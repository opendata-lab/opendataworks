package com.onedata.portal.service.inspection;

import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.InspectionRule;
import com.onedata.portal.service.audit.DorisAuditAccessSyncService;
import com.onedata.portal.service.audit.DorisAuditQueryRecord;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 检查 Doris 审计日志中的慢查询与大扫描查询。
 * 默认阈值：耗时超过 30 秒，或扫描超过 1 亿行，或扫描超过 50 GB。
 */
@Component
@RequiredArgsConstructor
public class SlowLargeQueryRuleHandler implements InspectionRuleHandler {

    private static final long BYTES_PER_GB = 1024L * 1024L * 1024L;

    private final InspectionSupport support;
    private final DorisAuditAccessSyncService dorisAuditAccessSyncService;

    @Override
    public String ruleType() {
        return "slow_large_query";
    }

    @Override
    public List<InspectionIssue> check(Long recordId, InspectionRule rule) {
        List<InspectionIssue> issues = new ArrayList<>();
        Map<String, Object> config = support.parseRuleConfig(rule.getRuleConfig());

        long maxDurationSeconds = ((Number) config.getOrDefault("maxDurationSeconds", 30L)).longValue();
        long maxDurationMs = Math.max(1L, maxDurationSeconds) * 1000L;
        long maxScanRows = ((Number) config.getOrDefault("maxScanRows", 100_000_000L)).longValue();
        double maxScanGb = ((Number) config.getOrDefault("maxScanGb", 50.0)).doubleValue();
        long maxScanBytes = Math.max(1L, Math.round(maxScanGb * BYTES_PER_GB));
        int lookbackHours = ((Number) config.getOrDefault("lookbackHours", 24)).intValue();
        int maxIssuesPerCluster = ((Number) config.getOrDefault("maxIssuesPerCluster", 50)).intValue();

        Set<Long> targetClusterIds = resolveTargetClusters(config);
        if (targetClusterIds.isEmpty()) {
            return issues;
        }
        Set<String> allowedDbs = extractScopedDbNames(config);
        String expectedValue = String.format("耗时 <= %ds，扫描行数 <= %,d，扫描数据量 <= %s GB",
                maxDurationSeconds, maxScanRows,
                maxScanGb == Math.rint(maxScanGb) ? String.valueOf((long) maxScanGb) : String.format("%.2f", maxScanGb));

        for (Long clusterId : targetClusterIds) {
            List<DorisAuditQueryRecord> records = dorisAuditAccessSyncService.querySlowOrLargeQueries(
                    clusterId, lookbackHours, maxDurationMs, maxScanRows, maxScanBytes, maxIssuesPerCluster);
            if (records == null || records.isEmpty()) {
                continue;
            }
            for (DorisAuditQueryRecord record : records) {
                if (record == null || (!allowedDbs.isEmpty() && (!StringUtils.hasText(record.getDatabaseName())
                        || !allowedDbs.contains(record.getDatabaseName().trim().toLowerCase(Locale.ROOT))))) {
                    continue;
                }
                boolean slow = record.getQueryTimeMs() != null && record.getQueryTimeMs() > maxDurationMs;
                boolean largeRows = record.getScanRows() != null && record.getScanRows() > maxScanRows;
                boolean largeBytes = record.getScanBytes() != null && record.getScanBytes() > maxScanBytes;
                if (!slow && !largeRows && !largeBytes) {
                    continue;
                }

                InspectionIssue issue = new InspectionIssue();
                issue.setRecordId(recordId);
                issue.setClusterId(record.getClusterId() != null ? record.getClusterId() : clusterId);
                issue.setDbName(record.getDatabaseName());
                issue.setIssueType(rule.getRuleType());
                issue.setSeverity(StringUtils.hasText(rule.getSeverity()) ? rule.getSeverity() : "high");
                issue.setResourceType("query");
                issue.setResourceName(truncate(record.getQueryId(), 200));
                issue.setExecutionUser(auditLogin(record.getUserName()));
                issue.setStatus("open");
                issue.setIssueDescription(buildDescription(record, slow, largeRows, largeBytes));
                issue.setCurrentValue(truncate(buildCurrentValue(record), 500));
                issue.setExpectedValue(expectedValue);
                issue.setSuggestion("建议检查查询是否缺少分区/分桶裁剪条件、避免无过滤全表 SELECT *，必要时优化表模型或添加物化视图/索引");

                support.insertIssue(issue);
                issues.add(issue);
            }
        }
        return issues;
    }

