package com.onedata.portal.service.backup;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.dto.backup.DataBackupModels.*;
import com.onedata.portal.dto.portal.NotificationModels;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.service.MetadataRefresh;
import com.onedata.portal.service.SpaceAccessService;
import com.onedata.portal.service.health.DorisBackends;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/**
 * 空间管理员把一张表在原库原名上恢复到保留期内某天（U5），或从 Doris 回收站直接找回刚删的表（U6）。
 * 步骤：保护（暂停读写工作流的调度）→ 原表改名为 t_bak_日期 → 按链逐步 RESTORE → 核对 → 恢复调度。
 * 任一步失败先确认 Doris 作业已终止，删掉能确认是本次回放的半成品，把保留表改回原名、核实物理 ID 后才恢复调度；
 * 原表本已删除、归属不清或回滚失败时保持暂停和占库，标记 NEEDS_ATTENTION，由平台管理员人工处理后解除。
 */
@Slf4j
@Service
public class RestoreService {
    static final String STEP_PROTECT = "PROTECT", STEP_RENAME = "RENAME", STEP_RESTORE = "RESTORE",
            STEP_RECOVER = "RECOVER", STEP_VERIFY = "VERIFY", STEP_RESUME = "RESUME", STEP_ROLLBACK = "ROLLBACK",
            STEP_RESUME_AFTER_ROLLBACK = "RESUME_AFTER_ROLLBACK", STEP_RESUME_AFTER_ABORT = "RESUME_AFTER_ABORT";
    static final String MODE_RESTORE = "RESTORE", MODE_RECOVER = "RECOVER";
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");
    private static final DateTimeFormatter BAK_DATE = DateTimeFormatter.BASIC_ISO_DATE;
    /** 冷启动估时：单 BE 约 100 MB/s 下载加每步固定 1 分钟（A5）。 */
    private static final long BYTES_PER_SECOND = 100L * 1024 * 1024;
    private static final Duration STUCK_LIMIT = Duration.ofHours(25);
    private static final Duration MISSING_JOB_LIMIT = Duration.ofMinutes(10);
    /** 失败原因里带这个标记表示做过回滚，通知同时发给平台管理员。 */
    public static final String ROLLED_BACK = "已回滚到恢复前状态";

    private final SpaceAccessService spaces;
    private final BackupVisibility visibility;
    private final BackupScopeMapper scopeMapper;
    private final BackupRunMapper runMapper;
    private final BackupItemMapper itemMapper;
    private final BackupRepositoryMapper repoMapper;
    private final BackupManifestService manifest;
    private final BackupDorisClient doris;
    private final DorisBackends backends;
    private final DatasourceSubjectAccessService access;
    private final RestoreProtectionService protection;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final Executor executor;
    private final Clock clock;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();

    public RestoreService(SpaceAccessService spaces, BackupVisibility visibility, BackupScopeMapper scopeMapper,
                          BackupRunMapper runMapper, BackupItemMapper itemMapper, BackupRepositoryMapper repoMapper,
                          BackupManifestService manifest, BackupDorisClient doris, DorisBackends backends,
                          DatasourceSubjectAccessService access, RestoreProtectionService protection,
                          ApplicationEventPublisher events, TransactionTemplate tx,
                          @Qualifier("backupTaskExecutor") Executor executor, Clock clock) {
        this.spaces = spaces; this.visibility = visibility; this.scopeMapper = scopeMapper; this.runMapper = runMapper;
        this.itemMapper = itemMapper; this.repoMapper = repoMapper; this.manifest = manifest; this.doris = doris;
        this.backends = backends; this.access = access; this.protection = protection; this.events = events;
        this.tx = tx; this.executor = executor; this.clock = clock;
    }

    /** 恢复回放的一步，存在 backup_run.chain_json。 */
    public record ChainStep(Long runId, LocalDate bizDate, String snapshot, String timestamp, String repoName,
                            boolean whole, List<String> partitions) {}

    private record Target(BackupScope scope, String table, Long tableId) {
        boolean exists() { return tableId != null; }
    }

    // ===== 查询与预检（空间管理员）=====

    public List<RestoreTable> tables(Long spaceId) {
        requireSpaceAdmin(spaceId);
        LocalDate earliest = earliestDate();
        List<RestoreTable> out = new ArrayList<>();
        Set<String> listed = new HashSet<>();
        for (BackupScope scope : visibility.visibleScopes()) {
            // 从保留期内最早那次备份所在的轮起列表名：一直没变化的表只出现在那一轮的全量里
            Long round = RestoreChain.earliestRetainedRound(scopeRuns(scope), earliest);
            if (round == null) continue;
            List<String> names = itemMapper.tablesSince(scope.getId(), round);
            if (names.isEmpty()) continue;
            Set<String> live = new HashSet<>(doris.listOlapTables(scope.getClusterId(), scope.getDbName()));
            for (String name : names) {
                boolean exists = live.contains(name);
                // 现存的表要空间账号看得到；已删的表要空间账号还有它的授权（库级或这张表），和 Databricks / Snowflake 一样只列有权限恢复的
                if (exists ? !access.isVisible(scope.getClusterId(), scope.getDbName(), name)
                        : !access.hasGrantOn(scope.getClusterId(), scope.getDbName(), name)) continue;
                out.add(new RestoreTable(scope.getClusterId(), scope.getDbName(), name, exists));
                listed.add(scope.getClusterId() + "|" + scope.getDbName() + "|" + name);
            }
        }
        // 回收站里刚删的表：不论有没有备份记录，只要在空间看得到的库里就能直接找回
        for (Long clusterId : access.activeSourceNames().keySet()) {
            Set<String> dbs = new HashSet<>(access.databases(clusterId));
            for (var entry : doris.recycleBinTablesByDb(clusterId).entrySet()) {
                if (!dbs.contains(entry.getKey())) continue;
                Set<String> live = new HashSet<>(doris.listOlapTables(clusterId, entry.getKey()));
                for (String name : entry.getValue()) {
                    if (live.contains(name) || !access.hasGrantOn(clusterId, entry.getKey(), name)
                            || !listed.add(clusterId + "|" + entry.getKey() + "|" + name)) continue;
                    out.add(new RestoreTable(clusterId, entry.getKey(), name, false));
                }
            }
        }
        return out;
    }

