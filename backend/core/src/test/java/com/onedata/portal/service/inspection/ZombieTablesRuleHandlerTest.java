package com.onedata.portal.service.inspection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.onedata.portal.dto.TableAccessStats;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.InspectionRule;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.service.DorisTableAccessService;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ZombieTablesRuleHandlerTest {

    @Mock private InspectionSupport support;
    @Mock private DataTableMapper dataTableMapper;
    @Mock private DorisTableAccessService tableAccessService;
    @InjectMocks private ZombieTablesRuleHandler handler;

    private static DataTable table(Long id, String name, LocalDateTime createdAt) {
        DataTable t = new DataTable();
        t.setId(id);
        t.setClusterId(1L);
        t.setDbName("dw");
        t.setTableName(name);
        t.setStatus("active");
        t.setDorisCreateTime(createdAt);
        return t;
    }

    private static TableAccessStats stats(
            String status, boolean coverageComplete, long recentCount, LocalDateTime lastAccess) {
        TableAccessStats s = new TableAccessStats();
        s.setTableAccessSyncStatus(status);
        s.setTableAccessCoverageComplete(coverageComplete);
        s.setRecentAccessCount(recentCount);
        s.setLastAccessTime(lastAccess);
        return s;
    }

    @Test
    void flagsZombieTablesAndRespectsActivityAndAuditCoverage() {
        InspectionRule rule = new InspectionRule();
        rule.setRuleType("zombie_tables");
        rule.setSeverity("medium");

        LocalDateTime now = LocalDateTime.now();
        // 命中 1：75 天无访问（>=60 天 -> medium）
        DataTable hitMedium = table(1L, "dws_idle_75d", now.minusDays(200));
        // 命中 2：建表 120 天从未访问（>=90 天 -> high）
        DataTable hitHighNeverUsed = table(2L, "dws_never_used", now.minusDays(120));
        // 不命中 1：近期有读写
        DataTable missActive = table(3L, "dws_hot", now.minusDays(200));
        // 不命中 2：审计历史覆盖不足，不得误判
        DataTable missIncompleteCoverage = table(4L, "dws_no_coverage", now.minusDays(200));
        // 不命中 3：新表建表不足 60 天
        DataTable missNewTable = table(5L, "dws_brand_new", now.minusDays(10));

        when(support.parseRuleConfig(any())).thenReturn(new HashMap<>());
        when(support.resolveDorisClusterIds()).thenReturn(Collections.singleton(1L));
        when(support.isViewTable(any())).thenReturn(false);
        when(dataTableMapper.selectList(any())).thenReturn(Arrays.asList(
                hitMedium, hitHighNeverUsed, missActive, missIncompleteCoverage, missNewTable));

        when(tableAccessService.getTableAccessStats(eq(hitMedium), eq(1L), eq(60), anyInt(), anyInt()))
                .thenReturn(stats("READY", true, 0L, now.minusDays(75)));
        when(tableAccessService.getTableAccessStats(eq(hitHighNeverUsed), eq(1L), eq(60), anyInt(), anyInt()))
                .thenReturn(stats("READY", true, 0L, null));
        when(tableAccessService.getTableAccessStats(eq(missActive), eq(1L), eq(60), anyInt(), anyInt()))
                .thenReturn(stats("READY", true, 12L, now.minusDays(2)));
        when(tableAccessService.getTableAccessStats(eq(missIncompleteCoverage), eq(1L), eq(60), anyInt(), anyInt()))
                .thenReturn(stats("READY", false, 0L, null));
        when(tableAccessService.getTableAccessStats(eq(missNewTable), eq(1L), eq(60), anyInt(), anyInt()))
                .thenReturn(stats("READY", true, 0L, null));

        when(support.createIssue(any(), any(), any())).thenAnswer(inv -> {
            DataTable t = inv.getArgument(2);
            InspectionIssue issue = new InspectionIssue();
            issue.setResourceId(t.getId());
            issue.setResourceName(t.getTableName());
            issue.setSeverity(rule.getSeverity());
            return issue;
        });

        List<InspectionIssue> issues = handler.check(103L, rule);

        assertEquals(2, issues.size());
        assertEquals(1L, issues.get(0).getResourceId());
        assertEquals("medium", issues.get(0).getSeverity());
        assertEquals(2L, issues.get(1).getResourceId());
        assertEquals("high", issues.get(1).getSeverity());
        verify(support, times(2)).insertIssue(any());
    }
}
