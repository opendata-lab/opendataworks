package com.onedata.portal.service.backup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.MinioConfigService;
import java.time.*;
import java.util.*;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class BackupCleanupServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 23);
    // 保留 2 周：最早保留日 = 12-23 − 13 天 = 12-10
    private static final LocalDate EARLIEST = LocalDate.of(2026, 12, 10);

    @BeforeAll
    static void initLambdaCache() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        for (Class<?> type : List.of(BackupPolicy.class, BackupRepository.class, BackupRun.class, BackupScope.class)) {
            TableInfoHelper.initTableInfo(assistant, type);
        }
    }

    private BackupPolicyMapper policies;
    private BackupScopeMapper scopes;
    private BackupRunMapper runs;
    private BackupRepositoryMapper repos;
    private MinioConfigService minio;
    private BackupS3Client s3;
    private BackupDorisClient doris;
    private BackupCapacityService capacity;
    private BackupCleanupService service;
    private BackupScope scope;
    private final Map<Long, String> status = new HashMap<>();

    @BeforeEach
    void setUp() {
        policies = mock(BackupPolicyMapper.class);
        scopes = mock(BackupScopeMapper.class);
        runs = mock(BackupRunMapper.class);
        repos = mock(BackupRepositoryMapper.class);
        minio = mock(MinioConfigService.class);
        s3 = mock(BackupS3Client.class);
        doris = mock(BackupDorisClient.class);
        capacity = mock(BackupCapacityService.class);
        var tx = new TransactionTemplate(new PlatformTransactionManager() {
            public TransactionStatus getTransaction(TransactionDefinition d) { return new SimpleTransactionStatus(); }
            public void commit(TransactionStatus s) {}
            public void rollback(TransactionStatus s) {}
        });
        var clock = Clock.fixed(TODAY.atTime(10, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        service = new BackupCleanupService(policies, scopes, runs, repos, minio, s3, doris, capacity, tx, clock);

        var policy = new BackupPolicy();
        policy.setId(BackupPolicy.SINGLETON_ID); policy.setMinioConfigId(1L); policy.setRetentionWeeks(2);
        when(policies.selectById(BackupPolicy.SINGLETON_ID)).thenReturn(policy);
        scope = new BackupScope();
        scope.setId(5L); scope.setClusterId(2L); scope.setDbName("sales"); scope.setEnabled(true);
        when(scopes.selectList(any())).thenReturn(List.of(scope));
        when(scopes.selectByIdForUpdate(5L)).thenAnswer(i -> scope);
        var repo = new BackupRepository();
        repo.setId(3L); repo.setClusterId(2L); repo.setRepoName("odw_backup_c2"); repo.setBucket("b");
        repo.setBasePath("c2"); repo.setMinioConfigId(1L);
        when(repos.selectById(3L)).thenReturn(repo);
        when(minio.getById(1L)).thenReturn(new MinioConfig());
        when(doris.showBackup(2L, "sales")).thenReturn(List.of(Map.of("State", "FINISHED")));
        when(doris.showRestore(2L, "sales")).thenReturn(List.of());
    }

    private static BackupRun run(long id, String type, String day, String st, boolean snapshot) {
        var r = new BackupRun();
        r.setId(id); r.setScopeId(5L); r.setClusterId(2L); r.setRepoId(3L); r.setRunType(type);
        r.setBizDate(LocalDate.parse(day)); r.setStatus(st); r.setEmptyRun(!snapshot);
        if (snapshot) r.setSnapshotName("odw_r" + id + "_" + day.replace("-", ""));
        return r;
    }


    private static BackupRun round(BackupRun r, long round) { r.setRoundId(round); return r; }

    /** 两轮：12-01 全量 + 增量，12-08 全量 + 增量（12-10、12-12 在保留期内）；12-15 是本轮全量。 */
    private List<BackupRun> twoOldRounds() {
        return List.of(
                round(run(10, "FULL", "2026-12-01", "SUCCESS", true), 10),
                round(run(11, "DELTA", "2026-12-02", "SUCCESS", true), 10),
                round(run(12, "DELTA", "2026-12-03", "SUCCESS", false), 10),
                run(13, "DELTA", "2026-12-04", "FAILED", true),
                round(run(20, "FULL", "2026-12-08", "SUCCESS", true), 20),
                round(run(21, "DELTA", "2026-12-10", "SUCCESS", true), 20),
                round(run(22, "DELTA", "2026-12-12", "SUCCESS", false), 20),
                round(run(30, "FULL", "2026-12-15", "SUCCESS", true), 30),
                round(run(31, "DELTA", "2026-12-16", "RUNNING", true), 30));
    }

    @Test
    void roundsBeforeTheEarliestRetainedBackupPointExpire() {
        // 保留期内最早的备份点是 12-10 的增量，属于 12-08 那一轮：这一轮要留着，只有 12-01 那轮过期
        assertEquals(20L, BackupCleanupService.expiryBound(scope, EARLIEST, twoOldRounds()));
        // 新全量失败：保留期内的增量仍属于旧轮，旧轮一份也不删
        var failedNewFull = List.of(round(run(10, "FULL", "2026-12-01", "SUCCESS", true), 10),
                run(20, "FULL", "2026-12-08", "FAILED", true), round(run(21, "DELTA", "2026-12-12", "SUCCESS", true), 10));
        assertEquals(10L, BackupCleanupService.expiryBound(scope, EARLIEST, failedNewFull));
        // 保留期内没有任何成功备份：至少留最近一轮全量作增量基准
        var stalled = List.of(round(run(10, "FULL", "2026-12-01", "SUCCESS", true), 10),
                round(run(20, "FULL", "2026-12-05", "SUCCESS", true), 20));
        assertEquals(20L, BackupCleanupService.expiryBound(scope, EARLIEST, stalled));
        // 移出库：移出日早于最早日时整体过期，否则照常按轮
        scope.setEnabled(false); scope.setDisabledAt(LocalDateTime.of(2026, 12, 9, 18, 0));
        assertEquals(Long.MAX_VALUE, BackupCleanupService.expiryBound(scope, EARLIEST, List.of()));
        scope.setDisabledAt(LocalDateTime.of(2026, 12, 10, 18, 0));
        assertNull(BackupCleanupService.expiryBound(scope, EARLIEST, List.of()));
    }

    @Test
    void aManualBackupOnTheEarliestDayKeepsItsRoundEvenIfTheNightlyFullRanLater() {
        // 复审发现：最早保留日 12-10 白天手动增量（属于 12-03 那轮），当晚定时全量。手动那次仍在保留期，它的轮不能删
        var runs = List.of(round(run(5, "FULL", "2026-12-03", "SUCCESS", true), 5),
                round(run(6, "DELTA", "2026-12-10", "SUCCESS", true), 5),
                round(run(7, "FULL", "2026-12-10", "SUCCESS", true), 7));
        assertEquals(5L, BackupCleanupService.expiryBound(scope, EARLIEST, runs));
    }

    @Test
    void expiredRoundIsMarkedThenDeletedSnapshotBySnapshot() {
        var all = new ArrayList<>(twoOldRounds());
        when(runs.selectList(any())).thenAnswer(i -> all).thenAnswer(i -> all.stream()
                .filter(r -> List.of(10L, 11L, 13L).contains(r.getId())).peek(r -> r.setStatus("DELETING")).toList());
        when(s3.deleteSnapshotPrefix(any(), eq("b"), anyString())).thenReturn(true);

        service.tick();

        verify(s3).deleteSnapshotPrefix(any(), eq("b"), eq("c2/__palo_repository_odw_backup_c2/__ss_odw_r10_20261201/"));
        verify(s3).deleteSnapshotPrefix(any(), eq("b"), eq("c2/__palo_repository_odw_backup_c2/__ss_odw_r11_20261202/"));
        verify(s3).deleteSnapshotPrefix(any(), eq("b"), eq("c2/__palo_repository_odw_backup_c2/__ss_odw_r13_20261204/"));
        verifyNoMoreInteractions(s3);
        verify(capacity).refreshUsage();
    }

    @Test
    void busyScopeOrActiveDorisJobDefersTheWholeRound() {
        var all = twoOldRounds();
        // 库被占用时不会去查本库运行，只剩查 DELETING 的那一次
        when(runs.selectList(any())).thenReturn(List.of());
        scope.setActiveRunId(99L);
        service.tick();
        verify(runs, never()).update(any(), any());

        scope.setActiveRunId(null);
        when(runs.selectList(any())).thenReturn(all, List.of());
        when(doris.showRestore(2L, "sales")).thenReturn(List.of(Map.of("State", "DOWNLOADING")));
        service.tick();
        verify(runs, never()).update(any(), any());
        verifyNoInteractions(s3);
    }

    @Test
    void retentionChangedDuringTheScanDefersMarking() {
        var policy = new BackupPolicy();
        policy.setId(BackupPolicy.SINGLETON_ID); policy.setMinioConfigId(1L); policy.setRetentionWeeks(2);
        var extended = new BackupPolicy();
        extended.setId(BackupPolicy.SINGLETON_ID); extended.setMinioConfigId(1L); extended.setRetentionWeeks(4);
        when(policies.selectById(BackupPolicy.SINGLETON_ID)).thenReturn(policy, extended);
        when(runs.selectList(any())).thenReturn(twoOldRounds(), List.of());
        service.tick();
        verify(runs, never()).update(any(), any());
    }

    @Test
    void snapshotNotOwnedByThePlatformIsNeverDeleted() {
        var foreign = run(10, "FULL", "2026-12-01", "DELETING", true);
        foreign.setSnapshotName("manual_snapshot");
        var otherCluster = run(11, "DELTA", "2026-12-02", "DELETING", true);
        otherCluster.setClusterId(9L);
        when(runs.selectList(any())).thenReturn(List.of(), List.of(foreign, otherCluster));
        service.tick();
        verifyNoInteractions(s3);
        verify(capacity, never()).refreshUsage();
    }

    @Test
    void partialDeleteKeepsTheRunDeletingForRetry() {
        var deleting = run(10, "FULL", "2026-12-01", "DELETING", true);
        when(runs.selectList(any())).thenReturn(List.of(), List.of(deleting));
        when(s3.deleteSnapshotPrefix(any(), any(), any())).thenReturn(false);
        service.tick();
        assertEquals("DELETING", deleting.getStatus());
        verify(capacity, never()).refreshUsage();
    }

    @Test
    void onlyExactSnapshotDirectoriesAreDeletable() {
        assertTrue(BackupS3Client.isSnapshotPrefix("c2/__palo_repository_odw_backup_c2/__ss_odw_r10_20261201/"));
        assertFalse(BackupS3Client.isSnapshotPrefix("c2/"));
        assertFalse(BackupS3Client.isSnapshotPrefix("c2/__palo_repository_odw_backup_c2/"));
        assertFalse(BackupS3Client.isSnapshotPrefix("c2/__palo_repository_odw_backup_c2/__repo_info"));
        // 没有结尾斜杠会连带删掉 odw_r10_… 之外名字相邻的快照
        assertFalse(BackupS3Client.isSnapshotPrefix("c2/__palo_repository_odw_backup_c2/__ss_odw_r1"));
        assertEquals("c2/__palo_repository_r/__ss_s/", BackupS3Client.snapshotPrefix("/c2/", "r", "s"));
    }
}