    public RestorePoints points(Long spaceId, Long clusterId, String dbName, String table) {
        Target t = resolve(spaceId, clusterId, dbName, table);
        LocalDate earliest = earliestDate();
        var rows = runMapper.scopeSuccessRuns(t.scope().getId());
        var runs = toScopeRuns(rows);
        var history = history(t);
        Map<Long, BackupRunMapper.ScopeRunRow> byId = new HashMap<>();
        rows.forEach(r -> byId.put(r.getRunId(), r));
        List<RestorePoint> points = RestoreChain.selectablePoints(runs, history, earliest, manifest::parsePartitions).stream()
                .map(id -> new RestorePoint(id, byId.get(id).getBizDate(), byId.get(id).getFinishedAt(), byId.get(id).getRunType(),
                        RestoreChain.chainFor(runs, history, id, manifest::parsePartitions).map(RestoreChain.Chain::restoreBytes).orElse(0L)))
                .toList();
        return new RestorePoints(points, earliest);
    }

    public RestorePreview preview(Long spaceId, RestoreRequest req) {
        Target t = resolve(spaceId, req.clusterId(), req.dbName(), req.tableName(), MODE_RECOVER.equals(mode(req)));
        return buildPreview(spaceId, t, req);
    }

    public ManualSql manualSql(Long spaceId, RestoreRequest req, String targetDb) {
        Target t = resolve(spaceId, req.clusterId(), req.dbName(), req.tableName());
        if (targetDb == null || !IDENTIFIER.matcher(targetDb.trim()).matches()) {
            throw new IllegalArgumentException("目标库名只能包含字母、数字和下划线");
        }
        List<ChainStep> steps = chainSteps(t, requirePoint(t, req.targetRunId()).getRunId());
        String db = targetDb.trim();
        StringBuilder sql = new StringBuilder("-- 用 Doris ADMIN 账号逐条执行；每条执行后等 SHOW RESTORE FROM `")
                .append(db).append("` 里该 Label 的 State 为 FINISHED 再执行下一条。平台不执行这些语句。\n");
        for (int i = 0; i < steps.size(); i++) {
            ChainStep s = steps.get(i);
            sql.append("-- 第 ").append(i + 1).append(" 步：").append(s.bizDate()).append(s.whole() ? "（整表）" : "（增量）").append('\n')
                    .append(restoreSql(db, t.table(), s)).append(";\n");
        }
        return new ManualSql(sql.toString());
    }

    // ===== 发起 =====

    public Long submit(Long spaceId, RestoreRequest req) {
        Target t = resolve(spaceId, req.clusterId(), req.dbName(), req.tableName(), MODE_RECOVER.equals(mode(req)));
        boolean recover = MODE_RECOVER.equals(mode(req));
        OperationAuditContext.Handle audit = OperationAuditContext.active();
        if (audit != null) {
            audit.space(spaceId, spaces.verifiedSpaceName(spaceId));
            String db = t.scope().getDbName();
            String objName = StringUtils.hasText(db) ? db + "." + t.table() : t.table();
            audit.object("TABLE", t.tableId() != null ? String.valueOf(t.tableId()) : null, objName);
            audit.putSummary("dbName", db);
            audit.putSummary("originTableName", t.table());
            audit.putSummary("restoreMode", mode(req));
            if (!recover && req.targetRunId() != null) audit.putSummary("targetRunId", req.targetRunId());
        }
        if (!recover && !Boolean.TRUE.equals(req.confirmed())) {
            throw new BusinessException("请先确认：恢复期间该表不可用、原表保留为 _bak");
        }
        RestorePreview preview = buildPreview(spaceId, t, req);
        if (!preview.blockers().isEmpty()) throw new BusinessException(String.join("；", preview.blockers()));
        BackupRunMapper.ScopeRunRow point = recover ? null : requirePoint(t, req.targetRunId());
        List<ChainStep> steps = recover ? List.of() : chainSteps(t, point.getRunId());
        // 找回记下回收站里那张表的物理 ID，执行时只找回它、核对时也按它
        Long recycleId = recover ? recycleTableId(t) : null;
        LocalDateTime now = LocalDateTime.now(clock);
        String initiator = PrincipalContextHolder.require().getSubjectId() == null ? null
                : String.valueOf(PrincipalContextHolder.require().getSubjectId());
        BackupRun run = tx.execute(s -> {
            BackupScope scope = scopeMapper.selectByIdForUpdate(t.scope().getId());
            if (scope.getActiveRunId() != null) throw new BusinessException("该库正在备份或恢复，请稍后再试");
            if (!recover) requireChainStillValid(steps, point.getBizDate());
            BackupRun r = new BackupRun();
            r.setScopeId(scope.getId());
            r.setClusterId(scope.getClusterId());
            r.setDbName(scope.getDbName());
            r.setBizDate(LocalDate.now(clock));
            r.setRunType(recover ? BackupRun.TYPE_RECOVER : BackupRun.TYPE_RESTORE);
            r.setAttempt(1);
            r.setTriggerType("MANUAL");
            r.setStatus(BackupRun.STATUS_RUNNING);
            r.setStep(STEP_PROTECT);
            r.setEmptyRun(false);
            r.setActualBytes(preview.restoreBytes());
            r.setTableCount(1);
            r.setPartitionCount(0);
            r.setStartedAt(now);
            r.setEstimatedEndAt(now.plusMinutes(preview.estimatedMinutes()));
            r.setInitiatedBy(initiator);
            r.setSpaceId(spaceId);
            r.setTargetTable(t.table());
            r.setTargetDate(recover ? null : point.getBizDate());
            r.setTargetRunId(recover ? null : point.getRunId());
            r.setTargetBackupAt(recover ? null : point.getFinishedAt());
            r.setOriginalTableId(recover ? recycleId : t.tableId());
            r.setBackupTableName(t.exists() && !recover ? preview.backupTableName() : null);
            r.setChainJson(write(steps));
            r.setChainIndex(0);
            runMapper.insert(r);
            scopeMapper.update(null, new LambdaUpdateWrapper<BackupScope>()
                    .eq(BackupScope::getId, scope.getId()).set(BackupScope::getActiveRunId, r.getId()));
            return r;
        });
        if (audit != null) {
            if (audit.objectId() == null && run.getOriginalTableId() != null) {
                audit.object("TABLE", String.valueOf(run.getOriginalTableId()), audit.objectName());
            }
            audit.putSummary("accepted", true);
            audit.putSummary("runId", run.getId());
            audit.putSummary("runStatus", run.getStatus());
            if (run.getTargetDate() != null) audit.putSummary("targetDate", run.getTargetDate().toString());
            if (run.getBackupTableName() != null) audit.putSummary("backupTableName", run.getBackupTableName());
        }
        dispatch(run.getId());
        return run.getId();
    }

