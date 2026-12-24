package com.onedata.portal.service.quality;

import com.fasterxml.jackson.databind.JsonNode;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.service.DataQueryService;
import com.onedata.portal.service.TableVisibility;

import java.util.List;
import java.util.stream.Collectors;

public final class StrongRuleSql {
    public static final String MARKER = "/* odw_quality_check */";
    /**
     * Dolphin 3.2.2 的 Doris 数据源执行前用 Druid（DbType.other）去注释，会把块注释截坏（残留半截注释），
     * MySQL 数据源则整段删掉注释。所以下发给 Dolphin 的检查 SQL 用字面量列做标记，平台自己的 JDBC 查询仍用注释。
     */
    public static final String NODE_MARKER = "'odw_quality_check' AS odw_check";

    private StrongRuleSql() {}

    public record Rule(Long id, String type, JsonNode params) {
        public String label() {
            if (QualityTemplates.isTemplate(type)) return QualityTemplates.label(type, params);
            return switch (type) {
                case "ROW_COUNT" -> "行数下限（" + ("TABLE".equals(params.path("scope").asText())
                        ? "整表" : "业务日期分区") + "） ≥ " + params.path("minRows").asText();
                case "CUSTOM_SQL" -> "自定义 SQL " + params.path("op").asText() + " " + params.path("expected").asText();
                default -> "数据新鲜度 ≥ 业务日期";
            };
        }

        boolean needsDate() {
            return QualityMeasurement.needsDate(type, "STRONG", params);
        }
    }

    /**
     * 检查节点的 SQL：每条规则一列，不通过时让语句报错，Dolphin 把节点判失败。
     * Doris 把每条规则的取值放进 FROM 的子查询再比较：Doris 2.0 默认的优化器不支持 SELECT 列表里的子查询
     * （2026-12-24 在 2.0.15 实测「Subquery is not supported in the select list」），2.1 两种写法都行。
     * 取值子查询外面再包一层 MAX，保证恰好一行：没有结果时取到 NULL，照样判不通过。
     */
    static String guard(DataTable table, List<Rule> rules, boolean doris) {
        if (doris) {
            String columns = rules.stream().map(rule -> "non_nullable(IF(" + condition(rule, "q" + rule.id() + ".v")
                    + ", 1, NULL)) AS r" + rule.id()).collect(Collectors.joining(", "));
            String sources = rules.stream().map(rule -> "(SELECT MAX(x.v) AS v FROM (" + value(table, rule) + ") x) q" + rule.id())
                    .collect(Collectors.joining(", "));
            return "SELECT " + NODE_MARKER + ", " + columns + " FROM " + sources;
        }
        return rules.stream().map(rule -> "(SELECT 1 FROM (SELECT 1 UNION ALL SELECT 1) q WHERE NOT COALESCE(("
                        + condition(rule, "(" + value(table, rule) + "\n)") + "), FALSE)) AS r" + rule.id())
                .collect(Collectors.joining(", ", "SELECT " + NODE_MARKER + ", ", ""));
    }

    /** 规则的取值 SELECT，唯一一列命名为 v。 */
    static String value(DataTable table, Rule rule) {
        var params = rule.params();
        if (QualityTemplates.isTemplate(rule.type())) return QualityTemplates.valueSql(table, rule.type(), params);
        return switch (rule.type()) {
            case "ROW_COUNT" -> "SELECT COUNT(*) AS v FROM " + quote(table.getDbName()) + "."
                    + quote(TableVisibility.name(table.getDbName(), table.getTableName()))
                    + (rule.needsDate() ? " WHERE " + quote(params.path("partitionColumn").asText()) + " = '${biz_date}'" : "");
            case "CUSTOM_SQL" -> aliasValue(qualify(DataQueryService.normalizeQualitySelect(params.path("sql").asText()), table.getDbName()));
            case "FRESHNESS" -> freshnessValue(table, params);
            default -> throw new IllegalArgumentException("未知规则类型 " + rule.type());
        };
    }

