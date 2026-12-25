package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.dto.DashboardTableAccessItem;
import com.onedata.portal.dto.DashboardTableAccessSummary;
import com.onedata.portal.dto.portal.ObjectRef;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.Space;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.PortalRunMapper;
import com.onedata.portal.mapper.SpaceMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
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
        TableInfoHelper.initTableInfo(assistant, Space.class);
    }

    @Mock private SpaceAccessService spaces;
    @Mock private SpaceMapper spaceMapper;
    @Mock private DataTableService tables;
    @Mock private DataTableMapper dataTableMapper;
    @Mock private DataTaskMapper dataTaskMapper;
    @Mock private DataWorkflowMapper dataWorkflowMapper;
    @Mock private DorisTableAccessService dorisTableAccessService;
    @Mock private PortalRunMapper portalRunMapper;
    @Mock private WorkflowExecutionMonitorService executionMonitorService;

    private PortalOverviewService service;

    @BeforeEach
    void setUp() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-17T10:30:00Z"), ZoneId.of("UTC"));
        service = new PortalOverviewService(spaces, spaceMapper, tables, dataTableMapper, dataTaskMapper,
                dataWorkflowMapper, dorisTableAccessService, portalRunMapper,
                executionMonitorService, fixedClock);
    }

    @Test
    void dataOverviewComputesVisibleSourcesDomainsStorageTrendCompletenessAndAlternatingUsers() {
        DataTable t1 = table(1L, 100L, "dw", "dw.orders", "ODS", "交易", "订单域", "alice", "订单表", 1000L, 50L);
        DataTable t2 = table(2L, 100L, "dw", "users", null, null, null, null, null, 3000L, 120L);
        DataTable t3 = table(3L, 200L, "secret", "payroll", "DWD", "财务", "薪资域", "bob", "薪资表", 9000L, 10L);
        when(dataTableMapper.selectList(any())).thenReturn(List.of(t1, t2, t3));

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
        hot.setTableId(1L); hot.setClusterId(100L); hot.setDbName("dw"); hot.setTableName("orders"); hot.setAccessCount(42L);
        access.setHotTables(List.of(hot));
        access.setLongUnusedTables(List.of());
        when(dorisTableAccessService.getDashboardAccessSummary(isNull(), eq(Set.of(1L, 2L)), eq(30), eq(10), eq(90), eq(10)))
                .thenReturn(access);

        when(portalRunMapper.selectLatestStorageBefore(eq(Set.of(1L, 2L)), any())).thenReturn(List.of());
        when(portalRunMapper.selectTableStorageHistory(eq(Set.of(1L, 2L)), any(), any())).thenReturn(List.of(
                storageRow(1L, 100L, LocalDateTime.of(2026, 12, 15, 8, 0)),
                storageRow(1L, 120L, LocalDateTime.of(2026, 12, 15, 20, 0)),
                storageRow(2L, 300L, LocalDateTime.of(2026, 12, 17, 6, 0))));

        PortalOverviewService.DataOverview u1 = service.getDataOverview();
        assertEquals(1, u1.sourceCount());
        assertEquals(2L, u1.totalTables());
        assertEquals(1, u1.totalDomains());
        assertEquals("1", u1.hotTables().get(0).spaceId());
        assertEquals(4000L, u1.storage().totalBytes());
        assertEquals("orders", u1.storage().topTables().get(1).tableName()); // TableVisibility.name strips dw.
        assertEquals(3, u1.storageTrend().points().size());
        assertEquals(120L, u1.storageTrend().points().get(0).totalBytes());
        assertEquals(120L, u1.storageTrend().points().get(1).totalBytes());
        assertEquals(420L, u1.storageTrend().points().get(2).totalBytes());
        assertEquals(50.0, u1.completeness().withCommentRate());
        assertEquals(List.of("表说明", "负责人", "分层"), u1.completeness().leastCompleteTables().get(0).missingFields());

        // Alternating user 2 -> isolated results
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
        assertEquals(1L, u2.totalTables());
        assertEquals(9000L, u2.storage().totalBytes());
        assertTrue(u2.completeness().leastCompleteTables().isEmpty());
    }

    @Test
    void runsListPushesCountsAndPagingToSqlEnrichesCurrentPageOnlyAndSkipsScansOnPageTurn() {
        Set<Long> allowed = new LinkedHashSet<>(List.of(1L, 2L));
        when(spaces.readable(null)).thenReturn(allowed);
        when(spaceMapper.selectList(any())).thenReturn(List.of(space(1L, "销售空间"), space(2L, "财务空间")));
        when(spaces.inSpace(eq(1L), any())).thenReturn("DEVELOPER");
        when(spaces.inSpace(eq(2L), any())).thenReturn("VIEWER");

        DataWorkflow wf1 = workflow(10L, 1L, "wf_sales", 3001L, 501L, "online");
        DataWorkflow wf2 = workflow(20L, 2L, "wf_finance", 3001L, 502L, "online");
        when(dataWorkflowMapper.selectList(any())).thenReturn(List.of(wf1, wf2));
        when(spaces.resolveUserDisplayNames(any())).thenReturn(Map.of(501L, "张三", 502L, "李四"));

        // SQL returns pre-filter status counts totaling 61 (60 synced + 1 pre-submit failure)
        when(portalRunMapper.selectRunStatusCounts(eq(allowed), isNull(), isNull(), isNull(), isNull(), isNull()))
                .thenReturn(List.of(statusCount("success", 57L), statusCount("failed", 3L)));
        when(portalRunMapper.countPreSubmitFailures(eq(allowed), isNull(), isNull(), isNull(), isNull())).thenReturn(1L);
        LocalDateTime base = LocalDateTime.of(2026, 12, 17, 9, 0);
        when(portalRunMapper.selectRunCoverage(allowed)).thenReturn(coverage(base.minusDays(5), base, 60L));
        when(portalRunMapper.countUnlinkedLocalLogs(allowed)).thenReturn(4L);

        // Page 1 (limit=2, offset=0): 1 pre-submit failure + 1 synced failed run (space 1 DEVELOPER)
        PortalRunMapper.UnifiedRunRow preFail = localRow(88L, 1L, 10L, base.plusMinutes(1), "Dolphin 不可达");
        PortalRunMapper.UnifiedRunRow devRun = syncedRow(1000L, 1L, 10L, 9001L, "failed", base);
        when(portalRunMapper.selectRunPage(eq(allowed), isNull(), isNull(), isNull(), isNull(), isNull(), eq("failed"), eq(2), eq(0)))
                .thenReturn(List.of(preFail, devRun));
        when(portalRunMapper.selectMatchedLocalLogs(eq(Set.of(1L)), eq(Set.of("9001")))).thenReturn(List.of());
        when(executionMonitorService.resolveWorkflowDurationSeconds(any(), any(), any())).thenReturn(30);

        PortalOverviewService.PortalRunPage page1 = service.listRuns("all", null, null, "failed",
                null, null, null, null, 1, 2);

        assertEquals(61L, page1.counts().get("all"));
        assertEquals(57L, page1.counts().get("success"));
        assertEquals(4L, page1.counts().get("failed"));
        assertEquals(4L, page1.total());
        assertEquals(2, page1.records().size());
        assertEquals(4L, page1.unlinkedLocalLogCount());
        assertNotNull(page1.coverageStart());
        // Pre-submit failure: no ObjectRef, not operable
        assertNull(page1.records().get(0).ref());
        assertTrue(page1.records().get(0).submitFailed());
        assertFalse(page1.records().get(0).canOperate());
        // Synced run in space 1: PR1 ObjectRef + canOperate=true
        assertEquals(ObjectRef.of(ObjectRef.RUN, 1000L, 1L), page1.records().get(1).ref());
        assertTrue(page1.records().get(1).canOperate());
        // Only the current page's instanceId (9001) queried in selectMatchedLocalLogs
        verify(portalRunMapper).selectMatchedLocalLogs(eq(Set.of(1L)), eq(Set.of("9001")));
        verify(spaces, never()).list();

        // Page 2 (limit=2, offset=2): space 2 VIEWER with same instanceId=9001; skips coverage & unlinked scans
        PortalRunMapper.UnifiedRunRow viewerRun = syncedRow(1001L, 2L, 20L, 9001L, "failed", base.minusMinutes(1));
        when(portalRunMapper.selectRunPage(eq(allowed), isNull(), isNull(), isNull(), isNull(), isNull(), eq("failed"), eq(2), eq(2)))
                .thenReturn(List.of(viewerRun));
        when(portalRunMapper.selectMatchedLocalLogs(eq(Set.of(2L)), eq(Set.of("9001")))).thenReturn(List.of());

        PortalOverviewService.PortalRunPage page2 = service.listRuns("all", null, null, "failed",
                null, null, null, null, 2, 2);
        assertFalse(page2.records().get(0).canOperate());
        assertNull(page2.unlinkedLocalLogCount());
        assertNull(page2.coverageStart());
        // Still only called once (from page 1), NOT recomputed on page 2
        verify(portalRunMapper, times(1)).selectRunCoverage(allowed);
        verify(portalRunMapper, times(1)).countUnlinkedLocalLogs(allowed);
    }

    @Test
    void opsOverviewUsesSqlAggregationsAndHandlesNoSyncedRunData() {
        Set<Long> allowed = new LinkedHashSet<>(List.of(1L, 2L));
        when(spaces.readable(null)).thenReturn(allowed);
        when(spaceMapper.selectList(any())).thenReturn(List.of(space(1L, "空间A"), space(2L, "空间B")));

        DataTask task1 = new DataTask(); task1.setId(1L); task1.setSpaceId(1L);
        DataTask task2 = new DataTask(); task2.setId(2L); task2.setSpaceId(2L);
        when(dataTaskMapper.selectList(any())).thenReturn(List.of(task1, task2));


        PortalRunMapper.OpsRunSummary s = new PortalRunMapper.OpsRunSummary();
        s.setTotalExecutions(5L); s.setSuccessExecutions(1L); s.setFailedExecutions(4L);
        s.setRunningExecutions(0L); s.setKilledExecutions(0L);
        s.setTodayExecutions(4L); s.setTodaySuccessExecutions(1L); s.setTodayFailedExecutions(3L);
        s.setRecent7dExecutions(5L); s.setRecent7dSuccessExecutions(1L); s.setRecent7dFailedExecutions(4L);
        s.setMinStartTime(LocalDateTime.of(2026, 12, 16, 23, 30));
        s.setMaxObservedAt(LocalDateTime.of(2026, 12, 17, 10, 0));
        s.setRunCount(5L);
        when(portalRunMapper.selectOpsRunSummary(eq(allowed), any(), any(), any())).thenReturn(s);
        when(portalRunMapper.selectPreSubmitFailureSummary(eq(allowed), any(), any(), any()))
                .thenReturn(new PortalRunMapper.PreSubmitFailureSummary());
        when(portalRunMapper.countUnlinkedLocalLogs(allowed)).thenReturn(2L);
        when(portalRunMapper.selectCompletionWindow(eq(allowed), any(), any())).thenReturn(List.of(
                LocalDateTime.of(2026, 12, 17, 1, 10),
                LocalDateTime.of(2026, 12, 17, 4, 5)));
        PortalRunMapper.SlowestRunRow slow = new PortalRunMapper.SlowestRunRow();
        slow.setRunId(3L); slow.setSpaceId(2L); slow.setWorkflowId(20L); slow.setWorkflowName("wf_b"); slow.setDurationMs(1_200_000L);
        when(portalRunMapper.selectSlowestRuns(eq(allowed), any(), any(), eq(10))).thenReturn(List.of(slow));
        when(executionMonitorService.resolveWorkflowDurationSeconds(any(), any(), eq(1_200_000L))).thenReturn(1200);
        PortalRunMapper.TopFailedWorkflowRow top = new PortalRunMapper.TopFailedWorkflowRow();
        top.setWorkflowId(10L); top.setWorkflowName("wf_a"); top.setSpaceId(1L); top.setFailedCount(3L);
        when(portalRunMapper.selectTopFailedWorkflows(eq(allowed), any(), any(), eq(5))).thenReturn(List.of(top));

        PortalOverviewService.OpsOverview ops = service.getOpsOverview("all", null);
        assertTrue(ops.hasRunData());
        assertEquals(LocalDateTime.of(2026, 12, 17, 10, 0), ops.lastSyncedAt());
        assertEquals(2L, ops.totalTasks());
        assertEquals(5L, ops.totalExecutions());
        assertEquals(3L, ops.todayFailedExecutions());
        assertEquals(20.0, ops.executionSuccessRate());
        assertEquals(24, ops.completionTrend().size());
        assertEquals(2L, ops.completionTrend().get(10).todayCompleted());
        assertNull(ops.completionTrend().get(11).todayCompleted());
        assertEquals("3", ops.slowestRuns().get(0).runId());
        assertEquals("10", ops.topFailedWorkflows().get(0).workflowId());
        verify(spaces, never()).list();
        verify(dataWorkflowMapper, never()).selectList(any());

        // When no synced runs exist, hasRunData is false and trend/slowest/topFailed are not queried
        PortalRunMapper.OpsRunSummary emptySummary = new PortalRunMapper.OpsRunSummary();
        emptySummary.setRunCount(0L);
        when(portalRunMapper.selectOpsRunSummary(eq(allowed), any(), any(), any())).thenReturn(emptySummary);
        PortalOverviewService.OpsOverview noRuns = service.getOpsOverview("all", null);
        assertFalse(noRuns.hasRunData());
        assertNull(noRuns.lastSyncedAt());
        assertEquals(2L, noRuns.totalTasks());
        assertTrue(noRuns.slowestRuns().isEmpty());
        verify(portalRunMapper, times(1)).selectCompletionWindow(any(), any(), any());
    }

    @Test
    void pointLookupByRunIdSkipsCoverageUnlinkedAndPreSubmitQueries() {
        when(spaces.readable(1L)).thenReturn(Set.of(1L));
        when(spaceMapper.selectList(any())).thenReturn(List.of(space(1L, "空间A")));
        when(spaces.inSpace(eq(1L), any())).thenReturn("DEVELOPER");
        when(dataWorkflowMapper.selectList(any())).thenReturn(List.of(workflow(10L, 1L, "wf_a", 3001L, null, "online")));
        when(portalRunMapper.selectRunStatusCounts(eq(Set.of(1L)), isNull(), isNull(), isNull(), isNull(), eq(77L)))
                .thenReturn(List.of(statusCount("failed", 1L)));
        when(portalRunMapper.selectRunPage(eq(Set.of(1L)), isNull(), isNull(), isNull(), isNull(), eq(77L), isNull(), eq(20), eq(0)))
                .thenReturn(List.of(syncedRow(77L, 1L, 10L, 500L, "failed", LocalDateTime.of(2026, 11, 1, 0, 0))));
        when(portalRunMapper.selectMatchedLocalLogs(any(), any())).thenReturn(List.of());

        PortalOverviewService.PortalRunPage page = service.listRuns("current", 1L, null, null,
                LocalDateTime.of(2026, 12, 17, 0, 0), LocalDateTime.of(2026, 12, 18, 0, 0), null, 77L, 1, 20);

        assertEquals(1L, page.total());
        assertEquals("77", page.records().get(0).id());
        assertNull(page.coverageStart());
        assertNull(page.unlinkedLocalLogCount());
        verify(portalRunMapper, never()).selectRunCoverage(any());
        verify(portalRunMapper, never()).countUnlinkedLocalLogs(any());
        verify(portalRunMapper, never()).countPreSubmitFailures(any(), any(), any(), any(), any());
    }

    @Test
    void scopeValidationRejectsContradictoryOrMissingSpaceId() {
        assertThrows(IllegalArgumentException.class, () -> service.getOpsOverview("all", 1L));
        assertThrows(IllegalArgumentException.class, () -> service.getOpsOverview("current", null));
        assertThrows(IllegalArgumentException.class, () -> service.getOpsOverview("invalid", null));
        assertThrows(IllegalArgumentException.class, () -> service.listRuns("all", 2L, null, null, null, null, null, null, 1, 20));
    }

    @Test
    void runsViewShowsDeletedSpaceLabelWhenSpaceIsDeletedOrMissing() {
        Space deleted = space(9L, "旧空间");
        deleted.setDeletedAt(LocalDateTime.of(2026, 12, 1, 0, 0));
        when(spaces.readable(null)).thenReturn(Set.of(9L));
        when(spaceMapper.selectList(any())).thenReturn(List.of(deleted));
        when(spaces.inSpace(eq(9L), any())).thenReturn("VIEWER");
        when(dataWorkflowMapper.selectList(any())).thenReturn(List.of(workflow(10L, 9L, "wf_old", 3001L, null, "offline")));
        when(portalRunMapper.selectRunStatusCounts(any(), any(), any(), any(), any(), any()))
                .thenReturn(List.of(statusCount("success", 1L)));
        when(portalRunMapper.selectRunPage(any(), any(), any(), any(), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(List.of(syncedRow(77L, 9L, 10L, 500L, "success", LocalDateTime.of(2026, 12, 10, 0, 0))));
        when(portalRunMapper.selectMatchedLocalLogs(any(), any())).thenReturn(List.of());

        PortalOverviewService.PortalRunPage page = service.listRuns("all", null, null, null,
                null, null, null, 77L, 1, 20);
        assertEquals("已删除的空间", page.records().get(0).spaceName());
    }

    private static Space space(Long id, String name) { Space s = new Space(); s.setId(id); s.setName(name); return s; }
    private static DataTable table(Long id, Long clusterId, String db, String name, String layer,
                                   String biz, String domain, String owner, String comment, Long size, Long rows) {
        DataTable t = new DataTable();
        t.setId(id); t.setClusterId(clusterId); t.setDbName(db); t.setTableName(name);
        t.setLayer(layer); t.setBusinessDomain(biz); t.setDataDomain(domain);
        t.setOwner(owner); t.setTableComment(comment); t.setStorageSize(size); t.setRowCount(rows); t.setStatus("active");
        return t;
    }
    private static PortalRunMapper.StorageHistoryRow storageRow(Long tableId, Long size, LocalDateTime at) {
        PortalRunMapper.StorageHistoryRow r = new PortalRunMapper.StorageHistoryRow();
        r.setTableId(tableId); r.setDataSize(size); r.setStatisticsTime(at); return r;
    }
    private static DataWorkflow workflow(Long id, Long spaceId, String name, Long code, Long ownerId, String status) {
        DataWorkflow wf = new DataWorkflow();
        wf.setId(id); wf.setSpaceId(spaceId); wf.setWorkflowName(name); wf.setWorkflowCode(code); wf.setOwnerUserId(ownerId); wf.setStatus(status);
        return wf;
    }
    private static PortalRunMapper.StatusCountRow statusCount(String st, long cnt) {
        PortalRunMapper.StatusCountRow r = new PortalRunMapper.StatusCountRow(); r.setStatus(st); r.setCnt(cnt); return r;
    }
    private static PortalRunMapper.UnifiedRunRow syncedRow(Long id, Long spaceId, Long wfId, Long instanceId, String st, LocalDateTime start) {
        PortalRunMapper.UnifiedRunRow r = new PortalRunMapper.UnifiedRunRow();
        r.setRunId(id); r.setSpaceId(spaceId); r.setWorkflowId(wfId); r.setInstanceId(instanceId);
        r.setStatus(st); r.setStartTime(start); r.setTriggerType("schedule"); r.setObservedAt(start);
        return r;
    }
    private static PortalRunMapper.UnifiedRunRow localRow(Long logId, Long spaceId, Long wfId, LocalDateTime start, String err) {
        PortalRunMapper.UnifiedRunRow r = new PortalRunMapper.UnifiedRunRow();
        r.setLocalLogId(logId); r.setSpaceId(spaceId); r.setWorkflowId(wfId);
        r.setStatus("failed"); r.setStartTime(start); r.setTriggerType("manual"); r.setErrorMessage(err);
        return r;
    }
    private static PortalRunMapper.RunCoverage coverage(LocalDateTime min, LocalDateTime max, long count) {
        PortalRunMapper.RunCoverage c = new PortalRunMapper.RunCoverage();
        c.setMinStartTime(min); c.setMaxObservedAt(max); c.setRunCount(count); return c;
    }
}
