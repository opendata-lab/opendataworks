package com.onedata.portal.service.inspection;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.InspectionRule;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.service.DorisConnectionService;
import com.onedata.portal.util.DorisCreateTableUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 检查日志、明细类表是否配置动态分区或自动分区保留期（过期策略）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MissingRetentionPolicyRuleHandler implements InspectionRuleHandler {

    private static final List<String> DEFAULT_MODELS = Arrays.asList("DUPLICATE");
    private static final List<String> DEFAULT_LAYERS = Arrays.asList("ODS", "DWD");
    private static final List<String> DEFAULT_KEYWORDS = Arrays.asList("log", "event", "detail", "trace", "audit");

    private final InspectionSupport support;
    private final DataTableMapper dataTableMapper;
    private final DorisConnectionService dorisConnectionService;

    @Override
    public String ruleType() {
        return "missing_retention_policy";
    }

    @Override
    public List<InspectionIssue> check(Long recordId, InspectionRule rule) {
        List<InspectionIssue> issues = new ArrayList<>();
        Map<String, Object> config = support.parseRuleConfig(rule.getRuleConfig());
        Set<String> targetModels = normalizeSet(config.get("targetTableModels"), DEFAULT_MODELS, true);
        Set<String> targetLayers = normalizeSet(config.get("targetLayers"), DEFAULT_LAYERS, true);
        Set<String> nameKeywords = normalizeSet(config.get("nameKeywords"), DEFAULT_KEYWORDS, false);

        Set<Long> dorisClusterIds = support.resolveDorisClusterIds();
        if (dorisClusterIds.isEmpty()) {
            return issues;
        }

        LambdaQueryWrapper<DataTable> wrapper = new LambdaQueryWrapper<DataTable>()
                .eq(DataTable::getStatus, "active")
                .isNotNull(DataTable::getClusterId)
                .in(DataTable::getClusterId, dorisClusterIds);
        support.applyTableScope(wrapper, config);

        for (DataTable table : dataTableMapper.selectList(wrapper)) {
            if (table == null || support.isHidden(table) || support.isViewTable(table)
                    || !isTargetLogOrDetailTable(table, targetModels, targetLayers, nameKeywords)) {
                continue;
            }
            String createSql = resolveCreateTableSql(table);
            if (!StringUtils.hasText(createSql)) {
                continue;
            }
            Map<String, String> props = DorisCreateTableUtils.extractProperties(createSql);
            if (hasRetentionPolicy(props)) {
                continue;
            }

            boolean dynamicEnabled = "true".equalsIgnoreCase(props.get("dynamic_partition.enable"));
            InspectionIssue issue = support.createIssue(recordId, rule, table);
            issue.setIssueDescription(dynamicEnabled
                    ? "日志/明细类表已开启自动或动态分区但未设置有限保留期（dynamic_partition.start）"
                    : "日志/明细类表未设置动态分区或自动分区保留期，长期写入可能导致存储无限膨胀");
            issue.setCurrentValue(dynamicEnabled
                    ? "dynamic_partition.enable=true, 未设置有限 dynamic_partition.start"
                    : "未配置动态分区/自动分区保留期");
            issue.setExpectedValue("设置 dynamic_partition.enable=true 及有限的 dynamic_partition.start（如 -90）或保留策略");
            issue.setSuggestion(buildSuggestion(table));
            support.insertIssue(issue);
            issues.add(issue);
        }

        return issues;
    }

    private boolean isTargetLogOrDetailTable(
            DataTable table, Set<String> targetModels, Set<String> targetLayers, Set<String> nameKeywords) {
        if (StringUtils.hasText(table.getTableModel())
                && targetModels.contains(table.getTableModel().trim().toUpperCase(Locale.ROOT))) {
            return true;
        }
        if (!StringUtils.hasText(table.getTableModel()) && targetModels.contains("DUPLICATE")
                && StringUtils.hasText(table.getDorisDdl())
                && table.getDorisDdl().toUpperCase(Locale.ROOT).contains("DUPLICATE KEY")) {
            return true;
        }
        if (StringUtils.hasText(table.getLayer())
                && targetLayers.contains(table.getLayer().trim().toUpperCase(Locale.ROOT))) {
            return true;
        }
        String actualName = support.resolveActualTableName(table.getTableName());
        if (StringUtils.hasText(actualName)) {
            for (String token : actualName.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
                if (nameKeywords.contains(token)
                        || (token.endsWith("s") && nameKeywords.contains(token.substring(0, token.length() - 1)))) {
                    return true;
                }
            }
        }
        return false;
    }

    private String resolveCreateTableSql(DataTable table) {
        if (StringUtils.hasText(table.getDorisDdl())) {
            return table.getDorisDdl();
        }
        String actualName = support.resolveActualTableName(table.getTableName());
        if (dorisConnectionService == null || table.getClusterId() == null
                || !StringUtils.hasText(table.getDbName()) || !StringUtils.hasText(actualName)) {
            return null;
        }
        try {
            Map<String, Object> info = dorisConnectionService.getTableCreateInfoAsSystem(
                    table.getClusterId(), table.getDbName(), actualName);
            Object ddl = info == null ? null : info.get("createTableSql");
            return ddl == null ? null : String.valueOf(ddl);
        } catch (Exception e) {
            log.warn("Failed to load CREATE TABLE DDL for {}.{}: {}", table.getDbName(), actualName, e.getMessage());
            return null;
        }
    }

    private boolean hasRetentionPolicy(Map<String, String> props) {
        if (props == null || props.isEmpty()) {
            return false;
        }
        Integer start = parseInt(props.get("dynamic_partition.start"));
        // Doris 默认 -2147483648 表示不清理历史分区
        if ("true".equalsIgnoreCase(props.get("dynamic_partition.enable"))
                && start != null && start <= 0 && start > Integer.MIN_VALUE) {
            return true;
        }
        Integer retentionCount = parseInt(props.get("partition.retention_count"));
        return (retentionCount != null && retentionCount > 0) || StringUtils.hasText(props.get("storage_policy"));
    }

    private Integer parseInt(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String buildSuggestion(DataTable table) {
        String actualName = support.resolveActualTableName(table.getTableName());
        if (StringUtils.hasText(table.getDbName()) && StringUtils.hasText(actualName)) {
            return String.format(
                    "建议为表配置动态分区过期策略，例如: ALTER TABLE `%s`.`%s` SET "
                            + "(\"dynamic_partition.enable\" = \"true\", \"dynamic_partition.time_unit\" = \"DAY\", "
                            + "\"dynamic_partition.start\" = \"-90\", \"dynamic_partition.end\" = \"3\")",
                    table.getDbName(), actualName);
        }
        return "建议为表配置动态分区保留期（dynamic_partition.enable=true 与有限的 dynamic_partition.start）或冷热分层存储策略";
    }

    private Set<String> normalizeSet(Object raw, List<String> defaults, boolean upper) {
        Collection<?> source = (raw instanceof Collection) ? (Collection<?>) raw : defaults;
        return source.stream()
                .filter(item -> item != null && StringUtils.hasText(String.valueOf(item)))
                .map(item -> {
                    String text = String.valueOf(item).trim();
                    return upper ? text.toUpperCase(Locale.ROOT) : text.toLowerCase(Locale.ROOT);
                })
                .collect(Collectors.toSet());
    }
}
