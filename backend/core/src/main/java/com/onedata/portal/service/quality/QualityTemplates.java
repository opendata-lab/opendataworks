package com.onedata.portal.service.quality;

import com.fasterxml.jackson.databind.JsonNode;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.service.TableVisibility;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 规则模板：每个模板生成一条返回一个数值的 SELECT，再和阈值比较。平台立即检查（弱规则、手动检查）和
 * Dolphin 检查节点（强规则）用同一条 SQL；业务日期写成 '${biz_date}'，平台执行前替换，检查节点由 Dolphin 替换。
 * 只支持 Doris / MySQL 表：标识符用反引号，日期函数两边通用。
 */
final class QualityTemplates {

    static final String ROW_COUNT_CHANGE = "ROW_COUNT_CHANGE";
    static final String NULL_RATE = "NULL_RATE";
    static final String UNIQUE = "UNIQUE";
    static final String VALUE_RANGE = "VALUE_RANGE";
    static final Set<String> TYPES = Set.of(ROW_COUNT_CHANGE, NULL_RATE, UNIQUE, VALUE_RANGE);

    private static final String DATE = "'" + QualityMeasurement.BIZ_DATE + "'";

    private QualityTemplates() {}

    static boolean isTemplate(String type) {
        return TYPES.contains(type);
    }

    /** columns 为表的字段名；sourceType 为 Doris / MySQL 之外时拒绝。 */
    static void validate(DataTable table, String type, JsonNode p, Set<String> columns, String sourceType) {
        require("DORIS".equalsIgnoreCase(sourceType) || "MYSQL".equalsIgnoreCase(sourceType),
                "模板规则仅支持 Doris / MySQL 表，其他表请用自定义 SQL");
        if (ROW_COUNT_CHANGE.equals(type)) {
            require(hasPartition(table) && table.getPartitionColumn().equals(p.path("partitionColumn").asText()),
                    "行数波动只支持按业务日期分区的表");
            int days = p.path("compareDays").asInt();
            require(days == 1 || days == 7, "请选择和 1 天前或 7 天前比");
            requirePercent(p.path("maxChangePercent"), "波动上限");
            return;
        }
        String scope = p.path("scope").asText();
        require("TABLE".equals(scope) || "BIZ_DATE_PARTITION".equals(scope), "请选择检查范围");
        if ("BIZ_DATE_PARTITION".equals(scope)) {
            require(hasPartition(table) && table.getPartitionColumn().equals(p.path("partitionColumn").asText()),
                    "业务日期分区必须使用表的分区列");
        }
        switch (type) {
            case NULL_RATE -> {
                requireColumn(p.path("column").asText(), columns);
                requirePercent(p.path("maxNullPercent"), "空值率上限");
            }
            case UNIQUE -> {
                List<String> keys = texts(p.path("columns"));
                require(!keys.isEmpty(), "请选择至少一个字段");
                keys.forEach(c -> requireColumn(c, columns));
            }
            case VALUE_RANGE -> {
                requireColumn(p.path("column").asText(), columns);
                String mode = p.path("mode").asText();
                if ("RANGE".equals(mode)) {
                    boolean hasMin = p.path("min").isNumber(), hasMax = p.path("max").isNumber();
                    require(hasMin || hasMax, "请填写最小值或最大值");
                    require(!(hasMin && hasMax) || p.path("min").decimalValue().compareTo(p.path("max").decimalValue()) <= 0,
                            "最小值不能大于最大值");
                } else {
                    require("ENUM".equals(mode), "请选择取值范围的方式");
                    List<String> values = texts(p.path("values"));
                    require(!values.isEmpty() && values.size() <= 200, "请填写 1–200 个允许的取值");
                    // ${...}、$[...] 会被平台和 Dolphin 当成参数替换掉，不能出现在取值里
                    require(values.stream().noneMatch(v -> v.contains("${") || v.contains("$[")), "取值里不能包含 ${ 或 $[");
                }
                var max = p.path("maxViolations");
                require(max.isMissingNode() || max.isNull() || (max.isIntegralNumber() && max.longValue() >= 0),
                        "允许超出的行数必须为非负整数");
            }
            default -> throw new IllegalArgumentException("未知规则类型");
        }
    }

