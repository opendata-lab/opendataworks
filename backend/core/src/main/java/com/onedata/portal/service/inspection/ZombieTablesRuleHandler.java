package com.onedata.portal.service.inspection;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.onedata.portal.dto.TableAccessStats;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.InspectionRule;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.service.DorisTableAccessService;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 检查僵尸表：基于审计访问统计，连续 N 天（默认 60 天，超过 90 天升级高危）无读写的在用表。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ZombieTablesRuleHandler implements InspectionRuleHandler {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final InspectionSupport support;
    private final DataTableMapper dataTableMapper;
    private final DorisTableAccessService dorisTableAccessService;

    @Override
    public String ruleType() {
        return "zombie_tables";
    }

    @Override
    public List<InspectionIssue> check(Long recordId, InspectionRule rule) {
        List<InspectionIssue> issues = new ArrayList<>();
        Map<String, Object> config = support.parseRuleConfig(rule.getRuleConfig());

        int inactiveDays = Math.max(1, ((Number) config.getOrDefault("inactiveDays", 60)).intValue());
        int highSeverityDays = Math.max(
                inactiveDays, ((Number) config.getOrDefault("highSeverityDays", 90)).intValue());

        Set<Long> dorisClusterIds = support.resolveDorisClusterIds();
        if (dorisClusterIds.isEmpty()) {
            return issues;
        }

        LambdaQueryWrapper<DataTable> tableWrapper = new LambdaQueryWrapper<DataTable>()
                .eq(DataTable::getStatus, "active")
                .isNotNull(DataTable::getClusterId)
                .in(DataTable::getClusterId, dorisClusterIds)
                .isNotNull(DataTable::getDbName)
                .isNotNull(DataTable::getTableName);
        support.applyTableScope(tableWrapper, config);
        List<DataTable> tables = dataTableMapper.selectList(tableWrapper);

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime threshold = now.minusDays(inactiveDays);

        for (DataTable table : tables) {
            if (table == null || support.isViewTable(table)) {
                continue;
            }
            TableAccessStats stats;
            try {
                stats = dorisTableAccessService.getTableAccessStats(table, table.getClusterId(), inactiveDays, 1, 1);
            } catch (Exception e) {
                log.warn("Failed to read access stats for table {}: {}", table.getTableName(), e.getMessage());
                continue;
            }
            if (stats == null
                    || !"READY".equalsIgnoreCase(stats.getTableAccessSyncStatus())
                    || !Boolean.TRUE.equals(stats.getTableAccessCoverageComplete())) {
                continue;
            }
            if (stats.getRecentAccessCount() != null && stats.getRecentAccessCount() > 0L) {
                continue;
            }

            LocalDateTime lastAccess = stats.getLastAccessTime();
            LocalDateTime referenceTime;
            if (lastAccess != null) {
                if (!lastAccess.isBefore(threshold)) {
                    continue;
                }
                referenceTime = lastAccess;
            } else {
                LocalDateTime createdAt = table.getDorisCreateTime() != null
                        ? table.getDorisCreateTime()
                        : table.getCreatedAt();
                if (createdAt == null || !createdAt.isBefore(threshold)) {
                    continue;
                }
                referenceTime = createdAt;
            }

            long idleDays = Math.max(inactiveDays, Duration.between(referenceTime, now).toDays());
            InspectionIssue issue = support.createIssue(recordId, rule, table);
            if (idleDays >= highSeverityDays) {
                issue.setSeverity("high");
            }
            issue.setIssueDescription(lastAccess != null
                    ? String.format("僵尸表：已连续 %d 天无审计读写记录", idleDays)
                    : String.format("僵尸表：建表已满 %d 天且审计覆盖期内无任何读写记录", idleDays));
            issue.setCurrentValue(buildCurrentValue(table, lastAccess, referenceTime, idleDays));
            issue.setExpectedValue(String.format("最近 %d 天内存在读写访问", inactiveDays));
            issue.setSuggestion(buildSuggestion(table, idleDays));

            support.insertIssue(issue);
            issues.add(issue);
        }

        return issues;
    }

    private String buildCurrentValue(DataTable table,
            LocalDateTime lastAccess,
            LocalDateTime referenceTime,
            long idleDays) {
        String activity = lastAccess != null
                ? String.format("最后访问: %s (已闲置 %d 天)", lastAccess.format(TIME_FORMATTER), idleDays)
                : String.format("无读写记录 (建表于 %s, 已闲置 %d 天)", referenceTime.format(TIME_FORMATTER), idleDays);
        if (table.getStorageSize() != null && table.getStorageSize() > 0L) {
            return activity + ", 占用存储: " + support.formatBytes(table.getStorageSize());
        }
        return activity;
    }

    private String buildSuggestion(DataTable table, long idleDays) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("该表已连续 %d 天无读写访问，建议与负责人确认是否仍在业务使用中；若不再使用请归档并标记 deprecated 或下线清理", idleDays));
        if (table.getStorageSize() != null && table.getStorageSize() > 0L) {
            sb.append(String.format("（可释放约 %s 存储）", support.formatBytes(table.getStorageSize())));
        }
        return sb.toString();
    }
}
