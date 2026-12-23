package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.onedata.portal.dto.DashboardTableAccessItem;
import com.onedata.portal.dto.DashboardTableAccessSummary;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.mapper.CleanupCandidateMapper;
import com.onedata.portal.mapper.DataTableMapper;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class CleanupCandidateServiceTest {
    private final SpaceAccessService spaces = mock(SpaceAccessService.class);
    private final DataTableService tables = mock(DataTableService.class);
    private final DataTableMapper tableMapper = mock(DataTableMapper.class);
    private final CleanupCandidateMapper mapper = mock(CleanupCandidateMapper.class);
    private final DorisTableAccessService access = mock(DorisTableAccessService.class);
    private final CleanupCandidateService service = new CleanupCandidateService(spaces, tables, tableMapper, mapper, access);
    private Long currentSpace;

    private static DataTable table(long id, String name, String status, LocalDateTime created) {
        var t = new DataTable();
        t.setId(id); t.setClusterId(3L); t.setDbName("dw"); t.setTableName(name); t.setStatus(status);
        t.setCreatedAt(created); t.setUpdatedAt(LocalDateTime.of(2026, 10, 12, 9, 0)); t.setStorageSize(id * 1000);
        return t;
    }

    @Test
    void orphansNeedNoLineageNoWriterAndNinetyIdleDaysAndDeprecatedListsOnlyOwnSpaceReaders() {
        service.setClock(Clock.fixed(Instant.parse("2026-12-23T02:00:00Z"), ZoneOffset.UTC));
        var old = LocalDateTime.of(2026, 6, 1, 0, 0);
        var orphan = table(1, "tmp_order_fix", "active", old);
        var withLineage = table(2, "dwd_order", "active", old);
        var fresh = table(3, "tmp_new", "active", LocalDateTime.of(2026, 12, 20, 0, 0));
        var hiddenInA = table(4, "fin_secret", "active", old);
        var deprecated = table(5, "dwd_trade_order_old", "deprecated", old);
        // 审计库的表没有访问统计，不能算孤立表
        var audit = table(6, "doris_audit_log_tbl__", "active", old); audit.setDbName("doris_audit_db__");
        when(tableMapper.selectList(any())).thenReturn(List.of(orphan, withLineage, fresh, hiddenInA, deprecated, audit));
        when(spaces.readable(null)).thenReturn(Set.of(11L));
        when(spaces.inSpace(anyLong(), any())).thenAnswer(inv -> {
            currentSpace = inv.getArgument(0);
            return ((Supplier<?>) inv.getArgument(1)).get();
        });
        // 空间 A 看不到 fin_secret
        when(tables.isVisible(any(DataTable.class))).thenAnswer(inv -> ((DataTable) inv.getArgument(0)).getId() != 4L);
        when(mapper.selectTablesWithRelations(List.of(1L, 2L))).thenReturn(List.of(2L));
        var summary = new DashboardTableAccessSummary();
        summary.setTableAccessSyncStatus("READY");
        summary.setTableAccessCoverageComplete(true);
        var cold = new DashboardTableAccessItem();
        cold.setTableId(1L); cold.setLastAccessTime(LocalDateTime.of(2026, 8, 1, 0, 0));
        summary.setLongUnusedTables(List.of(cold));
        when(access.getDashboardAccessSummary(isNull(), eq(List.of(1L)), anyInt(), anyInt(), eq(90), anyInt())).thenReturn(summary);
        var mine = new CleanupCandidateMapper.Reader();
        mine.setTableId(5L); mine.setTaskId(70L); mine.setTaskName("ads_refund_report_load"); mine.setSpaceId(11L); mine.setWorkflowName("wf_refund");
        var other = new CleanupCandidateMapper.Reader();
        other.setTableId(5L); other.setTaskId(71L); other.setTaskName("secret_job"); other.setSpaceId(12L);
        when(mapper.selectReaders(List.of(5L))).thenReturn(List.of(mine, other));

        var result = service.candidates();
        assertEquals(List.of("tmp_order_fix"), result.orphans().stream().map(CleanupCandidateService.OrphanTable::tableName).toList());
        assertEquals("11", result.orphans().get(0).spaceId());
        var dep = result.deprecated().get(0);
        assertEquals("dwd_trade_order_old", dep.tableName());
        assertEquals(List.of("ads_refund_report_load"), dep.readers().stream().map(CleanupCandidateService.Reader::taskName).toList());
        assertEquals(1, dep.otherSpaceReaders(), "别的空间的任务只计数");

        // 访问统计没覆盖 90 天：不判定孤立表，给出说明
        summary.setTableAccessCoverageComplete(false);
        summary.setNote("访问统计覆盖不足 90 天");
        var notReady = service.candidates();
        assertTrue(notReady.orphans().isEmpty());
        assertEquals("访问统计覆盖不足 90 天", notReady.orphanNote());
    }
}
