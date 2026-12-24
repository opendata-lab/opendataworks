package com.onedata.portal.service.backup;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRepository;
import com.onedata.portal.entity.BackupRun;
import com.onedata.portal.entity.BackupScope;
import com.onedata.portal.entity.MinioConfig;
import com.onedata.portal.mapper.BackupPolicyMapper;
import com.onedata.portal.mapper.BackupRepositoryMapper;
import com.onedata.portal.mapper.BackupRunMapper;
import com.onedata.portal.mapper.BackupScopeMapper;
import com.onedata.portal.service.MinioConfigService;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/**
 * 整轮过期清理。最早保留日 = 今天 − (7×保留周数 − 1)。只有同库已有一次不晚于最早日的成功全量，
 * 它之前的整轮（含无变化日、失败和跳过的运行）才过期；已移出的库以移出日封轮，移出日早于最早日即整体过期。
 * 锁库且库上没有进行中的备份或恢复、Doris 也没有活动作业时，先把这些运行记成 DELETING，
 * 恢复链只取成功运行，此后不会再引用它们；再逐份删快照目录，复列为空才记 EXPIRED，删不净的下次按原前缀重试。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BackupCleanupService {

    private static final List<String> EXPIRABLE = List.of(
            BackupRun.STATUS_SUCCESS, BackupRun.STATUS_FAILED, BackupRun.STATUS_SKIPPED);

    private final BackupPolicyMapper policyMapper;
    private final BackupScopeMapper scopeMapper;
    private final BackupRunMapper runMapper;
    private final BackupRepositoryMapper repositoryMapper;
    private final MinioConfigService minioConfigService;
    private final BackupS3Client s3Client;
    private final BackupDorisClient dorisClient;
    private final BackupCapacityService capacityService;
    private final TransactionTemplate tx;
    private final Clock clock;

    public void tick() {
        BackupPolicy policy = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        if (policy == null || policy.getMinioConfigId() == null || policy.getRetentionWeeks() == null) return;
        LocalDate earliest = LocalDate.now(clock).minusDays(7L * policy.getRetentionWeeks() - 1);
        for (BackupScope scope : scopeMapper.selectList(null)) {
            try {
                expireRounds(scope, policy.getRetentionWeeks(), earliest);
            } catch (RuntimeException e) {
                log.warn("Backup cleanup skipped scope {}.{}: {}", scope.getClusterId(), scope.getDbName(), e.getMessage());
            }
        }
        boolean removed = false;
        for (BackupRun run : runMapper.selectList(new LambdaQueryWrapper<BackupRun>()
                .eq(BackupRun::getStatus, BackupRun.STATUS_DELETING).orderByAsc(BackupRun::getId))) {
            removed |= deleteSnapshot(run);
        }
        if (removed) capacityService.refreshUsage();
    }

    /**
     * 返回本库可以过期的运行 ID 上界（不含）；null 表示没有可清理的整轮。
     * 保留期内最早那次成功备份所在的轮及以后都留着；保留期内没有成功备份时，至少留最近一轮成功全量作增量基准。
     */
    static Long expiryBound(BackupScope scope, LocalDate earliest, List<BackupRun> runs) {
        if (!Boolean.TRUE.equals(scope.getEnabled()) && scope.getDisabledAt() != null
                && scope.getDisabledAt().toLocalDate().isBefore(earliest)) {
            return Long.MAX_VALUE;
        }
        List<RestoreChain.ScopeRun> success = runs.stream()
                .filter(r -> BackupRun.STATUS_SUCCESS.equals(r.getStatus()) && r.getBizDate() != null)
                .map(r -> new RestoreChain.ScopeRun(r.getId(), r.getBizDate(), r.getRunType(), r.getRoundId())).toList();
        Long retained = RestoreChain.earliestRetainedRound(success, earliest);
        if (retained != null) return retained;
        return success.stream().filter(r -> BackupRun.TYPE_FULL.equals(r.runType()) && r.roundId() != null)
                .map(RestoreChain.ScopeRun::runId).max(Comparator.naturalOrder()).orElse(null);
    }

    private void expireRounds(BackupScope scope, int retentionWeeks, LocalDate earliest) {
        if (scope.getActiveRunId() != null) return;
        List<BackupRun> runs = runMapper.selectList(new LambdaQueryWrapper<BackupRun>()
                .eq(BackupRun::getScopeId, scope.getId())
                .in(BackupRun::getRunType, BackupRun.TYPE_FULL, BackupRun.TYPE_DELTA));
        Long bound = expiryBound(scope, earliest, runs);
        if (bound == null) return;
        List<BackupRun> expiring = runs.stream()
                .filter(r -> r.getId() < bound && EXPIRABLE.contains(r.getStatus())).toList();
        if (expiring.isEmpty()) return;
        List<Long> withSnapshot = expiring.stream().filter(r -> StringUtils.hasText(r.getSnapshotName())).map(BackupRun::getId).toList();
        List<Long> withoutSnapshot = expiring.stream().filter(r -> !StringUtils.hasText(r.getSnapshotName())).map(BackupRun::getId).toList();
        if (!withSnapshot.isEmpty()
                && (BackupExecutionService.hasActiveDorisJob(dorisClient.showBackup(scope.getClusterId(), scope.getDbName()))
                || BackupExecutionService.hasActiveDorisJob(dorisClient.showRestore(scope.getClusterId(), scope.getDbName())))) {
            log.info("Backup cleanup deferred for {}.{}: Doris has an active backup or restore job", scope.getClusterId(), scope.getDbName());
            return;
        }
        tx.executeWithoutResult(s -> {
            BackupScope locked = scopeMapper.selectByIdForUpdate(scope.getId());
            if (locked == null || locked.getActiveRunId() != null) return;
            // 扫描期间管理员改了保留周数，或把库重新加回、移出：这一轮先不动，下一分钟按新设置重算
            BackupPolicy current = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
            if (current == null || !Objects.equals(current.getRetentionWeeks(), retentionWeeks)
                    || !Objects.equals(locked.getEnabled(), scope.getEnabled())
                    || !Objects.equals(locked.getDisabledAt(), scope.getDisabledAt())) return;
            if (!withSnapshot.isEmpty()) mark(withSnapshot, BackupRun.STATUS_DELETING);
            if (!withoutSnapshot.isEmpty()) mark(withoutSnapshot, BackupRun.STATUS_EXPIRED);
        });
        log.info("Backup cleanup expired {} runs of {}.{} before run {}", expiring.size(),
                scope.getClusterId(), scope.getDbName(), bound == Long.MAX_VALUE ? "(removed)" : bound);
    }

    private void mark(List<Long> ids, String status) {
        runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                .in(BackupRun::getId, ids).in(BackupRun::getStatus, EXPIRABLE)
                .set(BackupRun::getStatus, status));
    }

    private boolean deleteSnapshot(BackupRun run) {
        BackupRepository repo = run.getRepoId() == null ? null : repositoryMapper.selectById(run.getRepoId());
        // 只删平台自己生成的快照：仓库属于同一计算源，快照名是 odw_r<本次运行 ID>_<日期>
        if (repo == null || !Objects.equals(repo.getClusterId(), run.getClusterId())
                || run.getSnapshotName() == null || !run.getSnapshotName().matches("odw_r" + run.getId() + "_\\d{8}")) {
            note(run, "快照归属无法确认，未删除 MinIO 对象，请按运维手册人工核对");
            return false;
        }
        MinioConfig minio = minioConfigService.getById(repo.getMinioConfigId());
        if (minio == null) {
            note(run, "MinIO 环境不存在，暂未删除，下次重试");
            return false;
        }
        String prefix = BackupS3Client.snapshotPrefix(repo.getBasePath(), repo.getRepoName(), run.getSnapshotName());
        if (!s3Client.deleteSnapshotPrefix(minio, repo.getBucket(), prefix)) {
            note(run, "部分对象删除失败，下次重试");
            return false;
        }
        runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                .eq(BackupRun::getId, run.getId()).eq(BackupRun::getStatus, BackupRun.STATUS_DELETING)
                .set(BackupRun::getStatus, BackupRun.STATUS_EXPIRED));
        return true;
    }

    private void note(BackupRun run, String message) {
        if (message.equals(run.getErrorMessage())) return;
        log.warn("Backup cleanup of run {} ({}): {}", run.getId(), run.getSnapshotName(), message);
        runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                .eq(BackupRun::getId, run.getId()).set(BackupRun::getErrorMessage, message));
    }
}
