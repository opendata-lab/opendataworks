package com.onedata.portal.service.backup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.dto.backup.DataBackupModels.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.service.MetadataRefresh;
import com.onedata.portal.service.SpaceAccessService;
import com.onedata.portal.service.health.DorisBackends;
import java.lang.reflect.Field;
import com.onedata.portal.dto.portal.NotificationModels;
import java.time.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** 用一个按表名/物理 ID 记账的假 Doris 走完恢复的各条路径。 */
class RestoreServiceTest {
    private static final long GB = 1024L * 1024 * 1024;
    private static final LocalDate D21 = LocalDate.of(2026, 12, 21), D22 = LocalDate.of(2026, 12, 22), D23 = LocalDate.of(2026, 12, 23);

    private final SpaceAccessService spaces = mock(SpaceAccessService.class);
    private final BackupVisibility visibility = mock(BackupVisibility.class);
    private final BackupScopeMapper scopeMapper = mock(BackupScopeMapper.class);
    private final BackupRunMapper runMapper = mock(BackupRunMapper.class);
    private final BackupItemMapper itemMapper = mock(BackupItemMapper.class);
    private final BackupRepositoryMapper repoMapper = mock(BackupRepositoryMapper.class);
    private final BackupManifestService manifest = mock(BackupManifestService.class);
    private final BackupDorisClient doris = mock(BackupDorisClient.class);
    private final DorisBackends backends = mock(DorisBackends.class);
    private final DatasourceSubjectAccessService access = mock(DatasourceSubjectAccessService.class);
    private final RestoreProtectionService protection = mock(RestoreProtectionService.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private RestoreService service;

    // 假 Doris：sales 库里的表名 → 物理 ID，回放作业，执行过的 SQL
    private final Map<String, Long> tables = new HashMap<>();
    private final List<Map<String, Object>> jobs = new ArrayList<>();
    private final List<String> sql = new ArrayList<>();
    private final Deque<String> jobOutcomes = new ArrayDeque<>();
    /** 刚提交的作业要过几次 SHOW RESTORE 才出现。 */
    private int hiddenPolls;
    private final Set<Long> deletingRuns = new HashSet<>();
    private final List<Map<String, Object>> hiddenJobs = new ArrayList<>();
    private long nextTableId = 500;
    private final Map<Long, BackupRun> runs = new HashMap<>();
    private final BackupScope scope = new BackupScope();

    @BeforeAll
    static void lambdaCache() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, BackupRun.class);
        TableInfoHelper.initTableInfo(assistant, BackupScope.class);
    }

    @BeforeEach
    void setUp() {
        var txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new RestoreService(spaces, visibility, scopeMapper, runMapper, itemMapper, repoMapper, manifest, doris,
                backends, access, protection, events, new TransactionTemplate(txManager), Runnable::run,
                Clock.fixed(Instant.parse("2026-12-23T02:00:00Z"), ZoneOffset.UTC));
        PrincipalContextHolder.setContext(new CurrentPrincipal("7", "alice", "user", "local"));
        when(spaces.currentRole()).thenReturn("ADMIN");
        when(visibility.visible(2L, "sales")).thenReturn(true);
        var policy = new BackupPolicy(); policy.setRetentionWeeks(2);
        when(visibility.policy()).thenReturn(policy);
        scope.setId(9L); scope.setClusterId(2L); scope.setDbName("sales"); scope.setEnabled(true);
        when(scopeMapper.selectOne(any())).thenReturn(scope);
        when(scopeMapper.selectById(9L)).thenReturn(scope);
        when(scopeMapper.selectByIdForUpdate(9L)).thenReturn(scope);
        when(access.isVisible(2L, "sales", "orders")).thenReturn(true);
        // 已删除的表要空间账号还有它的授权
        when(access.hasGrantOn(eq(2L), eq("sales"), anyString())).thenReturn(true);

        // 账表：21 日全量（整表）、22 日增量（只有 p1222）
        var full = history(1, D21, "WHOLE", "full"); var delta = history(2, D22, "PARTITIONS", "d22");
        when(itemMapper.tableHistory(9L, "orders")).thenReturn(List.of(full, delta));
        when(runMapper.scopeSuccessRuns(9L)).thenReturn(List.of(scopeRun(1, D21, "FULL"), scopeRun(2, D22, "DELTA")));
        when(manifest.parsePartitions("full")).thenReturn(List.of(new PartitionEntry("p1221", null, 1L, 1L, GB, 1, true),
                new PartitionEntry("p1222", null, 2L, 1L, GB, 1, true)));
        when(manifest.parsePartitions("d22")).thenReturn(List.of(new PartitionEntry("p1221", null, 1L, 1L, GB, 1, false),
                new PartitionEntry("p1222", null, 2L, 2L, GB, 1, true)));
        var repo = new BackupRepository(); repo.setRepoName("odw_backup_c2");
        when(repoMapper.selectById(3L)).thenReturn(repo);
        when(backends.list(2L)).thenReturn(List.of(new DorisBackends.Backend("be1", true, false, 40.0, 600 * GB, 1000 * GB, 10L)));
        when(protection.affected(2L, "sales", "orders")).thenReturn(List.of(
                new RestoreProtectionService.Affected(30L, "wf_orders", 11L, List.of("load_orders"), List.of(), true),
                new RestoreProtectionService.Affected(31L, "wf_secret", 12L, List.of(), List.of("read_secret"), true)));
        when(protection.blockers(any(), any())).thenReturn(List.of());
        when(protection.resume(anyLong())).thenReturn(List.of());

        // 假 Doris 的行为
        when(doris.tableId(eq(2L), eq("sales"), any())).thenAnswer(inv -> tables.get((String) inv.getArgument(2)));
        when(doris.showRestore(2L, "sales")).thenAnswer(inv -> {
            var visible = List.copyOf(jobs);
            if (!hiddenJobs.isEmpty() && hiddenPolls-- <= 0) { jobs.addAll(hiddenJobs); hiddenJobs.clear(); }
            return visible;
        });
        when(doris.showBackup(2L, "sales")).thenReturn(List.of());
        doAnswer(inv -> { apply(inv.getArgument(1)); return null; }).when(doris).executeDdl(eq(2L), anyString());

        // 运行账表：insert 给 ID，update 按 wrapper 改字段（含条件更新）
        when(runMapper.insert(any(BackupRun.class))).thenAnswer(inv -> {
            BackupRun r = inv.getArgument(0); r.setId(100L + runs.size()); runs.put(r.getId(), r); return 1;
        });
        when(runMapper.selectById(anyLong())).thenAnswer(inv -> copy(runs.get((Long) inv.getArgument(0))));
        when(runMapper.update(isNull(), any())).thenAnswer(inv -> applyUpdate(inv.getArgument(1)));
        // 链上的备份运行：默认都还是成功状态，个别用例改成清理中
        when(runMapper.selectBatchIds(anyCollection())).thenAnswer(inv -> ((Collection<?>) inv.getArgument(0)).stream().map(id -> {
            var r = new BackupRun(); r.setId((Long) id);
            r.setStatus(deletingRuns.contains(id) ? BackupRun.STATUS_DELETING : BackupRun.STATUS_SUCCESS); return r;
        }).toList());
    }

    @AfterEach
    void clear() { PrincipalContextHolder.clear(); }

    @Test
    void restoresExistingTableStepByStepAndResumesSchedules() {
        tables.put("orders", 42L);
        var preview = service.preview(11L, req(D22, null));
        assertTrue(preview.blockers().isEmpty(), preview.blockers().toString());
        assertEquals(2, preview.stepCount());
        assertEquals("orders_bak_20261223", preview.backupTableName());
        // 别的空间的工作流不显示名字和任务
        assertEquals(List.of("wf_orders", "其他空间的工作流"), preview.workflows().stream().map(AffectedWorkflow::workflowName).toList());
        assertTrue(preview.workflows().get(1).readers().isEmpty());

        assertThrows(BusinessException.class, () -> service.submit(11L, req(D22, false)), "未确认不提交");
        assertTrue(sql.isEmpty());

        when(spaces.verifiedSpaceName(11L)).thenReturn("销售");
        var audit = new com.onedata.portal.audit.OperationAuditContext.Handle(
                "req-restore-1", "USER", 7L, "alice", null, null, "PORTAL", null, "10.0.8.1",
                "TABLE", "BACKUP_RESTORE_SUBMIT", "TABLE", true);
        com.onedata.portal.audit.OperationAuditContext.setActive(audit);
        Long runId;
        try {
            runId = service.submit(11L, req(D22, true));
        } finally {
            com.onedata.portal.audit.OperationAuditContext.clearActive(audit);
        }
        assertEquals(11L, audit.spaceId());
        assertEquals("销售", audit.spaceName());
        assertEquals("42", audit.objectId());
        assertEquals("sales.orders", audit.objectName());
        assertEquals(Boolean.TRUE, audit.summary().get("accepted"));
        assertEquals(runId, audit.summary().get("runId"));
        assertEquals("RESTORE", audit.summary().get("restoreMode"));
        BackupRun run = runs.get(runId);
        assertEquals(BackupRun.STATUS_SUCCESS, run.getStatus(), run.getErrorMessage());
        assertEquals(List.of(
                "ALTER TABLE `sales`.`orders` RENAME `orders_bak_20261223`",
                "RESTORE SNAPSHOT `sales`.`odw_r1` FROM `odw_backup_c2` ON (`orders`) PROPERTIES (\"backup_timestamp\" = \"ts1\", \"reserve_replica\" = \"true\")",
                "RESTORE SNAPSHOT `sales`.`odw_r2` FROM `odw_backup_c2` ON (`orders` PARTITION (`p1222`)) PROPERTIES (\"backup_timestamp\" = \"ts2\", \"reserve_replica\" = \"true\")"),
                sql);
        assertEquals(42L, tables.get("orders_bak_20261223"), "原表保留为 _bak");
        assertNotEquals(42L, tables.get("orders"));
        var order = inOrder(protection, scopeMapper);
        order.verify(protection).pause(eq(runId), any());
        order.verify(protection).resume(runId);
        order.verify(scopeMapper).releaseActiveRun(9L, runId);
        verify(events).publishEvent(new MetadataRefresh(2L, "sales", "orders", false, 11L));
        verify(events).publishEvent(new MetadataRefresh(2L, "sales", "orders_bak_20261223", false, 11L));
    }

    @Test
    void failedSecondStepRollsBackToTheOriginalTableBeforeResumingSchedules() {
        tables.put("orders", 42L);
        jobOutcomes.add("FINISHED"); jobOutcomes.add("CANCELLED");
        Long runId = service.submit(11L, req(D22, true));
        BackupRun run = runs.get(runId);
        assertEquals(BackupRun.STATUS_FAILED, run.getStatus());
        assertTrue(run.getErrorMessage().contains(RestoreService.ROLLED_BACK), run.getErrorMessage());
        assertTrue(sql.contains("DROP TABLE `sales`.`orders` FORCE"), "删掉回放半成品");
        assertTrue(sql.contains("ALTER TABLE `sales`.`orders_bak_20261223` RENAME `orders`"));
        assertEquals(42L, tables.get("orders"), "原表回到原名，物理 ID 不变");
        assertNull(tables.get("orders_bak_20261223"));
        var order = inOrder(doris, protection);
        order.verify(doris).executeDdl(2L, "ALTER TABLE `sales`.`orders_bak_20261223` RENAME `orders`");
        order.verify(protection).resume(runId);
    }

    @Test
    void aRejectedStepIsNotMistakenForAnOlderFinishedJobWithTheSameLabel() {
        // 本地实测发现：上一次恢复留下同 Label（odw_r2）的 FINISHED 作业，本次第二步被 Doris 拒绝，不能当成功
        tables.put("orders", 42L);
        jobs.add(Map.of("Label", "odw_r2", "JobId", "900", "State", "FINISHED", "Status", "[OK]"));
        jobOutcomes.add("FINISHED"); jobOutcomes.add("REJECT");
        Long runId = service.submit(11L, req(D22, true));
        BackupRun run = runs.get(runId);
        assertEquals(BackupRun.STATUS_FAILED, run.getStatus(), run.getErrorMessage());
        assertTrue(run.getErrorMessage().contains("第 2 步回放提交失败"), run.getErrorMessage());
        assertTrue(run.getErrorMessage().contains(RestoreService.ROLLED_BACK));
        assertEquals(42L, tables.get("orders"), "回滚到原表");
    }

    private void tick() {
        when(runMapper.selectList(any())).thenAnswer(inv -> runs.values().stream()
                .filter(r -> BackupRun.STATUS_RUNNING.equals(r.getStatus())).map(RestoreServiceTest::copy).toList());
        service.tick();
    }

    @Test
    void aJobThatShowsUpLateIsWaitedForNotRolledBack() {
        // 本地实测：提交后第一次 SHOW RESTORE 还看不到作业；updated_at 由 MySQL 按另一个时区生成，曾被当成「10 分钟没出现」直接回滚
        tables.put("orders", 42L);
        jobOutcomes.add("LATE_FINISHED");
        hiddenPolls = 1;
        Long runId = service.submit(11L, req(D22, true));
        assertEquals(BackupRun.STATUS_RUNNING, runs.get(runId).getStatus(), runs.get(runId).getErrorMessage());
        runs.get(runId).setUpdatedAt(LocalDateTime.of(2026, 12, 22, 18, 0)); // 数据库时区差 8 小时
        tick(); // 仍看不到：继续等
        assertEquals(BackupRun.STATUS_RUNNING, runs.get(runId).getStatus(), runs.get(runId).getErrorMessage());
        tick(); // 作业出现并完成，继续第二步
        assertEquals(BackupRun.STATUS_SUCCESS, runs.get(runId).getStatus(), runs.get(runId).getErrorMessage());
        assertFalse(sql.stream().anyMatch(x -> x.startsWith("DROP")));
    }

    @Test
    void rollbackWaitsWhileAnUnidentifiedRestoreIsStillRunning() {
        // 提交时连接断开，但 Doris 其实收下了：回滚前看到库上有回放在跑，不删表、不改名，等它结束
        tables.put("orders", 42L);
        jobOutcomes.add("DOWNLOADING_THEN_DROP");
        Long runId = service.submit(11L, req(D22, true));
        assertEquals(BackupRun.STATUS_RUNNING, runs.get(runId).getStatus());
        assertFalse(sql.stream().anyMatch(x -> x.startsWith("DROP") || x.endsWith("RENAME `orders`")), sql.toString());
        jobs.replaceAll(j -> Map.of("Label", j.get("Label"), "JobId", j.get("JobId"), "State", "CANCELLED", "Status", "[OK]"));
        tick();
        BackupRun run = runs.get(runId);
        assertEquals(BackupRun.STATUS_FAILED, run.getStatus(), run.getErrorMessage());
        assertTrue(run.getErrorMessage().contains(RestoreService.ROLLED_BACK), run.getErrorMessage());
        assertEquals(42L, tables.get("orders"));
    }

    @Test
    void aChainThatCleanupJustExpiredIsRejectedUnderTheLock() {
        // 预检之后、加锁之前，清理把 21 日那一轮标成了清理中：不能再用这条链，也不能动表
        tables.put("orders", 42L);
        deletingRuns.add(1L);
        assertThrows(BusinessException.class, () -> service.submit(11L, req(D22, true)));
        assertTrue(sql.isEmpty());
        assertTrue(runs.isEmpty());
    }

    @Test
    void aSubmittedJobThatNeverShowsUpNeedsAttentionInsteadOfRollingBack() {
        tables.put("orders", 42L);
        jobOutcomes.add("LATE_FINISHED");
        hiddenPolls = 1000;
        Long runId = service.submit(11L, req(D22, true));
        assertEquals(BackupRun.STATUS_RUNNING, runs.get(runId).getStatus());
        runs.get(runId).setStepSubmittedAt(LocalDateTime.of(2026, 12, 23, 1, 49)); // 11 分钟前
        tick(); // 回放判定看不到作业
        tick(); // 回滚：看不到的作业不能当成已取消
        assertEquals(BackupRun.STATUS_NEEDS_ATTENTION, runs.get(runId).getStatus(), runs.get(runId).getErrorMessage());
        assertFalse(sql.stream().anyMatch(x -> x.startsWith("DROP") || x.endsWith("RENAME `orders`")), sql.toString());
        verify(protection, never()).resume(anyLong());
    }

    @Test
    void needsAttentionRestoresAreRemindedDailyFromTheNextDay() {
        var yesterday = new BackupRun(); yesterday.setId(7L); yesterday.setStatus(BackupRun.STATUS_NEEDS_ATTENTION);
        yesterday.setFinishedAt(LocalDateTime.of(2026, 12, 22, 23, 0));
        var today = new BackupRun(); today.setId(8L); today.setStatus(BackupRun.STATUS_NEEDS_ATTENTION);
        today.setFinishedAt(LocalDateTime.of(2026, 12, 23, 1, 0));
        when(runMapper.selectList(any())).thenReturn(List.of(yesterday, today));
        service.remindAttention();
        verify(events).publishEvent(new NotificationModels.RestoreAttentionReminderEvent(7L, D23));
        verify(events, never()).publishEvent(new NotificationModels.RestoreAttentionReminderEvent(8L, D23));
    }

    @Test
    void aDroppedTableThisSpaceHasNoGrantOnIsNeitherListedNorRestorable() {
        // orders 已删除，空间账号对它没有授权（同库的表分给了别的空间）：恢复弹窗不列、接口也拒绝，回答和没有备份一样
        when(access.hasGrantOn(2L, "sales", "orders")).thenReturn(false);
        when(visibility.visibleScopes()).thenReturn(List.of(scope));
        when(itemMapper.tablesSince(eq(9L), anyLong())).thenReturn(List.of("orders"));
        when(doris.listOlapTables(2L, "sales")).thenReturn(List.of());
        when(access.activeSourceNames()).thenReturn(Map.of());
        assertTrue(service.tables(11L).stream().noneMatch(t -> t.tableName().equals("orders")));
        var e = assertThrows(IllegalArgumentException.class, () -> service.preview(11L, req(D22, null)));
        assertEquals("没有找到这张表的备份", e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> service.submit(11L, req(D22, true)));
        assertTrue(sql.isEmpty());
    }

    @Test
    void failureWhenTheOriginalWasAlreadyDroppedKeepsProtectionAndNeedsAttention() {
        jobOutcomes.add("CANCELLED");
        Long runId = service.submit(11L, req(D22, true));
        BackupRun run = runs.get(runId);
        assertEquals(BackupRun.STATUS_NEEDS_ATTENTION, run.getStatus());
        verify(protection, never()).resume(anyLong());
        verify(scopeMapper, never()).releaseActiveRun(anyLong(), anyLong());
        assertFalse(sql.stream().anyMatch(s -> s.startsWith("DROP")), "归属不清不删表");

        // 平台管理员核实后解除：恢复调度、释放占库
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "admin", "admin", "local"));
        service.resolveAttention(runId);
        verify(protection).resume(runId);
        verify(scopeMapper).releaseActiveRun(9L, runId);
        assertEquals(BackupRun.STATUS_FAILED, runs.get(runId).getStatus());
    }

    @Test
    void runningInstanceFoundAfterSubmitStopsBeforeRenaming() {
        tables.put("orders", 42L);
        when(protection.blockers(any(), any())).thenReturn(List.of(), List.of("工作流「wf_orders」有运行中的实例"));
        Long runId = service.submit(11L, req(D22, true));
        assertEquals(BackupRun.STATUS_FAILED, runs.get(runId).getStatus());
        assertTrue(sql.isEmpty(), "改名前就停下，没有任何 Doris 写操作");
        verify(protection, never()).pause(anyLong(), any());
    }

    @Test
    void previewBlocksOnCapacityDiskOccupancyAndHidesOtherSpacesTables() {
        tables.put("orders", 42L);
        when(backends.list(2L)).thenReturn(List.of(new DorisBackends.Backend("be1", true, false, 85.0, 150 * GB, 1000 * GB, 10L)));
        var active = new BackupRun(); active.setId(77L); active.setRunType("DELTA"); active.setEstimatedEndAt(LocalDateTime.of(2026, 12, 23, 3, 40));
        scope.setActiveRunId(77L);
        when(runMapper.selectById(77L)).thenReturn(active);
        var blockers = service.preview(11L, req(D22, null)).blockers();
        assertTrue(blockers.stream().anyMatch(b -> b.contains("低于 20%")), blockers.toString());
        assertTrue(blockers.stream().anyMatch(b -> b.contains("85.0%")), blockers.toString());
        assertTrue(blockers.stream().anyMatch(b -> b.contains("正在备份，预计 03:40 结束")), blockers.toString());
        assertThrows(BusinessException.class, () -> service.submit(11L, req(D22, true)));

        // A 伪造看不到的库或表：和不存在一样，且没有任何 Doris 写操作
        when(visibility.visible(2L, "sales")).thenReturn(false);
        var hidden = assertThrows(IllegalArgumentException.class, () -> service.preview(11L, req(D22, null)));
        assertEquals("没有找到这张表的备份", hidden.getMessage());
        when(visibility.visible(2L, "sales")).thenReturn(true);
        when(access.isVisible(2L, "sales", "orders")).thenReturn(false);
        assertEquals("没有找到这张表的备份", assertThrows(IllegalArgumentException.class,
                () -> service.submit(11L, req(D22, true))).getMessage());
        verify(doris, never()).executeDdl(anyLong(), anyString());
    }

    @Test
    void manualSqlUsesTheChosenDatabaseRealTimestampsAndReserveReplica() {
        tables.put("orders", 42L);
        String text = service.manualSql(11L, req(D22, null), "sales_restore").sql();
        assertTrue(text.contains("RESTORE SNAPSHOT `sales_restore`.`odw_r1` FROM `odw_backup_c2` ON (`orders`) PROPERTIES (\"backup_timestamp\" = \"ts1\", \"reserve_replica\" = \"true\")"));
        assertTrue(text.indexOf("odw_r1") < text.indexOf("odw_r2"));
        assertThrows(IllegalArgumentException.class, () -> service.manualSql(11L, req(D22, null), "bad-name;drop"));
        verify(doris, never()).executeDdl(anyLong(), anyString());
    }

    @Test
    void recoversADroppedTableFromTheRecycleBinWithoutRestore() {
        when(doris.recycleBinTables(2L, "sales", "orders")).thenReturn(List.of(Map.of("DropTime", "2026-12-23 01:00:00", "TableId", "600")));
        when(doris.trashExpireSeconds(2L)).thenReturn(86400L);
        // Doris FE 的时钟（FE 时区），不是后台时钟
        when(doris.dorisNow(2L)).thenReturn(LocalDateTime.of(2026, 12, 23, 2, 0));
        var preview = service.preview(11L, new RestoreRequest(2L, "sales", "orders", null, "RECOVER", null));
        assertTrue(preview.recycle().available());
        assertEquals(82800L, preview.recycle().remainingSeconds());
        Long runId = service.submit(11L, new RestoreRequest(2L, "sales", "orders", null, "RECOVER", null));
        assertEquals(BackupRun.STATUS_SUCCESS, runs.get(runId).getStatus(), runs.get(runId).getErrorMessage());
        assertEquals(List.of("RECOVER TABLE `sales`.`orders`"), sql);
        assertEquals(600L, tables.get("orders"), "找回的是回收站里选中的那张表");

        // 提交后原名下被人建了另一张同名表：不找回、不当成功，也不删那张表
        tables.remove("orders");
        sql.clear();
        when(protection.blockers(any(), any())).thenAnswer(inv -> { tables.put("orders", 777L); return List.of(); });
        Long second = service.submit(11L, new RestoreRequest(2L, "sales", "orders", null, "RECOVER", null));
        assertEquals(BackupRun.STATUS_FAILED, runs.get(second).getStatus());
        assertTrue(runs.get(second).getErrorMessage().contains("另一张同名表"), runs.get(second).getErrorMessage());
        assertEquals(777L, tables.get("orders"));
        assertTrue(sql.isEmpty(), "没有任何 Doris 写操作");
    }

    @Test
    void aJustDroppedTableWithoutAnyBackupCanBeRecoveredFromTheRecycleBin() {
        // 晚上备份之后新建、下午误删的表：没有备份记录，库也可以不在备份范围里，仍能直接找回
        when(scopeMapper.selectOne(any())).thenReturn(null);
        when(scopeMapper.insert(any(BackupScope.class))).thenAnswer(inv -> {
            BackupScope created = inv.getArgument(0);
            created.setId(9L);
            assertFalse(created.getEnabled(), "只建停用的范围，用来互斥");
            return 1;
        });
        when(itemMapper.tableHistory(9L, "tmp_new")).thenReturn(List.of());
        when(doris.recycleBinTables(2L, "sales", "tmp_new")).thenReturn(List.of(Map.of("DropTime", "2026-12-23 01:00:00", "TableId", "600")));
        when(doris.trashExpireSeconds(2L)).thenReturn(86400L);
        when(doris.dorisNow(2L)).thenReturn(LocalDateTime.of(2026, 12, 23, 2, 0));
        when(protection.affected(2L, "sales", "tmp_new")).thenReturn(List.of());
        var body = new RestoreRequest(2L, "sales", "tmp_new", null, "RECOVER", null);
        assertTrue(service.preview(11L, body).recycle().available());
        Long runId = service.submit(11L, body);
        assertEquals(BackupRun.STATUS_SUCCESS, runs.get(runId).getStatus(), runs.get(runId).getErrorMessage());
        assertEquals(List.of("RECOVER TABLE `sales`.`tmp_new`"), sql);
        // 从备份恢复仍然要有备份记录
        assertThrows(IllegalArgumentException.class, () -> service.preview(11L, new RestoreRequest(2L, "sales", "tmp_new", 2L, "RESTORE", null)));
    }

    @Test
    void aTableRecreatedBeforeRenameIsNeverDropped() {
        // 审查发现的删表风险：提交后原表被删了又建，改名前发现物理 ID 变了，不能进入会删表的回滚
        tables.put("orders", 42L);
        when(protection.blockers(any(), any())).thenAnswer(inv -> { tables.put("orders", 4242L); return List.of(); });
        Long runId = service.submit(11L, req(D22, true));
        assertEquals(BackupRun.STATUS_FAILED, runs.get(runId).getStatus());
        assertEquals(4242L, tables.get("orders"), "新建的表原样保留");
        assertTrue(sql.isEmpty(), "没有改名、回放或删表");
        verify(protection).resume(runId);
    }

    // ===== 假 Doris 与账表 =====

    private void apply(String statement) {
        sql.add(statement);
        Matcher m;
        if ((m = Pattern.compile("ALTER TABLE `sales`\\.`(\\w+)` RENAME `(\\w+)`").matcher(statement)).matches()) {
            tables.put(m.group(2), tables.remove(m.group(1)));
        } else if ((m = Pattern.compile("DROP TABLE `sales`\\.`(\\w+)` FORCE").matcher(statement)).matches()) {
            tables.remove(m.group(1));
        } else if ((m = Pattern.compile("RECOVER TABLE `sales`\\.`(\\w+)`").matcher(statement)).matches()) {
            tables.put(m.group(1), 600L);
        } else if ((m = Pattern.compile("RESTORE SNAPSHOT `sales`\\.`(\\w+)` FROM .* ON \\(`(\\w+)`.*").matcher(statement)).matches()) {
            String state = jobOutcomes.isEmpty() ? "FINISHED" : jobOutcomes.poll();
            if ("REJECT".equals(state)) throw new IllegalStateException("系统数据库操作失败");
            var job = Map.<String, Object>of("Label", m.group(1), "JobId", String.valueOf(1000 + jobs.size()),
                    "State", state.replace("LATE_", "").replace("_THEN_DROP", ""), "Status", "[OK]");
            if (state.startsWith("LATE_")) hiddenJobs.add(job); else jobs.add(job);
            tables.putIfAbsent(m.group(2), nextTableId++);
            if (state.endsWith("_THEN_DROP")) {
                throw new IllegalStateException(new java.sql.SQLException("Communications link failure", "08S01"));
            }
            // 回放创建原名下的新表（失败的作业也可能留下半成品）
            tables.putIfAbsent(m.group(2), nextTableId++);
        }
    }

    private static TableHistoryRowBuilder.Row history(long runId, LocalDate date, String kind, String parts) {
        return TableHistoryRowBuilder.of(runId, date, kind, parts);
    }

    private static BackupRunMapper.ScopeRunRow scopeRun(long id, LocalDate date, String type) {
        var r = new BackupRunMapper.ScopeRunRow();
        r.setRunId(id); r.setBizDate(date); r.setRunType(type); r.setRoundId(1L);
        return r;
    }

    private static RestoreRequest req(LocalDate date, Boolean confirmed) {
        // 账表里 21 日全量是运行 1，22 日增量是运行 2：按备份点恢复
        Long point = date == null ? null : date.equals(D21) ? 1L : 2L;
        return new RestoreRequest(2L, "sales", "orders", point, "RESTORE", confirmed);
    }

    private static final Pattern EQ = Pattern.compile("(\\w+) = #\\{ew\\.paramNameValuePairs\\.(\\w+)}");
    private static final Pattern NULL = Pattern.compile("(\\w+) IS NULL");
    private static final Pattern SET = Pattern.compile("(\\w+)=#\\{ew\\.paramNameValuePairs\\.(\\w+)}");

    private int applyUpdate(LambdaUpdateWrapper<?> w) {
        Map<String, Object> params = w.getParamNameValuePairs();
        String where = w.getSqlSegment();
        Matcher id = Pattern.compile("id = #\\{ew\\.paramNameValuePairs\\.(\\w+)}").matcher(where);
        if (!id.find()) return 0;
        BackupRun run = runs.get((Long) params.get(id.group(1)));
        if (run == null) return 0;
        Matcher eq = EQ.matcher(where);
        while (eq.find()) if (!Objects.equals(get(run, eq.group(1)), params.get(eq.group(2)))) return 0;
        Matcher isNull = NULL.matcher(where);
        while (isNull.find()) if (get(run, isNull.group(1)) != null) return 0;
        Matcher set = SET.matcher(w.getSqlSet());
        while (set.find()) put(run, set.group(1), params.get(set.group(2)));
        return 1;
    }

    private static Object get(BackupRun run, String column) {
        try { return field(column).get(run); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    private static void put(BackupRun run, String column, Object value) {
        try { field(column).set(run, value); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    private static Field field(String column) throws NoSuchFieldException {
        StringBuilder camel = new StringBuilder();
        boolean up = false;
        for (char c : column.toCharArray()) {
            if (c == '_') { up = true; continue; }
            camel.append(up ? Character.toUpperCase(c) : c);
            up = false;
        }
        Field f = BackupRun.class.getDeclaredField(camel.toString());
        f.setAccessible(true);
        return f;
    }

    private static BackupRun copy(BackupRun r) {
        if (r == null) return null;
        BackupRun c = new BackupRun();
        for (Field f : BackupRun.class.getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
            f.setAccessible(true);
            try { f.set(c, f.get(r)); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        return c;
    }

    /** 账表历史行的构造。 */
    static final class TableHistoryRowBuilder {
        static final class Row extends BackupItemMapper.TableHistoryRow {}

        static Row of(long runId, LocalDate date, String kind, String parts) {
            Row r = new Row();
            r.setRunId(runId); r.setBizDate(date); r.setItemKind(kind); r.setRoundId(1L); r.setRepoId(3L);
            r.setSnapshotName("odw_r" + runId); r.setBackupTimestamp("ts" + runId); r.setPartitionsJson(parts);
            r.setTableName("orders");
            return r;
        }
    }
}
