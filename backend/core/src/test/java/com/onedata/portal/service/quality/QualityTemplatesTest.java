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
        assertEquals("SELECT ROUND(COALESCE(SUM(CASE WHEN `region` IS NULL THEN 1 ELSE 0 END) * 100.0 / NULLIF(COUNT(*), 0), 0), 2) AS v"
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
        assertTrue(change.contains("WHERE `dt` = '${biz_date}') c"), change);
        assertTrue(change.contains("INTERVAL 7 DAY), '%Y-%m-%d') OR `dt` = DATE_FORMAT("), change);
        assertEquals(new BigDecimal("30"), QualityTemplates.expected("ROW_COUNT_CHANGE", p("{\"maxChangePercent\":30}")));
        assertEquals(BigDecimal.ZERO, QualityTemplates.expected("UNIQUE", p("{}")));
        assertEquals(BigDecimal.ZERO, QualityTemplates.expected("VALUE_RANGE", p("{}")));
    }

    @Test
    void strongRuleGuardWrapsTheTemplateValue() throws Exception {
        var rule = new StrongRuleSql.Rule(9L, "NULL_RATE", p("{\"scope\":\"TABLE\",\"column\":\"region\",\"maxNullPercent\":5}"));
        String doris = StrongRuleSql.guard(table(), List.of(rule), true);
        // Doris：取值放进 FROM 子查询（2.0 不支持 SELECT 列表里的子查询）
        assertTrue(doris.startsWith("SELECT 'odw_quality_check' AS odw_check, non_nullable(IF(q9.v <= 5, 1, NULL)) AS r9 FROM (SELECT MAX(x.v) AS v FROM (SELECT ROUND("), doris);
        assertTrue(doris.endsWith(") x) q9"), doris);
        String mysql = StrongRuleSql.guard(table(), List.of(rule), false);
        assertTrue(mysql.contains("WHERE NOT COALESCE(((SELECT ROUND("), mysql);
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
        var unpartitioned = table(); unpartitioned.setPartitionColumn(null);
        assertThrows(IllegalArgumentException.class,
                () -> QualityTemplates.validate(unpartitioned, "ROW_COUNT_CHANGE", p("{\"partitionColumn\":\"dt\",\"compareDays\":1,\"maxChangePercent\":10}"), COLUMNS, "DORIS"));
    }
}
