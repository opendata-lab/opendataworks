package com.onedata.portal.service.quality;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.entity.DataTable;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class QualityTemplatesTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> COLUMNS = Set.of("dt", "id", "region", "amount", "status");

    private static DataTable table() {
        var t = new DataTable();
        t.setId(1L); t.setDbName("sales"); t.setTableName("orders"); t.setPartitionColumn("dt");
        return t;
    }

    private static JsonNode p(String json) throws Exception {
        return JSON.readTree(json);
    }

    @Test
    void eachTemplateBecomesOneNumericSelect() throws Exception {
        assertEquals("SELECT COALESCE(SUM(CASE WHEN `region` IS NULL THEN 1 ELSE 0 END) * 100.0E0 / NULLIF(COUNT(*), 0), 0) AS v"
                        + " FROM `sales`.`orders` WHERE `dt` = '${biz_date}'",
                QualityTemplates.valueSql(table(), "NULL_RATE",
                        p("{\"scope\":\"BIZ_DATE_PARTITION\",\"partitionColumn\":\"dt\",\"column\":\"region\",\"maxNullPercent\":5}")));
        assertEquals("SELECT COALESCE(SUM(d.n - 1), 0) AS v FROM (SELECT COUNT(*) AS n FROM `sales`.`orders` GROUP BY `id`, `dt` HAVING COUNT(*) > 1) d",
                QualityTemplates.valueSql(table(), "UNIQUE", p("{\"scope\":\"TABLE\",\"columns\":[\"id\",\"dt\"]}")));
        assertEquals("SELECT COUNT(*) AS v FROM `sales`.`orders` WHERE (`amount` < 0 OR `amount` > 1000.5)",
                QualityTemplates.valueSql(table(), "VALUE_RANGE", p("{\"scope\":\"TABLE\",\"column\":\"amount\",\"mode\":\"RANGE\",\"min\":0,\"max\":1000.5}")));
        assertEquals("SELECT COUNT(*) AS v FROM `sales`.`orders` WHERE `dt` = '${biz_date}' AND `status` NOT IN ('paid', 'it''s')",
                QualityTemplates.valueSql(table(), "VALUE_RANGE",
                        p("{\"scope\":\"BIZ_DATE_PARTITION\",\"partitionColumn\":\"dt\",\"column\":\"status\",\"mode\":\"ENUM\",\"values\":[\"paid\",\"it's\"]}")));
        String change = QualityTemplates.valueSql(table(), "ROW_COUNT_CHANGE",
                p("{\"partitionColumn\":\"dt\",\"compareDays\":7,\"maxChangePercent\":30}"));
        // 当天和 N 天前用同样的两种格式匹配（复审发现：只给前一天两种格式，当天会漏掉 yyyyMMdd 的字符串分区）
        assertTrue(change.contains("WHERE (`dt` = DATE_FORMAT(STR_TO_DATE(REPLACE('${biz_date}', '-', ''), '%Y%m%d'), '%Y-%m-%d') OR `dt` = DATE_FORMAT(STR_TO_DATE(REPLACE('${biz_date}', '-', ''), '%Y%m%d'), '%Y%m%d'))) c"), change);
        assertTrue(change.contains("INTERVAL 7 DAY), '%Y%m%d'))) p"), change);
        assertFalse(change.contains("ROUND"), "不先四舍五入再比较");
        assertEquals("<0.01", QualityTemplates.display("NULL_RATE", new BigDecimal("0.001")));
        assertEquals("14.29", QualityTemplates.display("NULL_RATE", new BigDecimal("14.285714")));
        assertEquals("3", QualityTemplates.display("UNIQUE", new BigDecimal("3")));
        assertEquals(new BigDecimal("30"), QualityTemplates.expected("ROW_COUNT_CHANGE", p("{\"maxChangePercent\":30}")));
        assertEquals(BigDecimal.ZERO, QualityTemplates.expected("UNIQUE", p("{}")));
        assertEquals(BigDecimal.ZERO, QualityTemplates.expected("VALUE_RANGE", p("{}")));
    }

    @Test
    void strongRuleGuardWrapsTheTemplateValue() throws Exception {
        var rule = new StrongRuleSql.Rule(9L, "NULL_RATE", p("{\"scope\":\"TABLE\",\"column\":\"region\",\"maxNullPercent\":5}"));
        String doris = StrongRuleSql.guard(table(), List.of(rule), true);
        // Doris：取值放进 FROM 子查询（2.0 不支持 SELECT 列表里的子查询）
        assertTrue(doris.startsWith("SELECT 'odw_quality_check' AS odw_check, non_nullable(IF(q9.v <= 5, 1, NULL)) AS r9"
                + " FROM (SELECT CASE WHEN COUNT(*) = 1 THEN MAX(x.`v`) END AS v FROM (SELECT COALESCE("), doris);
        assertTrue(doris.endsWith(") x) q9"), doris);
        // 发布时附加的规则集标记要在 FROM 之前（复审发现：追加在末尾会落进表列表，SQL 直接无效）
        String marked = StrongRuleSql.guard(table(), List.of(rule), true, "'odw_quality_rule_set:abc' AS odw_rule_set");
        assertTrue(marked.contains("AS r9, 'odw_quality_rule_set:abc' AS odw_rule_set FROM ("), marked);
        String mysql = StrongRuleSql.guard(table(), List.of(rule), false, "'odw_quality_rule_set:abc' AS odw_rule_set");
        assertTrue(mysql.contains("WHERE NOT COALESCE(((SELECT COALESCE("), mysql);
        assertTrue(mysql.endsWith(", 'odw_quality_rule_set:abc' AS odw_rule_set"), mysql);
        assertEquals("空值率（region，整表） ≤ 5%", rule.label());
        assertTrue(new StrongRuleSql.Rule(1L, "ROW_COUNT_CHANGE", p("{\"compareDays\":1}")).needsDate());
        assertFalse(rule.needsDate());
    }

    @Test
    void validationRejectsUnknownColumnsWrongScopesAndOtherEngines() throws Exception {
        var t = table();
        assertDoesNotThrow(() -> QualityTemplates.validate(t, "UNIQUE", p("{\"scope\":\"TABLE\",\"columns\":[\"id\"]}"), COLUMNS, "DORIS"));
        assertThrows(IllegalArgumentException.class,
                () -> QualityTemplates.validate(t, "UNIQUE", p("{\"scope\":\"TABLE\",\"columns\":[\"nope\"]}"), COLUMNS, "DORIS"));
        assertThrows(IllegalArgumentException.class,
                () -> QualityTemplates.validate(t, "NULL_RATE", p("{\"scope\":\"TABLE\",\"column\":\"id\",\"maxNullPercent\":5}"), COLUMNS, "POSTGRESQL"));
        assertThrows(IllegalArgumentException.class,
                () -> QualityTemplates.validate(t, "NULL_RATE", p("{\"scope\":\"TABLE\",\"column\":\"id\",\"maxNullPercent\":150}"), COLUMNS, "MYSQL"));
        assertThrows(IllegalArgumentException.class,
                () -> QualityTemplates.validate(t, "VALUE_RANGE", p("{\"scope\":\"TABLE\",\"column\":\"amount\",\"mode\":\"RANGE\",\"min\":5,\"max\":1}"), COLUMNS, "DORIS"));
        assertThrows(IllegalArgumentException.class,
                () -> QualityTemplates.validate(t, "VALUE_RANGE", p("{\"scope\":\"TABLE\",\"column\":\"status\",\"mode\":\"ENUM\",\"values\":[]}"), COLUMNS, "DORIS"));
        assertThrows(IllegalArgumentException.class,
                () -> QualityTemplates.validate(t, "ROW_COUNT_CHANGE", p("{\"partitionColumn\":\"dt\",\"compareDays\":3,\"maxChangePercent\":10}"), COLUMNS, "DORIS"));
        assertThrows(IllegalArgumentException.class,
                () -> QualityTemplates.validate(t, "VALUE_RANGE", p("{\"scope\":\"TABLE\",\"column\":\"status\",\"mode\":\"ENUM\",\"values\":[\"${biz_date}\"]}"), COLUMNS, "DORIS"));
        var unpartitioned = table(); unpartitioned.setPartitionColumn(null);
        assertThrows(IllegalArgumentException.class,
                () -> QualityTemplates.validate(unpartitioned, "ROW_COUNT_CHANGE", p("{\"partitionColumn\":\"dt\",\"compareDays\":1,\"maxChangePercent\":10}"), COLUMNS, "DORIS"));
    }

    @Test
    void customSqlKeepsItsOwnAliasAndOnlyOneRowCounts() throws Exception {
        // 复审发现：把别名改成 v 会让 ORDER BY 里的原别名失效；多行结果不能被 MAX 悄悄放过
        var aliased = new StrongRuleSql.Rule(3L, "CUSTOM_SQL",
                p("{\"sql\":\"SELECT amount AS highest FROM orders ORDER BY highest DESC LIMIT 1\",\"op\":\">=\",\"expected\":90}"));
        String doris = StrongRuleSql.guard(table(), List.of(aliased), true);
        assertTrue(doris.contains("CASE WHEN COUNT(*) = 1 THEN MAX(x.`highest`) END AS v"), doris);
        assertTrue(doris.contains("ORDER BY highest DESC"), doris);
        assertTrue(doris.contains("non_nullable(IF(q3.v >= 90, 1, NULL))"), doris);
        // MySQL 不改写，原样作标量子查询
        assertTrue(StrongRuleSql.guard(table(), List.of(aliased), false).contains("SELECT amount AS highest FROM `sales`.orders"));
        // 单列 UNION 取第一段的列
        assertEquals("v", StrongRuleSql.customValue("SELECT 1 UNION ALL SELECT 2").column());
        assertThrows(IllegalArgumentException.class, () -> StrongRuleSql.customValue("SELECT * FROM orders"));
    }
}