    /** 平台管理员按手册核实原名数据、Doris 作业终态和调度清单后解除保护（不自动解锁）。 */
    public void resolveAttention(Long runId) {
        if (!PrincipalContextHolder.require().isAdmin()) throw new ForbiddenException("仅平台管理员可解除恢复保护");
        BackupRun run = runMapper.selectById(runId);
        if (run == null || !BackupRun.STATUS_NEEDS_ATTENTION.equals(run.getStatus())) {
            throw new BusinessException("只有需要人工处理的恢复可以解除");
        }
        List<String> failed = protection.resume(runId);
        if (!failed.isEmpty()) throw new BusinessException("以下工作流的调度恢复失败，请重试：" + String.join("、", failed));
        finish(run, BackupRun.STATUS_FAILED, "平台管理员已人工处理并解除保护。" + Objects.requireNonNullElse(run.getErrorMessage(), ""));
    }

    // ===== 推进（每分钟一次，提交后立即一次）=====

    public void tick() {
        List<BackupRun> active = runMapper.selectList(new LambdaQueryWrapper<BackupRun>()
                .in(BackupRun::getRunType, BackupRun.TYPE_RESTORE, BackupRun.TYPE_RECOVER)
                .eq(BackupRun::getStatus, BackupRun.STATUS_RUNNING));
        if (active != null) active.forEach(r -> dispatch(r.getId()));
    }

    /** 「需要人工处理」的恢复调度一直停着：进入该状态的次日起每天提醒一次，直到平台管理员解除。 */
    public void remindAttention() {
        LocalDate today = LocalDate.now(clock);
        List<BackupRun> stuck = runMapper.selectList(new LambdaQueryWrapper<BackupRun>()
                .in(BackupRun::getRunType, BackupRun.TYPE_RESTORE, BackupRun.TYPE_RECOVER)
                .eq(BackupRun::getStatus, BackupRun.STATUS_NEEDS_ATTENTION));
        if (stuck == null) return;
        for (BackupRun run : stuck) {
            if (run.getFinishedAt() != null && run.getFinishedAt().toLocalDate().isBefore(today)) {
                events.publishEvent(new NotificationModels.RestoreAttentionReminderEvent(run.getId(), today));
            }
        }
    }

    private void dispatch(Long runId) {
        if (!inFlight.add(runId)) return;
        executor.execute(() -> {
            try { advance(runId); }
            catch (Exception e) { log.error("Restore worker error for run {}", runId, e); }
            finally { inFlight.remove(runId); }
        });
    }

    /** 一次处理到需要等待为止：步骤推进了就接着做下一步（最多 10 步），等 Doris 作业时留给下一分钟。 */
    void advance(Long runId) {
        for (int i = 0; i < 10; i++) {
            BackupRun before = runMapper.selectById(runId);
            if (before == null || !BackupRun.STATUS_RUNNING.equals(before.getStatus())) return;
            // 步骤函数会改传入对象，先记下原值再比较
            String step = before.getStep();
            Integer index = before.getChainIndex();
            advanceOnce(before);
            BackupRun after = runMapper.selectById(runId);
            if (after == null || Objects.equals(after.getStep(), step) && Objects.equals(after.getChainIndex(), index)) return;
        }
    }

    private void advanceOnce(BackupRun run) {
        Long runId = run.getId();
        String step = run.getStep();
        try {
            switch (step) {
                case STEP_PROTECT -> protect(run);
                case STEP_RENAME -> rename(run);
                case STEP_RESTORE -> replay(run);
                case STEP_RECOVER -> recover(run);
                case STEP_VERIFY -> verify(run);
                case STEP_RESUME, STEP_RESUME_AFTER_ROLLBACK, STEP_RESUME_AFTER_ABORT -> resume(run);
                case STEP_ROLLBACK -> rollback(run);
                default -> log.warn("Unknown restore step {} for run {}", step, runId);
            }
        } catch (BusinessException e) {
            onStepFailure(run, e.getMessage());
        } catch (RuntimeException e) {
            // 连接中断等：不把超时当失败，下一分钟按账表和 Doris 状态对账；超过 25 小时才按失败回滚
            log.warn("Restore run {} step {} hit {}, will retry", runId, step, e.getMessage());
            if (run.getStartedAt() != null && run.getStartedAt().plus(STUCK_LIMIT).isBefore(LocalDateTime.now(clock))) {
                onStepFailure(run, "超过 25 小时仍未完成：" + BackupExecutionService.sanitizeError(e));
            }
        }
    }

    private void protect(BackupRun run) {
        var affected = protection.affected(run.getClusterId(), run.getDbName(), run.getTargetTable());
        List<String> blockers = protection.blockers(affected, run.getSpaceId());
        if (!blockers.isEmpty()) { finish(run, BackupRun.STATUS_FAILED, String.join("；", blockers) + "（未改动表）"); return; }
        protection.pause(run.getId(), affected);
        // 暂停后再查一次，防止暂停前刚被调起的实例
        blockers = protection.blockers(affected, run.getSpaceId());
        if (!blockers.isEmpty()) {
            abort(run, String.join("；", blockers) + "（未改动表）");
            return;
        }
        String next = BackupRun.TYPE_RECOVER.equals(run.getRunType()) ? STEP_RECOVER
                : run.getOriginalTableId() != null ? STEP_RENAME : STEP_RESTORE;
        advanceStep(run, STEP_PROTECT, next);
    }

