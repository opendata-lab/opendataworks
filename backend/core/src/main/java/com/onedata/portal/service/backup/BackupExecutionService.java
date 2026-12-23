package com.onedata.portal.service.backup;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.onedata.portal.entity.BackupItem;
import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRepository;
import com.onedata.portal.entity.BackupRun;
import com.onedata.portal.entity.BackupScope;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.BackupItemMapper;
import com.onedata.portal.mapper.BackupPolicyMapper;
import com.onedata.portal.mapper.BackupRepositoryMapper;
import com.onedata.portal.mapper.BackupRunMapper;
import com.onedata.portal.mapper.BackupScopeMapper;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/**
 * 备份任务调度扫描、按库互斥占用、异步状态机推进与重启对账服务。
 */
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
    private final Set<Long> inFlightRuns = ConcurrentHashMap.newKeySet();

    @Autowired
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
            PlatformTransactionManager txManager) {
        this(policyMapper, scopeMapper, repositoryMapper, runMapper, itemMapper,
                repositoryService, manifestService, dorisClient, capacityService,
                new TransactionTemplate(txManager),
                Executors.newFixedThreadPool(4, r -> {
                    Thread t = new Thread(r, "odw-backup-worker");
                    t.setDaemon(true);
                    return t;
                }),
                Clock.systemDefaultZone());
    }

    BackupExecutionService(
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
            Executor executor,
            Clock clock) {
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

    /**
     * 每分钟扫描入口：先对账/推进在途作业，再在窗口内认领等待重试和到期自动任务。
     */
    public void tick() {
        LocalDateTime now = LocalDateTime.now(clock);
        reconcileActiveRuns();

        BackupPolicy policy = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        if (policy == null || policy.getMinioConfigId() == null || !StringUtils.hasText(policy.getBucket())) {
            return;
        }
        Optional<BackupSchedulePlanner.WindowMatch> windowOpt = BackupSchedulePlanner.resolveWindow(policy, now);
        if (windowOpt.isEmpty()) {
            return;
        }
        LocalDate bizDate = windowOpt.get().bizDate();

        promoteWaitingRuns(bizDate);

        List<BackupScope> scopes = scopeMapper.selectList(new LambdaQueryWrapper<BackupScope>()
                .eq(BackupScope::getEnabled, true)
                .orderByAsc(BackupScope::getId));
        for (BackupScope scope : scopes) {
            if (scope.getActiveRunId() != null) {
                continue;
            }
            Long runId = tryClaimAutoRun(policy, scope.getId(), bizDate, now);
            if (runId != null) {
                dispatchAsync(runId, false);
            }
        }
    }

    /**
     * 显式重试失败运行：走相同库互斥；在窗口内立即启动，过窗则排至下个窗口。
     */
    public BackupRun retryRun(Long failedRunId) {
        BackupPolicy policy = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        if (policy == null || policy.getMinioConfigId() == null || !StringUtils.hasText(policy.getBucket())) {
            throw new BusinessException("请先完成全局备份设置");
        }
        BackupRun failed = runMapper.selectById(failedRunId);
        if (failed == null) {
            throw new IllegalArgumentException("运行记录不存在: " + failedRunId);
        }
        if (!BackupRun.STATUS_FAILED.equals(failed.getStatus())) {
            throw new BusinessException("仅失败的备份记录支持重试");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Optional<BackupSchedulePlanner.WindowMatch> window = BackupSchedulePlanner.resolveWindow(policy, now);
        LocalDate bizDate = window.map(BackupSchedulePlanner.WindowMatch::bizDate)
                .orElseGet(() -> BackupSchedulePlanner.nextWindowBizDate(policy, now));
        boolean inWindow = window.isPresent();

        BackupRun created = tx.execute(status -> {
            BackupScope scope = scopeMapper.selectByIdForUpdate(failed.getScopeId());
            if (scope == null || !Boolean.TRUE.equals(scope.getEnabled())) {
                throw new BusinessException("该库已移出备份范围，无法重试");
            }
            if (scope.getActiveRunId() != null) {
                throw new BusinessException("该库已有进行中的备份或恢复任务，请稍后再试");
            }
            BackupRepository activeRepo = repositoryService.findActiveRepository(scope.getClusterId());
            BackupRun latestFull = activeRepo == null
                    ? null
                    : runMapper.findLatestSuccessFull(scope.getId(), activeRepo.getId());
            String runType = latestFull == null || BackupRun.TYPE_FULL.equals(failed.getRunType())
                    ? BackupRun.TYPE_FULL
                    : BackupRun.TYPE_DELTA;
            int attempt = runMapper.maxAttempt(scope.getId(), bizDate, runType) + 1;

            BackupRun next = new BackupRun();
            next.setScopeId(scope.getId());
            next.setClusterId(scope.getClusterId());
            next.setDbName(scope.getDbName());
            next.setBizDate(bizDate);
            next.setRunType(runType);
            next.setAttempt(attempt);
            next.setTriggerType(BackupRun.TRIGGER_RETRY);
            next.setEmptyRun(false);
            next.setActualBytes(0L);
            next.setTableCount(0);
            next.setPartitionCount(0);
            next.setStatus(inWindow ? BackupRun.STATUS_PENDING : BackupRun.STATUS_WAITING);
            next.setStep(BackupRun.STEP_INIT);
            runMapper.insert(next);

            if (inWindow) {
                scopeMapper.update(null, new LambdaUpdateWrapper<BackupScope>()
                        .eq(BackupScope::getId, scope.getId())
                        .set(BackupScope::getActiveRunId, next.getId()));
            }
            return next;
        });

        if (created != null && inWindow) {
            dispatchAsync(created.getId(), false);
        }
        return created;
    }

    public void reconcileActiveRuns() {
        List<BackupRun> active = runMapper.selectList(new LambdaQueryWrapper<BackupRun>()
                .in(BackupRun::getRunType, BackupRun.TYPE_FULL, BackupRun.TYPE_DELTA)
                .in(BackupRun::getStatus, BackupRun.STATUS_PENDING, BackupRun.STATUS_RUNNING)
                .orderByAsc(BackupRun::getId));
        if (active == null) {
            return;
        }
        for (BackupRun run : active) {
            dispatchAsync(run.getId(), true);
        }
    }

    private void promoteWaitingRuns(LocalDate bizDate) {
        List<BackupRun> waiting = runMapper.selectList(new LambdaQueryWrapper<BackupRun>()
                .in(BackupRun::getRunType, BackupRun.TYPE_FULL, BackupRun.TYPE_DELTA)
                .eq(BackupRun::getStatus, BackupRun.STATUS_WAITING)
                .le(BackupRun::getBizDate, bizDate)
                .orderByAsc(BackupRun::getId));
        if (waiting == null) {
            return;
        }
        for (BackupRun w : waiting) {
            Long claimedId = tx.execute(status -> {
                BackupScope scope = scopeMapper.selectByIdForUpdate(w.getScopeId());
                if (scope == null || !Boolean.TRUE.equals(scope.getEnabled()) || scope.getActiveRunId() != null) {
                    return null;
                }
                BackupRun fresh = runMapper.selectById(w.getId());
                if (fresh == null || !BackupRun.STATUS_WAITING.equals(fresh.getStatus())) {
                    return null;
                }
                runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                        .eq(BackupRun::getId, fresh.getId())
                        .eq(BackupRun::getStatus, BackupRun.STATUS_WAITING)
                        .set(BackupRun::getBizDate, bizDate)
                        .set(BackupRun::getStatus, BackupRun.STATUS_PENDING)
                        .set(BackupRun::getStep, BackupRun.STEP_INIT));
                scopeMapper.update(null, new LambdaUpdateWrapper<BackupScope>()
                        .eq(BackupScope::getId, scope.getId())
                        .set(BackupScope::getActiveRunId, fresh.getId()));
                return fresh.getId();
            });
            if (claimedId != null) {
                dispatchAsync(claimedId, false);
            }
        }
    }

    private Long tryClaimAutoRun(BackupPolicy policy, Long scopeId, LocalDate bizDate, LocalDateTime now) {
        return tx.execute(status -> {
            BackupScope scope = scopeMapper.selectByIdForUpdate(scopeId);
            if (scope == null || !Boolean.TRUE.equals(scope.getEnabled()) || scope.getActiveRunId() != null) {
                return null;
            }
            Long existingToday = runMapper.selectCount(new LambdaQueryWrapper<BackupRun>()
                    .eq(BackupRun::getScopeId, scopeId)
                    .eq(BackupRun::getBizDate, bizDate)
                    .eq(BackupRun::getTriggerType, BackupRun.TRIGGER_AUTO)
                    .in(BackupRun::getRunType, BackupRun.TYPE_FULL, BackupRun.TYPE_DELTA));
            boolean hasAutoToday = existingToday != null && existingToday > 0;

            BackupRepository activeRepo = repositoryService.findActiveRepository(scope.getClusterId());
            BackupRun latestFull = activeRepo == null
                    ? null
                    : runMapper.findLatestSuccessFull(scope.getId(), activeRepo.getId());

            BackupSchedulePlanner.Decision decision = BackupSchedulePlanner.decide(
                    policy, bizDate, now, latestFull, hasAutoToday);
            if (decision != BackupSchedulePlanner.Decision.FULL
                    && decision != BackupSchedulePlanner.Decision.DELTA) {
                return null;
            }
            String runType = decision == BackupSchedulePlanner.Decision.FULL
                    ? BackupRun.TYPE_FULL
                    : BackupRun.TYPE_DELTA;
            int attempt = runMapper.maxAttempt(scope.getId(), bizDate, runType) + 1;

            BackupRun run = new BackupRun();
            run.setScopeId(scope.getId());
            run.setClusterId(scope.getClusterId());
            run.setDbName(scope.getDbName());
            run.setBizDate(bizDate);
            run.setRunType(runType);
            run.setAttempt(attempt);
            run.setTriggerType(BackupRun.TRIGGER_AUTO);
            run.setStatus(BackupRun.STATUS_PENDING);
            run.setStep(BackupRun.STEP_INIT);
            run.setEmptyRun(false);
            run.setActualBytes(0L);
            run.setTableCount(0);
            run.setPartitionCount(0);
            runMapper.insert(run);

            scopeMapper.update(null, new LambdaUpdateWrapper<BackupScope>()
                    .eq(BackupScope::getId, scope.getId())
                    .set(BackupScope::getActiveRunId, run.getId()));
            return run.getId();
        });
    }

    private void dispatchAsync(Long runId, boolean reconcileMode) {
        if (!inFlightRuns.add(runId)) {
            return;
        }
        executor.execute(() -> {
            try {
                advanceRun(runId, reconcileMode);
            } catch (Exception e) {
                log.error("Unhandled backup worker error for runId={}", runId, e);
            } finally {
                inFlightRuns.remove(runId);
            }
        });
    }

    /**
     * 推进单个运行记录的当前就绪步骤。
     */
    void advanceRun(Long runId, boolean reconcileMode) {
        BackupRun run = runMapper.selectById(runId);
        if (run == null) {
            return;
        }
        if (!BackupRun.STATUS_PENDING.equals(run.getStatus())
                && !BackupRun.STATUS_RUNNING.equals(run.getStatus())) {
            return;
        }
        String step = run.getStep() == null ? BackupRun.STEP_INIT : run.getStep();
        try {
            switch (step) {
                case BackupRun.STEP_INIT -> handleInitAndSubmit(run);
                case BackupRun.STEP_SUBMITTING -> {
                    if (reconcileMode) {
                        reconcileSubmitting(run);
                    } else {
                        submitSnapshot(run, null);
                    }
                }
                case BackupRun.STEP_POLLING -> pollDorisBackup(run);
                case BackupRun.STEP_VERIFYING -> verifySnapshot(run);
                default -> log.warn("Unknown backup step {} for runId={}", step, runId);
            }
        } catch (Exception e) {
            failRun(run, sanitizeError(e));
        }
    }

    private void handleInitAndSubmit(BackupRun run) {
        BackupPolicy policy = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        BackupScope scope = scopeMapper.selectById(run.getScopeId());
        if (policy == null || scope == null) {
            failRun(run, "备份策略或库范围不存在");
            return;
        }

        BackupRepository repo = repositoryService.ensureActiveRepository(scope.getClusterId(), policy);
        BackupRun baseFull = runMapper.findLatestSuccessFull(scope.getId(), repo.getId());
        Long baseRoundId = baseFull != null ? baseFull.getId() : null;

        // If DELTA requested but no active-repo FULL exists (e.g. repo switched), upgrade to FULL.
        final String effectiveType = (BackupRun.TYPE_DELTA.equals(run.getRunType()) && baseRoundId == null)
                ? BackupRun.TYPE_FULL
                : run.getRunType();
        if (!Objects.equals(effectiveType, run.getRunType())) {
            run.setRunType(effectiveType);
            runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                    .eq(BackupRun::getId, run.getId())
                    .set(BackupRun::getRunType, effectiveType));
        }

        String snapshotName = buildSnapshotName(run.getId(), run.getBizDate());
        BackupManifestService.Manifest manifest = manifestService.computeManifest(
                scope, effectiveType, baseRoundId, repo.getRepoName(), snapshotName);

        LocalDateTime now = LocalDateTime.now(clock);
        if (manifest.isEmpty()) {
            tx.executeWithoutResult(status -> {
                for (BackupItem item : manifest.items()) {
                    item.setRunId(run.getId());
                    item.setStatus(BackupItem.STATUS_SUCCESS);
                    itemMapper.insert(item);
                }
                // Empty FULL does NOT start a new round ("范围为空不切轮").
                Long roundId = BackupRun.TYPE_DELTA.equals(effectiveType) ? baseRoundId : null;
                runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                        .eq(BackupRun::getId, run.getId())
                        .set(BackupRun::getRepoId, repo.getId())
                        .set(BackupRun::getRoundId, roundId)
                        .set(BackupRun::getEmptyRun, true)
                        .set(BackupRun::getTableCount, 0)
                        .set(BackupRun::getPartitionCount, 0)
                        .set(BackupRun::getStartedAt, now)
                        .set(BackupRun::getFinishedAt, now)
                        .set(BackupRun::getStatus, BackupRun.STATUS_SUCCESS)
                        .set(BackupRun::getStep, BackupRun.STEP_DONE));
                scopeMapper.releaseActiveRun(scope.getId(), run.getId());
            });
            return;
        }

        // Persist pre-submit sampled manifest and claim INIT -> SUBMITTING atomically.
        Boolean claimed = tx.execute(status -> {
            int updated = runMapper.advanceStep(
                    run.getId(), BackupRun.STEP_INIT, BackupRun.STEP_SUBMITTING, BackupRun.STATUS_RUNNING);
            if (updated == 0) {
                return false;
            }
            for (BackupItem item : manifest.items()) {
                item.setRunId(run.getId());
                itemMapper.insert(item);
            }
            runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                    .eq(BackupRun::getId, run.getId())
                    .set(BackupRun::getRepoId, repo.getId())
                    .set(BackupRun::getRoundId, BackupRun.TYPE_DELTA.equals(effectiveType) ? baseRoundId : null)
                    .set(BackupRun::getSnapshotName, snapshotName)
                    .set(BackupRun::getTableCount, manifest.backupTableCount())
                    .set(BackupRun::getPartitionCount, manifest.backupPartitionCount())
                    .set(BackupRun::getStartedAt, now));
            return true;
        });
        if (!Boolean.TRUE.equals(claimed)) {
            return;
        }

        run.setRepoId(repo.getId());
        run.setSnapshotName(snapshotName);
        run.setStep(BackupRun.STEP_SUBMITTING);
        run.setStatus(BackupRun.STATUS_RUNNING);
        submitSnapshot(run, manifest.backupSql());
    }

    private void submitSnapshot(BackupRun run, String backupSql) {
        if (!StringUtils.hasText(backupSql)) {
            reconcileSubmitting(run);
            return;
        }
        // Pre-submit occupancy check on Doris (blocks if any external BACKUP/RESTORE is running on this db).
        List<Map<String, Object>> backupRows = dorisClient.showBackup(run.getClusterId(), run.getDbName());
        Map<String, Object> existingOwn = findBackupRow(backupRows, run.getSnapshotName(), null);
        if (existingOwn != null) {
            adoptDorisJob(run, existingOwn);
            return;
        }
        if (hasActiveDorisJob(backupRows)
                || hasActiveDorisJob(dorisClient.showRestore(run.getClusterId(), run.getDbName()))) {
            failRun(run, "目标库在 Doris 中存在未完成的备份或恢复作业，已阻挡本次提交");
            return;
        }

        dorisClient.executeDdl(run.getClusterId(), backupSql);

        List<Map<String, Object>> afterRows = dorisClient.showBackup(run.getClusterId(), run.getDbName());
        Map<String, Object> submitted = findBackupRow(afterRows, run.getSnapshotName(), null);
        Long jobId = submitted != null ? parseLong(BackupRepositoryService.firstText(submitted, "JobId", "job_id")) : null;

        runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                .eq(BackupRun::getId, run.getId())
                .eq(BackupRun::getStep, BackupRun.STEP_SUBMITTING)
                .set(BackupRun::getDorisJobId, jobId)
                .set(BackupRun::getStep, BackupRun.STEP_POLLING));
        run.setDorisJobId(jobId);
        run.setStep(BackupRun.STEP_POLLING);

        if (submitted != null && isTerminalState(BackupRepositoryService.firstText(submitted, "State", "state"))) {
            pollDorisBackup(run);
        }
    }

    /**
     * 重启对账：遇到停在 SUBMITTING 的运行，先查 SHOW BACKUP / SHOW SNAPSHOT，绝不盲重发。
     */
    private void reconcileSubmitting(BackupRun run) {
        if (StringUtils.hasText(run.getSnapshotName())) {
            List<Map<String, Object>> backupRows = dorisClient.showBackup(run.getClusterId(), run.getDbName());
            Map<String, Object> own = findBackupRow(backupRows, run.getSnapshotName(), run.getDorisJobId());
            if (own != null) {
                adoptDorisJob(run, own);
                return;
            }
            if (findOkSnapshot(run) != null) {
                runMapper.advanceStep(
                        run.getId(), BackupRun.STEP_SUBMITTING, BackupRun.STEP_VERIFYING, BackupRun.STATUS_RUNNING);
                run.setStep(BackupRun.STEP_VERIFYING);
                verifySnapshot(run);
                return;
            }
        }
        markNeedsAttention(run, "服务重启时无法确认该次备份是否已提交到 Doris，已保留库占用，请人工核实后处理");
    }

    private void adoptDorisJob(BackupRun run, Map<String, Object> row) {
        Long jobId = parseLong(BackupRepositoryService.firstText(row, "JobId", "job_id"));
        runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                .eq(BackupRun::getId, run.getId())
                .eq(BackupRun::getStep, BackupRun.STEP_SUBMITTING)
                .set(BackupRun::getDorisJobId, jobId)
                .set(BackupRun::getStep, BackupRun.STEP_POLLING));
        run.setDorisJobId(jobId);
        run.setStep(BackupRun.STEP_POLLING);
        pollDorisBackup(run);
    }

    private void pollDorisBackup(BackupRun run) {
        List<Map<String, Object>> rows = dorisClient.showBackup(run.getClusterId(), run.getDbName());
        Map<String, Object> row = findBackupRow(rows, run.getSnapshotName(), run.getDorisJobId());
        if (row == null) {
            if (findOkSnapshot(run) != null) {
                runMapper.advanceStep(
                        run.getId(), BackupRun.STEP_POLLING, BackupRun.STEP_VERIFYING, BackupRun.STATUS_RUNNING);
                run.setStep(BackupRun.STEP_VERIFYING);
                verifySnapshot(run);
                return;
            }
            markNeedsAttention(run, "SHOW BACKUP 未找到已提交作业且仓库未确认快照，已保留库占用等待核实");
            return;
        }
        String state = BackupRepositoryService.firstText(row, "State", "state");
        if ("FINISHED".equalsIgnoreCase(state)) {
            int moved = runMapper.advanceStep(
                    run.getId(), BackupRun.STEP_POLLING, BackupRun.STEP_VERIFYING, BackupRun.STATUS_RUNNING);
            if (moved > 0) {
                run.setStep(BackupRun.STEP_VERIFYING);
                verifySnapshot(run);
            }
            return;
        }
        if ("CANCELLED".equalsIgnoreCase(state)) {
            String statusText = BackupRepositoryService.firstText(row, "Status", "status", "ErrMsg", "err_msg");
            failRun(run, sanitizeError(StringUtils.hasText(statusText) ? statusText : "Doris 备份作业已取消"));
        }
        // Otherwise still in progress (PENDING / SNAPSHOTING / UPLOAD_SNAPSHOT / UPLOADING / SAVE_META / UPLOAD_INFO)
    }

    private void verifySnapshot(BackupRun run) {
        Map<String, Object> snap = findOkSnapshot(run);
        if (snap == null) {
            failRun(run, "SHOW SNAPSHOT 未找到状态为 OK 的快照: " + run.getSnapshotName());
            return;
        }
        String timestamp = BackupRepositoryService.firstText(snap, "Timestamp", "timestamp", "backup_timestamp");
        if (!StringUtils.hasText(timestamp)) {
            failRun(run, "SHOW SNAPSHOT 缺少有效的备份时间戳");
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        tx.executeWithoutResult(status -> {
            int moved = runMapper.advanceStep(
                    run.getId(), BackupRun.STEP_VERIFYING, BackupRun.STEP_DONE, BackupRun.STATUS_SUCCESS);
            if (moved == 0) {
                return;
            }
            itemMapper.updateStatusByRunId(run.getId(), BackupItem.STATUS_SUCCESS);
            Long roundId = BackupRun.TYPE_FULL.equals(run.getRunType()) ? run.getId() : run.getRoundId();
            runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                    .eq(BackupRun::getId, run.getId())
                    .set(BackupRun::getBackupTimestamp, timestamp)
                    .set(BackupRun::getRoundId, roundId)
                    .set(BackupRun::getFinishedAt, now)
                    .set(BackupRun::getErrorMessage, null));
            scopeMapper.releaseActiveRun(run.getScopeId(), run.getId());
        });

        try {
            capacityService.refreshUsage();
        } catch (Exception e) {
            log.warn("Post-backup usage refresh failed for runId={}: {}", run.getId(), e.getMessage());
        }
    }

    private Map<String, Object> findOkSnapshot(BackupRun run) {
        if (run.getRepoId() == null || !StringUtils.hasText(run.getSnapshotName())) {
            return null;
        }
        BackupRepository repo = repositoryMapper.selectById(run.getRepoId());
        if (repo == null) {
            return null;
        }
        List<Map<String, Object>> snaps =
                dorisClient.showSnapshots(run.getClusterId(), repo.getRepoName(), run.getSnapshotName());
        for (Map<String, Object> row : snaps) {
            String name = BackupRepositoryService.firstText(row, "Snapshot", "snapshot", "snapshot_name");
            String status = BackupRepositoryService.firstText(row, "Status", "status");
            if (run.getSnapshotName().equals(name) && "OK".equalsIgnoreCase(status)) {
                return row;
            }
        }
        return null;
    }

    private void failRun(BackupRun run, String reason) {
        LocalDateTime now = LocalDateTime.now(clock);
        tx.executeWithoutResult(status -> {
            itemMapper.updateStatusByRunId(run.getId(), BackupItem.STATUS_FAILED);
            runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                    .eq(BackupRun::getId, run.getId())
                    .set(BackupRun::getStatus, BackupRun.STATUS_FAILED)
                    .set(BackupRun::getStep, BackupRun.STEP_DONE)
                    .set(BackupRun::getFinishedAt, now)
                    .set(BackupRun::getErrorMessage, reason));
            scopeMapper.releaseActiveRun(run.getScopeId(), run.getId());
        });
    }

    private void markNeedsAttention(BackupRun run, String reason) {
        runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                .eq(BackupRun::getId, run.getId())
                .set(BackupRun::getStatus, BackupRun.STATUS_NEEDS_ATTENTION)
                .set(BackupRun::getErrorMessage, reason));
        log.warn("Backup run {} marked NEEDS_ATTENTION (occupancy retained): {}", run.getId(), reason);
    }

    static String buildSnapshotName(Long runId, LocalDate bizDate) {
        String datePart = bizDate != null ? SNAPSHOT_DATE.format(bizDate) : "00000000";
        return "odw_r" + runId + "_" + datePart;
    }

    static boolean hasActiveDorisJob(List<Map<String, Object>> rows) {
        if (rows == null) return false;
        for (Map<String, Object> row : rows) {
            String state = BackupRepositoryService.firstText(row, "State", "state");
            if (StringUtils.hasText(state) && !isTerminalState(state)) {
                return true;
            }
        }
        return false;
    }

    static boolean isTerminalState(String state) {
        if (!StringUtils.hasText(state)) return false;
        String upper = state.trim().toUpperCase(Locale.ROOT);
        return "FINISHED".equals(upper) || "CANCELLED".equals(upper);
    }

    private Map<String, Object> findBackupRow(
            List<Map<String, Object>> rows, String snapshotName, Long dorisJobId) {
        if (rows == null) return null;
        for (Map<String, Object> row : rows) {
            String name = BackupRepositoryService.firstText(row, "SnapshotName", "snapshot_name");
            Long jobId = parseLong(BackupRepositoryService.firstText(row, "JobId", "job_id"));
            if (StringUtils.hasText(snapshotName) && snapshotName.equals(name)) {
                if (dorisJobId == null || Objects.equals(dorisJobId, jobId)) {
                    return row;
                }
            }
        }
        return null;
    }

    private Long parseLong(String text) {
        if (!StringUtils.hasText(text)) return null;
        try {
            return Long.parseLong(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String sanitizeError(Throwable t) {
        if (t == null) return "未知错误";
        String msg = t.getMessage();
        if (!StringUtils.hasText(msg) && t.getCause() != null) {
            msg = t.getCause().getMessage();
        }
        return sanitizeError(msg);
    }

    static String sanitizeError(String msg) {
        if (!StringUtils.hasText(msg)) return "备份执行失败";
        String clean = CREDENTIAL_PATTERN.matcher(msg).replaceAll("$1=***");
        return clean.length() > 900 ? clean.substring(0, 900) : clean;
    }
}
