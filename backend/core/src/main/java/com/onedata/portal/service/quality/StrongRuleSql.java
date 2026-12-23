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

    static String guard(DataTable table, List<Rule> rules, boolean doris) {
        return rules.stream().map(rule -> {
            String condition = condition(table, rule);
            String expression = doris ? "non_nullable(IF(" + condition + ", 1, NULL))"
                    : "(SELECT 1 FROM (SELECT 1 UNION ALL SELECT 1) q WHERE NOT COALESCE((" + condition + "), FALSE))";
            return expression + " AS r" + rule.id();
        }).collect(Collectors.joining(", ", "SELECT " + NODE_MARKER + ", ", ""));
    }

    private static String condition(DataTable table, Rule rule) {
        var params = rule.params();
        String from = " FROM " + quote(table.getDbName()) + "."
                + quote(TableVisibility.name(table.getDbName(), table.getTableName()));
        return switch (rule.type()) {
            case "ROW_COUNT" -> "(SELECT COUNT(*)" + from
                    + (rule.needsDate() ? " WHERE " + quote(params.path("partitionColumn").asText())
                    + " = '${biz_date}'" : "") + ") >= " + params.path("minRows").asText();
            case "CUSTOM_SQL" -> {
                String sql = qualify(DataQueryService.normalizeQualitySelect(params.path("sql").asText()), table.getDbName());
                yield "(" + sql + "\n) " + params.path("op").asText() + " " + params.path("expected").asText();
            }
            case "FRESHNESS" -> "(" + freshnessValue(table, params) + ") >= "
                    + "CAST(REPLACE('${biz_date}', '-', '') AS DECIMAL(8,0))";
            default -> throw new IllegalArgumentException("未知规则类型 " + rule.type());
        };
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
        return "SELECT MAX(CAST(" + date + " AS DECIMAL(8,0))) FROM " + quote(table.getDbName()) + "."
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