    private void rename(BackupRun run) {
        Long atName = doris.tableId(run.getClusterId(), run.getDbName(), run.getTargetTable());
        Long atBak = doris.tableId(run.getClusterId(), run.getDbName(), run.getBackupTableName());
        if (!(Objects.equals(atBak, run.getOriginalTableId()) && atName == null)) {
            if (!Objects.equals(atName, run.getOriginalTableId())) throw new BusinessException("原表已不是预检时的那张表（物理 ID 变了），已停止");
            if (atBak != null) throw new BusinessException("保留表名 " + run.getBackupTableName() + " 已被占用");
            doris.executeDdl(run.getClusterId(), "ALTER TABLE " + q(run.getDbName()) + "." + q(run.getTargetTable())
                    + " RENAME " + q(run.getBackupTableName()));
            if (!Objects.equals(doris.tableId(run.getClusterId(), run.getDbName(), run.getBackupTableName()), run.getOriginalTableId())) {
                throw new BusinessException("改名后核对保留表的物理 ID 不一致");
            }
        }
        advanceStep(run, STEP_RENAME, STEP_RESTORE);
    }

    /** 逐步回放：每步提交一次 RESTORE，等 SHOW RESTORE 里本次作业 FINISHED 再走下一步。 */
    /**
     * 回放一步。同一快照的 Label 会被多次恢复复用，所以提交前记下当时 SHOW RESTORE 里最大的 JobId，
     * 只认比它新的作业：dorisJobId 为负数表示「已提交、等新作业出现」，值是 -(基线 + 1)；为正数就是本步的作业 ID。
     */
    private void replay(BackupRun run) {
        List<ChainStep> steps = read(run.getChainJson());
        int index = run.getChainIndex() == null ? 0 : run.getChainIndex();
        if (index >= steps.size()) { advanceStep(run, STEP_RESTORE, STEP_VERIFY); return; }
        ChainStep step = steps.get(index);
        if (run.getDorisJobId() == null) {
            long baseline = maxRestoreJobId(run);
            long marker = -(baseline + 1);
            if (runMapper.update(null, new LambdaUpdateWrapper<BackupRun>().eq(BackupRun::getId, run.getId())
                    .isNull(BackupRun::getDorisJobId).set(BackupRun::getDorisJobId, marker)
                    .set(BackupRun::getStepSubmittedAt, LocalDateTime.now(clock))) == 0) return;
            run.setDorisJobId(marker);
            run.setStepSubmittedAt(LocalDateTime.now(clock));
            try {
                doris.executeDdl(run.getClusterId(), restoreSql(run.getDbName(), run.getTargetTable(), step));
            } catch (RuntimeException e) {
                // Doris 明确拒绝了这条 RESTORE（快照缺件、库表状态不对等）：本步没有作业，清掉已提交标记再按失败回滚。
                // 连接断开时 Doris 可能已经收下：保留标记，回滚会等作业出现或结束，超时仍看不到就转人工处理
                if (!connectionLost(e)) {
                    runMapper.update(null, new LambdaUpdateWrapper<BackupRun>().eq(BackupRun::getId, run.getId())
                            .eq(BackupRun::getDorisJobId, marker).set(BackupRun::getDorisJobId, null));
                    run.setDorisJobId(null);
                }
                throw new BusinessException("第 " + (index + 1) + " 步回放提交失败：" + BackupExecutionService.sanitizeError(e));
            }
        }
        Map<String, Object> job = currentRestoreJob(run, step.snapshot());
        if (job == null) {
            // 标了已提交却一直看不到新作业（提交前进程中断，或 Doris 状态不明）：不无限等，交给平台管理员核实
            if (missingTooLong(run) && !BackupExecutionService.hasActiveDorisJob(doris.showRestore(run.getClusterId(), run.getDbName()))) {
                throw new BusinessException("第 " + (index + 1) + " 步提交后 " + MISSING_JOB_LIMIT.toMinutes()
                        + " 分钟仍看不到 Doris 回放作业，提交状态不明");
            }
            return; // 新作业还没出现在 SHOW RESTORE 里，下一分钟再看
        }
        Long jobId = BackupDorisClient.toLong(job.get("JobId"));
        if (!Objects.equals(jobId, run.getDorisJobId())) {
            runMapper.update(null, new LambdaUpdateWrapper<BackupRun>().eq(BackupRun::getId, run.getId())
                    .set(BackupRun::getDorisJobId, jobId));
            run.setDorisJobId(jobId);
        }
        String state = String.valueOf(job.get("State"));
        if ("FINISHED".equalsIgnoreCase(state)) {
            runMapper.update(null, new LambdaUpdateWrapper<BackupRun>().eq(BackupRun::getId, run.getId())
                    .set(BackupRun::getChainIndex, index + 1).set(BackupRun::getDorisJobId, null)
                    .set(BackupRun::getStep, index + 1 >= steps.size() ? STEP_VERIFY : STEP_RESTORE));
        } else if ("CANCELLED".equalsIgnoreCase(state)) {
            throw new BusinessException("第 " + (index + 1) + " 步回放被 Doris 取消："
                    + BackupExecutionService.sanitizeError(String.valueOf(job.getOrDefault("Status", ""))));
        }
    }

    /** 锁库后再核对一次：预检到加锁之间过了零点或清理把这一轮标成了过期，就不能再用这条链。 */
    private void requireChainStillValid(List<ChainStep> steps, LocalDate targetDate) {
        List<Long> ids = steps.stream().map(ChainStep::runId).distinct().toList();
        long ok = runMapper.selectBatchIds(ids).stream().filter(r -> BackupRun.STATUS_SUCCESS.equals(r.getStatus())).count();
        if (targetDate.isBefore(earliestDate()) || ok != ids.size()) {
            throw new BusinessException("这一天的备份刚过保留期或正在清理，请刷新后另选日期");
        }
    }

    /** 已提交的一步超过时限仍看不到作业。用应用时钟记下的提交时间，旧记录没有时退回到开始时间。 */
    private boolean missingTooLong(BackupRun run) {
        LocalDateTime since = run.getStepSubmittedAt() != null ? run.getStepSubmittedAt() : run.getStartedAt();
        return since == null || since.plus(MISSING_JOB_LIMIT).isBefore(LocalDateTime.now(clock));
    }

    /** 连接断开、超时这类错误：语句可能已经被 Doris 收下。 */
    static boolean connectionLost(Throwable e) {
        for (Throwable c = e; c != null; c = c.getCause()) {
            if (c instanceof java.sql.SQLException sql && sql.getSQLState() != null && sql.getSQLState().startsWith("08")) return true;
            if (c instanceof java.sql.SQLRecoverableException || c instanceof java.sql.SQLTransientConnectionException
                    || c instanceof java.io.IOException) return true;
            if (c.getClass().getName().contains("CommunicationsException")) return true;
        }
        return false;
    }

