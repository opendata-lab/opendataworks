package com.onedata.portal.service.inspection;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.InspectionRule;
import com.onedata.portal.mapper.DataTableMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 检查无分区大表：超过阈值大小（默认 50 GB）且未配置分区的 Doris 表。
 */
@Component
@RequiredArgsConstructor
public class UnpartitionedLargeTableRuleHandler implements InspectionRuleHandler {

    private static final long BYTES_PER_GB = 1024L * 1024L * 1024L;
    private static final Pattern PARTITION_BY_PATTERN = Pattern.compile("(?is)\\bPARTITION\\s+BY\\b");

    private final InspectionSupport support;
    private final DataTableMapper dataTableMapper;

    @Override
    public String ruleType() {
        return "unpartitioned_large_table";
    }

    @Override
    public List<InspectionIssue> check(Long recordId, InspectionRule rule) {
        List<InspectionIssue> issues = new ArrayList<>();
        Map<String, Object> config = support.parseRuleConfig(rule.getRuleConfig());
        double maxSizeGb = ((Number) config.getOrDefault("maxSizeGb", 50)).doubleValue();
        long maxSizeBytes = Math.max(1L, Math.round(maxSizeGb * BYTES_PER_GB));

        Set<Long> dorisClusterIds = support.resolveDorisClusterIds();
        if (dorisClusterIds.isEmpty()) {
            return issues;
        }

        LambdaQueryWrapper<DataTable> tableWrapper = new LambdaQueryWrapper<DataTable>()
                .eq(DataTable::getStatus, "active")
                .isNotNull(DataTable::getClusterId)
                .in(DataTable::getClusterId, dorisClusterIds)
                .isNotNull(DataTable::getStorageSize)
                .gt(DataTable::getStorageSize, maxSizeBytes);
        support.applyTableScope(tableWrapper, config);
        List<DataTable> tables = dataTableMapper.selectList(tableWrapper);

        for (DataTable table : tables) {
            if (table == null || support.isViewTable(table)) {
                continue;
            }
            Long storageSize = table.getStorageSize();
            if (storageSize == null || storageSize <= maxSizeBytes || isPartitioned(table)) {
                continue;
            }

            InspectionIssue issue = support.createIssue(recordId, rule, table);
            issue.setIssueDescription("无分区大表超过大小阈值，可能影响查询分区裁剪与历史数据清理");
            issue.setCurrentValue(String.format("%s (未分区)", support.formatBytes(storageSize)));
            issue.setExpectedValue(String.format("<= %s GB 或配置分区策略", formatGb(maxSizeGb)));
            issue.setSuggestion("建议按日期/时间列或业务高过滤列重建为 RANGE/AUTO 分区表，并配合动态分区管理历史数据");
            support.insertIssue(issue);
            issues.add(issue);
        }

        return issues;
    }

    private boolean isPartitioned(DataTable table) {
        if (StringUtils.hasText(table.getPartitionColumn())) {
            return true;
        }
        String ddl = table.getDorisDdl();
        return StringUtils.hasText(ddl) && PARTITION_BY_PATTERN.matcher(ddl).find();
    }

    private String formatGb(double value) {
        if (value == Math.rint(value)) {
            return String.valueOf((long) value);
        }
        return String.format("%.2f", value);
    }
}
