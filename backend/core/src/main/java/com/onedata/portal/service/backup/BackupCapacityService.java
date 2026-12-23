package com.onedata.portal.service.backup;

import com.onedata.portal.dto.portal.NotificationModels;
import org.springframework.context.ApplicationEventPublisher;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.MinioConfigService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 备份容量实测服务：汇总各活跃仓库前缀的对象字节数并维护 80% 预警线状态。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BackupCapacityService {

    private final BackupPolicyMapper policyMapper;
    private final BackupRepositoryMapper repositoryMapper;
    private final BackupScopeMapper scopeMapper;
    private final BackupRunMapper runMapper;
    private final MinioConfigService minioConfigService;
    private final BackupS3Client s3Client;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    /**
     * 扫描所有活跃仓库独立前缀的对象字节和，按快照归属更新仓库、运行、库及策略总用量。
     * S3 扫描失败时保留上次测量值与采样时间。
     */
    public void refreshUsage() {
        BackupPolicy policy = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        if (policy == null || policy.getMinioConfigId() == null) return;
        List<BackupRepository> repos = repositoryMapper.selectList(
                new LambdaQueryWrapper<BackupRepository>().eq(BackupRepository::getStatus, BackupRepository.STATUS_ACTIVE));
        if (repos == null || repos.isEmpty()) return;

        // 账表列是秒级 DATETIME，MySQL 会把毫秒四舍五入；取整秒，存下的预警时间才和通知里的时间一致
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Set<String> seenPrefixes = new HashSet<>();
        long platformTotal = 0L;
        Map<Long, Long> scopeTotals = new HashMap<>();

        for (BackupRepository repo : repos) {
            if (!seenPrefixes.add(repo.getMinioConfigId() + "|" + repo.getBucket() + "|" + repo.getBasePath())) continue;
            MinioConfig minio = minioConfigService.getById(repo.getMinioConfigId());
            if (minio == null) return;
            BackupS3Client.RepoUsage usage;
            try {
                usage = s3Client.measureRepoUsage(minio, repo.getBucket(), repo.getBasePath(), repo.getRepoName());
            } catch (RuntimeException e) {
                log.warn("Usage measurement failed for repo {}, keeping previous value: {}", repo.getRepoName(), e.getMessage());
                return;
            }
            platformTotal += usage.totalBytes();
            repositoryMapper.update(null, new LambdaUpdateWrapper<BackupRepository>()
                    .eq(BackupRepository::getId, repo.getId())
                    .set(BackupRepository::getUsedBytes, usage.totalBytes())
                    .set(BackupRepository::getMeasuredAt, now));

            List<BackupRun> runs = runMapper.selectList(new LambdaQueryWrapper<BackupRun>()
                    .eq(BackupRun::getRepoId, repo.getId()).isNotNull(BackupRun::getSnapshotName));
            for (BackupRun run : runs) {
                Long snapBytes = usage.bytesBySnapshot().get(run.getSnapshotName());
                if (snapBytes == null) continue;
                if (!Objects.equals(run.getActualBytes(), snapBytes)) {
                    runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                            .eq(BackupRun::getId, run.getId()).set(BackupRun::getActualBytes, snapBytes));
                }
                if (run.getScopeId() != null) scopeTotals.merge(run.getScopeId(), snapBytes, Long::sum);
            }
        }

        for (BackupScope scope : scopeMapper.selectList(null)) {
            long bytes = scopeTotals.getOrDefault(scope.getId(), 0L);
            if (!Objects.equals(scope.getUsedBytes(), bytes)) {
                scopeMapper.update(null, new LambdaUpdateWrapper<BackupScope>()
                        .eq(BackupScope::getId, scope.getId()).set(BackupScope::getUsedBytes, bytes));
            }
        }

        long cap = policy.getCapBytes() == null ? 0L : policy.getCapBytes();
        boolean over80 = cap > 0 && platformTotal * 100L >= cap * 80L;
        LocalDateTime warningSince = over80 ? (policy.getWarningSince() != null ? policy.getWarningSince() : now) : null;
        // 只在首次越过 80% 时通知；降回 80% 以下后清空，下次越线再通知
        if (over80 && policy.getWarningSince() == null) events.publishEvent(new NotificationModels.BackupCapacityWarningEvent(now));
        policyMapper.update(null, new LambdaUpdateWrapper<BackupPolicy>()
                .eq(BackupPolicy::getId, BackupPolicy.SINGLETON_ID)
                .set(BackupPolicy::getUsedBytes, platformTotal)
                .set(BackupPolicy::getMeasuredAt, now)
                .set(BackupPolicy::getWarningSince, warningSince));
    }
}