    private long maxRestoreJobId(BackupRun run) {
        long max = 0;
        for (var row : doris.showRestore(run.getClusterId(), run.getDbName())) {
            Long id = BackupDorisClient.toLong(row.get("JobId"));
            if (id != null && id > max) max = id;
        }
        return max;
    }

    /** 本步的作业：已知 ID 就按 ID 找；还在等就找该 Label 下比基线新的。 */
    private Map<String, Object> currentRestoreJob(BackupRun run, String label) {
        Long marker = run.getDorisJobId();
        if (marker == null) return null;
        Map<String, Object> found = null;
        long foundId = -1;
        for (var row : doris.showRestore(run.getClusterId(), run.getDbName())) {
            Long id = BackupDorisClient.toLong(row.get("JobId"));
            if (id == null) continue;
            if (marker > 0 && id.equals(marker)) return row;
            // 已知 ID 找不到时（FE 重启后作业可能换了 ID），认同一 Label 下更新的作业
            long floor = marker > 0 ? marker : -marker - 1;
            if (label.equals(String.valueOf(row.get("Label"))) && id > floor && id > foundId) {
                found = row;
                foundId = id;
            }
        }
        return found;
    }

    private void recover(BackupRun run) {
        Long atName = doris.tableId(run.getClusterId(), run.getDbName(), run.getTargetTable());
        if (atName == null) {
            boolean stillThere = doris.recycleBinTables(run.getClusterId(), run.getDbName(), run.getTargetTable()).stream()
                    .anyMatch(r -> Objects.equals(BackupDorisClient.toLong(r.get("TableId")), run.getOriginalTableId()));
            if (!stillThere) throw new BusinessException("回收站里已没有这张表（可能已过期），请改选日期从备份恢复");
            doris.executeDdl(run.getClusterId(), "RECOVER TABLE " + q(run.getDbName()) + "." + q(run.getTargetTable()));
        } else if (!atName.equals(run.getOriginalTableId())) {
            // 原名下出现了另一张表（不是回收站里选中的那张）：不找回、不当成功
            throw new BusinessException("原名下已出现另一张同名表，未执行找回");
        }
        advanceStep(run, STEP_RECOVER, STEP_VERIFY);
    }

    private void verify(BackupRun run) {
        Long atName = doris.tableId(run.getClusterId(), run.getDbName(), run.getTargetTable());
        if (atName == null) throw new BusinessException("回放结束后原名下没有表");
        if (BackupRun.TYPE_RECOVER.equals(run.getRunType()) && !atName.equals(run.getOriginalTableId())) {
            throw new BusinessException("找回后原名下不是回收站里的那张表");
        }
        events.publishEvent(new MetadataRefresh(run.getClusterId(), run.getDbName(), run.getTargetTable(), false, run.getSpaceId()));
        if (run.getBackupTableName() != null) {
            events.publishEvent(new MetadataRefresh(run.getClusterId(), run.getDbName(), run.getBackupTableName(), false, run.getSpaceId()));
        }
        advanceStep(run, STEP_VERIFY, STEP_RESUME);
    }

    private void resume(BackupRun run) {
        List<String> failed = protection.resume(run.getId());
        if (!failed.isEmpty()) {
            // 只重试没恢复的，不重复回放；下一分钟再试
            runMapper.update(null, new LambdaUpdateWrapper<BackupRun>().eq(BackupRun::getId, run.getId())
                    .set(BackupRun::getErrorMessage, "恢复调度失败，稍后重试：" + String.join("、", failed)));
            return;
        }
        if (STEP_RESUME_AFTER_ABORT.equals(run.getStep())) {
            finish(run, BackupRun.STATUS_FAILED, Objects.requireNonNullElse(run.getErrorMessage(), "恢复失败"));
        } else if (STEP_RESUME_AFTER_ROLLBACK.equals(run.getStep())) {
            finish(run, BackupRun.STATUS_FAILED, Objects.requireNonNullElse(run.getErrorMessage(), "恢复失败")
                    + "；" + ROLLED_BACK + "，调度已恢复");
        } else {
            finish(run, BackupRun.STATUS_SUCCESS, null);
        }
    }

    private void onStepFailure(BackupRun run, String reason) {
        String step = run.getStep();
        if (STEP_ROLLBACK.equals(step) || STEP_RESUME.equals(step) || STEP_RESUME_AFTER_ROLLBACK.equals(step)
                || STEP_RESUME_AFTER_ABORT.equals(step)) {
            attention(run, reason);
            return;
        }
        // 找回只做 RECOVER，不改名不回放：失败时不动任何表，恢复调度后结束
        // 还没改名（保留表名下不是原表）也同样：表没被我们动过，绝不进入会删表的回滚
        if (STEP_PROTECT.equals(step) || BackupRun.TYPE_RECOVER.equals(run.getRunType()) || !renamedByUs(run)) {
            if (run.getOriginalTableId() == null && STEP_RESTORE.equals(step) && run.getChainIndex() != null
                    && (run.getChainIndex() > 0 || run.getDorisJobId() != null)) {
                // 原表本已删除且已开始回放：原名下可能有半成品，归属不清，交给平台管理员
                attention(run, reason + "；原表在恢复前已删除，无法确认原名下的表归属，已保持暂停，请平台管理员处理");
                return;
            }
            abort(run, reason + "（未改动表）");
            return;
        }
        runMapper.update(null, new LambdaUpdateWrapper<BackupRun>().eq(BackupRun::getId, run.getId())
                .set(BackupRun::getStep, STEP_ROLLBACK).set(BackupRun::getErrorMessage, reason));
        run.setStep(STEP_ROLLBACK);
        run.setErrorMessage(reason);
    }

    /** 保留表名下正是恢复前的原表（物理 ID 一致）才算我们改过名。 */
    private boolean renamedByUs(BackupRun run) {
        return run.getOriginalTableId() != null && run.getBackupTableName() != null
                && Objects.equals(doris.tableId(run.getClusterId(), run.getDbName(), run.getBackupTableName()), run.getOriginalTableId());
    }

