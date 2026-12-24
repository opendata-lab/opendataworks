package com.onedata.portal.service.backup;

import com.onedata.portal.dto.portal.NotificationModels;
import org.springframework.context.ApplicationEventPublisher;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/** 备份调度扫描、按库互斥占用、异步状态机推进与重启对账服务。 */
@Slf4j
@Service
public class BackupExecutionService {

    private static final DateTimeFormatter SNAPSHOT_DATE = DateTimeFormatter.BASIC_ISO_DATE;
    private static final Pattern CREDENTIAL_PATTERN = Pattern.compile(
            "(?i)(secret_key|access_key|aws_secret_key|aws_access_key|password)\\s*[:=]\\s*['\"]?[^'\",\\s)\\]]+['\"]?");

    private final BackupPolicyMapper policyMapper;
    private final BackupScopeMapper scopeMapper;
    private final BackupRepositoryMapper repositoryMapper;
    private final BackupRunMapper runMapper;
    private final BackupItemMapper itemMapper;
    private final BackupRepositoryService repositoryService;
    private final BackupManifestService manifestService;
    private final BackupDorisClient dorisClient;
    private final BackupCapacityService capacityService;
    private final TransactionTemplate tx;
    private final Executor executor;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    /** Doris 备份作业默认 1 天超时；提交后超过这个时长仍没有结果，说明一直对不上账，不再占着这个库。 */
    static final Duration STUCK_LIMIT = Duration.ofHours(25);
    private final Set<Long> inFlightRuns = ConcurrentHashMap.newKeySet();

    public BackupExecutionService(
            BackupPolicyMapper policyMapper,
            BackupScopeMapper scopeMapper,
            BackupRepositoryMapper repositoryMapper,
            BackupRunMapper runMapper,
            BackupItemMapper itemMapper,
            BackupRepositoryService repositoryService,
            BackupManifestService manifestService,
            BackupDorisClient dorisClient,
            BackupCapacityService capacityService,
            TransactionTemplate tx,
            @Qualifier("backupTaskExecutor") Executor executor,
            Clock clock,
            ApplicationEventPublisher events) {
        this.events = events;
        this.policyMapper = policyMapper;
        this.scopeMapper = scopeMapper;
        this.repositoryMapper = repositoryMapper;
        this.runMapper = runMapper;
        this.itemMapper = itemMapper;
        this.repositoryService = repositoryService;
        this.manifestService = manifestService;
        this.dorisClient = dorisClient;
        this.capacityService = capacityService;
        this.tx = tx;
        this.executor = executor;
        this.clock = clock;
    }

    public void tick() {
        reconcileActiveRuns();
        BackupPolicy policy = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        if (policy == null || policy.getMinioConfigId() == null || !StringUtils.hasText(policy.getBucket())) return;
        LocalDateTime now = LocalDateTime.now(clock);
        var windowOpt = BackupSchedulePlanner.resolveWindow(policy, now);
        if (windowOpt.isEmpty()) return;
        LocalDate bizDate = windowOpt.get().bizDate();

        List<BackupScope> scopes = scopeMapper.selectList(new LambdaQueryWrapper<BackupScope>()
                .eq(BackupScope::getEnabled, true).orderByAsc(BackupScope::getId));
        for (BackupScope scope : scopes) {
            if (scope.getActiveRunId() != null) continue;
            Long runId = tryClaimAutoRun(policy, scope.getId(), bizDate, now);
            if (runId != null) dispatchAsync(runId, false);
        }
    }

