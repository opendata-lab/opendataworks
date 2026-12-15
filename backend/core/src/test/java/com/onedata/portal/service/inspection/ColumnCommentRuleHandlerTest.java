package com.onedata.portal.service.inspection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.onedata.portal.entity.DataField;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.InspectionRule;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataTableMapper;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ColumnCommentRuleHandlerTest {

    @Mock private InspectionSupport support;
    @Mock private DataTableMapper dataTableMapper;
    @Mock private DataFieldMapper dataFieldMapper;
    @InjectMocks private ColumnCommentRuleHandler handler;

    private static DataTable table(Long id, String name) {
        DataTable t = new DataTable();
        t.setId(id);
        t.setClusterId(1L);
        t.setDbName("dw");
        t.setTableName(name);
        t.setStatus("active");
        return t;
    }

    private static DataField field(Long tableId, String name, String comment) {
        DataField f = new DataField();
        f.setTableId(tableId);
        f.setFieldName(name);
        f.setFieldComment(comment);
        return f;
    }

    @Test
    void flagsTablesWithMissingColumnCommentsAndSkipsFullyDocumentedTables() {
        InspectionRule rule = new InspectionRule();
        rule.setRuleType("column_comment");
        rule.setSeverity("low");

        DataTable hitTable = table(1L, "dwd_orders");
        DataTable missTable = table(2L, "dim_users");

        when(support.parseRuleConfig(any())).thenReturn(new HashMap<>());
        when(dataTableMapper.selectList(any())).thenReturn(Arrays.asList(hitTable, missTable));
        when(dataFieldMapper.selectList(any())).thenReturn(Arrays.asList(
                field(1L, "order_id", "订单ID"),
                field(1L, "amount", ""),
                field(1L, "ext_json", null),
                field(2L, "user_id", "用户ID"),
                field(2L, "user_name", "用户名称")));
        when(support.createIssue(any(), any(), any())).thenAnswer(inv -> {
            DataTable t = inv.getArgument(2);
            InspectionIssue issue = new InspectionIssue();
            issue.setResourceId(t.getId());
            issue.setResourceName(t.getTableName());
            return issue;
        });

        List<InspectionIssue> issues = handler.check(104L, rule);

        assertEquals(1, issues.size());
        assertEquals(1L, issues.get(0).getResourceId());
        assertTrue(issues.get(0).getCurrentValue().contains("amount"));
        assertTrue(issues.get(0).getCurrentValue().contains("ext_json"));
        verify(support, times(1)).insertIssue(any());
    }
}
