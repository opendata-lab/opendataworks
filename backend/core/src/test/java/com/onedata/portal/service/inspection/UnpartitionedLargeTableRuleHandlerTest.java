package com.onedata.portal.service.inspection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.InspectionRule;
import com.onedata.portal.mapper.DataTableMapper;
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
class UnpartitionedLargeTableRuleHandlerTest {

    private static final long GB = 1024L * 1024L * 1024L;

    @Mock private InspectionSupport support;
    @Mock private DataTableMapper dataTableMapper;
    @InjectMocks private UnpartitionedLargeTableRuleHandler handler;

    private static DataTable table(Long id, String name, long storageSize, String partitionCol, String ddl) {
        DataTable t = new DataTable();
        t.setId(id);
        t.setClusterId(1L);
        t.setDbName("dw");
        t.setTableName(name);
        t.setStatus("active");
        t.setStorageSize(storageSize);
        t.setPartitionColumn(partitionCol);
        t.setDorisDdl(ddl);
        return t;
    }

    @Test
    void flagsUnpartitionedTableExceedingThresholdAndSkipsPartitionedOrSmallTables() {
        InspectionRule rule = new InspectionRule();
        rule.setRuleType("unpartitioned_large_table");
        rule.setSeverity("high");

        DataTable hitUnpartitionedLarge = table(1L, "ods_big_raw", 60L * GB, null,
                "CREATE TABLE ods_big_raw (id BIGINT) DISTRIBUTED BY HASH(id) BUCKETS 16");
        DataTable missPartitionedByColumn = table(2L, "ods_big_part_col", 80L * GB, "dt", null);
        DataTable missPartitionedByDdl = table(3L, "ods_big_auto_part", 80L * GB, null,
                "CREATE TABLE ods_big_auto_part (dt DATE) AUTO PARTITION BY RANGE (date_trunc(dt, 'day')) ()");
        DataTable missSmall = table(4L, "ods_small_raw", 20L * GB, null,
                "CREATE TABLE ods_small_raw (id BIGINT) DISTRIBUTED BY HASH(id) BUCKETS 4");

        when(support.parseRuleConfig(any())).thenReturn(new HashMap<>());
        when(support.resolveDorisClusterIds()).thenReturn(Collections.singleton(1L));
        when(support.isViewTable(any())).thenReturn(false);
        when(support.formatBytes(anyLong())).thenReturn("60.00 GB");
        when(dataTableMapper.selectList(any())).thenReturn(Arrays.asList(
                hitUnpartitionedLarge, missPartitionedByColumn, missPartitionedByDdl, missSmall));
        when(support.createIssue(any(), any(), any())).thenAnswer(inv -> {
            DataTable t = inv.getArgument(2);
            InspectionIssue issue = new InspectionIssue();
            issue.setResourceId(t.getId());
            issue.setResourceName(t.getTableName());
            return issue;
        });

        List<InspectionIssue> issues = handler.check(100L, rule);

        assertEquals(1, issues.size());
        assertEquals(1L, issues.get(0).getResourceId());
        assertTrue(issues.get(0).getCurrentValue().contains("60.00 GB"));
        verify(support, times(1)).insertIssue(any());
    }
}
