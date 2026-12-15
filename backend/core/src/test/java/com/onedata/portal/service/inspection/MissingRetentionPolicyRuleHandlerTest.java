package com.onedata.portal.service.inspection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.InspectionRule;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.service.DorisConnectionService;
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
class MissingRetentionPolicyRuleHandlerTest {

    @Mock private InspectionSupport support;
    @Mock private DataTableMapper dataTableMapper;
    @Mock private DorisConnectionService dorisConnectionService;
    @InjectMocks private MissingRetentionPolicyRuleHandler handler;

    private static DataTable table(Long id, String name, String model, String layer, String ddl) {
        DataTable t = new DataTable();
        t.setId(id);
        t.setClusterId(1L);
        t.setDbName("dw");
        t.setTableName(name);
        t.setStatus("active");
        t.setTableModel(model);
        t.setLayer(layer);
        t.setDorisDdl(ddl);
        return t;
    }

    @Test
    void flagsLogOrDetailTablesWithoutRetentionAndSkipsCompliantOrNonDetailTables() {
        InspectionRule rule = new InspectionRule();
        rule.setRuleType("missing_retention_policy");
        rule.setSeverity("medium");

        // 命中 1：DUPLICATE 明细表未配置动态分区
        DataTable hitNoDynamic = table(1L, "dwd_order_detail", "DUPLICATE", "DWD",
                "CREATE TABLE dwd_order_detail (dt DATE) DUPLICATE KEY(dt) PROPERTIES (\"replication_num\" = \"3\")");
        // 命中 2：开启了 dynamic_partition 但 start 是 Doris 默认无限值 -2147483648
        DataTable hitInfiniteStart = table(2L, "ods_app_log", "DUPLICATE", "ODS",
                "CREATE TABLE ods_app_log (dt DATE) PROPERTIES ("
                        + "\"dynamic_partition.enable\" = \"true\", "
                        + "\"dynamic_partition.start\" = \"-2147483648\")");
        // 不命中 1：已配置有限保留期 dynamic_partition.start = -90
        DataTable missWithDynamicRetention = table(3L, "ods_access_log", "DUPLICATE", "ODS",
                "CREATE TABLE ods_access_log (dt DATE) PROPERTIES ("
                        + "\"dynamic_partition.enable\" = \"true\", "
                        + "\"dynamic_partition.start\" = \"-90\", "
                        + "\"dynamic_partition.end\" = \"3\")");
        // 不命中 2：维度聚合表（非日志/明细类表）
        DataTable missDimUnique = table(4L, "dim_user_profile", "UNIQUE", "DIM",
                "CREATE TABLE dim_user_profile (uid BIGINT) UNIQUE KEY(uid) PROPERTIES (\"replication_num\" = \"3\")");

        when(support.parseRuleConfig(any())).thenReturn(new HashMap<>());
        when(support.resolveDorisClusterIds()).thenReturn(Collections.singleton(1L));
        when(support.isViewTable(any())).thenReturn(false);
        when(support.resolveActualTableName(any())).thenAnswer(inv -> inv.getArgument(0));
        when(dataTableMapper.selectList(any())).thenReturn(Arrays.asList(
                hitNoDynamic, hitInfiniteStart, missWithDynamicRetention, missDimUnique));
        when(support.createIssue(any(), any(), any())).thenAnswer(inv -> {
            DataTable t = inv.getArgument(2);
            InspectionIssue issue = new InspectionIssue();
            issue.setResourceId(t.getId());
            issue.setResourceName(t.getTableName());
            return issue;
        });

        List<InspectionIssue> issues = handler.check(101L, rule);

        assertEquals(2, issues.size());
        assertEquals(1L, issues.get(0).getResourceId());
        assertEquals(2L, issues.get(1).getResourceId());
        verify(support, times(2)).insertIssue(any());
    }
}
