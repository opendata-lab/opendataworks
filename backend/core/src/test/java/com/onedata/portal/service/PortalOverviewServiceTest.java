package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.dto.DashboardTableAccessItem;
import com.onedata.portal.dto.DashboardTableAccessSummary;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.WorkflowRun;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.PortalRunMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PortalOverviewServiceTest {

    @BeforeAll
    static void initMybatisTables() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, DataTable.class);
        TableInfoHelper.initTableInfo(assistant, DataTask.class);
        TableInfoHelper.initTableInfo(assistant, DataWorkflow.class);
    }

    @Mock private SpaceAccessService spaces;
    @Mock private DataTableService tables;
    @Mock private DataTableMapper dataTableMapper;
    @Mock private DataTaskMapper dataTaskMapper;
    @Mock private DataWorkflowMapper dataWorkflowMapper;
    @Mock private InspectionService inspectionService;
    @Mock private DorisTableAccessService dorisTableAccessService;
    @Mock private PortalRunMapper portalRunMapper;
    @Mock private WorkflowExecutionMonitorService executionMonitorService;

    private Clock fixedClock;
    private PortalOverviewService service;

    @BeforeEach
    void setUp() {
        fixedClock = Clock.fixed(Instant.parse("2026-12-17T10:30:00Z"), ZoneId.of("UTC"));
        service = new PortalOverviewService(spaces, tables, dataTableMapper, dataTaskMapper,
                dataWorkflowMapper, inspectionService, dorisTableAccessService, portalRunMapper,
                executionMonitorService, fixedClock);
    }

    @Test
    void dataOverviewComputesVisibleSourcesDomainsStorageTrendCompletenessAndAlternatingUsers() {
        DataTable t1 = table(1L, 100L, "dw", "orders", "ODS", "交易", "订单域", "alice", "订单表", 1000L, 50L);
        DataTable t2 = table(2L, 100L, "dw", "users", null, null, null, null, null, 3000L, 120L);
        DataTable t3 = table(3L, 200L, "secret", "payroll", "DWD", "财务", "薪资域", "bob", "薪资表", 9000L, 10L);
        when(dataTableMapper.selectList(any())).thenReturn(List.of(t1, t2, t3));

        // User 1 sees space 1 -> t1, t2 only (NOT t3 in cluster 200 / domain 薪资域)
        when(spaces.readable(null)).thenReturn(Set.of(1L));
        when(spaces.inSpace(eq(1L), any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
        when(tables.isVisible(t1)).thenReturn(true);
        when(tables.isVisible(t2)).thenReturn(true);
        when(tables.isVisible(t3)).thenReturn(false);

        DashboardTableAccessSummary access = new DashboardTableAccessSummary();
        access.setHotWindowDays(30);
        access.setColdWindowDays(90);
        access.setTableAccessSyncStatus("READY");
        access.setTableAccessCoverageComplete(true);
        DashboardTableAccessItem hot = new DashboardTableAccessItem();
        hot.setTableId(1L);
        hot.setClusterId(100L);
        hot.setDbName("dw");
        hot.setTableName("orders");
        hot.setAccessCount(42L);
        access.setHotTables(List.of(hot));
        access.setLongUnusedTables(List.of());
        when(dorisTableAccessService.getDashboardAccessSummary(isNull(), eq(Set.of(1L, 2L)), eq(30), eq(10), eq(90), eq(10)))
                .thenReturn(access);

        // Storage trend: no prior history; t1 collected Dec 15 (100, then 120 same day), no snapshot Dec 16 (carry forward 120), t2 collected Dec 17 (300)
        when(portalRunMapper.selectLatestStorageBefore(eq(Set.of(1L, 2L)), any())).thenReturn(List.of());
        when(portalRunMapper.selectTableStorageHistory(eq(Set.of(1L, 2L)), any(), any())).thenReturn(List.of(
                storageRow(1L, 100L, LocalDateTime.of(2026, 12, 15, 8, 0)),
                storageRow(1L, 120L, LocalDateTime.of(2026, 12, 15, 20, 0)),
                storageRow(2L, 300L, LocalDateTime.of(2026, 12, 17, 6, 0))));

        PortalOverviewService.DataOverview u1 = service.getDataOverview();
        assertEquals(1, u1.sourceCount());
        assertEquals(2L, u1.totalTables());
        assertEquals(1, u1.totalDomains()); // only 订单域, NOT 薪资域
        assertEquals("1", u1.hotTables().get(0).spaceId());
        assertEquals(4000L, u1.storage().totalBytes());
        assertEquals(170L, u1.storage().totalRows());
        assertEquals("2", u1.storage().topTables().get(0).tableId()); // largest first
        // Only Dec 15, 16, 17 plotted (days before Dec 15 omitted — 无历史的日子不画点)
        assertEquals(3, u1.storageTrend().points().size());
        assertEquals(120L, u1.storageTrend().points().get(0).totalBytes()); // Dec 15 last snapshot
        assertEquals(120L, u1.storageTrend().points().get(1).totalBytes()); // Dec 16 carried forward
        assertEquals(420L, u1.storageTrend().points().get(2).totalBytes()); // Dec 17: 120 + 300
        // Completeness: 1/2 have comment/owner/layer (50%), t2 missing all 3
        assertEquals(50.0, u1.completeness().withCommentRate());
        assertEquals(50.0, u1.completeness().withOwnerRate());
        assertEquals(50.0, u1.completeness().withLayerRate());
        assertEquals(1, u1.completeness().leastCompleteTables().size());
        assertEquals(List.of("表说明", "负责人", "分层"), u1.completeness().leastCompleteTables().get(0).missingFields());

        // Alternating to User 2 (space 2 -> t3 only) verifies no cross-user leakage
        when(spaces.readable(null)).thenReturn(Set.of(2L));
        when(spaces.inSpace(eq(2L), any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
        when(tables.isVisible(t1)).thenReturn(false);
        when(tables.isVisible(t2)).thenReturn(false);
        when(tables.isVisible(t3)).thenReturn(true);
        when(dorisTableAccessService.getDashboardAccessSummary(isNull(), eq(Set.of(3L)), eq(30), eq(10), eq(90), eq(10)))
                .thenReturn(new DashboardTableAccessSummary());
        when(portalRunMapper.selectLatestStorageBefore(eq(Set.of(3L)), any())).thenReturn(List.of());
        when(portalRunMapper.selectTableStorageHistory(eq(Set.of(3L)), any(), any())).thenReturn(List.of());

        PortalOverviewService.DataOverview u2 = service.getDataOverview();
        assertEquals(1, u2.sourceCount());
        assertEquals(1L, u2.totalTables());
        assertEquals(1, u2.totalDomains());
        assertEquals(9000L, u2.storage().totalBytes());
        assertEquals(100.0, u2.completeness().withCommentRate());
        assertTrue(u2.completeness().leastCompleteTables().isEmpty());
    }

    @Test
    void runsListSupportsMoreThan50RowsSameInstanceIdTwoSpacesPreFilterCountsAndRowPermissions() {
        Set<Long> allowed = new LinkedHashSet<>(List.of(1L, 2L));
        when(spaces.readable(null)).thenReturn(allowed);
        when(spaces.list()).thenReturn(List.of(
                new SpaceAccessService.Summary(1L, "销售空间", false, "DEVELOPER", 1L, "c1", "p1", "100", 1),
                new SpaceAccessService.Summary(2L, "财务空间", false, "VIEWER", 2L, "c2", "p2", "200", 1)));
        DataWorkflow wf1 = workflow(10L, 1L, "wf_sales", 3001L, 501L, "online");
        DataWorkflow wf2 = workflow(20L, 2L, "wf_finance", 3001L, 502L, "online");
        when(dataWorkflowMapper.selectList(any())).thenReturn(List.of(wf1, wf2));
        when(spaces.resolveUserDisplayNames(any())).thenReturn(Map.of(501L, "张三", 502L, "李四"));

        // 60 runs (> 50 old RECENT_INSTANCE_WINDOW), including same instanceId=9001 in both spaces
        List<WorkflowRun> runs = new ArrayList<>();
        LocalDateTime base = LocalDateTime.of(2026, 12, 17, 9, 0);
        for (int i = 0; i < 60; i++) {
            boolean spaceOne = i % 2 == 0;
            long instanceId = i < 2 ? 9001L : 10000L + i;
            String state = i < 3 ? "failed" : "success";
            runs.add(run(1000L + i, spaceOne ? 1L : 2L, spaceOne ? 10L : 20L, instanceId, state,
                    base.minusMinutes(i), base.minusMinutes(i).plusSeconds(30), 30000L));
        }
        PortalRunMapper.LocalRunRow preFail = new PortalRunMapper.LocalRunRow();
        preFail.setId(88L);
        preFail.setSpaceId(1L);
        preFail.setWorkflowId(10L);
        preFail.setStatus("failed");
        preFail.setTriggerType("manual");
        preFail.setStartTime(base.plusMinutes(1));
        preFail.setErrorMessage("Dolphin 不可达");

        when(portalRunMapper.selectRuns(eq(allowed), isNull(), isNull(), isNull(), isNull(), isNull())).thenReturn(runs);
        when(portalRunMapper.selectPreSubmitFailures(eq(allowed), isNull(), isNull(), isNull(), isNull()))
                .thenReturn(List.of(preFail));
        when(portalRunMapper.selectMatchedLocalLogs(eq(allowed), any())).thenReturn(List.of());
        when(portalRunMapper.selectRunCoverage(allowed)).thenReturn(coverage(base.minusDays(5), base, 60L));
        when(portalRunMapper.countUnlinkedLocalLogs(allowed)).thenReturn(4L);
        when(executionMonitorService.resolveWorkflowDurationSeconds(any(), any(), any())).thenReturn(30);

        // Filter by status=failed: counts MUST reflect all 61 rows BEFORE status filtering!
        PortalOverviewService.PortalRunPage page = service.listRuns("all", null, null, "failed",
                null, null, null, null, 1, 2);

        assertEquals(61L, page.counts().get("all"));
        assertEquals(57L, page.counts().get("success"));
        assertEquals(4L, page.counts().get("failed")); // 3 synced failed + 1 pre-submit failure
        assertEquals(0L, page.counts().get("running"));
        assertEquals(4L, page.total()); // filtered total
        assertEquals(2, page.records().size()); // paginated size

        // First record is the newest pre-submit failure (no RUN ref, not expandable, not operable)
        PortalOverviewService.PortalRunItem first = page.records().get(0);
        assertNull(first.id());
        assertNull(first.ref());
        assertTrue(first.submitFailed());
        assertFalse(first.expandable());
        assertFalse(first.canOperate());

        // Second record is space 1 (DEVELOPER -> canOperate = true)
        PortalOverviewService.PortalRunItem second = page.records().get(1);
        assertEquals("1", second.spaceId());
        assertEquals(9001L, second.instanceId());
        assertTrue(second.canOperate());
        assertEquals("张三", second.ownerName());

        // Page 2 includes space 2 with same instanceId=9001 (VIEWER -> canOperate = false)
        PortalOverviewService.PortalRunPage page2 = service.listRuns("all", null, null, "failed",
                null, null, null, null, 2, 2);
        PortalOverviewService.PortalRunItem viewerRow = page2.records().get(0);
        assertEquals("2", viewerRow.spaceId());
        assertEquals(9001L, viewerRow.instanceId());
        assertFalse(viewerRow.canOperate());
    }

    @Test
    void opsOverviewMatchesRunsTodayFailedCountDeduplicatesIssuesAndComputesAdditions() {
        Set<Long> allowed = new LinkedHashSet<>(List.of(1L, 2L));
        when(spaces.readable(null)).thenReturn(allowed);
        when(spaces.list()).thenReturn(List.of(
                new SpaceAccessService.Summary(1L, "空间A", false, "ADMIN", 1L, "c1", "p1", "100", 1),
                new SpaceAccessService.Summary(2L, "空间B", false, "DEVELOPER", 1L, "c1", "p2", "200", 1)));

        DataTask task1 = new DataTask(); task1.setId(1L); task1.setSpaceId(1L);
        DataTask task2 = new DataTask(); task2.setId(2L); task2.setSpaceId(2L);
        when(dataTaskMapper.selectList(any())).thenReturn(List.of(task1, task2));

        // Shared issue #99 visible in both spaces + unique issue #100 in space 2 -> deduped open=2, critical=1
        InspectionIssue sharedCritical = new InspectionIssue(); sharedCritical.setId(99L); sharedCritical.setSeverity("critical");
        InspectionIssue bMedium = new InspectionIssue(); bMedium.setId(100L); bMedium.setSeverity("medium");
        when(spaces.inSpace(eq(1L), any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
        when(spaces.inSpace(eq(2L), any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
        when(inspectionService.getInspectionIssues(null, "open", null))
                .thenReturn(List.of(sharedCritical))
                .thenReturn(List.of(sharedCritical, bMedium));

        DataWorkflow wfA = workflow(10L, 1L, "wf_a", 3001L, null, "online");
        DataWorkflow wfB = workflow(20L, 2L, "wf_b", 3002L, null, "online");
        when(dataWorkflowMapper.selectList(any())).thenReturn(List.of(wfA, wfB));

        // Today (2026-12-17): A failed 2, B failed 1, A success 1; Yesterday (2026-12-16): A failed 1
        List<WorkflowRun> runs = List.of(
                run(1L, 1L, 10L, 101L, "failed", LocalDateTime.of(2026, 12, 17, 1, 0), LocalDateTime.of(2026, 12, 17, 1, 10), 600_000L),
                run(2L, 1L, 10L, 102L, "failed", LocalDateTime.of(2026, 12, 17, 2, 0), LocalDateTime.of(2026, 12, 17, 2, 2), 120_000L),
                run(3L, 2L, 20L, 103L, "failed", LocalDateTime.of(2026, 12, 17, 3, 0), LocalDateTime.of(2026, 12, 17, 3, 20), 1_200_000L),
                run(4L, 1L, 10L, 104L, "success", LocalDateTime.of(2026, 12, 17, 4, 0), LocalDateTime.of(2026, 12, 17, 4, 5), 300_000L),
                run(5L, 1L, 10L, 105L, "failed", LocalDateTime.of(2026, 12, 16, 23, 30), LocalDateTime.of(2026, 12, 16, 23, 35), 300_000L));
        when(portalRunMapper.selectRuns(eq(allowed), isNull(), isNull(), isNull(), isNull(), isNull())).thenReturn(runs);
        when(portalRunMapper.selectPreSubmitFailures(eq(allowed), isNull(), isNull(), isNull(), isNull())).thenReturn(List.of());
        when(portalRunMapper.selectRunCoverage(allowed))
                .thenReturn(coverage(LocalDateTime.of(2026, 12, 16, 23, 30), LocalDateTime.of(2026, 12, 17, 10, 0), 5L));
        when(portalRunMapper.countUnlinkedLocalLogs(allowed)).thenReturn(2L);

        PortalOverviewService.OpsOverview ops = service.getOpsOverview("all", null);

        // Verify all legacy KPIs + new additions
        assertEquals(2L, ops.totalTasks());
        assertEquals(2L, ops.openIssues());
        assertEquals(1L, ops.criticalIssues());
        assertEquals(5L, ops.totalExecutions());
        assertEquals(1L, ops.successExecutions());
        assertEquals(4L, ops.failedExecutions());
        assertEquals(0L, ops.runningExecutions());
        assertEquals(20.0, ops.executionSuccessRate());
        assertEquals(4L, ops.todayExecutions());
        assertEquals(1L, ops.todaySuccessExecutions());
        assertEquals(3L, ops.todayFailedExecutions());
        assertEquals(LocalDateTime.of(2026, 12, 17, 0, 0), ops.todayFrom());
        assertEquals(LocalDateTime.of(2026, 12, 18, 0, 0), ops.todayTo());
        assertEquals(2L, ops.unlinkedLocalLogCount());

        // Additions: completionTrend (24 hours; hour 10 = 4 today completed, hour 11 = null)
        assertEquals(24, ops.completionTrend().size());
        assertEquals(4L, ops.completionTrend().get(10).todayCompleted());
        assertNull(ops.completionTrend().get(11).todayCompleted());
        // slowestRuns ordered by durationMs DESC: run 3 (1200s) then run 1 (600s)
        assertEquals("3", ops.slowestRuns().get(0).runId());
        assertEquals("1", ops.slowestRuns().get(1).runId());
        // topFailedWorkflows: wfA (3 failures in 7d) before wfB (1 failure)
        assertEquals("10", ops.topFailedWorkflows().get(0).workflowId());
        assertEquals(3L, ops.topFailedWorkflows().get(0).failedCount());
        assertEquals("20", ops.topFailedWorkflows().get(1).workflowId());
    }

    @Test
    void scopeValidationRejectsContradictoryOrMissingSpaceId() {
        assertThrows(IllegalArgumentException.class, () -> service.getOpsOverview("all", 1L));
        assertThrows(IllegalArgumentException.class, () -> service.getOpsOverview("current", null));
        assertThrows(IllegalArgumentException.class, () -> service.getOpsOverview("invalid", null));
        assertThrows(IllegalArgumentException.class, () -> service.listRuns("all", 2L, null, null, null, null, null, null, 1, 20));
    }

    @Test
    void pointLookupByRunIdIgnoresTimeRangeFilter() {
        when(spaces.readable(1L)).thenReturn(Set.of(1L));
        when(spaces.list()).thenReturn(List.of(new SpaceAccessService.Summary(1L, "空间A", false, "DEVELOPER", 1L, "c1", "p1", "100", 1)));
        when(dataWorkflowMapper.selectList(any())).thenReturn(List.of(workflow(10L, 1L, "wf_a", 3001L, null, "online")));
        when(portalRunMapper.selectRuns(eq(Set.of(1L)), isNull(), isNull(), isNull(), isNull(), eq(77L)))
                .thenReturn(List.of(run(77L, 1L, 10L, 500L, "failed",
                        LocalDateTime.of(2026, 11, 1, 0, 0), null, null)));
        when(portalRunMapper.selectMatchedLocalLogs(any(), any())).thenReturn(List.of());
        when(portalRunMapper.selectRunCoverage(Set.of(1L))).thenReturn(coverage(null, null, 1L));
        when(portalRunMapper.countUnlinkedLocalLogs(Set.of(1L))).thenReturn(0L);

        PortalOverviewService.PortalRunPage page = service.listRuns("current", 1L, null, null,
                LocalDateTime.of(2026, 12, 17, 0, 0), LocalDateTime.of(2026, 12, 18, 0, 0), null, 77L, 1, 20);

        assertEquals(1L, page.total());
        assertEquals("77", page.records().get(0).id());
        verify(portalRunMapper).selectRuns(eq(Set.of(1L)), isNull(), isNull(), isNull(), isNull(), eq(77L));
    }

    private static DataTable table(Long id, Long clusterId, String db, String name, String layer,
                                   String biz, String domain, String owner, String comment, Long size, Long rows) {
        DataTable t = new DataTable();
        t.setId(id);
        t.setClusterId(clusterId);
        t.setDbName(db);
        t.setTableName(name);
        t.setLayer(layer);
        t.setBusinessDomain(biz);
        t.setDataDomain(domain);
        t.setOwner(owner);
        t.setTableComment(comment);
        t.setStorageSize(size);
        t.setRowCount(rows);
        t.setStatus("active");
        return t;
    }

    private static PortalRunMapper.StorageHistoryRow storageRow(Long tableId, Long size, LocalDateTime at) {
        PortalRunMapper.StorageHistoryRow r = new PortalRunMapper.StorageHistoryRow();
        r.setTableId(tableId);
        r.setDataSize(size);
        r.setStatisticsTime(at);
        return r;
    }

    private static DataWorkflow workflow(Long id, Long spaceId, String name, Long code, Long ownerId, String status) {
        DataWorkflow wf = new DataWorkflow();
        wf.setId(id);
        wf.setSpaceId(spaceId);
        wf.setWorkflowName(name);
        wf.setWorkflowCode(code);
        wf.setOwnerUserId(ownerId);
        wf.setStatus(status);
        return wf;
    }

    private static WorkflowRun run(Long id, Long spaceId, Long wfId, Long instanceId, String state,
                                   LocalDateTime start, LocalDateTime end, Long durationMs) {
        WorkflowRun r = new WorkflowRun();
        r.setId(id);
        r.setSpaceId(spaceId);
        r.setWorkflowId(wfId);
        r.setInstanceId(instanceId);
        r.setState(state);
        r.setStartTime(start);
        r.setEndTime(end);
        r.setDurationMs(durationMs);
        r.setTriggerType("schedule");
        r.setObservedAt(start);
        return r;
    }

    private static PortalRunMapper.RunCoverage coverage(LocalDateTime min, LocalDateTime max, long count) {
        PortalRunMapper.RunCoverage c = new PortalRunMapper.RunCoverage();
        c.setMinStartTime(min);
        c.setMaxObservedAt(max);
        c.setRunCount(count);
        return c;
    }
}
