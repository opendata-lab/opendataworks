package com.onedata.portal.service.inspection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.InspectionRule;
import com.onedata.portal.service.audit.DorisAuditAccessSyncService;
import com.onedata.portal.service.audit.DorisAuditQueryRecord;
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
class SlowLargeQueryRuleHandlerTest {

    private static final long GB = 1024L * 1024L * 1024L;

    @Mock private InspectionSupport support;
    @Mock private DorisAuditAccessSyncService auditAccessSyncService;
    @InjectMocks private SlowLargeQueryRuleHandler handler;

    private static DorisAuditQueryRecord record(
            String queryId, Long durationMs, Long scanRows, Long scanBytes) {
        DorisAuditQueryRecord r = new DorisAuditQueryRecord();
        r.setClusterId(1L);
        r.setQueryId(queryId);
        r.setEventTime(LocalDateTime.now().minusMinutes(5));
        r.setDatabaseName("dw");
        r.setUserName("analyst");
        r.setStatement("SELECT * FROM dw.ods_events");
        r.setQueryTimeMs(durationMs);
        r.setScanRows(scanRows);
        r.setScanBytes(scanBytes);
        return r;
    }

    @Test
    void flagsSlowAndLargeScanAuditRecordsAndSkipsNormalQueries() {
        InspectionRule rule = new InspectionRule();
        rule.setRuleType("slow_large_query");
        rule.setSeverity("high");

        DorisAuditQueryRecord hitSlow = record("q-slow", 45_000L, 1_000L, 1024L);
        DorisAuditQueryRecord hitRows = record("q-rows", 5_000L, 150_000_000L, 10L * GB);
        DorisAuditQueryRecord hitBytes = record("q-bytes", 8_000L, 10_000_000L, 60L * GB);
        DorisAuditQueryRecord missNormal = record("q-normal", 10_000L, 50_000L, 2L * GB);

        when(support.parseRuleConfig(any())).thenReturn(new HashMap<>());
        when(support.resolveDorisClusterIds()).thenReturn(Collections.singleton(1L));
        when(support.formatBytes(anyLong())).thenAnswer(inv -> inv.getArgument(0) + " B");
        when(auditAccessSyncService.querySlowOrLargeQueries(
                eq(1L), eq(24), eq(30_000L), eq(100_000_000L), eq(50L * GB), anyInt()))
                .thenReturn(Arrays.asList(hitSlow, hitRows, hitBytes, missNormal));

        List<InspectionIssue> issues = handler.check(102L, rule);

        assertEquals(3, issues.size());
        assertEquals("q-slow", issues.get(0).getResourceName());
        assertTrue(issues.get(0).getIssueDescription().contains("慢查询"));
        assertEquals("q-rows", issues.get(1).getResourceName());
        assertTrue(issues.get(1).getIssueDescription().contains("大扫描查询"));
        assertEquals("q-bytes", issues.get(2).getResourceName());
        assertEquals("query", issues.get(0).getResourceType());
        verify(support, times(3)).insertIssue(any());
    }
}
