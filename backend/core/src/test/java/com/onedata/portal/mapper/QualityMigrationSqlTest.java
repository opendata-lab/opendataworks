package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;

class QualityMigrationSqlTest {
    @Test
    void migratesEveryConfigAndResultIncludingHistoryWithoutCurrentConfig() throws Exception {
        String sql = Files.readString(Path.of("..", "app", "src", "main", "resources", "db", "migration",
                "V87__table_quality_rules.sql"));
        try (var connection = DriverManager.getConnection("jdbc:duckdb:"); var st = connection.createStatement()) {
            st.execute("""
                    CREATE TABLE table_freshness_config (id BIGINT, table_id BIGINT, mode VARCHAR, loaded_at_field VARCHAR,
                    loaded_at_query VARCHAR, partition_format VARCHAR, filter_expr VARCHAR, warn_after_count INTEGER,
                    warn_after_period VARCHAR, error_after_count INTEGER, error_after_period VARCHAR,
                    enabled INTEGER, created_by VARCHAR, updated_by VARCHAR, created_at TIMESTAMP, updated_at TIMESTAMP)
                    """);
            st.execute("""
                    CREATE TABLE table_freshness_result (id BIGINT, table_id BIGINT, status VARCHAR,
                    age_seconds BIGINT, error_message VARCHAR, reason VARCHAR, trigger_type VARCHAR,
                    workflow_id BIGINT, workflow_instance_id BIGINT, created_at TIMESTAMP)
                    """);
            st.execute("""
                    INSERT INTO table_freshness_config VALUES
                    (1, 10, 'column', 'loaded_at', NULL, NULL, NULL, 2, 'hour', 4, 'hour', 1, 'alice', 'alice', NULL, NULL),
                    (2, 20, 'partition', NULL, NULL, 'yyyyMMdd', NULL, NULL, NULL, 3, 'day', 0, NULL, NULL, NULL, NULL),
                    (3, 30, 'column', 'loaded_at', NULL, NULL, NULL, NULL, NULL, 1, 'day', 1, NULL, NULL, '2026-12-23 00:00:00', NULL)
                    """);
            st.execute("""
                    INSERT INTO table_freshness_result VALUES
                    (1, 10, 'warn', 14401, NULL, NULL, 'workflow', 7, 904, '2026-12-23 02:00:00'),
                    (2, 10, 'pass', 300, NULL, NULL, 'manual', NULL, NULL, '2026-12-23 03:00:00'),
                    (3, 10, 'error', NULL, NULL, 'never_loaded', 'inspection', NULL, NULL, '2026-12-23 04:00:00'),
                    (4, 99, 'runtime_error', NULL, 'timeout', NULL, 'schedule', NULL, NULL, '2026-12-23 05:00:00'),
                    (5, 30, 'error', NULL, NULL, 'stale', 'workflow', NULL, NULL, '2026-12-22 06:00:00')
                    """);
            st.execute("""
                    CREATE TABLE table_quality_rule (id BIGINT, table_id BIGINT, rule_type VARCHAR, strength VARCHAR,
                    params JSON, enabled INTEGER, created_by VARCHAR, updated_by VARCHAR, created_at TIMESTAMP, updated_at TIMESTAMP)
                    """);
            st.execute("""
                    CREATE TABLE table_quality_result (id BIGINT, rule_id BIGINT, table_id BIGINT, rule_type VARCHAR,
                    strength VARCHAR, status VARCHAR, actual_value VARCHAR, message VARCHAR, "trigger" VARCHAR,
                    workflow_id BIGINT, workflow_instance_id BIGINT, resolved_at TIMESTAMP, created_at TIMESTAMP)
                    """);
            // Execute the production data copy with DuckDB identifier quoting. The MySQL DDL needs a separate Flyway run.
            for (String statement : sql.split(";")) {
                if (statement.stripLeading().startsWith("INSERT INTO")) st.execute(statement.replace('`', '"'));
            }
            try (var rows = st.executeQuery("""
                    SELECT rule_type, strength, json_extract_string(params, '$.mode') AS mode, enabled
                    FROM table_quality_rule ORDER BY id
                    """)) {
                assertTrue(rows.next());
                assertEquals("FRESHNESS", rows.getString("rule_type"));
                assertEquals("WEAK", rows.getString("strength"));
                assertEquals("column", rows.getString("mode"));
                assertTrue(rows.next());
                assertEquals(0, rows.getInt("enabled"));
                assertTrue(rows.next());
                assertFalse(rows.next());
            }
            try (var rows = st.executeQuery("SELECT * FROM table_quality_result ORDER BY id")) {
                assertTrue(rows.next());
                assertEquals("FAIL", rows.getString("status"));
                assertEquals("AFTER_RUN", rows.getString("trigger"));
                assertEquals(904L, rows.getLong("workflow_instance_id"));
                assertEquals("14401", rows.getString("actual_value"));
                assertNotNull(rows.getTimestamp("resolved_at"));
                assertTrue(rows.next());
                assertEquals("PASS", rows.getString("status"));
                assertTrue(rows.next());
                assertEquals("FAIL", rows.getString("status"));
                assertNull(rows.getTimestamp("resolved_at"));
                assertTrue(rows.next());
                assertEquals("ERROR", rows.getString("status"));
                assertNull(rows.getObject("rule_id"));
                // 表 30 的配置 12-23 才建，12-22 的失败属于已删除的旧配置：保留历史但不挂到新规则上
                assertTrue(rows.next());
                assertEquals("FAIL", rows.getString("status"));
                assertNull(rows.getObject("rule_id"));
                assertFalse(rows.next());
            }
        }
    }
}
