package com.onedata.portal.service;

import static com.onedata.portal.dto.portal.NotificationModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.mapper.PendingMapper;
import com.onedata.portal.mapper.PendingMapper.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;

class PendingServiceTest {

    private PendingMapper pendingMapper;
    private NotificationService notificationService;
    private SpaceAccessService spaces;
    private DataTableService tables;
    private com.onedata.portal.service.backup.BackupVisibility backups;
    private PendingService service;

    @BeforeEach
    void setUp() {
        pendingMapper = mock(PendingMapper.class);
        notificationService = mock(NotificationService.class);
        spaces = mock(SpaceAccessService.class);
        tables = mock(DataTableService.class);
        backups = mock(com.onedata.portal.service.backup.BackupVisibility.class);
        service = new PendingService(pendingMapper, notificationService, spaces, tables, backups);
        when(spaces.inSpace(anyLong(), any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
    }

    @AfterEach
    void tearDown() { PrincipalContextHolder.clear(); }

    @Test
    void backupFailuresGoToPlatformAdminsWithoutSpacesAndToSpaceAdminsWhoSeeTheDatabase() {
        var failed = new com.onedata.portal.entity.BackupRun();
        failed.setId(70L); failed.setClusterId(3L); failed.setDbName("sales_dw");
        failed.setStatus("FAILED"); failed.setErrorMessage("UPLOAD_FAILED");
        failed.setFinishedAt(LocalDateTime.of(2026, 12, 23, 2, 48));
        var finance = new com.onedata.portal.entity.BackupRun();
        finance.setId(71L); finance.setClusterId(3L); finance.setDbName("finance_dw"); finance.setStatus("FAILED");
        when(backups.openFailures()).thenReturn(List.of(failed, finance));
        var policy = new com.onedata.portal.entity.BackupPolicy();
        policy.setCapBytes(100L); policy.setUsedBytes(85L); policy.setWarningSince(LocalDateTime.of(2026, 12, 23, 3, 0));
        when(backups.policy()).thenReturn(policy);

        // 没加入任何空间的平台管理员：两条失败 + 容量
        CurrentPrincipal admin = new CurrentPrincipal("1", "admin", "admin", "local");
        PrincipalContextHolder.setContext(admin);
        when(notificationService.requireHumanUser()).thenReturn(admin);
        when(spaces.currentUserRoles()).thenReturn(Map.of());
        when(spaces.spaceNames()).thenReturn(Map.of());
        var page = service.listPending(null, 1, 20);
        assertEquals(Set.of("BACKUP:run:70:platform", "BACKUP:run:71:platform", "BACKUP:capacity"),
                page.items().stream().map(i -> i.key()).collect(java.util.stream.Collectors.toSet()));

        // 空间管理员 A：只看到自己空间能看到的库，没有容量；开发看不到备份待处理
        CurrentPrincipal alice = new CurrentPrincipal("5", "alice", "user", "local");
        PrincipalContextHolder.setContext(alice);
        when(notificationService.requireHumanUser()).thenReturn(alice);
        when(spaces.currentUserRoles()).thenReturn(Map.of(1L, "ADMIN", 2L, "DEVELOPER"));
        when(spaces.spaceNames()).thenReturn(Map.of(1L, "销售", 2L, "财务"));
        when(backups.visible(3L, "sales_dw")).thenReturn(true);
        when(backups.visible(3L, "finance_dw")).thenReturn(false);
        var mine = service.listPending(null, 1, 20);
        assertEquals(List.of("BACKUP:run:70:1"), mine.items().stream().map(i -> i.key()).toList());
        assertEquals("销售", mine.items().get(0).spaceName());
    }

    @Test
    void aggregatesRunsQualitySourcesAndMetadataComputesBySpaceBeforePaginationAndExcludesViewers() {
        CurrentPrincipal alice = new CurrentPrincipal("5", "alice", "user", "local");
        PrincipalContextHolder.setContext(alice);
        when(notificationService.requireHumanUser()).thenReturn(alice);
        when(spaces.currentUserRoles()).thenReturn(Map.of(1L, "ADMIN", 2L, "DEVELOPER", 3L, "VIEWER"));
        when(spaces.spaceNames()).thenReturn(Map.of(1L, "销售", 2L, "财务", 3L, "只读空间"));

        // Run in space 1 has no owner -> nobody's pending (not even the space admin); run in space 2 is owned by alice
        PendingRunRow r1 = new PendingRunRow();
        r1.setRunId(10L); r1.setSpaceId(1L); r1.setWorkflowId(100L); r1.setWorkflowName("wf_sales");
        r1.setOwnerUserId(null); r1.setInstanceId(501L); r1.setState("failed");
        r1.setFirstFailedAt(LocalDateTime.of(2026, 12, 17, 5, 0));

        PendingRunRow r2 = new PendingRunRow();
        r2.setRunId(11L); r2.setSpaceId(2L); r2.setWorkflowId(101L); r2.setWorkflowName("wf_fin");
        r2.setOwnerUserId(5L); r2.setInstanceId(502L); r2.setState("running");
        r2.setFirstFailedAt(LocalDateTime.of(2026, 12, 17, 6, 0));

        PendingRunRow rOther = new PendingRunRow();
        rOther.setRunId(12L); rOther.setSpaceId(2L); rOther.setWorkflowId(102L); rOther.setWorkflowName("wf_other");
        rOther.setOwnerUserId(99L); rOther.setInstanceId(503L); rOther.setState("failed");
        rOther.setFirstFailedAt(LocalDateTime.of(2026, 12, 17, 7, 0));
        when(pendingMapper.selectUnresolvedFailedRuns(anyCollection())).thenReturn(List.of(r1, r2, rOther));

        PendingIssueRow q1 = new PendingIssueRow();
        q1.setResultId(201L); q1.setRuleId(1L); q1.setTableId(900L);
        q1.setStrength("WEAK"); q1.setTableName("orders");
        q1.setCreatedAt(LocalDateTime.of(2026, 12, 17, 4, 0));
        when(pendingMapper.selectOpenQualityIssues()).thenReturn(List.of(q1));
        when(tables.visibleTableIds(List.of(900L))).thenReturn(Set.of(900L));
        when(notificationService.qualityOwners(anyLong(), eq(q1))).thenReturn(List.of(5L));

        // Space 1 datasource has BOTH RO_ISOLATION and SOURCE_SYNC failure
        SpaceDatasource sd = new SpaceDatasource();
        sd.setId(301L); sd.setSpaceId(1L); sd.setName("sales_mysql");
        sd.setRoIsolated(false); sd.setRoUnisolatedSince(LocalDateTime.of(2026, 12, 17, 3, 0));
        sd.setDolphinSyncStatus(DolphinDatasourceSyncService.STATUS_FAILED);
        sd.setSyncFailedSince(LocalDateTime.of(2026, 12, 17, 2, 0));
        when(pendingMapper.selectSpaceDatasourceProblems(anyCollection())).thenReturn(List.of(sd));

        // Space 1 metadata: all FAILED (pending), inventory SUCCESS (does not clear all)
        MetadataSyncRow m1 = new MetadataSyncRow();
        m1.setId(401L); m1.setSpaceDatasourceId(301L); m1.setSpaceId(1L); m1.setSourceName("sales_mysql");
        m1.setClusterId(7L); m1.setSourceType("MYSQL"); m1.setScopeType("all"); m1.setStatus("FAILED");
        m1.setFinishedAt(LocalDateTime.of(2026, 12, 17, 1, 0));
        MetadataSyncRow m2 = new MetadataSyncRow();
        m2.setId(402L); m2.setSpaceDatasourceId(301L); m2.setSpaceId(1L); m2.setSourceName("sales_mysql");
        m2.setClusterId(7L); m2.setSourceType("MYSQL"); m2.setScopeType("all"); m2.setScopeTarget("inventory");
        m2.setStatus("SUCCESS"); m2.setFinishedAt(LocalDateTime.of(2026, 12, 17, 1, 30));
        when(pendingMapper.selectSpaceMetadataHistories(anyCollection())).thenReturn(List.of(m1, m2));

        // Page size 2 -> total 6 (space 1 has 4: quality, ro, sync, meta; space 2 has 2: run, quality)
        var page = service.listPending(null, 1, 2);
        assertEquals(2, page.items().size());
        assertEquals(6, page.total());
        assertEquals(4L, page.bySpace().get("1"));
        assertTrue(service.listPending(1L, 1, 20).items().stream().noneMatch(i -> i.key().equals("RUN_FAILED:10")));
        assertEquals(2L, page.bySpace().get("2"));
        assertNull(page.bySpace().get("3")); // VIEWER space never has pending

        // Filter by space 2 -> total 2, bySpace still reports all spaces
        var s2 = service.listPending(2L, 1, 5);
        assertEquals(2, s2.total());
        assertTrue(s2.items().stream().anyMatch(i -> "QUALITY_WEAK".equals(i.category())));
        assertEquals(4L, s2.bySpace().get("1"));
    }

    @Test
    void viewerOnlyUserReceivesEmptyPendingList() {
        CurrentPrincipal viewer = new CurrentPrincipal("8", "viewer", "user", "local");
        PrincipalContextHolder.setContext(viewer);
        when(notificationService.requireHumanUser()).thenReturn(viewer);
        when(spaces.currentUserRoles()).thenReturn(Map.of(1L, "VIEWER"));
        when(spaces.spaceNames()).thenReturn(Map.of(1L, "销售"));

        var page = service.listPending(null, 1, 5);
        assertTrue(page.items().isEmpty());
        assertEquals(0, page.total());
        verifyNoInteractions(pendingMapper);
    }

    @Test
    void sourceSyncPendingStaysOnFailedThenUnboundButNotOnCleanUnbound() {
        CurrentPrincipal admin = new CurrentPrincipal("6", "sadmin", "user", "local");
        PrincipalContextHolder.setContext(admin);
        when(notificationService.requireHumanUser()).thenReturn(admin);
        when(spaces.currentUserRoles()).thenReturn(Map.of(1L, "ADMIN"));
        when(spaces.spaceNames()).thenReturn(Map.of(1L, "销售"));

        SpaceDatasource failedThenUnbound = new SpaceDatasource();
        failedThenUnbound.setId(305L); failedThenUnbound.setSpaceId(1L); failedThenUnbound.setName("sales_pg");
        failedThenUnbound.setRoIsolated(true);
        failedThenUnbound.setDolphinSyncStatus(DolphinDatasourceSyncService.STATUS_UNBOUND);
        failedThenUnbound.setSyncFailedSince(LocalDateTime.of(2026, 12, 17, 1, 30));

        SpaceDatasource cleanUnbound = new SpaceDatasource();
        cleanUnbound.setId(303L); cleanUnbound.setSpaceId(1L); cleanUnbound.setName("fresh_pg");
        cleanUnbound.setRoIsolated(true);
        cleanUnbound.setDolphinSyncStatus(DolphinDatasourceSyncService.STATUS_UNBOUND);
        cleanUnbound.setSyncFailedSince(null);

        when(pendingMapper.selectSpaceDatasourceProblems(anyCollection())).thenReturn(List.of(failedThenUnbound, cleanUnbound));
        var page = service.listPending(null, 1, 10);
        assertEquals(1, page.total());
        assertEquals("SOURCE_SYNC:305", page.items().get(0).key());
    }
}
