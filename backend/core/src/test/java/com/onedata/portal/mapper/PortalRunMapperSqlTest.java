package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.mapping.SqlSource;
import org.apache.ibatis.parsing.XNode;
import org.apache.ibatis.parsing.XPathParser;
import org.apache.ibatis.scripting.xmltags.XMLScriptBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 用 MyBatis BoundSql 展开 {@link PortalRunMapper} 真实动态 SQL（含空集合与多值分支），
 * 直接在内存 DuckDB 中执行并验证结果契约。
 */
@DisplayName("门户运行与趋势 Mapper SQL(DuckDB)")
class PortalRunMapperSqlTest {

    private Connection conn;
    private Configuration mybatisConfig;

    @BeforeEach
    void setUp() throws Exception {
        mybatisConfig = new Configuration();
        Class.forName("org.duckdb.DuckDBDriver");
        conn = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE data_workflow (
                        id BIGINT,
                        space_id BIGINT,
                        workflow_name VARCHAR,
                        owner_user_id BIGINT,
                        deleted INTEGER
                    )
                    """);
            st.execute("""
                    CREATE TABLE workflow_task_relation (
                        id BIGINT,
                        workflow_id BIGINT,
                        task_id BIGINT
                    )
                    """);
            st.execute("""
                    CREATE TABLE workflow_run (
                        id BIGINT,
                        space_id BIGINT,
                        workflow_id BIGINT,
                        dolphin_config_id BIGINT,
                        project_code BIGINT,
                        workflow_code BIGINT,
                        instance_id BIGINT,
                        state VARCHAR,
                        start_time TIMESTAMP,
                        end_time TIMESTAMP,
                        schedule_time TIMESTAMP,
                        duration_ms BIGINT,
                        trigger_type VARCHAR,
                        observed_at TIMESTAMP,
                        first_failed_at TIMESTAMP,
                        recovered_at TIMESTAMP
                    )
                    """);
            st.execute("""
                    CREATE TABLE task_execution_log (
                        id BIGINT,
                        space_id BIGINT,
                        task_id BIGINT,
                        execution_id VARCHAR,
                        status VARCHAR,
                        trigger_type VARCHAR,
                        start_time TIMESTAMP,
                        end_time TIMESTAMP,
                        duration_seconds INTEGER,
                        error_message VARCHAR
                    )
                    """);
            st.execute("""
                    CREATE TABLE table_statistics_history (
                        id BIGINT,
                        table_id BIGINT,
                        data_size BIGINT,
                        statistics_time TIMESTAMP
                    )
                    """);

            st.execute("""
                    INSERT INTO data_workflow VALUES
                        (10, 1, 'wf_a', 101, 0),
                        (11, 2, 'wf_b', 102, 0),
                        (12, 1, 'wf_deleted', 101, 1)
                    """);
            st.execute("""
                    INSERT INTO workflow_task_relation VALUES
                        (1, 10, 1001),
                        (2, 11, 1002),
                        (3, 12, 1003)
                    """);
            st.execute("""
                    INSERT INTO workflow_run VALUES
                        (1, 1, 10, 1, 100, 3001, 500, 'failed',
                         '2026-12-17 08:00:00', '2026-12-17 08:05:00', '2026-12-17 00:00:00', 300000, 'schedule',
                         '2026-12-17 08:06:00', '2026-12-17 08:06:00', NULL),
                        (2, 2, 11, 2, 200, 3001, 500, 'success',
                         '2026-12-17 09:00:00', '2026-12-17 09:02:00', '2026-12-17 00:00:00', 120000, 'manual',
                         '2026-12-17 09:03:00', NULL, NULL),
                        (3, 1, 10, 1, 100, 3001, 501, 'success',
                         '2026-12-16 23:59:59', '2026-12-17 00:01:00', NULL, 61000, 'schedule',
                         '2026-12-17 00:02:00', NULL, NULL),
                        (4, 1, 12, 1, 100, 3002, 502, 'failed',
                         '2026-12-17 10:00:00', '2026-12-17 10:01:00', NULL, 60000, 'schedule',
                         '2026-12-17 10:02:00', '2026-12-17 10:02:00', NULL)
                    """);
            st.execute("""
                    INSERT INTO task_execution_log VALUES
                        (201, 1, 1001, '500', 'failed', 'manual', '2026-12-17 08:00:00', '2026-12-17 08:05:00', 300, 'matched err'),
                        (202, 1, 1001, NULL, 'failed', 'manual', '2026-12-17 11:00:00', '2026-12-17 11:00:05', 5, 'submit failed'),
                        (203, 1, 1001, '', 'running', 'manual', '2026-12-17 11:05:00', NULL, NULL, NULL),
                        (204, 1, 1001, '9999', 'success', 'manual', '2026-12-15 10:00:00', '2026-12-15 10:02:00', 120, NULL),
                        (205, 1, 1003, NULL, 'failed', 'manual', '2026-12-17 11:10:00', NULL, NULL, 'deleted wf submit fail')
                    """);
            st.execute("""
                    INSERT INTO table_statistics_history VALUES
                        (1, 10, 100, '2026-11-10 08:00:00'),
                        (2, 10, 150, '2026-11-15 09:00:00'),
                        (3, 10, 200, '2026-12-16 08:00:00'),
                        (4, 10, 250, '2026-12-16 20:00:00'),
                        (5, 20, 500, '2026-12-17 07:00:00')
                    """);
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        if (conn != null) conn.close();
    }

    @Test
    void selectRunsSupportsEmptySpacesMultiSpacesOwnerTimeAndRunId() throws Exception {
        Method method = PortalRunMapper.class.getMethod("selectRuns",
                Collection.class, Long.class, Long.class, LocalDateTime.class, LocalDateTime.class, Long.class);

        // Empty spaces -> 0 rows
        assertTrue(queryLongColumn(method, mapOf("spaceIds", List.of(), "workflowId", null,
                "ownerId", null, "from", null, "to", null, "runId", null), "id").isEmpty());

        // Multi spaces (1, 2) excludes soft-deleted workflow 12 -> ids [2, 1, 3] ordered by start_time DESC
        List<Long> all = queryLongColumn(method, mapOf("spaceIds", List.of(1L, 2L), "workflowId", null,
                "ownerId", null, "from", null, "to", null, "runId", null), "id");
        assertEquals(List.of(2L, 1L, 3L), all);

        // Today boundary [2026-12-17 00:00, 2026-12-18 00:00) excludes id=3 (23:59:59 previous day)
        List<Long> today = queryLongColumn(method, mapOf("spaceIds", List.of(1L, 2L), "workflowId", null,
                "ownerId", null, "from", LocalDateTime.of(2026, 12, 17, 0, 0),
                "to", LocalDateTime.of(2026, 12, 18, 0, 0), "runId", null), "id");
        assertEquals(List.of(2L, 1L), today);

        // Owner filter + point lookup runId
        List<Long> byOwner = queryLongColumn(method, mapOf("spaceIds", List.of(1L, 2L), "workflowId", null,
                "ownerId", 102L, "from", null, "to", null, "runId", null), "id");
        assertEquals(List.of(2L), byOwner);

        List<Long> byRunId = queryLongColumn(method, mapOf("spaceIds", List.of(1L), "workflowId", null,
                "ownerId", null, "from", null, "to", null, "runId", 3L), "id");
        assertEquals(List.of(3L), byRunId);
    }

    @Test
    void selectPreSubmitFailuresAndMatchedLogsAndUnlinkedCount() throws Exception {
        Method preSubmit = PortalRunMapper.class.getMethod("selectPreSubmitFailures",
                Collection.class, Long.class, Long.class, LocalDateTime.class, LocalDateTime.class);
        assertTrue(queryLongColumn(preSubmit, mapOf("spaceIds", List.of(), "workflowId", null,
                "ownerId", null, "from", null, "to", null), "id").isEmpty());
        // Only id=202 (null execution_id, failed, non-deleted workflow); excludes 203 (running) and 205 (deleted wf)
        assertEquals(List.of(202L), queryLongColumn(preSubmit, mapOf("spaceIds", List.of(1L, 2L),
                "workflowId", null, "ownerId", null, "from", null, "to", null), "id"));

        Method matched = PortalRunMapper.class.getMethod("selectMatchedLocalLogs", Collection.class, Collection.class);
        assertTrue(queryLongColumn(matched, mapOf("spaceIds", List.of(1L), "executionIds", List.of()), "id").isEmpty());
        assertEquals(List.of(201L), queryLongColumn(matched, mapOf("spaceIds", List.of(1L, 2L),
                "executionIds", List.of("500")), "id"));

        Method coverage = PortalRunMapper.class.getMethod("selectRunCoverage", Collection.class);
        assertEquals(List.of(0L), queryLongColumn(coverage, mapOf("spaceIds", List.of()), "run_count"));
        assertEquals(List.of(3L), queryLongColumn(coverage, mapOf("spaceIds", List.of(1L, 2L)), "run_count"));

        Method unlinked = PortalRunMapper.class.getMethod("countUnlinkedLocalLogs", Collection.class);
        assertEquals(List.of(0L), queryLongColumn(unlinked, mapOf("spaceIds", List.of()), 1));
        // Only id=204 (execution_id='9999' not in workflow_run); id=201 ('500') IS linked to run id=1
        assertEquals(List.of(1L), queryLongColumn(unlinked, mapOf("spaceIds", List.of(1L, 2L)), 1));
    }

    @Test
    void storageHistoryBeforeAndWindowQueriesWorkInDuckDb() throws Exception {
        Method before = PortalRunMapper.class.getMethod("selectLatestStorageBefore", Collection.class, LocalDateTime.class);
        LocalDateTime cutoff = LocalDateTime.of(2026, 11, 18, 0, 0);
        assertTrue(queryLongColumn(before, mapOf("tableIds", List.of(), "before", cutoff), "data_size").isEmpty());
        // Table 10 has 100 on Nov 10 and 150 on Nov 15 -> latest before Nov 18 is 150
        assertEquals(List.of(150L), queryLongColumn(before, mapOf("tableIds", List.of(10L, 20L), "before", cutoff), "data_size"));

        Method window = PortalRunMapper.class.getMethod("selectTableStorageHistory",
                Collection.class, LocalDateTime.class, LocalDateTime.class);
        assertTrue(queryLongColumn(window, mapOf("tableIds", List.of(), "from", cutoff,
                "to", LocalDateTime.of(2026, 12, 18, 0, 0)), "data_size").isEmpty());
        assertEquals(List.of(200L, 250L, 500L), queryLongColumn(window, mapOf("tableIds", List.of(10L, 20L),
                "from", cutoff, "to", LocalDateTime.of(2026, 12, 18, 0, 0)), "data_size"));
    }

    private List<Long> queryLongColumn(Method method, Map<String, Object> params, Object col) throws Exception {
        BoundSql bound = expandDynamicSql(method, params);
        List<Long> values = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(bound.getSql())) {
            bindParams(ps, bound, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    values.add(col instanceof Integer idx ? rs.getLong(idx) : rs.getLong((String) col));
                }
            }
        }
        return values;
    }

    private BoundSql expandDynamicSql(Method method, Map<String, Object> params) {
        String raw = String.join("\n", method.getAnnotation(Select.class).value());
        XPathParser parser = new XPathParser(raw);
        XNode node = parser.evalNode("/script");
        SqlSource source = new XMLScriptBuilder(mybatisConfig, node).parseScriptNode();
        return source.getBoundSql(params);
    }

    private void bindParams(PreparedStatement ps, BoundSql bound, Map<String, Object> params) throws Exception {
        List<ParameterMapping> mappings = bound.getParameterMappings();
        for (int i = 0; i < mappings.size(); i++) {
            String prop = mappings.get(i).getProperty();
            Object val = bound.hasAdditionalParameter(prop) ? bound.getAdditionalParameter(prop) : params.get(prop);
            if (val instanceof LocalDateTime ldt) {
                ps.setTimestamp(i + 1, Timestamp.valueOf(ldt));
            } else {
                ps.setObject(i + 1, val);
            }
        }
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], kv[i + 1]);
        }
        return map;
    }
}