    public BackupRun retryRun(Long failedRunId) {
        BackupPolicy policy = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        if (policy == null || policy.getMinioConfigId() == null || !StringUtils.hasText(policy.getBucket())) {
            throw new BusinessException("请先完成全局备份设置");
        }
        BackupRun failed = runMapper.selectById(failedRunId);
        if (failed == null) throw new IllegalArgumentException("运行记录不存在: " + failedRunId);
        if (!BackupRun.STATUS_FAILED.equals(failed.getStatus())) {
            throw new BusinessException("仅失败的备份记录支持重试");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        var window = BackupSchedulePlanner.resolveWindow(policy, now);
        if (window.isEmpty()) {
            throw new BusinessException("当前不在备份窗口内，请在备份窗口内重试");
        }
        LocalDate bizDate = window.get().bizDate();

        BackupRun created = tx.execute(s -> {
            BackupScope scope = scopeMapper.selectByIdForUpdate(failed.getScopeId());
            if (scope == null || !Boolean.TRUE.equals(scope.getEnabled())) {
                throw new BusinessException("该库已移出备份范围，无法重试");
            }
            if (scope.getActiveRunId() != null) {
                throw new BusinessException("该库已有进行中的备份或恢复任务，请稍后再试");
            }
            BackupRepository repo = repositoryService.findActiveRepository(scope.getClusterId());
            BackupRun latestFull = repo == null ? null : runMapper.findLatestSuccessFull(scope.getId(), repo.getId());
            String runType = (latestFull == null || BackupRun.TYPE_FULL.equals(failed.getRunType()))
                    ? BackupRun.TYPE_FULL : BackupRun.TYPE_DELTA;
            return insertClaimedRun(scope, bizDate, runType, BackupRun.TRIGGER_RETRY);
        });
        if (created != null) dispatchAsync(created.getId(), false);
        return created;
    }

    /**
     * 「立即备份」：没有全量时做全量，否则只备变化的部分；业务日记为今天。
     * 夜间窗口内由定时任务负责，不接受手动触发，避免同一窗口里两次运行的业务日交错。
     */
    public BackupRun runNow(Long scopeId) {
        BackupPolicy policy = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        if (policy == null || policy.getMinioConfigId() == null || !StringUtils.hasText(policy.getBucket())) {
            throw new BusinessException("请先完成全局备份设置");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (BackupSchedulePlanner.resolveWindow(policy, now).isPresent()) {
            throw new BusinessException("现在是夜间备份窗口，会自动备份，请在窗口外再手动备份");
        }
        BackupRun created = tx.execute(s -> {
            BackupScope scope = scopeMapper.selectByIdForUpdate(scopeId);
            if (scope == null || !Boolean.TRUE.equals(scope.getEnabled())) throw new BusinessException("该库不在备份范围内");
            if (scope.getActiveRunId() != null) throw new BusinessException("该库已有进行中的备份或恢复任务，请稍后再试");
            BackupRepository repo = repositoryService.findActiveRepository(scope.getClusterId());
            BackupRun latestFull = repo == null ? null : runMapper.findLatestSuccessFull(scope.getId(), repo.getId());
            String runType = latestFull == null ? BackupRun.TYPE_FULL : BackupRun.TYPE_DELTA;
            return insertClaimedRun(scope, now.toLocalDate(), runType, BackupRun.TRIGGER_MANUAL);
        });
        dispatchAsync(created.getId(), false);
        return created;
    }

    public void reconcileActiveRuns() {
        List<BackupRun> active = runMapper.selectList(new LambdaQueryWrapper<BackupRun>()
                .in(BackupRun::getRunType, BackupRun.TYPE_FULL, BackupRun.TYPE_DELTA)
                .in(BackupRun::getStatus, BackupRun.STATUS_PENDING, BackupRun.STATUS_RUNNING)
                .orderByAsc(BackupRun::getId));
        if (active != null) active.forEach(r -> dispatchAsync(r.getId(), true));
    }

    private Long tryClaimAutoRun(BackupPolicy policy, Long scopeId, LocalDate bizDate, LocalDateTime now) {
        return tx.execute(s -> {
            BackupScope scope = scopeMapper.selectByIdForUpdate(scopeId);
            if (scope == null || !Boolean.TRUE.equals(scope.getEnabled()) || scope.getActiveRunId() != null) return null;
            Long todayCount = runMapper.selectCount(new LambdaQueryWrapper<BackupRun>()
                    .eq(BackupRun::getScopeId, scopeId).eq(BackupRun::getBizDate, bizDate)
                    .eq(BackupRun::getTriggerType, BackupRun.TRIGGER_AUTO)
                    .in(BackupRun::getRunType, BackupRun.TYPE_FULL, BackupRun.TYPE_DELTA));
            BackupRepository repo = repositoryService.findActiveRepository(scope.getClusterId());
            BackupRun latestFull = repo == null ? null : runMapper.findLatestSuccessFull(scope.getId(), repo.getId());
            var decision = BackupSchedulePlanner.decide(policy, bizDate, now, latestFull, todayCount != null && todayCount > 0);
            if (decision != BackupSchedulePlanner.Decision.FULL && decision != BackupSchedulePlanner.Decision.DELTA) return null;
            String runType = decision == BackupSchedulePlanner.Decision.FULL ? BackupRun.TYPE_FULL : BackupRun.TYPE_DELTA;
            return insertClaimedRun(scope, bizDate, runType, BackupRun.TRIGGER_AUTO).getId();
        });
    }

    private BackupRun insertClaimedRun(BackupScope scope, LocalDate bizDate, String runType, String trigger) {
        BackupRun run = new BackupRun();
        run.setScopeId(scope.getId());
        run.setClusterId(scope.getClusterId());
        run.setDbName(scope.getDbName());
        run.setBizDate(bizDate);
        run.setRunType(runType);
        run.setAttempt(runMapper.maxAttempt(scope.getId(), bizDate, runType) + 1);
        run.setTriggerType(trigger);
        run.setStatus(BackupRun.STATUS_PENDING);
        run.setStep(BackupRun.STEP_INIT);
        run.setEmptyRun(false);
        run.setActualBytes(0L);
        run.setTableCount(0);
        run.setPartitionCount(0);
        runMapper.insert(run);
        scopeMapper.update(null, new LambdaUpdateWrapper<BackupScope>()
                .eq(BackupScope::getId, scope.getId()).set(BackupScope::getActiveRunId, run.getId()));
        return run;
    }

    private void dispatchAsync(Long runId, boolean reconcileMode) {
        if (!inFlightRuns.add(runId)) return;
        executor.execute(() -> {
            try { advanceRun(runId, reconcileMode); }
            catch (Exception e) { log.error("Unhandled backup worker error for runId={}", runId, e); }
            finally { inFlightRuns.remove(runId); }
        });
    }

    void advanceRun(Long runId, boolean reconcileMode) {
        BackupRun run = runMapper.selectById(runId);
        if (run == null || (!BackupRun.STATUS_PENDING.equals(run.getStatus())
                && !BackupRun.STATUS_RUNNING.equals(run.getStatus()))) return;
        String step = run.getStep() == null ? BackupRun.STEP_INIT : run.getStep();
        if (!BackupRun.STEP_INIT.equals(step) && run.getStartedAt() != null
                && run.getStartedAt().plus(STUCK_LIMIT).isBefore(LocalDateTime.now(clock))) {
            finishWithStatus(run, BackupRun.STATUS_FAILED, "提交后超过 25 小时仍未拿到结果（Doris 备份作业默认 1 天超时），按失败处理");
            return;
        }
        try {
            switch (step) {
                case BackupRun.STEP_INIT -> handleInitAndSubmit(run);
                case BackupRun.STEP_SUBMITTING -> { if (reconcileMode) reconcileSubmitting(run); else submitSnapshot(run, null); }
                case BackupRun.STEP_POLLING -> pollDorisBackup(run);
                case BackupRun.STEP_VERIFYING -> verifySnapshot(run);
                default -> log.warn("Unknown backup step {} for runId={}", step, runId);
            }
        } catch (Exception e) {
            BackupRun latest = runMapper.selectById(runId);
            String nowStep = latest == null || latest.getStep() == null ? BackupRun.STEP_INIT : latest.getStep();
            if (BackupRun.STEP_INIT.equals(nowStep)) {
                finishWithStatus(run, BackupRun.STATUS_FAILED, sanitizeError(e));
            } else {
                // 已进入提交/轮询/校验：作业可能已在 Doris 中，保留占用，下一分钟按快照名对账
                log.warn("Backup run {} step {} hit {}, will reconcile next tick", runId, nowStep, e.getMessage());
            }
        }
    }

    private void handleInitAndSubmit(BackupRun run) {
        BackupPolicy policy = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        BackupScope scope = scopeMapper.selectById(run.getScopeId());
        if (policy == null || scope == null) {
            finishWithStatus(run, BackupRun.STATUS_FAILED, "备份策略或库范围不存在");
            return;
        }
        var window = BackupSchedulePlanner.resolveWindow(policy, LocalDateTime.now(clock));
        if (BackupRun.TRIGGER_MANUAL.equals(run.getTriggerType())) {
            // 手动备份点下后、提交前进程重启，再处理时可能已进入夜间窗口或过了当天：不再提交，交给定时任务
            if (window.isPresent() || !Objects.equals(LocalDate.now(clock), run.getBizDate())) {
                finishWithStatus(run, BackupRun.STATUS_SKIPPED, "手动备份未及时提交，已进入夜间窗口或过了当天，由定时备份接手");
                return;
            }
        } else if (window.isEmpty() || !Objects.equals(window.get().bizDate(), run.getBizDate())) {
            finishWithStatus(run, BackupRun.STATUS_SKIPPED, "已过本次备份窗口，未提交，下次窗口补差");
            return;
        }
        BackupRepository repo = repositoryService.ensureActiveRepository(scope.getClusterId(), policy);
        BackupRun baseFull = runMapper.findLatestSuccessFull(scope.getId(), repo.getId());
        Long baseRoundId = baseFull != null ? baseFull.getId() : null;
        final String effectiveType = (BackupRun.TYPE_DELTA.equals(run.getRunType()) && baseRoundId == null)
                ? BackupRun.TYPE_FULL : run.getRunType();
        if (!Objects.equals(effectiveType, run.getRunType())) {
            run.setRunType(effectiveType);
            runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                    .eq(BackupRun::getId, run.getId()).set(BackupRun::getRunType, effectiveType));
        }

        String snapshotName = "odw_r" + run.getId() + "_"
                + (run.getBizDate() != null ? SNAPSHOT_DATE.format(run.getBizDate()) : "00000000");
        var manifest = manifestService.computeManifest(scope, effectiveType, baseRoundId, repo.getRepoName(), snapshotName);
        LocalDateTime now = LocalDateTime.now(clock);

        if (manifest.isEmpty()) {
            tx.executeWithoutResult(s -> {
                for (BackupItem item : manifest.items()) {
                    item.setRunId(run.getId());
                    item.setStatus(BackupItem.STATUS_SUCCESS);
                    itemMapper.insert(item);
                }
                Long roundId = BackupRun.TYPE_DELTA.equals(effectiveType) ? baseRoundId : null;
                runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                        .eq(BackupRun::getId, run.getId()).set(BackupRun::getRepoId, repo.getId())
                        .set(BackupRun::getRoundId, roundId).set(BackupRun::getEmptyRun, true)
                        .set(BackupRun::getStartedAt, now).set(BackupRun::getFinishedAt, now)
                        .set(BackupRun::getStatus, BackupRun.STATUS_SUCCESS).set(BackupRun::getStep, BackupRun.STEP_DONE));
                scopeMapper.releaseActiveRun(scope.getId(), run.getId());
            });
            return;
        }

        Boolean claimed = tx.execute(s -> {
            if (runMapper.advanceStep(run.getId(), BackupRun.STEP_INIT, BackupRun.STEP_SUBMITTING, BackupRun.STATUS_RUNNING) == 0) {
                return false;
            }
            for (BackupItem item : manifest.items()) {
                item.setRunId(run.getId());
                itemMapper.insert(item);
            }
            runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                    .eq(BackupRun::getId, run.getId()).set(BackupRun::getRepoId, repo.getId())
                    .set(BackupRun::getRoundId, BackupRun.TYPE_DELTA.equals(effectiveType) ? baseRoundId : null)
                    .set(BackupRun::getSnapshotName, snapshotName)
                    .set(BackupRun::getTableCount, manifest.backupTableCount())
                    .set(BackupRun::getPartitionCount, manifest.backupPartitionCount())
                    .set(BackupRun::getStartedAt, now));
            return true;
        });
        if (!Boolean.TRUE.equals(claimed)) return;

