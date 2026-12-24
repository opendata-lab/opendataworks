package com.onedata.portal.service.backup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import java.time.*;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.*;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class BackupExecutionServiceTest {

    @BeforeAll
    static void initLambdaCache() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, BackupRun.class);
        TableInfoHelper.initTableInfo(assistant, BackupScope.class);
    }

    private static TransactionTemplate noopTx() {
        return new TransactionTemplate(new PlatformTransactionManager() {
            @Override public TransactionStatus getTransaction(TransactionDefinition d) { return new SimpleTransactionStatus(); }
            @Override public void commit(TransactionStatus s) {}
            @Override public void rollback(TransactionStatus s) {}
        });
    }

    private BackupPolicy policy(String start, String end, int fullDay, String fullTime) {
        BackupPolicy p = new BackupPolicy();
        p.setId(BackupPolicy.SINGLETON_ID); p.setMinioConfigId(1L); p.setBucket("odw-backup");
        p.setWindowStart(start); p.setWindowEnd(end); p.setFullWeekday(fullDay); p.setFullTime(fullTime);
        return p;
    }

    @Test
    void schedulerHandlesFullDeltaWaitSkipAndCrossMidnightWindow() {
        BackupPolicy cross = policy("22:00", "04:00", 7, "01:00");
        assertEquals(LocalDate.of(2026, 12, 19), BackupSchedulePlanner.resolveWindow(cross, LocalDateTime.of(2026, 12, 19, 23, 30)).orElseThrow().bizDate());
        assertEquals(LocalDate.of(2026, 12, 19), BackupSchedulePlanner.resolveWindow(cross, LocalDateTime.of(2026, 12, 20, 1, 30)).orElseThrow().bizDate());
        assertTrue(BackupSchedulePlanner.resolveWindow(cross, LocalDateTime.of(2026, 12, 20, 5, 0)).isEmpty());

        BackupPolicy std = policy("01:00", "06:00", 7, "02:00");
        LocalDate sun = LocalDate.of(2026, 12, 20), mon = LocalDate.of(2026, 12, 21);
        assertEquals(BackupSchedulePlanner.Decision.FULL, BackupSchedulePlanner.decide(std, mon, LocalDateTime.of(2026, 12, 21, 1, 0), null, false));

        BackupRun oldFull = new BackupRun(); oldFull.setBizDate(LocalDate.of(2026, 12, 13));
        assertEquals(BackupSchedulePlanner.Decision.WAIT_FOR_FULL_TIME, BackupSchedulePlanner.decide(std, sun, LocalDateTime.of(2026, 12, 20, 1, 30), oldFull, false));
        assertEquals(BackupSchedulePlanner.Decision.FULL, BackupSchedulePlanner.decide(std, sun, LocalDateTime.of(2026, 12, 20, 2, 0), oldFull, false));
        assertEquals(BackupSchedulePlanner.Decision.FULL, BackupSchedulePlanner.decide(std, mon, LocalDateTime.of(2026, 12, 21, 1, 0), oldFull, false));

        BackupRun sunFull = new BackupRun(); sunFull.setBizDate(sun);
        assertEquals(BackupSchedulePlanner.Decision.DELTA, BackupSchedulePlanner.decide(std, mon, LocalDateTime.of(2026, 12, 21, 1, 0), sunFull, false));
        assertEquals(BackupSchedulePlanner.Decision.SKIP, BackupSchedulePlanner.decide(std, mon, LocalDateTime.of(2026, 12, 21, 1, 5), sunFull, true));
    }

    @Test
    void restartNeverResubmitsCancelledDoesNotAdvanceBaselineAndOccupancyBlocksRetry() {
        BackupPolicyMapper policyMapper = mock(BackupPolicyMapper.class);
        BackupRunMapper runMapper = mock(BackupRunMapper.class);
        BackupScopeMapper scopeMapper = mock(BackupScopeMapper.class);
        BackupRepositoryMapper repoMapper = mock(BackupRepositoryMapper.class);
        BackupItemMapper itemMapper = mock(BackupItemMapper.class);
        BackupDorisClient doris = mock(BackupDorisClient.class);
        var events = mock(org.springframework.context.ApplicationEventPublisher.class);

        BackupExecutionService exec = new BackupExecutionService(
                policyMapper, scopeMapper, repoMapper, runMapper, itemMapper,
                mock(BackupRepositoryService.class), mock(BackupManifestService.class),
                doris, mock(BackupCapacityService.class), noopTx(), Runnable::run,
                Clock.fixed(Instant.parse("2026-12-23T02:00:00Z"), ZoneOffset.UTC), events);

        when(runMapper.update(any(), any())).thenReturn(1);
        when(runMapper.advanceStep(anyLong(), anyString(), anyString(), anyString())).thenReturn(1);

        // 1a. Restart while SUBMITTING; Doris already moved the job past PENDING with a new JobId
        //     -> adopt it by label, never resubmit, keep occupancy while it runs
        BackupRun stuck = new BackupRun();
        stuck.setId(50L); stuck.setScopeId(10L); stuck.setClusterId(1L); stuck.setDbName("sales");
        stuck.setRepoId(3L); stuck.setSnapshotName("odw_r50_20261223"); stuck.setDorisJobId(900L);
        stuck.setStatus(BackupRun.STATUS_RUNNING); stuck.setStep(BackupRun.STEP_SUBMITTING);
        BackupRepository repo = new BackupRepository(); repo.setId(3L); repo.setRepoName("odw_backup_c1");
        when(runMapper.selectById(50L)).thenReturn(stuck);
        when(repoMapper.selectById(3L)).thenReturn(repo);
        when(doris.showBackup(1L, "sales")).thenReturn(List.of(Map.of(
                "JobId", "901", "SnapshotName", "odw_r50_20261223", "State", "UPLOADING")));

        exec.advanceRun(50L, true);
        verify(doris, never()).executeDdl(anyLong(), anyString());
        verify(scopeMapper, never()).releaseActiveRun(anyLong(), anyLong());
        assertEquals(901L, stuck.getDorisJobId());

        // 1b. Neither SHOW BACKUP nor the repository knows the label -> definite failure, occupancy released
        when(doris.showBackup(1L, "sales")).thenReturn(List.of());
        when(doris.showSnapshots(1L, "odw_backup_c1", "odw_r50_20261223")).thenReturn(List.of());
        stuck.setStep(BackupRun.STEP_SUBMITTING);
        exec.advanceRun(50L, true);
        verify(doris, never()).executeDdl(anyLong(), anyString());
        verify(scopeMapper).releaseActiveRun(10L, 50L);

        // 1c. A transient error while polling keeps the run (and occupancy) for the next tick
        BackupRun flaky = new BackupRun();
        flaky.setId(55L); flaky.setScopeId(11L); flaky.setClusterId(1L); flaky.setDbName("hr");
        flaky.setSnapshotName("odw_r55_20261223"); flaky.setStatus(BackupRun.STATUS_RUNNING); flaky.setStep(BackupRun.STEP_POLLING);
        when(runMapper.selectById(55L)).thenReturn(flaky);
        when(doris.showBackup(1L, "hr")).thenThrow(new RuntimeException("Communications link failure"));
        flaky.setStartedAt(LocalDateTime.of(2026, 12, 22, 3, 0));
        exec.advanceRun(55L, true);
        verify(scopeMapper, never()).releaseActiveRun(eq(11L), anyLong());

        // 1d. The same error past the 25h limit after submission -> failed, occupancy released
        flaky.setStartedAt(LocalDateTime.of(2026, 12, 22, 0, 59));
        exec.advanceRun(55L, true);
        verify(scopeMapper).releaseActiveRun(11L, 55L);
        verify(itemMapper).updateStatusByRunId(55L, BackupItem.STATUS_FAILED);

        // 2. CANCELLED -> marks items FAILED, releases occupancy, sanitizes credentials
        BackupRun polling = new BackupRun();
        polling.setId(60L); polling.setScopeId(10L); polling.setClusterId(1L); polling.setDbName("sales");
        polling.setSnapshotName("odw_r60_20261223"); polling.setStatus(BackupRun.STATUS_RUNNING); polling.setStep(BackupRun.STEP_POLLING);
        polling.setRunType(BackupRun.TYPE_DELTA);
        when(runMapper.selectById(60L)).thenReturn(polling);
        when(doris.showBackup(1L, "sales")).thenReturn(List.of(Map.of(
                "JobId", "1001", "SnapshotName", "odw_r60_20261223", "State", "CANCELLED",
                "Status", "UPLOAD_FAILED secret_key=topsecret")));

        exec.advanceRun(60L, true);
        verify(itemMapper).updateStatusByRunId(60L, BackupItem.STATUS_FAILED);
        verify(scopeMapper).releaseActiveRun(10L, 60L);
        // 失败的备份在提交后通知（平台管理员和能看到该库的空间管理员）
        verify(events).publishEvent(new com.onedata.portal.dto.portal.NotificationModels.BackupRunFailedEvent(60L));
        assertFalse(BackupExecutionService.sanitizeError("secret_key=topsecret").contains("topsecret"));

        // 3. Retry rejected when scope is occupied
        when(policyMapper.selectById(BackupPolicy.SINGLETON_ID)).thenReturn(policy("01:00", "06:00", 7, "01:00"));
        BackupRun failed = new BackupRun(); failed.setId(70L); failed.setScopeId(10L); failed.setStatus(BackupRun.STATUS_FAILED);
        when(runMapper.selectById(70L)).thenReturn(failed);
        BackupScope busy = new BackupScope(); busy.setId(10L); busy.setEnabled(true); busy.setActiveRunId(71L);
        when(scopeMapper.selectByIdForUpdate(10L)).thenReturn(busy);
        assertThrows(BusinessException.class, () -> exec.retryRun(70L));
    }

    @Test
    void runNowIsRefusedInsideTheNightlyWindowAndStartsAManualRunOutsideIt() {
        BackupPolicyMapper policyMapper = mock(BackupPolicyMapper.class);
        BackupRunMapper runMapper = mock(BackupRunMapper.class);
        BackupScopeMapper scopeMapper = mock(BackupScopeMapper.class);
        BackupRepositoryService repos = mock(BackupRepositoryService.class);
        java.util.concurrent.atomic.AtomicReference<Instant> now = new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-12-23T02:00:00Z"));
        Clock clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId z) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        BackupExecutionService exec = new BackupExecutionService(
                policyMapper, scopeMapper, mock(BackupRepositoryMapper.class), runMapper, mock(BackupItemMapper.class),
                repos, mock(BackupManifestService.class), mock(BackupDorisClient.class), mock(BackupCapacityService.class),
                noopTx(), r -> {}, clock, mock(org.springframework.context.ApplicationEventPublisher.class));
        when(policyMapper.selectById(BackupPolicy.SINGLETON_ID)).thenReturn(policy("01:00", "06:00", 7, "02:00"));
        BackupScope scope = new BackupScope(); scope.setId(10L); scope.setClusterId(1L); scope.setDbName("sales"); scope.setEnabled(true);
        when(scopeMapper.selectByIdForUpdate(10L)).thenReturn(scope);
        when(runMapper.insert(any(BackupRun.class))).thenAnswer(inv -> { ((BackupRun) inv.getArgument(0)).setId(70L); return 1; });

        // 02:00 在 01:00–06:00 的夜间窗口里：交给定时任务
        assertThrows(com.onedata.portal.exception.BusinessException.class, () -> exec.runNow(10L));
        verify(runMapper, never()).insert(any(BackupRun.class));

        // 14:00 窗口外：还没有全量，做一次手动全量，业务日为今天
        now.set(Instant.parse("2026-12-23T14:00:00Z"));
        BackupRun run = exec.runNow(10L);
        assertEquals(BackupRun.TRIGGER_MANUAL, run.getTriggerType());
        assertEquals(BackupRun.TYPE_FULL, run.getRunType());
        assertEquals(LocalDate.of(2026, 12, 23), run.getBizDate());

        // 库上已有进行中的任务时不能再点
        scope.setActiveRunId(99L);
        assertThrows(com.onedata.portal.exception.BusinessException.class, () -> exec.runNow(10L));
    }

    @Test
    void aManualRunPickedUpInsideTheNightlyWindowIsSkippedNotSubmitted() {
        BackupPolicyMapper policyMapper = mock(BackupPolicyMapper.class);
        BackupRunMapper runMapper = mock(BackupRunMapper.class);
        BackupScopeMapper scopeMapper = mock(BackupScopeMapper.class);
        BackupRepositoryService repos = mock(BackupRepositoryService.class);
        BackupDorisClient doris = mock(BackupDorisClient.class);
        // 02:00 在 01:00–06:00 窗口里：重启后才处理到点下的手动备份
        BackupExecutionService exec = new BackupExecutionService(
                policyMapper, scopeMapper, mock(BackupRepositoryMapper.class), runMapper, mock(BackupItemMapper.class),
                repos, mock(BackupManifestService.class), doris, mock(BackupCapacityService.class),
                noopTx(), Runnable::run, Clock.fixed(Instant.parse("2026-12-23T02:00:00Z"), ZoneOffset.UTC),
                mock(org.springframework.context.ApplicationEventPublisher.class));
        when(policyMapper.selectById(BackupPolicy.SINGLETON_ID)).thenReturn(policy("01:00", "06:00", 7, "02:00"));
        BackupScope scope = new BackupScope(); scope.setId(10L); scope.setClusterId(1L); scope.setDbName("sales"); scope.setEnabled(true);
        when(scopeMapper.selectById(10L)).thenReturn(scope);
        BackupRun run = new BackupRun();
        run.setId(80L); run.setScopeId(10L); run.setClusterId(1L); run.setDbName("sales"); run.setBizDate(LocalDate.of(2026, 12, 23));
        run.setRunType(BackupRun.TYPE_DELTA); run.setTriggerType(BackupRun.TRIGGER_MANUAL);
        run.setStatus(BackupRun.STATUS_PENDING); run.setStep(BackupRun.STEP_INIT);
        when(runMapper.selectById(80L)).thenReturn(run);
        when(runMapper.update(any(), any())).thenReturn(1);

        exec.advanceRun(80L, true);
        verify(repos, never()).ensureActiveRepository(anyLong(), any());
        verify(doris, never()).executeDdl(anyLong(), anyString());
        verify(scopeMapper).releaseActiveRun(10L, 80L);
    }
}