    /** 没动过表：恢复调度后结束；有调度没恢复就留在恢复调度这一步重试，不谎称已恢复。 */
    private void abort(BackupRun run, String reason) {
        List<String> failed = protection.resume(run.getId());
        if (failed.isEmpty()) {
            finish(run, BackupRun.STATUS_FAILED, reason);
            return;
        }
        runMapper.update(null, new LambdaUpdateWrapper<BackupRun>().eq(BackupRun::getId, run.getId())
                .set(BackupRun::getStep, STEP_RESUME_AFTER_ABORT).set(BackupRun::getErrorMessage, reason));
        run.setStep(STEP_RESUME_AFTER_ABORT);
        run.setErrorMessage(reason);
    }

    /** 回滚：先确认回放作业已终止，删掉本次回放的半成品，再把保留表改回原名并核实物理 ID。 */
    private void rollback(BackupRun run) {
        // 先确认 Doris 上没有还在跑的回放，看不到作业不等于已取消
        Long jobId = run.getDorisJobId();
        List<ChainStep> steps = read(run.getChainJson());
        int index = run.getChainIndex() == null ? 0 : run.getChainIndex();
        Map<String, Object> job = jobId == null || index >= steps.size() ? null : currentRestoreJob(run, steps.get(index).snapshot());
        if (job != null) {
            String state = String.valueOf(job.get("State"));
            if (!"FINISHED".equalsIgnoreCase(state) && !"CANCELLED".equalsIgnoreCase(state)) {
                doris.executeDdl(run.getClusterId(), "CANCEL RESTORE FROM " + q(run.getDbName()));
                return; // 下一分钟确认已取消再继续
            }
        } else {
            if (BackupExecutionService.hasActiveDorisJob(doris.showRestore(run.getClusterId(), run.getDbName()))) return;
            if (jobId != null && jobId < 0) {
                if (!missingTooLong(run)) return; // 刚提交，作业可能还没出现在 SHOW RESTORE 里
                attention(run, Objects.requireNonNullElse(run.getErrorMessage(), "恢复失败")
                        + "；提交的回放作业一直看不到，无法确认 Doris 是否收下，已保持暂停，请平台管理员处理");
                return;
            }
        }
        if (run.getOriginalTableId() == null) {
            attention(run, Objects.requireNonNullElse(run.getErrorMessage(), "恢复失败")
                    + "；原表在恢复前已删除，无法确认原名下的表归属，已保持暂停，请平台管理员处理");
            return;
        }
        Long atName = doris.tableId(run.getClusterId(), run.getDbName(), run.getTargetTable());
        if (!renamedByUs(run)) {
            // 保留表名下不是原表：要么已回滚过（原表在原名下），要么归属不清——绝不删表
            if (Objects.equals(atName, run.getOriginalTableId())) { advanceStep(run, STEP_ROLLBACK, STEP_RESUME_AFTER_ROLLBACK); return; }
            attention(run, Objects.requireNonNullElse(run.getErrorMessage(), "恢复失败")
                    + "；保留表下找不到恢复前的原表，无法确认归属，已保持暂停，请平台管理员处理");
            return;
        }
        // 原表已确认在保留表名下：此时原名下的表只能是改名之后回放出来的
        if (atName != null) {
            doris.executeDdl(run.getClusterId(), "DROP TABLE " + q(run.getDbName()) + "." + q(run.getTargetTable()) + " FORCE");
        }
        doris.executeDdl(run.getClusterId(), "ALTER TABLE " + q(run.getDbName()) + "." + q(run.getBackupTableName())
                + " RENAME " + q(run.getTargetTable()));
        if (!Objects.equals(doris.tableId(run.getClusterId(), run.getDbName(), run.getTargetTable()), run.getOriginalTableId())) {
            throw new BusinessException("回滚后原名下的表与恢复前不是同一张（物理 ID 不一致）");
        }
        advanceStep(run, STEP_ROLLBACK, STEP_RESUME_AFTER_ROLLBACK);
    }

    private void attention(BackupRun run, String reason) {
        runMapper.update(null, new LambdaUpdateWrapper<BackupRun>().eq(BackupRun::getId, run.getId())
                .set(BackupRun::getStatus, BackupRun.STATUS_NEEDS_ATTENTION).set(BackupRun::getErrorMessage, reason)
                .set(BackupRun::getFinishedAt, LocalDateTime.now(clock)));
        events.publishEvent(new NotificationModels.RestoreFinishedEvent(run.getId()));
    }

    private void finish(BackupRun run, String status, String reason) {
        tx.executeWithoutResult(s -> {
            runMapper.update(null, new LambdaUpdateWrapper<BackupRun>().eq(BackupRun::getId, run.getId())
                    .set(BackupRun::getStatus, status).set(BackupRun::getStep, BackupRun.STEP_DONE)
                    .set(BackupRun::getErrorMessage, reason).set(BackupRun::getFinishedAt, LocalDateTime.now(clock))
                    .set(BackupRun::getDorisJobId, null));
            scopeMapper.releaseActiveRun(run.getScopeId(), run.getId());
            events.publishEvent(new NotificationModels.RestoreFinishedEvent(run.getId()));
        });
    }

    private void advanceStep(BackupRun run, String from, String to) {
        if (runMapper.update(null, new LambdaUpdateWrapper<BackupRun>().eq(BackupRun::getId, run.getId())
                .eq(BackupRun::getStep, from).set(BackupRun::getStep, to)) > 0) {
            run.setStep(to);
        }
    }

    // ===== 预检细节 =====