    static boolean needsDate(String type, JsonNode p) {
        return ROW_COUNT_CHANGE.equals(type) || "BIZ_DATE_PARTITION".equals(p.path("scope").asText());
    }

    /** 返回一个数值的 SELECT（不含标记），唯一一列命名为 v。 */
    static String valueSql(DataTable table, String type, JsonNode p) {
        String from = " FROM " + q(table.getDbName()) + "." + q(TableVisibility.name(table.getDbName(), table.getTableName()));
        if (ROW_COUNT_CHANGE.equals(type)) {
            String column = q(table.getPartitionColumn());
            // 当天和 N 天前都按「两种格式之一」匹配：分区值可能是 yyyy-MM-dd 也可能是 yyyyMMdd，biz_date 两种写法都接受；
            // 日期列两种字符串都能隐式转换，只会命中一次。格式串必须是字面量：Doris 2.0 的旧优化器不接受计算出来的格式串。
            // 用 DOUBLE 算百分比，不先四舍五入：0.001% 也要和 0% 的上限比出不通过
            String today = "STR_TO_DATE(REPLACE(" + DATE + ", '-', ''), '%Y%m%d')";
            String before = "DATE_SUB(" + today + ", INTERVAL " + p.path("compareDays").asInt() + " DAY)";
            return "SELECT CASE WHEN p.n = 0 THEN (CASE WHEN c.n = 0 THEN 0 ELSE 100 END)"
                    + " ELSE ABS(c.n - p.n) * 100.0E0 / p.n END AS v"
                    + " FROM (SELECT COUNT(*) AS n" + from + " WHERE " + onDay(column, today) + ") c,"
                    + " (SELECT COUNT(*) AS n" + from + " WHERE " + onDay(column, before) + ") p";
        }
        List<String> where = new ArrayList<>();
        if ("BIZ_DATE_PARTITION".equals(p.path("scope").asText())) where.add(q(p.path("partitionColumn").asText()) + " = " + DATE);
        return switch (type) {
            case NULL_RATE -> "SELECT COALESCE(SUM(CASE WHEN " + q(p.path("column").asText())
                    + " IS NULL THEN 1 ELSE 0 END) * 100.0E0 / NULLIF(COUNT(*), 0), 0) AS v" + from + filter(where);
            case UNIQUE -> {
                String keys = texts(p.path("columns")).stream().map(QualityTemplates::q).collect(Collectors.joining(", "));
                // 按字段分组数多出来的行：空值也算一组，和 COUNT(DISTINCT) 不同，不会把含空值的行误算成重复
                yield "SELECT COALESCE(SUM(d.n - 1), 0) AS v FROM (SELECT COUNT(*) AS n" + from + filter(where)
                        + " GROUP BY " + keys + " HAVING COUNT(*) > 1) d";
            }
            case VALUE_RANGE -> {
                String column = q(p.path("column").asText());
                if ("RANGE".equals(p.path("mode").asText())) {
                    List<String> outside = new ArrayList<>();
                    if (p.path("min").isNumber()) outside.add(column + " < " + p.path("min").decimalValue().toPlainString());
                    if (p.path("max").isNumber()) outside.add(column + " > " + p.path("max").decimalValue().toPlainString());
                    where.add("(" + String.join(" OR ", outside) + ")");
                } else {
                    where.add(column + " NOT IN (" + texts(p.path("values")).stream()
                            .map(v -> "'" + v.replace("\\", "\\\\").replace("'", "''") + "'").collect(Collectors.joining(", ")) + ")");
                }
                yield "SELECT COUNT(*) AS v" + from + filter(where);
            }
            default -> throw new IllegalArgumentException("未知规则类型 " + type);
        };
    }

