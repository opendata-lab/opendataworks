package com.onedata.portal.service.inspection;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.onedata.portal.entity.DataField;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.InspectionRule;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataTableMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 检查列注释缺失（独立于只查表注释的 {@link TableCommentRuleHandler}）。
 */
@Component
@RequiredArgsConstructor
public class ColumnCommentRuleHandler implements InspectionRuleHandler {

    private static final int TABLE_ID_CHUNK_SIZE = 500;
    private static final int SAMPLE_COLUMN_LIMIT = 5;

    private final InspectionSupport support;
    private final DataTableMapper dataTableMapper;
    private final DataFieldMapper dataFieldMapper;

    @Override
    public String ruleType() {
        return "column_comment";
    }

    @Override
    public List<InspectionIssue> check(Long recordId, InspectionRule rule) {
        List<InspectionIssue> issues = new ArrayList<>();
        Map<String, Object> config = support.parseRuleConfig(rule.getRuleConfig());

        int minMissingCount = Math.max(1, ((Number) config.getOrDefault("minMissingCount", 1)).intValue());
        double maxMissingRatio = ((Number) config.getOrDefault("maxMissingRatio", 0.0)).doubleValue();

        LambdaQueryWrapper<DataTable> tableWrapper = new LambdaQueryWrapper<DataTable>()
                .eq(DataTable::getStatus, "active");
        support.applyTableScope(tableWrapper, config);
        List<DataTable> tables = dataTableMapper.selectList(tableWrapper);
        if (tables == null || tables.isEmpty()) {
            return issues;
        }

        Map<Long, List<DataField>> fieldsByTableId = loadFieldsByTableIds(tables);
        for (DataTable table : tables) {
            if (table == null || table.getId() == null) {
                continue;
            }
            List<DataField> fields = fieldsByTableId.get(table.getId());
            if (fields == null || fields.isEmpty()) {
                continue;
            }

            List<String> missingColumns = new ArrayList<>();
            for (DataField field : fields) {
                if (field != null && !StringUtils.hasText(field.getFieldComment())) {
                    missingColumns.add(StringUtils.hasText(field.getFieldName()) ? field.getFieldName().trim() : "unknown");
                }
            }

            int totalCount = fields.size();
            int missingCount = missingColumns.size();
            double missingRatio = (double) missingCount / totalCount;
            if (missingCount < minMissingCount || missingRatio <= maxMissingRatio) {
                continue;
            }

            String sampleColumns = formatSampleColumns(missingColumns);
            InspectionIssue issue = support.createIssue(recordId, rule, table);
            issue.setIssueDescription(String.format("表存在 %d/%d 列缺少注释说明", missingCount, totalCount));
            issue.setCurrentValue(String.format("缺失 %d/%d 列 (%.1f%%): %s",
                    missingCount, totalCount, missingRatio * 100.0, sampleColumns));
            issue.setExpectedValue(maxMissingRatio <= 0.0
                    ? "所有列均有注释"
                    : String.format("缺失列比例 <= %.0f%%", maxMissingRatio * 100.0));
            issue.setSuggestion("请为缺失注释的列补充业务含义说明（示例列: " + sampleColumns + "）");
            support.insertIssue(issue);
            issues.add(issue);
        }

        return issues;
    }

    private Map<Long, List<DataField>> loadFieldsByTableIds(List<DataTable> tables) {
        List<Long> tableIds = tables.stream()
                .filter(t -> t != null && t.getId() != null)
                .map(DataTable::getId)
                .distinct()
                .collect(Collectors.toList());
        Map<Long, List<DataField>> grouped = new HashMap<>();
        for (int from = 0; from < tableIds.size(); from += TABLE_ID_CHUNK_SIZE) {
            List<Long> chunk = tableIds.subList(from, Math.min(from + TABLE_ID_CHUNK_SIZE, tableIds.size()));
            List<DataField> fields = dataFieldMapper.selectList(
                    new LambdaQueryWrapper<DataField>().in(DataField::getTableId, chunk));
            if (fields == null) {
                continue;
            }
            for (DataField field : fields) {
                if (field != null && field.getTableId() != null) {
                    grouped.computeIfAbsent(field.getTableId(), ignored -> new ArrayList<>()).add(field);
                }
            }
        }
        return grouped;
    }

    private String formatSampleColumns(List<String> missingColumns) {
        if (missingColumns.size() <= SAMPLE_COLUMN_LIMIT) {
            return String.join(", ", missingColumns);
        }
        return String.join(", ", missingColumns.subList(0, SAMPLE_COLUMN_LIMIT))
                + " 等 " + missingColumns.size() + " 列";
    }
}