    @SuppressWarnings("unchecked")
    private Set<Long> resolveTargetClusters(Map<String, Object> config) {
        Set<Long> dorisClusterIds = support.resolveDorisClusterIds();
        if (dorisClusterIds.isEmpty() || !(config.get("scope") instanceof Map)) {
            return dorisClusterIds;
        }
        Map<String, Object> scope = (Map<String, Object>) config.get("scope");
        Object rawIds = scope.get("clusterIds") != null ? scope.get("clusterIds") : scope.get("clusterId");
        Collection<?> items = rawIds instanceof Collection ? (Collection<?>) rawIds
                : (rawIds != null ? Collections.singletonList(rawIds) : Collections.emptyList());
        Set<Long> scoped = items.stream()
                .map(this::parseLong)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        return scoped.isEmpty() ? dorisClusterIds
                : dorisClusterIds.stream().filter(scoped::contains).collect(Collectors.toSet());
    }

    @SuppressWarnings("unchecked")
    private Set<String> extractScopedDbNames(Map<String, Object> config) {
        if (!(config.get("scope") instanceof Map)) {
            return Collections.emptySet();
        }
        Map<String, Object> scope = (Map<String, Object>) config.get("scope");
        Object raw = scope.get("dbNames") != null ? scope.get("dbNames")
                : (scope.get("dbName") != null ? scope.get("dbName") : scope.get("schemas"));
        Collection<?> items = raw instanceof Collection ? (Collection<?>) raw
                : (raw != null ? Collections.singletonList(raw) : Collections.emptyList());
        return items.stream()
                .filter(item -> item != null && StringUtils.hasText(String.valueOf(item)))
                .map(item -> String.valueOf(item).trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
    }

    private Long parseLong(Object value) {
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof String && StringUtils.hasText((String) value)) {
            try {
                return Long.parseLong(((String) value).trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String auditLogin(String value) {
        if (!StringUtils.hasText(value)) return null;
        String login = value.trim();
        if (login.matches("'[^']+'@'[^']+'")) login = login.substring(1, login.indexOf("'@'"));
        if (login.startsWith("default_cluster:")) login = login.substring("default_cluster:".length());
        return login.length() <= 255 ? login : null;
    }

    private String buildDescription(DorisAuditQueryRecord record, boolean slow, boolean largeRows, boolean largeBytes) {
        List<String> reasons = new ArrayList<>();
        if (slow) {
            reasons.add("慢查询");
        }
        if (largeRows || largeBytes) {
            reasons.add("大扫描查询");
        }
        StringBuilder sb = new StringBuilder("检测到").append(String.join("/", reasons));
        if (StringUtils.hasText(record.getUserName())) {
            sb.append(" (用户: ").append(record.getUserName().trim()).append(")");
        }
        if (StringUtils.hasText(record.getStatement())) {
            sb.append(" SQL: ").append(truncate(record.getStatement().replaceAll("\\s+", " ").trim(), 180));
        }
        return sb.toString();
    }

    private String buildCurrentValue(DorisAuditQueryRecord record) {
        List<String> parts = new ArrayList<>();
        if (record.getQueryTimeMs() != null) {
            parts.add(String.format("耗时 %.2fs", record.getQueryTimeMs() / 1000.0));
        }
        if (record.getScanRows() != null) {
            parts.add(String.format("扫描 %,d 行", record.getScanRows()));
        }
        if (record.getScanBytes() != null) {
            parts.add(String.format("扫描 %s", support.formatBytes(record.getScanBytes())));
        }
        return String.join(", ", parts);
    }

    private String truncate(String value, int maxLen) {
        return (value == null || value.length() <= maxLen) ? value : value.substring(0, maxLen - 3) + "...";
    }
}