        run.setRepoId(repo.getId());
        run.setRoundId(BackupRun.TYPE_DELTA.equals(effectiveType) ? baseRoundId : null);
        run.setSnapshotName(snapshotName);
        run.setStep(BackupRun.STEP_SUBMITTING);
        run.setStatus(BackupRun.STATUS_RUNNING);
        submitSnapshot(run, manifest.backupSql());
    }

    private void submitSnapshot(BackupRun run, String backupSql) {
        if (!StringUtils.hasText(backupSql)) { reconcileSubmitting(run); return; }
        List<Map<String, Object>> backupRows = dorisClient.showBackup(run.getClusterId(), run.getDbName());
        Map<String, Object> own = findBackupRow(backupRows, run.getSnapshotName());
        if (own != null) { adoptDorisJob(run, own); return; }
        if (hasActiveDorisJob(backupRows) || hasActiveDorisJob(dorisClient.showRestore(run.getClusterId(), run.getDbName()))) {
            finishWithStatus(run, BackupRun.STATUS_SKIPPED, "目标库在 Doris 中存在进行中的备份或恢复作业，本次跳过，下次窗口补差");
            return;
        }
        dorisClient.executeDdl(run.getClusterId(), backupSql);
        Map<String, Object> submitted = findBackupRow(
                dorisClient.showBackup(run.getClusterId(), run.getDbName()), run.getSnapshotName());
        Long jobId = submitted != null ? parseLong(BackupRepositoryService.firstText(submitted, "JobId", "job_id")) : null;
        runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                .eq(BackupRun::getId, run.getId()).eq(BackupRun::getStep, BackupRun.STEP_SUBMITTING)
                .set(BackupRun::getDorisJobId, jobId).set(BackupRun::getStep, BackupRun.STEP_POLLING));
        run.setDorisJobId(jobId);
        run.setStep(BackupRun.STEP_POLLING);
        if (submitted != null && isTerminalState(BackupRepositoryService.firstText(submitted, "State", "state"))) {
            pollDorisBackup(run);
        }
    }

    private void reconcileSubmitting(BackupRun run) {
        if (StringUtils.hasText(run.getSnapshotName())) {
            Map<String, Object> own = findBackupRow(
                    dorisClient.showBackup(run.getClusterId(), run.getDbName()), run.getSnapshotName());
            if (own != null) { adoptDorisJob(run, own); return; }
            if (findOkSnapshot(run) != null) {
                runMapper.advanceStep(run.getId(), BackupRun.STEP_SUBMITTING, BackupRun.STEP_VERIFYING, BackupRun.STATUS_RUNNING);
                run.setStep(BackupRun.STEP_VERIFYING);
                verifySnapshot(run);
                return;
            }
        }
        finishWithStatus(run, BackupRun.STATUS_FAILED, "Doris 中没有该次备份作业，仓库也没有对应快照，按失败处理");
    }

    private void adoptDorisJob(BackupRun run, Map<String, Object> row) {
        Long jobId = parseLong(BackupRepositoryService.firstText(row, "JobId", "job_id"));
        runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                .eq(BackupRun::getId, run.getId()).eq(BackupRun::getStep, BackupRun.STEP_SUBMITTING)
                .set(BackupRun::getDorisJobId, jobId).set(BackupRun::getStep, BackupRun.STEP_POLLING));
        run.setDorisJobId(jobId);
        run.setStep(BackupRun.STEP_POLLING);
        pollDorisBackup(run);
    }

    private void pollDorisBackup(BackupRun run) {
        Map<String, Object> row = findBackupRow(
                dorisClient.showBackup(run.getClusterId(), run.getDbName()), run.getSnapshotName());
        if (row == null) {
            if (findOkSnapshot(run) != null) {
                runMapper.advanceStep(run.getId(), BackupRun.STEP_POLLING, BackupRun.STEP_VERIFYING, BackupRun.STATUS_RUNNING);
                run.setStep(BackupRun.STEP_VERIFYING);
                verifySnapshot(run);
            } else {
                finishWithStatus(run, BackupRun.STATUS_FAILED, "SHOW BACKUP 找不到该作业，仓库也没有对应快照，按失败处理");
            }
            return;
        }
        Long currentJobId = parseLong(BackupRepositoryService.firstText(row, "JobId", "job_id"));
        if (currentJobId != null && !Objects.equals(currentJobId, run.getDorisJobId())) {
            runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                    .eq(BackupRun::getId, run.getId()).set(BackupRun::getDorisJobId, currentJobId));
            run.setDorisJobId(currentJobId);
        }
        String state = BackupRepositoryService.firstText(row, "State", "state");
        if ("FINISHED".equalsIgnoreCase(state)) {
            if (runMapper.advanceStep(run.getId(), BackupRun.STEP_POLLING, BackupRun.STEP_VERIFYING, BackupRun.STATUS_RUNNING) > 0) {
                run.setStep(BackupRun.STEP_VERIFYING);
                verifySnapshot(run);
            }
        } else if ("CANCELLED".equalsIgnoreCase(state)) {
            String err = BackupRepositoryService.firstText(row, "Status", "status", "ErrMsg", "err_msg");
            finishWithStatus(run, BackupRun.STATUS_FAILED, sanitizeError(StringUtils.hasText(err) ? err : "Doris 备份作业已取消"));
        }
    }

    private void verifySnapshot(BackupRun run) {
        Map<String, Object> snap = findOkSnapshot(run);
        String ts = snap == null ? null : BackupRepositoryService.firstText(snap, "Timestamp", "timestamp", "backup_timestamp");
        if (!StringUtils.hasText(ts)) {
            finishWithStatus(run, BackupRun.STATUS_FAILED, "SHOW SNAPSHOT 未确认 OK 快照或缺少有效时间戳: " + run.getSnapshotName());
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        tx.executeWithoutResult(s -> {
            if (runMapper.advanceStep(run.getId(), BackupRun.STEP_VERIFYING, BackupRun.STEP_DONE, BackupRun.STATUS_SUCCESS) == 0) return;
            itemMapper.updateStatusByRunId(run.getId(), BackupItem.STATUS_SUCCESS);
            LambdaUpdateWrapper<BackupRun> done = new LambdaUpdateWrapper<BackupRun>()
                    .eq(BackupRun::getId, run.getId()).set(BackupRun::getBackupTimestamp, ts)
                    .set(BackupRun::getFinishedAt, now).set(BackupRun::getErrorMessage, null);
            if (BackupRun.TYPE_FULL.equals(run.getRunType())) done.set(BackupRun::getRoundId, run.getId());
            runMapper.update(null, done);
            scopeMapper.releaseActiveRun(run.getScopeId(), run.getId());
        });
        try { capacityService.refreshUsage(); }
        catch (Exception e) { log.warn("Post-backup usage refresh failed for runId={}: {}", run.getId(), e.getMessage()); }
    }

    private Map<String, Object> findOkSnapshot(BackupRun run) {
        if (run.getRepoId() == null || !StringUtils.hasText(run.getSnapshotName())) return null;
        BackupRepository repo = repositoryMapper.selectById(run.getRepoId());
        if (repo == null) return null;
        for (Map<String, Object> row : dorisClient.showSnapshots(run.getClusterId(), repo.getRepoName(), run.getSnapshotName())) {
            String name = BackupRepositoryService.firstText(row, "Snapshot", "snapshot", "snapshot_name");
            String status = BackupRepositoryService.firstText(row, "Status", "status");
            if (run.getSnapshotName().equals(name) && "OK".equalsIgnoreCase(status)) return row;
        }
        return null;
    }

    private void finishWithStatus(BackupRun run, String finalStatus, String reason) {
        LocalDateTime now = LocalDateTime.now(clock);
        tx.executeWithoutResult(s -> {
            int won = runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                    .eq(BackupRun::getId, run.getId())
                    .in(BackupRun::getStatus, BackupRun.STATUS_PENDING, BackupRun.STATUS_RUNNING)
                    .set(BackupRun::getStatus, finalStatus)
                    .set(BackupRun::getStep, BackupRun.STEP_DONE).set(BackupRun::getFinishedAt, now)
                    .set(BackupRun::getErrorMessage, reason));
            if (won == 0) return;
            itemMapper.updateStatusByRunId(run.getId(), BackupItem.STATUS_FAILED);
            scopeMapper.releaseActiveRun(run.getScopeId(), run.getId());
            // 提交后才通知（NotificationService 的 AFTER_COMMIT 监听）
            if (BackupRun.STATUS_FAILED.equals(finalStatus)
                    && (BackupRun.TYPE_FULL.equals(run.getRunType()) || BackupRun.TYPE_DELTA.equals(run.getRunType()))) {
                events.publishEvent(new NotificationModels.BackupRunFailedEvent(run.getId()));
            }
        });
    }

    static boolean hasActiveDorisJob(List<Map<String, Object>> rows) {
        return rows != null && rows.stream()
                .map(r -> BackupRepositoryService.firstText(r, "State", "state"))
                .anyMatch(s -> StringUtils.hasText(s) && !isTerminalState(s));
    }

    static boolean isTerminalState(String state) {
        return StringUtils.hasText(state) && ("FINISHED".equalsIgnoreCase(state.trim()) || "CANCELLED".equalsIgnoreCase(state.trim()));
    }

    /** 快照名 odw_r{runId}_{日期} 每次运行唯一；Doris 离开 PENDING 时会换 JobId，所以只按名字找，取最后一行。 */
    private static Map<String, Object> findBackupRow(List<Map<String, Object>> rows, String snapshotName) {
        if (rows == null || !StringUtils.hasText(snapshotName)) return null;
        Map<String, Object> found = null;
        for (Map<String, Object> r : rows) {
            if (snapshotName.equals(BackupRepositoryService.firstText(r, "SnapshotName", "snapshot_name"))) found = r;
        }
        return found;
    }

    private static Long parseLong(String s) {
        try { return StringUtils.hasText(s) ? Long.parseLong(s.trim()) : null; } catch (NumberFormatException e) { return null; }
    }

    static String sanitizeError(Throwable t) {
        if (t == null) return "未知错误";
        String msg = StringUtils.hasText(t.getMessage()) ? t.getMessage() : (t.getCause() != null ? t.getCause().getMessage() : null);
        return sanitizeError(msg);
    }

    static String sanitizeError(String msg) {
        if (!StringUtils.hasText(msg)) return "备份执行失败";
        String clean = CREDENTIAL_PATTERN.matcher(msg).replaceAll("$1=***");
        return clean.length() > 900 ? clean.substring(0, 900) : clean;
    }
}
