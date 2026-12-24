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
     * 检查节点的 SQL：每条规则一列，不通过时让语句报错，Dolphin 把节点判失败。extraColumn 是发布时附加的规则集标记列。
     * Doris 把每条规则的取值放进 FROM 的子查询再比较：Doris 2.0 默认的优化器不支持 SELECT 列表里的子查询
     * （2026-12-24 在 2.0.15 实测「Subquery is not supported in the select list」），2.1 两种写法都行。
     * 取值子查询恰好一行才取它的值，没有结果或多行都变成 NULL，照样判不通过（和平台复测「必须一行一列」一致）。
     * MySQL 保持原来的标量子查询写法。
     */
    static String guard(DataTable table, List<Rule> rules, boolean doris, String extraColumn) {
        String extra = extraColumn == null ? "" : ", " + extraColumn;
        if (doris) {
            String columns = rules.stream().map(rule -> "non_nullable(IF(" + condition(rule, "q" + rule.id() + ".v")
                    + ", 1, NULL)) AS r" + rule.id()).collect(Collectors.joining(", "));
            String sources = rules.stream().map(rule -> {
                var value = dorisValue(table, rule);
                return "(SELECT CASE WHEN COUNT(*) = 1 THEN MAX(x." + quote(value.column()) + ") END AS v FROM ("
                        + value.sql() + "\n) x) q" + rule.id();
            }).collect(Collectors.joining(", "));
            return "SELECT " + NODE_MARKER + ", " + columns + extra + " FROM " + sources;
        }
        return rules.stream().map(rule -> "(SELECT 1 FROM (SELECT 1 UNION ALL SELECT 1) q WHERE NOT COALESCE(("
                        + condition(rule, "(" + scalarValue(table, rule) + "\n)") + "), FALSE)) AS r" + rule.id())
                .collect(Collectors.joining(", ", "SELECT " + NODE_MARKER + ", ", extra));
    }

    static String guard(DataTable table, List<Rule> rules, boolean doris) {
        return guard(table, rules, doris, null);
    }

    record Value(String sql, String column) {}

    /** 原样的取值 SELECT（MySQL 标量子查询用）。 */
    private static String scalarValue(DataTable table, Rule rule) {
        if ("CUSTOM_SQL".equals(rule.type())) {
            return qualify(DataQueryService.normalizeQualitySelect(rule.params().path("sql").asText()), table.getDbName());
        }
        return dorisValue(table, rule).sql();
    }

    /** Doris 放进 FROM 的取值 SELECT 及其列名：平台生成的 SQL 列名是 v；自定义 SQL 保留原来的列别名，没有别名才补 v。 */
    private static Value dorisValue(DataTable table, Rule rule) {
        var params = rule.params();
        if (QualityTemplates.isTemplate(rule.type())) return new Value(QualityTemplates.valueSql(table, rule.type(), params), "v");
        return switch (rule.type()) {
            case "ROW_COUNT" -> new Value("SELECT COUNT(*) AS v FROM " + quote(table.getDbName()) + "."
                    + quote(TableVisibility.name(table.getDbName(), table.getTableName()))
                    + (rule.needsDate() ? " WHERE " + quote(params.path("partitionColumn").asText()) + " = '${biz_date}'" : ""), "v");
            case "CUSTOM_SQL" -> customValue(qualify(DataQueryService.normalizeQualitySelect(params.path("sql").asText()), table.getDbName()));
            case "FRESHNESS" -> new Value(freshnessValue(table, params), "v");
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

    /**
     * 自定义 SQL 放进 FROM 子查询时要知道它那一列叫什么：取第一个 SELECT（UNION 取第一段）的唯一一列，
     * 有别名就用别名（ORDER BY 等可能引用它），没有才补别名 v。
     */
    static Value customValue(String select) {
        try {
            var statement = (net.sf.jsqlparser.statement.select.Select) net.sf.jsqlparser.parser.CCJSqlParserUtil.parse(select);
            var body = statement.getSelectBody();
            if (body instanceof net.sf.jsqlparser.statement.select.SetOperationList union && !union.getSelects().isEmpty()) {
                body = union.getSelects().get(0);
            }
            if (body instanceof net.sf.jsqlparser.statement.select.PlainSelect plain
                    && plain.getSelectItems().size() == 1
                    && plain.getSelectItems().get(0) instanceof net.sf.jsqlparser.statement.select.SelectExpressionItem item) {
                if (item.getAlias() != null) return new Value(statement.toString(), item.getAlias().getName().replaceAll("^[`\"]|[`\"]$", ""));
                item.setAlias(new net.sf.jsqlparser.expression.Alias("v", true));
                return new Value(statement.toString(), "v");
            }
        } catch (net.sf.jsqlparser.JSQLParserException | ClassCastException e) {
            throw new IllegalArgumentException("仅支持单条只读 SELECT", e);
        }
        throw new IllegalArgumentException("强规则的自定义 SQL 只能返回一列（不支持 SELECT *）");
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