    private RestorePreview buildPreview(Long spaceId, Target t, RestoreRequest req) {
        boolean recover = MODE_RECOVER.equals(mode(req));
        List<String> blockers = new ArrayList<>();
        RecycleOption recycle = recycleOption(t);
        List<ChainStep> steps = List.of();
        long bytes = 0;
        LocalDateTime backupAt = null;
        if (recover) {
            if (t.exists()) blockers.add("原名下已有表，不能从回收站找回");
            if (!recycle.available()) blockers.add("回收站里没有这张表或已过期，请改选日期从备份恢复");
        } else {
            BackupRunMapper.ScopeRunRow point = requirePoint(t, req.targetRunId());
            backupAt = point.getFinishedAt();
            steps = chainSteps(t, point.getRunId());
            bytes = RestoreChain.chainFor(scopeRuns(t.scope()), history(t), point.getRunId(), manifest::parsePartitions)
                    .map(RestoreChain.Chain::restoreBytes).orElse(0L);
        }
        // 同库互斥：账表占用或 Doris 里有进行中的备份/恢复（含平台外的作业）
        BackupScope scope = scopeMapper.selectById(t.scope().getId());
        LocalDateTime occupiedUntil = null;
        if (scope.getActiveRunId() != null) {
            BackupRun active = runMapper.selectById(scope.getActiveRunId());
            occupiedUntil = active == null ? null : active.getEstimatedEndAt();
            blockers.add("该库正在" + (active != null && BackupRun.TYPE_RESTORE.equals(active.getRunType()) ? "恢复" : "备份")
                    + (occupiedUntil == null ? "" : "，预计 " + occupiedUntil.toLocalTime().withNano(0) + " 结束") + "，请稍后再试");
        } else if (BackupExecutionService.hasActiveDorisJob(doris.showBackup(t.scope().getClusterId(), t.scope().getDbName()))
                || BackupExecutionService.hasActiveDorisJob(doris.showRestore(t.scope().getClusterId(), t.scope().getDbName()))) {
            blockers.add("Doris 里该库有进行中的备份或恢复作业，请等它结束");
        }
        Double availAfter = null, maxDisk = null;
        if (!recover) {
            var cap = capacity(t.scope().getClusterId(), bytes);
            availAfter = cap.availAfterPct();
            maxDisk = cap.maxDisk();
            blockers.addAll(cap.blockers());
        }
        var affected = protection.affected(t.scope().getClusterId(), t.scope().getDbName(), t.table());
        blockers.addAll(protection.blockers(affected, spaceId));
        String bak = t.exists() && !recover ? t.table() + "_bak_" + BAK_DATE.format(LocalDate.now(clock)) : null;
        if (bak != null && doris.tableId(t.scope().getClusterId(), t.scope().getDbName(), bak) != null) {
            blockers.add("保留表名 " + bak + " 已被占用，请先处理同名表");
        }
        List<AffectedWorkflow> workflows = affected.stream().map(a -> {
            boolean other = !Objects.equals(a.spaceId(), spaceId);
            // 别的空间的任务名不给看
            return new AffectedWorkflow(other ? "其他空间的工作流" : a.workflowName(), other,
                    other ? List.of() : a.writers(), other ? List.of() : a.readers(), a.scheduleOnline());
        }).toList();
        int minutes = recover ? 1 : (int) Math.max(1, Math.ceil(bytes / (double) BYTES_PER_SECOND / 60.0) + steps.size());
        return new RestorePreview(t.exists(), backupAt, steps.size(), steps.stream().map(ChainStep::bizDate).toList(), bytes,
                minutes, bak, workflows, blockers, recycle, availAfter, maxDisk, occupiedUntil);
    }

    private record Capacity(Double availAfterPct, Double maxDisk, List<String> blockers) {}

    /** 只算在线、未下线、有容量的 BE；当前可用已扣原表，不再扣一次（原表改名保留）。 */
    private Capacity capacity(Long clusterId, long restoreBytes) {
        List<String> blockers = new ArrayList<>();
        List<DorisBackends.Backend> nodes;
        try {
            nodes = backends.list(clusterId).stream().filter(b -> b.alive() && !b.decommissioned() && b.totalBytes() > 0).toList();
        } catch (RuntimeException e) {
            return new Capacity(null, null, List.of("读取 Doris 磁盘容量失败，暂不能恢复：" + e.getMessage()));
        }
        if (nodes.isEmpty()) return new Capacity(null, null, List.of("没有可用的 BE 容量数据，暂不能恢复"));
        long avail = nodes.stream().mapToLong(DorisBackends.Backend::availBytes).sum();
        long total = nodes.stream().mapToLong(DorisBackends.Backend::totalBytes).sum();
        double after = (avail - restoreBytes) * 100.0 / total;
        Double maxDisk = nodes.stream().map(DorisBackends.Backend::maxDiskUsedPct).filter(Objects::nonNull).max(Double::compare).orElse(null);
        if (after < 20.0) blockers.add(String.format("恢复后集群剩余空间约 %.1f%%，低于 20%%", after));
        if (maxDisk != null && maxDisk >= 80.0) blockers.add(String.format("有磁盘使用率已达 %.1f%%（≥ 80%%）", maxDisk));
        return new Capacity(Math.round(after * 10) / 10.0, maxDisk, blockers);
    }

    private Long recycleTableId(Target t) {
        return doris.recycleBinTables(t.scope().getClusterId(), t.scope().getDbName(), t.table()).stream()
                .max(Comparator.comparing(r -> String.valueOf(r.get("DropTime"))))
                .map(r -> BackupDorisClient.toLong(r.get("TableId")))
                .orElseThrow(() -> new BusinessException("回收站里没有这张表或已过期，请改选日期从备份恢复"));
    }

    private RecycleOption recycleOption(Target t) {
        if (t.exists()) return new RecycleOption(false, null, null);
        var rows = doris.recycleBinTables(t.scope().getClusterId(), t.scope().getDbName(), t.table());
        if (rows.isEmpty()) return new RecycleOption(false, null, null);
        LocalDateTime dropped = rows.stream().map(r -> r.get("DropTime")).filter(Objects::nonNull)
                .map(v -> LocalDateTime.parse(String.valueOf(v).replace(' ', 'T')))
                .max(Comparator.naturalOrder()).orElse(null);
        long expire = doris.trashExpireSeconds(t.scope().getClusterId());
        // DropTime 是 Doris FE 时区的时间，和 FE 自己的 NOW() 比，不和后台时钟比
        Long remaining = dropped == null ? null
                : Math.max(0L, expire - Duration.between(dropped, doris.dorisNow(t.scope().getClusterId())).getSeconds());
        return new RecycleOption(true, dropped, remaining);
    }

    private Target resolve(Long spaceId, Long clusterId, String dbName, String table) {
        return resolve(spaceId, clusterId, dbName, table, false);
    }

