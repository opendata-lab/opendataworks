package com.onedata.portal.service.quality;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.config.FreshnessCheckProperties;
import com.onedata.portal.dto.TableFreshnessRequest;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.TableFreshnessConfig;
import com.onedata.portal.entity.DataField;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.util.stream.Collectors;
import com.onedata.portal.service.DataQueryService;
import com.onedata.portal.service.DorisConnectionService;
import com.onedata.portal.service.freshness.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class QualityMeasurement {
    static final String BIZ_DATE = "${biz_date}";
    private static final Set<String> OPS = Set.of("=", ">=", "<=", ">", "<");
    private final DorisClusterMapper clusters;
    private final DataFieldMapper fields;
    private final DorisConnectionService connection;
    private final FreshnessCheckService freshness;
    private final TableFreshnessService legacyFreshness;
    private final FreshnessContractResolver resolver;
    private final FreshnessCheckProperties properties;
    private final ObjectMapper json;

    record Outcome(String status, String value, String message, FreshnessCheckResult freshness) {}

    void validate(DataTable table, String type, String strength, JsonNode params) {
        require("WEAK".equals(strength) || "STRONG".equals(strength), "请选择强规则或弱规则");
        require(params != null && params.isObject(), "缺少规则参数");
        if ("STRONG".equals(strength)) {
            var source = clusters.selectById(table.getClusterId());
            require(source != null && ("DORIS".equalsIgnoreCase(source.getSourceType())
                    || "MYSQL".equalsIgnoreCase(source.getSourceType())), "仅 Doris / MySQL 表可配置强规则");
        }
        if (QualityTemplates.isTemplate(type)) {
            var source = clusters.selectById(table.getClusterId());
            Set<String> columns = fields.selectList(new LambdaQueryWrapper<DataField>().eq(DataField::getTableId, table.getId()))
                    .stream().filter(f -> f.getDeleted() == null || f.getDeleted() == 0)
                    .map(DataField::getFieldName).collect(Collectors.toSet());
            QualityTemplates.validate(table, type, params, columns, source == null ? null : source.getSourceType());
            return;
        }
        switch (type == null ? "" : type) {
            case "ROW_COUNT" -> {
                String scope = params.path("scope").asText();
                require("TABLE".equals(scope) || "BIZ_DATE_PARTITION".equals(scope), "请选择检查范围");
                if ("BIZ_DATE_PARTITION".equals(scope)) {
                    require(table.getPartitionColumn() != null && !table.getPartitionColumn().isBlank()
                            && table.getPartitionColumn().equals(params.path("partitionColumn").asText()),
                            "业务日期分区必须使用表的分区列");
                }
                var min = params.path("minRows");
                require(min.isIntegralNumber() && min.canConvertToLong() && min.longValue() >= 0, "行数下限必须为非负整数");
            }
            case "CUSTOM_SQL" -> {
                validateSql(params.path("sql").asText());
                if ("STRONG".equals(strength)) {
                    StrongRuleSql.aliasValue(StrongRuleSql.qualify(
                            DataQueryService.normalizeQualitySelect(params.path("sql").asText()), table.getDbName()));
                }
                require(OPS.contains(params.path("op").asText()) && params.path("expected").isNumber(), "请填写数值比较条件");
            }
            case "FRESHNESS" -> {
                var req = json.convertValue(params, TableFreshnessRequest.class);
                var mode = FreshnessMode.parse(req.getMode()).orElseThrow(() -> new IllegalArgumentException("请选择新鲜度取值方式"));
                require(!"STRONG".equals(strength) || mode == FreshnessMode.COLUMN || mode == FreshnessMode.PARTITION,
                        "强新鲜度规则只支持时间字段或分区");
                legacyFreshness.validate(table, req);
                if (mode == FreshnessMode.CUSTOM_SQL) validateSql(req.getLoadedAtQuery());
                if (mode == FreshnessMode.PARTITION) DateTimeFormatter.ofPattern(req.getPartitionFormat());
                require("STRONG".equals(strength) || contract(params).isCheckable(), "请填写时效阈值");
            }
            default -> throw new IllegalArgumentException("未知规则类型");
        }
    }

    Outcome measure(DataTable table, String type, String strength, JsonNode params, String bizDate) throws Exception {
        // 强新鲜度手动检查和检查节点用同一个取值（分区列最大值），不按分区名判断，免得预建的空分区被当成已到达
        if ("FRESHNESS".equals(type) && "STRONG".equals(strength)) {
            return measureNode(table, new StrongRuleSql.Rule(null, type, params), bizDate);
        }
        if ("FRESHNESS".equals(type)) {
            var contract = contract(params);
            boolean strong = "STRONG".equals(strength);
            require(contract.getMode() != null && (strong || contract.isCheckable()), "缺少新鲜度取值方式或时效阈值");
            if (contract.getMode() == FreshnessMode.CUSTOM_SQL) validateSql(contract.getLoadedAtQuery());
            var result = freshness.evaluate(table, contract, strong ? parseDate(bizDate) : null);
            String status = switch (result.getStatus()) {
                case FreshnessCheckResult.STATUS_PASS -> "PASS";
                case FreshnessCheckResult.STATUS_RUNTIME_ERROR -> "ERROR";
                default -> "FAIL";
            };
            Object value = strong ? result.getMaxLoadedAt() : result.getAgeSeconds();
            String message = result.getErrorMessage();
            if ("FAIL".equals(status)) {
                message = result.getMaxLoadedAt() == null ? "未发现已加载的数据"
                        : strong ? "最新数据未到达业务日期 " + bizDate
                        : "数据新鲜度超过阈值，数据年龄 " + result.getAgeSeconds() + " 秒";
            }
            return new Outcome(status, value == null ? null : value.toString(), message, result);
        }

        if (QualityTemplates.isTemplate(type)) {
            String sql = QualityTemplates.valueSql(table, type, params).replace(BIZ_DATE, bizDate == null ? "" : bizDate);
            BigDecimal actual = new BigDecimal(connection.qualityNumber(table, sql, null, null, properties.getQueryTimeoutSeconds()).toString());
            BigDecimal expected = QualityTemplates.expected(type, params);
            boolean passed = actual.compareTo(expected) <= 0;
            return new Outcome(passed ? "PASS" : "FAIL", actual.stripTrailingZeros().toPlainString(),
                    passed ? null : QualityTemplates.failure(type, actual, expected), null);
        }
        boolean rows = "ROW_COUNT".equals(type);
        String partition = rows && "BIZ_DATE_PARTITION".equals(params.path("scope").asText())
                ? params.path("partitionColumn").asText() : null;
        String sql = rows ? null : params.path("sql").asText();
        if (sql != null) {
            validateSql(sql);
            sql = sql.replace(BIZ_DATE, bizDate == null ? "" : bizDate);
        }
        Number number = connection.qualityNumber(table, sql, partition, bizDate, properties.getQueryTimeoutSeconds());
        BigDecimal actual = new BigDecimal(number.toString());
        BigDecimal expected = params.path(rows ? "minRows" : "expected").decimalValue();
        String op = rows ? ">=" : params.path("op").asText();
        int comparison = actual.compareTo(expected);
        boolean passed = switch (op) {
            case "=" -> comparison == 0;
            case ">=" -> comparison >= 0;
            case "<=" -> comparison <= 0;
            case ">" -> comparison > 0;
            case "<" -> comparison < 0;
            default -> throw new IllegalArgumentException("未知比较符");
        };
        return new Outcome(passed ? "PASS" : "FAIL", actual.toString(),
                passed ? null : "期望 " + op + " " + expected + "，实际 " + actual, null);
    }

    Outcome measureNode(DataTable table, StrongRuleSql.Rule rule, String date) throws Exception {
        if (!"FRESHNESS".equals(rule.type())) {
            return measure(table, rule.type(), "STRONG", rule.params(), date);
        }
        var expected = parseDate(date);
        String sql = "SELECT " + StrongRuleSql.MARKER + " COALESCE(f.v, 0) FROM ("
                + StrongRuleSql.freshnessValue(table, rule.params()) + ") f";
        int value = connection.qualityNumber(table, sql, null, null, properties.getQueryTimeoutSeconds()).intValue();
        if (value == 0) return new Outcome("FAIL", null, "未发现已加载的数据", null);
        var actual = parseDate(Integer.toString(value));
        boolean pass = !actual.isBefore(expected);
        return new Outcome(pass ? "PASS" : "FAIL", actual.toString(),
                pass ? null : "最新数据未到达业务日期 " + date, null);
    }

    static boolean needsDate(String type, String strength, JsonNode params) {
        if (QualityTemplates.isTemplate(type)) return QualityTemplates.needsDate(type, params);
        return switch (type) {
            case "ROW_COUNT" -> "BIZ_DATE_PARTITION".equals(params.path("scope").asText());
            case "CUSTOM_SQL" -> params.path("sql").asText().contains(BIZ_DATE);
            case "FRESHNESS" -> "STRONG".equals(strength);
            default -> false;
        };
    }

    static boolean hasFreshnessThreshold(JsonNode params) {
        return hasThreshold(params, "warnAfter") || hasThreshold(params, "errorAfter");
    }

    private static boolean hasThreshold(JsonNode params, String name) {
        return params.path(name + "Count").asInt() > 0
                && FreshnessPeriod.parse(params.path(name + "Period").asText(null)).isPresent();
    }

    static LocalDate parseDate(String date) {
        require(date != null && date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}|[0-9]{8}"), "请提供有效的业务日期 biz_date");
        try {
            return LocalDate.parse(date, date.length() == 8 ? DateTimeFormatter.BASIC_ISO_DATE : DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (java.time.DateTimeException e) {
            throw new IllegalArgumentException("请提供有效的业务日期 biz_date", e);
        }
    }

    private FreshnessContract contract(JsonNode params) {
        return resolver.fromConfig(json.convertValue(params, TableFreshnessConfig.class));
    }

    private static void validateSql(String sql) {
        require(sql != null && !sql.isBlank(), "请填写自定义 SQL");
        // 业务日期按字符串替换进 SQL，必须写成带引号的 '${biz_date}'；裸写 dt = 2026-12-22 会被当成减法
        require(sql.replace("'" + BIZ_DATE + "'", "").indexOf(BIZ_DATE) < 0, "业务日期请写成带引号的 '${biz_date}'");
        DataQueryService.normalizeQualitySelect(sql);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
