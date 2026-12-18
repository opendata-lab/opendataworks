package com.onedata.portal.service;

import static com.onedata.portal.dto.portal.NotificationModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.entity.InspectionIssue;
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
    private InspectionService inspectionService;
    private PendingService service;

    @BeforeEach
    void setUp() {
        pendingMapper = mock(PendingMapper.class);
        notificationService = mock(NotificationService.class);
        spaces = mock(SpaceAccessService.class);
        inspectionService = mock(InspectionService.class);
        service = new PendingService(pendingMapper, notificationService, spaces, inspectionService);
        when(spaces.inSpace(anyLong(), any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
    }

    @AfterEach
    void tearDown() { PrincipalContextHolder.clear(); }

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

        // Quality issue (acknowledged -> still pending!) visible in space 1 owned by alice
        PendingIssueRow q1 = new PendingIssueRow();
        q1.setIssueId(201L); q1.setRuleId(1L); q1.setRuleOwnerUserId(5L); q1.setClusterId(7L);
        q1.setDbName("sales"); q1.setResourceType("table"); q1.setResourceId(900L); q1.setResourceName("orders");
        q1.setStatus("acknowledged"); q1.setCreatedTime(LocalDateTime.of(2026, 12, 17, 4, 0));
        when(pendingMapper.selectOpenQualityIssues()).thenReturn(List.of(q1));
        when(inspectionService.visibleIssues(anyList())).thenAnswer(inv -> inv.getArgument(0));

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