    /**
     * recycleOnly：直接找回不依赖备份记录——表在空间看得到的库里、原名空着、回收站里有它就行；
     * 这个库没有备份范围时建一行停用的范围，只用来和同库的备份/恢复互斥（设计：无备份配置的库仅建停用的 scope 行）。
     */
    private Target resolve(Long spaceId, Long clusterId, String dbName, String table, boolean recycleOnly) {
        requireSpaceAdmin(spaceId);
        if (clusterId == null || !StringUtils.hasText(dbName) || !StringUtils.hasText(table)) {
            throw new IllegalArgumentException("请选择要恢复的表");
        }
        // 看不到的库和没备份的库给同样的回答
        if (!visibility.visible(clusterId, dbName)) throw new IllegalArgumentException("没有找到这张表的备份");
        Long tableId = doris.tableId(clusterId, dbName, table);
        if (tableId != null ? !access.isVisible(clusterId, dbName, table) : !access.hasGrantOn(clusterId, dbName, table)) {
            throw new IllegalArgumentException("没有找到这张表的备份");
        }
        BackupScope scope = scopeMapper.selectOne(new LambdaQueryWrapper<BackupScope>()
                .eq(BackupScope::getClusterId, clusterId).eq(BackupScope::getDbName, dbName).last("LIMIT 1"));
        boolean inRecycle = recycleOnly && tableId == null && !doris.recycleBinTables(clusterId, dbName, table).isEmpty();
        if (scope == null) {
            if (!inRecycle) throw new IllegalArgumentException("没有找到这张表的备份");
            scope = disabledScope(clusterId, dbName);
        }
        Target t = new Target(scope, table, tableId);
        if (!inRecycle && history(t).isEmpty()) throw new IllegalArgumentException("没有找到这张表的备份");
        return t;
    }

    private BackupScope disabledScope(Long clusterId, String dbName) {
        BackupScope s = new BackupScope();
        s.setClusterId(clusterId);
        s.setDbName(dbName);
        s.setMode(BackupScope.MODE_ALL);
        s.setTablesJson("[]");
        s.setEnabled(false);
        s.setUsedBytes(0L);
        try {
            scopeMapper.insert(s);
            return s;
        } catch (org.springframework.dao.DuplicateKeyException race) {
            return scopeMapper.selectOne(new LambdaQueryWrapper<BackupScope>()
                    .eq(BackupScope::getClusterId, clusterId).eq(BackupScope::getDbName, dbName).last("LIMIT 1"));
        }
    }

    /** 要恢复到的那次备份：必须是这个库的一次成功备份，且在保留期内。 */
    private BackupRunMapper.ScopeRunRow requirePoint(Target t, Long runId) {
        if (runId == null) throw new IllegalArgumentException("请选择恢复到哪一次备份");
        var point = runMapper.scopeSuccessRuns(t.scope().getId()).stream()
                .filter(r -> runId.equals(r.getRunId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("这次备份不存在或已不可用，请刷新后另选"));
        if (point.getBizDate().isBefore(earliestDate())) throw new IllegalArgumentException("只能选择保留期内的备份");
        return point;
    }

    private List<ChainStep> chainSteps(Target t, Long targetRunId) {
        var chain = RestoreChain.chainFor(scopeRuns(t.scope()), history(t), targetRunId, manifest::parsePartitions)
                .orElseThrow(() -> new BusinessException("这张表到这次备份为止没有完整的备份链，不能恢复，请另选一次备份"));
        Map<Long, String> repoNames = new HashMap<>();
        return chain.steps().stream().map(s -> new ChainStep(s.runId(), s.bizDate(), s.snapshotName(), s.backupTimestamp(),
                repoNames.computeIfAbsent(s.repoId(), id -> Optional.ofNullable(repoMapper.selectById(id))
                        .map(BackupRepository::getRepoName).orElseThrow(() -> new BusinessException("备份仓库已不存在"))),
                s.whole(), s.partitions())).toList();
    }

    private List<RestoreChain.ScopeRun> scopeRuns(BackupScope scope) {
        return toScopeRuns(runMapper.scopeSuccessRuns(scope.getId()));
    }

    private static List<RestoreChain.ScopeRun> toScopeRuns(List<BackupRunMapper.ScopeRunRow> rows) {
        return rows.stream().map(r -> new RestoreChain.ScopeRun(r.getRunId(), r.getBizDate(), r.getRunType(), r.getRoundId())).toList();
    }

    private List<BackupItemMapper.TableHistoryRow> history(Target t) {
        return itemMapper.tableHistory(t.scope().getId(), t.table());
    }

    private LocalDate earliestDate() {
        BackupPolicy policy = visibility.policy();
        int weeks = policy == null || policy.getRetentionWeeks() == null ? 2 : policy.getRetentionWeeks();
        return LocalDate.now(clock).minusDays(7L * weeks - 1);
    }

    static String restoreSql(String db, String table, ChainStep s) {
        String on = q(table) + (s.whole() || s.partitions().isEmpty() ? ""
                : " PARTITION (" + String.join(", ", s.partitions().stream().map(RestoreService::q).toList()) + ")");
        return "RESTORE SNAPSHOT " + q(db) + "." + q(s.snapshot()) + " FROM " + q(s.repoName()) + " ON (" + on + ")"
                + " PROPERTIES (\"backup_timestamp\" = \"" + s.timestamp().replace("\"", "") + "\", \"reserve_replica\" = \"true\")";
    }

    private void requireSpaceAdmin(Long spaceId) {
        spaces.bind(spaceId);
        if (!"ADMIN".equals(spaces.currentRole())) {
            OperationAuditContext.Handle audit = OperationAuditContext.active();
            if (audit != null) audit.space(spaceId, spaces.verifiedSpaceName(spaceId));
            throw new ForbiddenException("需要当前空间的管理员权限");
        }
    }

    private static String mode(RestoreRequest req) {
        return MODE_RECOVER.equalsIgnoreCase(Objects.requireNonNullElse(req.mode(), MODE_RESTORE)) ? MODE_RECOVER : MODE_RESTORE;
    }

    private static String q(String id) { return "`" + id.replace("`", "``") + "`"; }

    private String write(List<ChainStep> steps) {
        try { return json.writeValueAsString(steps); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private List<ChainStep> read(String value) {
        try {
            return value == null ? List.of() : json.readValue(value, new TypeReference<List<ChainStep>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("无法读取恢复链", e);
        }
    }
}
