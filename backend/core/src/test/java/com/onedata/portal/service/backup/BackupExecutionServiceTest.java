package com.onedata.portal.service.backup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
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
        PlatformTransactionManager tm = new PlatformTransactionManager() {
            @Override public TransactionStatus getTransaction(TransactionDefinition def) { return new SimpleTransactionStatus(); }
            @Override public void commit(TransactionStatus status) {}
            @Override public void rollback(TransactionStatus status) {}
        };
        return new TransactionTemplate(tm);
    }

    private BackupPolicy policy(String start, String end, int fullWeekday, String fullTime) {
        BackupPolicy p = new BackupPolicy();
        p.setId(BackupPolicy.SINGLETON_ID);
        p.setMinioConfigId(1L);
        p.setBucket("odw-backup");
        p.setWindowStart(start);
        p.setWindowEnd(end);
        p.setFullWeekday(fullWeekday);
        p.setFullTime(fullTime);
        p.setRetentionWeeks(2);
        return p;
    }

    @Test
    void schedulerDecisionsHandleFullDeltaWaitSkipAndMidnightWindow() {
        BackupPolicy cross = policy("22:00", "04:00", 7, "01:00");

        // Saturday 23:30 -> inside Saturday bizDate window
        var satLate = BackupSchedulePlanner.resolveWindow(cross, LocalDateTime.of(2026, 12, 19, 23, 30));
        assertTrue(satLate.isPresent());
        assertEquals(LocalDate.of(2026, 12, 19), satLate.get().bizDate());

        // Sunday 01:30 -> still belongs to Saturday bizDate window (22:00 Sat -> 04:00 Sun)!
        var sunEarly = BackupSchedulePlanner.resolveWindow(cross, LocalDateTime.of(2026, 12, 20, 1, 30));
        assertTrue(sunEarly.isPresent());
        assertEquals(LocalDate.of(2026, 12, 19), sunEarly.get().bizDate());

        // Sunday 05:00 -> outside window
        assertTrue(BackupSchedulePlanner.resolveWindow(cross, LocalDateTime.of(2026, 12, 20, 5, 0)).isEmpty());

        // Standard window 01:00 - 06:00, full on Sunday 02:00
        BackupPolicy std = policy("01:00", "06:00", 7, "02:00");
        LocalDate sun = LocalDate.of(2026, 12, 20); // Sunday
        LocalDate mon = LocalDate.of(2026, 12, 21); // Monday

        // First run ever -> FULL immediately
        assertEquals(BackupSchedulePlanner.Decision.FULL,
                BackupSchedulePlanner.decide(std, mon, LocalDateTime.of(2026, 12, 21, 1, 0), null, false));

        // Has prior Sunday full -> Sunday 01:30 waits for 02:00 fullTime
        BackupRun prevSunFull = new BackupRun();
        prevSunFull.setBizDate(LocalDate.of(2026, 12, 13));
        assertEquals(BackupSchedulePlanner.Decision.WAIT_FOR_FULL_TIME,
                BackupSchedulePlanner.decide(std, sun, LocalDateTime.of(2026, 12, 20, 1, 30), prevSunFull, false));
        assertEquals(BackupSchedulePlanner.Decision.FULL,
                BackupSchedulePlanner.decide(std, sun, LocalDateTime.of(2026, 12, 20, 2, 0), prevSunFull, false));

        // Missed Sunday full -> Monday immediately triggers FULL
        assertEquals(BackupSchedulePlanner.Decision.FULL,
                BackupSchedulePlanner.decide(std, mon, LocalDateTime.of(2026, 12, 21, 1, 0), prevSunFull, false));

        // Succeeded Sunday full -> Monday triggers DELTA; already triggered today -> SKIP
        BackupRun currSunFull = new BackupRun();
        currSunFull.setBizDate(sun);
        assertEquals(BackupSchedulePlanner.Decision.DELTA,
                BackupSchedulePlanner.decide(std, mon, LocalDateTime.of(2026, 12, 21, 1, 0), currSunFull, false));
        assertEquals(BackupSchedulePlanner.Decision.SKIP,
                BackupSchedulePlanner.decide(std, mon, LocalDateTime.of(2026, 12, 21, 1, 5), currSunFull, true));
    }

    @Test
    void restartInSubmittingNeverResubmitsAndMarksNeedsAttentionWhenUnknown() {
        BackupRunMapper runMapper = mock(BackupRunMapper.class);
        BackupScopeMapper scopeMapper = mock(BackupScopeMapper.class);
        BackupRepositoryMapper repoMapper = mock(BackupRepositoryMapper.class);
        BackupDorisClient doris = mock(BackupDorisClient.class);

        BackupExecutionService exec = new BackupExecutionService(
                mock(BackupPolicyMapper.class), scopeMapper, repoMapper, runMapper,
                mock(BackupItemMapper.class), mock(BackupRepositoryService.class),
                mock(BackupManifestService.class), doris, mock(BackupCapacityService.class),
                noopTx(), Runnable::run,
                Clock.fixed(Instant.parse("2026-12-23T02:00:00Z"), ZoneOffset.UTC));

        BackupRun stuck = new BackupRun();
        stuck.setId(50L);
        stuck.setScopeId(10L);
        stuck.setClusterId(1L);
        stuck.setDbName("sales");
        stuck.setRepoId(3L);
        stuck.setSnapshotName("odw_r50_20261223");
        stuck.setStatus(BackupRun.STATUS_RUNNING);
        stuck.setStep(BackupRun.STEP_SUBMITTING);

        BackupRepository repo = new BackupRepository();
        repo.setId(3L);
        repo.setRepoName("odw_backup_c1");

        when(runMapper.selectById(50L)).thenReturn(stuck);
        when(repoMapper.selectById(3L)).thenReturn(repo);
        when(doris.showBackup(1L, "sales")).thenReturn(List.of());
        when(doris.showSnapshots(1L, "odw_backup_c1", "odw_r50_20261223")).thenReturn(List.of());

        exec.advanceRun(50L, true);

        verify(doris, never()).executeDdl(anyLong(), anyString());
        verify(scopeMapper, never()).releaseActiveRun(anyLong(), anyLong()); // occupancy retained
        verify(runMapper).update(isNull(), any()); // marked NEEDS_ATTENTION
    }

    @Test
    void cancelledDorisBackupFailsWithoutAdvancingBaselineAndReleasesOccupancy() {
        BackupRunMapper runMapper = mock(BackupRunMapper.class);
        BackupScopeMapper scopeMapper = mock(BackupScopeMapper.class);
        BackupItemMapper itemMapper = mock(BackupItemMapper.class);
        BackupDorisClient doris = mock(BackupDorisClient.class);

        BackupExecutionService exec = new BackupExecutionService(
                mock(BackupPolicyMapper.class), scopeMapper, mock(BackupRepositoryMapper.class), runMapper,
                itemMapper, mock(BackupRepositoryService.class),
                mock(BackupManifestService.class), doris, mock(BackupCapacityService.class),
                noopTx(), Runnable::run,
                Clock.fixed(Instant.parse("2026-12-23T02:00:00Z"), ZoneOffset.UTC));

        BackupRun polling = new BackupRun();
        polling.setId(60L);
        polling.setScopeId(10L);
        polling.setClusterId(1L);
        polling.setDbName("sales");
        polling.setSnapshotName("odw_r60_20261223");
        polling.setStatus(BackupRun.STATUS_RUNNING);
        polling.setStep(BackupRun.STEP_POLLING);

        when(runMapper.selectById(60L)).thenReturn(polling);
        when(doris.showBackup(1L, "sales")).thenReturn(List.of(Map.of(
                "JobId", "1001",
                "SnapshotName", "odw_r60_20261223",
                "State", "CANCELLED",
                "Status", "[UPLOAD_FAILED, msg: MinIO timeout, secret_key=topsecret]")));

        exec.advanceRun(60L, true);

        verify(itemMapper).updateStatusByRunId(60L, BackupItem.STATUS_FAILED);
        verify(scopeMapper).releaseActiveRun(10L, 60L);
        assertFalse(BackupExecutionService.sanitizeError("err secret_key=abc123").contains("abc123"));
    }

    @Test
    void retryRespectsOccupancyAndQueuesWaitingOutsideWindow() {
        BackupPolicyMapper policyMapper = mock(BackupPolicyMapper.class);
        BackupScopeMapper scopeMapper = mock(BackupScopeMapper.class);
        BackupRunMapper runMapper = mock(BackupRunMapper.class);
        BackupRepositoryService repoService = mock(BackupRepositoryService.class);

        // 14:00 is outside 01:00-06:00 window
        BackupExecutionService exec = new BackupExecutionService(
                policyMapper, scopeMapper, mock(BackupRepositoryMapper.class), runMapper,
                mock(BackupItemMapper.class), repoService,
                mock(BackupManifestService.class), mock(BackupDorisClient.class),
                mock(BackupCapacityService.class),
                noopTx(), Runnable::run,
                Clock.fixed(Instant.parse("2026-12-23T14:00:00Z"), ZoneOffset.UTC));

        when(policyMapper.selectById(BackupPolicy.SINGLETON_ID)).thenReturn(policy("01:00", "06:00", 7, "01:00"));
        BackupRun failed = new BackupRun();
        failed.setId(70L);
        failed.setScopeId(10L);
        failed.setRunType(BackupRun.TYPE_DELTA);
        failed.setStatus(BackupRun.STATUS_FAILED);
        when(runMapper.selectById(70L)).thenReturn(failed);

        // Occupied scope -> rejected
        BackupScope occupied = new BackupScope();
        occupied.setId(10L);
        occupied.setEnabled(true);
        occupied.setActiveRunId(71L);
        when(scopeMapper.selectByIdForUpdate(10L)).thenReturn(occupied);
        assertThrows(BusinessException.class, () -> exec.retryRun(70L));

        // Free scope outside window -> queued as WAITING for next window (2026-12-24)
        occupied.setActiveRunId(null);
        occupied.setClusterId(1L);
        occupied.setDbName("sales");
        when(runMapper.maxAttempt(eq(10L), any(), any())).thenReturn(0);
        BackupRun queued = exec.retryRun(70L);
        assertEquals(BackupRun.STATUS_WAITING, queued.getStatus());
        assertEquals(LocalDate.of(2026, 12, 24), queued.getBizDate());
    }
}