    private static String condition(Rule rule, String value) {
        var params = rule.params();
        if (QualityTemplates.isTemplate(rule.type())) {
            return value + " " + QualityTemplates.op(rule.type()) + " " + QualityTemplates.expected(rule.type(), params).toPlainString();
        }
        return switch (rule.type()) {
            case "ROW_COUNT" -> value + " >= " + params.path("minRows").asText();
            case "CUSTOM_SQL" -> value + " " + params.path("op").asText() + " " + params.path("expected").asText();
            case "FRESHNESS" -> value + " >= CAST(REPLACE('${biz_date}', '-', '') AS DECIMAL(8,0))";
            default -> throw new IllegalArgumentException("未知规则类型 " + rule.type());
        };
    }

    /** 强规则的自定义 SQL 要放进 FROM 子查询，唯一一列改名为 v；只接受返回一列的单个 SELECT。 */
    static String aliasValue(String select) {
        try {
            var statement = (net.sf.jsqlparser.statement.select.Select) net.sf.jsqlparser.parser.CCJSqlParserUtil.parse(select);
            if (statement.getSelectBody() instanceof net.sf.jsqlparser.statement.select.PlainSelect plain
                    && plain.getSelectItems().size() == 1
                    && plain.getSelectItems().get(0) instanceof net.sf.jsqlparser.statement.select.SelectExpressionItem item) {
                item.setAlias(new net.sf.jsqlparser.expression.Alias("v", true));
                return statement.toString();
            }
        } catch (net.sf.jsqlparser.JSQLParserException | ClassCastException e) {
            throw new IllegalArgumentException("仅支持单条只读 SELECT", e);
        }
        throw new IllegalArgumentException("强规则的自定义 SQL 只能是返回一列的单个 SELECT（不支持 UNION、SELECT *）");
    }

    static String freshnessValue(DataTable table, JsonNode params) {
        boolean partition = "partition".equalsIgnoreCase(params.path("mode").asText());
        String column = quote(partition ? table.getPartitionColumn() : params.path("loadedAtField").asText());
        String date = "DATE_FORMAT(" + column + ", '%Y%m%d')";
        if (partition) {
            String format = params.path("partitionFormat").asText().strip()
                    .replace("uuuu", "%Y").replace("yyyy", "%Y").replace("yy", "%y")
                    .replace("MM", "%m").replace("dd", "%d").replace("HH", "%H")
                    .replace("mm", "%i").replace("ss", "%s");
            date = "DATE_FORMAT(STR_TO_DATE(CAST(" + column + " AS CHAR), '" + format.replace("'", "''")
                    + "'), '%Y%m%d')";
        }
        String filter = params.path("filterExpr").asText("").strip();
        return "SELECT MAX(CAST(" + date + " AS DECIMAL(8,0))) AS v FROM " + quote(table.getDbName()) + "."
                + quote(TableVisibility.name(table.getDbName(), table.getTableName()))
                + (partition || filter.isEmpty() ? "" : " WHERE (" + filter + ")");
    }

    /**
     * Dolphin 在数据源的默认库里执行，平台复测在规则表所在库里执行；给没写库名的表补上规则表的库，两边才查同一张表。
     */
    static String qualify(String select, String database) {
        try {
            var statement = (net.sf.jsqlparser.statement.select.Select) net.sf.jsqlparser.parser.CCJSqlParserUtil.parse(select);
            var withNames = new java.util.HashSet<String>();
            if (statement.getWithItemsList() != null) {
                statement.getWithItemsList().forEach(w -> withNames.add(w.getName().replace("`", "").toLowerCase()));
            }
            String schema = quote(database);
            new net.sf.jsqlparser.util.TablesNamesFinder() {
                @Override
                public void visit(net.sf.jsqlparser.schema.Table table) {
                    if (table.getSchemaName() == null && !withNames.contains(table.getName().replace("`", "").toLowerCase())) {
                        table.setSchemaName(schema);
                    }
                    super.visit(table);
                }
            }.getTableList((net.sf.jsqlparser.statement.Statement) statement);
            return statement.toString();
        } catch (net.sf.jsqlparser.JSQLParserException e) {
            throw new IllegalArgumentException("仅支持单条只读 SELECT", e);
        }
    }

    private static String quote(String identifier) {
        if (identifier == null || identifier.isBlank()) throw new IllegalArgumentException("质量检查缺少表或字段");
        return "`" + identifier.replace("`", "``") + "`";
    }
}
