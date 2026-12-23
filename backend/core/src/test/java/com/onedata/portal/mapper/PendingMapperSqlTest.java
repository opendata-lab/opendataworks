package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Update;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.*;

/**
 * 用内存 DuckDB 直接执行 {@link PendingMapper} 注解中的真实生产 SQL（展开空集合与多值分支）。
 */
@DisplayName("待处理聚合 Mapper SQL(DuckDB)")
class PendingMapperSqlTest {
    private static final Pattern PARAM = Pattern.compile("#\\{[^}]+}");
    private Connection conn;

    @BeforeEach
    void setUp() throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        conn = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE data_workflow (id BIGINT, space_id BIGINT, workflow_name VARCHAR, owner_user_id BIGINT, deleted INTEGER)");
            st.execute("CREATE TABLE workflow_run (id BIGINT, space_id BIGINT, workflow_id BIGINT, instance_id BIGINT, state VARCHAR, first_failed_at TIMESTAMP, recovered_at TIMESTAMP)");
            st.execute("CREATE TABLE data_table (id BIGINT, table_name VARCHAR, owner VARCHAR, deleted INTEGER)");
            st.execute("CREATE TABLE table_quality_rule (id BIGINT, enabled INTEGER)");
            st.execute("""
                    CREATE TABLE table_quality_result (
                        id BIGINT, rule_id BIGINT, table_id BIGINT, strength VARCHAR, rule_type VARCHAR,
                        status VARCHAR, message VARCHAR, workflow_id BIGINT, resolved_at TIMESTAMP, created_at TIMESTAMP,
                        actual_value VARCHAR
                    )""");
            st.execute("""
                    CREATE TABLE space_datasource (
                        id BIGINT, space_id BIGINT, cluster_id BIGINT, name VARCHAR, status VARCHAR,
                        ro_isolated INTEGER, ro_unisolated_since TIMESTAMP,
                        dolphin_datasource_id BIGINT, dolphin_sync_status VARCHAR, dolphin_sync_error VARCHAR, sync_failed_since TIMESTAMP
                    )""");
            st.execute("""
                    CREATE TABLE metadata_sync_history (
                        id BIGINT, space_datasource_id BIGINT, cluster_id BIGINT, cluster_name VARCHAR,
                        source_type VARCHAR, scope_type VARCHAR, scope_target VARCHAR, status VARCHAR,
                        finished_at TIMESTAMP, error_summary VARCHAR
                    )""");
            st.execute("INSERT INTO data_workflow VALUES (10, 1, 'wf_a', 5, 0), (11, 1, 'wf_del', 5, 1), (12, 2, 'wf_b', 6, 0)");
            st.execute("""
                    INSERT INTO workflow_run VALUES
                        (1, 1, 10, 901, 'failed', '2026-12-17 01:00:00', NULL),
                        (2, 1, 10, 902, 'success', '2026-12-17 01:00:00', '2026-12-17 02:00:00'),
                        (3, 1, 11, 903, 'failed', '2026-12-17 01:00:00', NULL),
                        (4, 2, 12, 904, 'running', '2026-12-17 01:30:00', NULL)
                    """);
            st.execute("INSERT INTO data_table VALUES (1001, 'orders', 'alice', 0), (1002, 'deleted', NULL, 1)");
            st.execute("INSERT INTO table_quality_rule VALUES (20, 1), (21, 1), (22, 0), (23, 1)");
            st.execute("""
                    INSERT INTO table_quality_result (id, rule_id, table_id, strength, rule_type, status, message,
                        workflow_id, resolved_at, created_at) VALUES
                        (101, 20, 1001, 'WEAK', 'FRESHNESS', 'FAIL', NULL, NULL, NULL, '2026-12-17 01:00:00'),
                        (102, 20, 1001, 'WEAK', 'FRESHNESS', 'FAIL', NULL, NULL, NULL, '2026-12-17 02:00:00'),
                        (103, 20, 1001, 'WEAK', 'FRESHNESS', 'ERROR', NULL, NULL, NULL, '2026-12-17 03:00:00'),
                        (104, 21, 1001, 'STRONG', 'ROW_COUNT', 'FAIL', NULL, 10, '2026-12-17 03:30:00', '2026-12-17 03:00:00'),
                        (105, 22, 1001, 'WEAK', 'CUSTOM_SQL', 'FAIL', NULL, NULL, NULL, '2026-12-17 04:00:00'),
                        (106, 23, 1002, 'WEAK', 'CUSTOM_SQL', 'FAIL', NULL, NULL, NULL, '2026-12-17 05:00:00')
                    """);
            st.execute("""
                    INSERT INTO space_datasource VALUES
                        (301, 1, 7, 'sales_mysql', 'active', 0, '2026-12-17 01:00:00', NULL, 'SYNCED', NULL, NULL),
                        (302, 1, 8, 'sales_pg', 'active', 1, NULL, NULL, 'FAILED', 'timeout', '2026-12-17 02:00:00'),
                        (303, 1, 9, 'sales_unbound_clean', 'active', 1, NULL, NULL, 'UNBOUND', '未绑定', NULL),
                        (305, 1, 10, 'sales_failed_then_unbound', 'active', 1, NULL, NULL, 'UNBOUND', '未绑定', '2026-12-17 01:30:00'),
                        (304, 2, 7, 'fin_mysql', 'active', 0, '2026-12-17 01:00:00', NULL, 'FAILED', 'err', '2026-12-17 02:00:00')
                    """);
            st.execute("""
                    INSERT INTO metadata_sync_history VALUES
                        (401, 301, 7, 'sales_mysql', 'MYSQL', 'all', NULL, 'FAILED', '2026-12-17 01:00:00', 'boom'),
                        (402, NULL, 7, 'prod_doris', 'DORIS', 'all', NULL, 'FAILED', '2026-12-17 02:00:00', 'doris err')
                    """);
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        if (conn != null) conn.close();
    }

    @Test
    void unresolvedRunsExcludeRecoveredAndDeletedWorkflows() throws Exception {
        String script = selectSql("selectUnresolvedFailedRuns", Collection.class);
        assertTrue(queryLongs(script, Map.of("spaceIds", List.of()), "run_id").isEmpty());
        assertEquals(List.of(4L, 1L), queryLongs(script, Map.of("spaceIds", List.of(1L, 2L)), "run_id"));
    }

    @Test
    void openQualityIssuesKeepLatestUnresolvedFailureOfEachEnabledRule() throws Exception {
        String sql = selectSql("selectOpenQualityIssues");
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            List<Long> ids = new ArrayList<>();
            while (rs.next()) ids.add(rs.getLong("result_id"));
            assertEquals(List.of(102L), ids);
        }
    }

    @Test
    void qualityHistorySummaryAndResolutionUseProductionSql() throws Exception {
        var sql = TableQualityResultMapper.class.getMethod("recent", Collection.class).getAnnotation(Select.class);
        assertEquals(List.of(103L, 102L, 101L), queryLongs(String.join("\n", sql.value()),
                Map.of("ruleIds", List.of(20L)), "id"));
        var counts = TableQualityResultMapper.class.getMethod("counts", Collection.class,
                LocalDateTime.class, LocalDateTime.class).getAnnotation(Select.class);
        var day = LocalDateTime.parse("2026-12-17T00:00:00");
        var params = Map.<String, Object>of("tableIds", List.of(1001L), "today", day, "week", day.minusDays(6));
        assertEquals(List.of(5L), queryLongs(String.join("\n", counts.value()), params, "weekTotal"));
        assertEquals(List.of(3L), queryLongs(String.join("\n", counts.value()), params, "weakFailed"));
        var problems = TableQualityResultMapper.class.getMethod("problems", Collection.class, LocalDateTime.class)
                .getAnnotation(Select.class);
        assertEquals(List.of(4L), queryLongs(String.join("\n", problems.value()), params, "failures"));

        var update = TableQualityResultMapper.class.getMethod("resolveEarlier", com.onedata.portal.entity.TableQualityResult.class)
                .getAnnotation(Update.class);
        try (PreparedStatement ps = conn.prepareStatement(PARAM.matcher(String.join("\n", update.value())).replaceAll("?"))) {
            var time = Timestamp.valueOf(day.plusHours(2));
            ps.setTimestamp(1, time); ps.setLong(2, 20L);
            ps.setTimestamp(3, time); ps.setTimestamp(4, time); ps.setLong(5, 110L);
            assertEquals(2, ps.executeUpdate());
        }
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(selectSql("selectOpenQualityIssues"))) {
            assertFalse(rs.next());
        }
    }

    @Test
    void spaceDatasourceProblemsAndMetadataHistoriesRespectSpaceFilterAndExcludeUnbound() throws Exception {
        String dsScript = selectSql("selectSpaceDatasourceProblems", Collection.class);
        assertTrue(queryLongs(dsScript, Map.of("adminSpaceIds", List.of()), "id").isEmpty());
        assertEquals(List.of(305L, 302L, 301L), queryLongs(dsScript, Map.of("adminSpaceIds", List.of(1L)), "id"));

        String metaScript = selectSql("selectSpaceMetadataHistories", Collection.class);
        assertTrue(queryLongs(metaScript, Map.of("adminSpaceIds", List.of()), "id").isEmpty());
        assertEquals(List.of(401L), queryLongs(metaScript, Map.of("adminSpaceIds", List.of(1L)), "id"));

        String bySpaceSrc = PARAM.matcher(selectSql("selectMetadataHistoriesBySpaceDatasource", Long.class)).replaceAll("?");
        try (PreparedStatement ps = conn.prepareStatement(bySpaceSrc)) {
            ps.setLong(1, 301L);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(401L, rs.getLong("id"));
                assertFalse(rs.next());
            }
        }
        String byCompute = PARAM.matcher(selectSql("selectMetadataHistoriesByComputeSource", Long.class)).replaceAll("?");
        try (PreparedStatement ps = conn.prepareStatement(byCompute)) {
            ps.setLong(1, 7L);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(402L, rs.getLong("id"));
                assertFalse(rs.next());
            }
        }
    }

    private List<Long> queryLongs(String script, Map<String, Object> params, String col) throws Exception {
        BoundSql bound = new XMLLanguageDriver().createSqlSource(new Configuration(), script, Map.class).getBoundSql(params);
        try (PreparedStatement ps = conn.prepareStatement(bound.getSql())) {
            List<ParameterMapping> ms = bound.getParameterMappings();
            for (int i = 0; i < ms.size(); i++) {
                String prop = ms.get(i).getProperty();
                ps.setObject(i + 1, bound.hasAdditionalParameter(prop) ? bound.getAdditionalParameter(prop) : params.get(prop));
            }
            try (ResultSet rs = ps.executeQuery()) {
                List<Long> out = new ArrayList<>();
                while (rs.next()) out.add(rs.getLong(col));
                return out;
            }
        }
    }

    private static String selectSql(String name, Class<?>... args) throws Exception {
        Method m = PendingMapper.class.getMethod(name, args);
        return String.join("\n", m.getAnnotation(Select.class).value());
    }
}