    static String op(String type) {
        return "<=";
    }

    static BigDecimal expected(String type, JsonNode p) {
        return switch (type) {
            case ROW_COUNT_CHANGE -> p.path("maxChangePercent").decimalValue();
            case NULL_RATE -> p.path("maxNullPercent").decimalValue();
            case UNIQUE -> BigDecimal.ZERO;
            default -> p.path("maxViolations").isNumber() ? p.path("maxViolations").decimalValue() : BigDecimal.ZERO;
        };
    }

    static String label(String type, JsonNode p) {
        String scope = "BIZ_DATE_PARTITION".equals(p.path("scope").asText()) ? "业务日期分区" : "整表";
        return switch (type) {
            case ROW_COUNT_CHANGE -> "行数波动（与 " + p.path("compareDays").asInt() + " 天前比） ≤ "
                    + p.path("maxChangePercent").asText() + "%";
            case NULL_RATE -> "空值率（" + p.path("column").asText() + "，" + scope + "） ≤ " + p.path("maxNullPercent").asText() + "%";
            case UNIQUE -> "唯一性（" + String.join(", ", texts(p.path("columns"))) + "，" + scope + "）";
            default -> "取值范围（" + p.path("column").asText() + "，" + scope + "）";
        };
    }

    /** 不通过时的说明。 */
    static String failure(String type, BigDecimal actual, BigDecimal expected) {
        return switch (type) {
            case ROW_COUNT_CHANGE -> "行数波动 " + display(type, actual) + "%，超过上限 "
                    + expected.stripTrailingZeros().toPlainString() + "%";
            case NULL_RATE -> "空值率 " + display(type, actual) + "%，超过上限 "
                    + expected.stripTrailingZeros().toPlainString() + "%";
            case UNIQUE -> "有 " + actual.toPlainString() + " 行重复";
            default -> "有 " + actual.toPlainString() + " 行超出取值范围，允许 " + expected.toPlainString() + " 行";
        };
    }

    private static String onDay(String column, String day) {
        return "(" + column + " = DATE_FORMAT(" + day + ", '%Y-%m-%d') OR " + column + " = DATE_FORMAT(" + day + ", '%Y%m%d'))";
    }

    /** 展示用：百分比保留两位，大于 0 但不到 0.01 的显示 <0.01，免得「未通过」却显示 0。 */
    static String display(String type, java.math.BigDecimal actual) {
        if (!ROW_COUNT_CHANGE.equals(type) && !NULL_RATE.equals(type)) return actual.stripTrailingZeros().toPlainString();
        if (actual.signum() > 0 && actual.compareTo(new java.math.BigDecimal("0.01")) < 0) return "<0.01";
        return actual.setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    private static boolean hasPartition(DataTable table) {
        return table.getPartitionColumn() != null && !table.getPartitionColumn().isBlank();
    }

    private static String filter(List<String> where) {
        return where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
    }

    private static List<String> texts(JsonNode array) {
        List<String> out = new ArrayList<>();
        if (array != null && array.isArray()) array.forEach(n -> { if (n.isTextual() && !n.asText().isBlank()) out.add(n.asText()); });
        return out;
    }

    private static void requireColumn(String column, Set<String> columns) {
        require(column != null && !column.isBlank(), "请选择字段");
        require(columns.contains(column), "表里没有字段 " + column);
    }

    private static void requirePercent(JsonNode value, String name) {
        require(value.isNumber() && value.decimalValue().signum() >= 0 && value.decimalValue().compareTo(BigDecimal.valueOf(100)) <= 0,
                name + "必须在 0–100 之间");
    }

    static String q(String identifier) {
        if (identifier == null || identifier.isBlank()) throw new IllegalArgumentException("质量检查缺少表或字段");
        return "`" + identifier.replace("`", "``") + "`";
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
