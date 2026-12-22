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
import java.util.*;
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
 * 用 MyBatis BoundSql 展开 {@link PortalRunMapper} 全部真实动态 SQL（含空集合与多值分支），
 * 直接在内存 DuckDB 中执行并验证聚合、分页、窗口与存储基线查询契约。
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
            st.execute("CREATE MACRO unix_timestamp(ts) AS epoch(CAST(ts AS TIMESTAMP))");
            st.execute("""
                    CREATE TABLE data_workflow (
                        id BIGINT, space_id BIGINT, workflow_name VARCHAR, owner_user_id BIGINT, deleted INTEGER
                    )
                    """);
            st.execute("""
                    CREATE TABLE workflow_task_relation (id BIGINT, workflow_id BIGINT, task_id BIGINT)
                    """);
            st.execute("""
                    CREATE TABLE workflow_run (
                        id BIGINT, space_id BIGINT, workflow_id BIGINT, dolphin_config_id BIGINT,
                        project_code BIGINT, workflow_code BIGINT, instance_id BIGINT, state VARCHAR,
                        start_time TIMESTAMP, end_time TIMESTAMP, schedule_time TIMESTAMP, duration_ms BIGINT,
                        trigger_type VARCHAR, observed_at TIMESTAMP, first_failed_at TIMESTAMP, recovered_at TIMESTAMP
                    )
                    """);
            st.execute("""
                    CREATE TABLE task_execution_log (
                        id BIGINT, space_id BIGINT, task_id BIGINT, execution_id VARCHAR, status VARCHAR,
                        trigger_type VARCHAR, start_time TIMESTAMP, end_time TIMESTAMP,
                        duration_seconds INTEGER, error_message VARCHAR
                    )
                    """);
            st.execute("""
                    CREATE TABLE table_statistics_history (
                        id BIGINT, table_id BIGINT, data_size BIGINT, statistics_time TIMESTAMP
                    )
                    """);

            st.execute("""
                    INSERT INTO data_workflow VALUES
                        (10, 1, 'wf_a', 101, 0),
                        (11, 2, 'wf_b', 102, 0),
                        (12, 1, 'wf_deleted', 101, 1)
                    """);
            st.execute("""
                    INSERT INTO workflow_task_relation VALUES (1, 10, 1001), (2, 11, 1002), (3, 12, 1003)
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
                        (2, 10, 140, '2026-11-15 09:00:00'),
                        (6, 10, 150, '2026-11-15 09:00:00'),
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
    void runStatusCountsAndPreSubmitCountAndPagedUnionWorkInDuckDb() throws Exception {
        Method countsMethod = PortalRunMapper.class.getMethod("selectRunStatusCounts",
                Collection.class, Long.class, Long.class, LocalDateTime.class, LocalDateTime.class, Long.class);
        assertTrue(queryStringLongMap(countsMethod, mapOf("spaceIds", List.of(), "workflowId", null,
                "ownerId", null, "from", null, "to", null, "runId", null)).isEmpty());
        assertEquals(Map.of("failed", 1L, "success", 2L), queryStringLongMap(countsMethod,
                mapOf("spaceIds", List.of(1L, 2L), "workflowId", null, "ownerId", null, "from", null, "to", null, "runId", null)));

        Method preCount = PortalRunMapper.class.getMethod("countPreSubmitFailures",
                Collection.class, Long.class, Long.class, LocalDateTime.class, LocalDateTime.class);
        assertEquals(List.of(0L), queryLongColumn(preCount, mapOf("spaceIds", List.of(), "workflowId", null,
                "ownerId", null, "from", null, "to", null), 1));
        assertEquals(List.of(1L), queryLongColumn(preCount, mapOf("spaceIds", List.of(1L, 2L), "workflowId", null,
                "ownerId", null, "from", null, "to", null), 1));

        // Paged union: all 4 rows ordered by start_time DESC -> local 202 (11:00), run 2 (09:00), run 1 (08:00), run 3 (prev day)
        Method pageMethod = PortalRunMapper.class.getMethod("selectRunPage",
                Collection.class, Long.class, Long.class, LocalDateTime.class, LocalDateTime.class,
                Long.class, String.class, int.class, int.class);
        assertTrue(queryLongColumn(pageMethod, mapOf("spaceIds", List.of(), "workflowId", null, "ownerId", null,
                "from", null, "to", null, "runId", null, "status", null, "limit", 10, "offset", 0), "workflow_id").isEmpty());

        List<String> page1Keys = queryPageKeys(pageMethod, mapOf("spaceIds", List.of(1L, 2L), "workflowId", null,
                "ownerId", null, "from", null, "to", null, "runId", null, "status", null, "limit", 2, "offset", 0));
        assertEquals(List.of("local:202", "run:2"), page1Keys);

        List<String> page2Keys = queryPageKeys(pageMethod, mapOf("spaceIds", List.of(1L, 2L), "workflowId", null,
                "ownerId", null, "from", null, "to", null, "runId", null, "status", null, "limit", 2, "offset", 2));
        assertEquals(List.of("run:1", "run:3"), page2Keys);

        // status='failed' includes both synced failed run 1 and pre-submit local 202
        List<String> failedKeys = queryPageKeys(pageMethod, mapOf("spaceIds", List.of(1L, 2L), "workflowId", null,
                "ownerId", null, "from", null, "to", null, "runId", null, "status", "failed", "limit", 10, "offset", 0));
        assertEquals(List.of("local:202", "run:1"), failedKeys);

        // status='success' excludes pre-submit branch cleanly
        List<String> successKeys = queryPageKeys(pageMethod, mapOf("spaceIds", List.of(1L, 2L), "workflowId", null,
                "ownerId", null, "from", null, "to", null, "runId", null, "status", "success", "limit", 10, "offset", 0));
        assertEquals(List.of("run:2", "run:3"), successKeys);

        // runId point lookup returns only that run
        List<String> pointKeys = queryPageKeys(pageMethod, mapOf("spaceIds", List.of(1L), "workflowId", null,
                "ownerId", null, "from", null, "to", null, "runId", 3L, "status", null, "limit", 10, "offset", 0));
        assertEquals(List.of("run:3"), pointKeys);
    }

    @Test
    void opsSummaryCompletionWindowSlowestTopFailedAndMatchedLogsWorkInDuckDb() throws Exception {
        LocalDateTime todayStart = LocalDateTime.of(2026, 12, 17, 0, 0);
        LocalDateTime tomorrowStart = LocalDateTime.of(2026, 12, 18, 0, 0);
        LocalDateTime recent7dStart = LocalDateTime.of(2026, 12, 11, 0, 0);

        Method opsSummary = PortalRunMapper.class.getMethod("selectOpsRunSummary",
                Collection.class, LocalDateTime.class, LocalDateTime.class, LocalDateTime.class);
        assertEquals(List.of(0L), queryLongColumn(opsSummary, mapOf("spaceIds", List.of(),
                "todayStart", todayStart, "tomorrowStart", tomorrowStart, "recent7dStart", recent7dStart), "total_executions"));
        assertEquals(List.of(3L), queryLongColumn(opsSummary, mapOf("spaceIds", List.of(1L, 2L),
                "todayStart", todayStart, "tomorrowStart", tomorrowStart, "recent7dStart", recent7dStart), "total_executions"));
        assertEquals(List.of(2L), queryLongColumn(opsSummary, mapOf("spaceIds", List.of(1L, 2L),
                "todayStart", todayStart, "tomorrowStart", tomorrowStart, "recent7dStart", recent7dStart), "today_executions"));

        Method pfSummary = PortalRunMapper.class.getMethod("selectPreSubmitFailureSummary",
                Collection.class, LocalDateTime.class, LocalDateTime.class, LocalDateTime.class);
        assertEquals(List.of(0L), queryLongColumn(pfSummary, mapOf("spaceIds", List.of(),
                "todayStart", todayStart, "tomorrowStart", tomorrowStart, "recent7dStart", recent7dStart), "total_failed"));
        assertEquals(List.of(1L), queryLongColumn(pfSummary, mapOf("spaceIds", List.of(1L, 2L),
                "todayStart", todayStart, "tomorrowStart", tomorrowStart, "recent7dStart", recent7dStart), "today_failed"));

        Method compWin = PortalRunMapper.class.getMethod("selectCompletionWindow",
                Collection.class, LocalDateTime.class, LocalDateTime.class);
        assertEquals(0, queryCount(compWin, mapOf("spaceIds", List.of(), "from", recent7dStart, "to", tomorrowStart)));
        assertEquals(4, queryCount(compWin, mapOf("spaceIds", List.of(1L, 2L), "from", recent7dStart, "to", tomorrowStart)));

        Method slowest = PortalRunMapper.class.getMethod("selectSlowestRuns",
                Collection.class, LocalDateTime.class, LocalDateTime.class, int.class);
        assertTrue(queryLongColumn(slowest, mapOf("spaceIds", List.of(), "from", recent7dStart, "to", tomorrowStart, "limit", 10), "run_id").isEmpty());
        assertEquals(List.of(1L, 2L, 3L), queryLongColumn(slowest, mapOf("spaceIds", List.of(1L, 2L),
                "from", recent7dStart, "to", tomorrowStart, "limit", 10), "run_id"));

        Method topFailed = PortalRunMapper.class.getMethod("selectTopFailedWorkflows",
                Collection.class, LocalDateTime.class, LocalDateTime.class, int.class);
        assertTrue(queryLongColumn(topFailed, mapOf("spaceIds", List.of(), "from", recent7dStart, "to", tomorrowStart, "limit", 5), "workflow_id").isEmpty());
        // wf 10 has 1 synced failure (run 1) + 1 pre-submit failure (log 202) = 2
        assertEquals(List.of(2L), queryLongColumn(topFailed, mapOf("spaceIds", List.of(1L, 2L),
                "from", recent7dStart, "to", tomorrowStart, "limit", 5), "failed_count"));

        Method matched = PortalRunMapper.class.getMethod("selectMatchedLocalLogs", Collection.class, Collection.class);
        assertTrue(queryLongColumn(matched, mapOf("spaceIds", List.of(1L), "executionIds", List.of()), "id").isEmpty());
        assertEquals(List.of(201L), queryLongColumn(matched, mapOf("spaceIds", List.of(1L, 2L), "executionIds", List.of("500")), "id"));

        Method coverage = PortalRunMapper.class.getMethod("selectRunCoverage", Collection.class);
        assertEquals(List.of(3L), queryLongColumn(coverage, mapOf("spaceIds", List.of(1L, 2L)), "run_count"));

        Method unlinked = PortalRunMapper.class.getMethod("countUnlinkedLocalLogs", Collection.class);
        assertEquals(List.of(0L), queryLongColumn(unlinked, mapOf("spaceIds", List.of()), 1));
        assertEquals(List.of(1L), queryLongColumn(unlinked, mapOf("spaceIds", List.of(1L, 2L)), 1));
    }

    @Test
    void slowestRunsFallsBackToStartAndEndTimeWhenDurationMissingOrZero() throws Exception {
        try (Statement st = conn.createStatement()) {
            st.execute("""
                    INSERT INTO workflow_run VALUES
                        (5, 1, 10, 1, 100, 3001, 505, 'success',
                         '2026-12-17 10:00:00', '2026-12-17 10:10:00', NULL, 0, 'schedule',
                         '2026-12-17 10:11:00', NULL, NULL),
                        (6, 2, 11, 2, 200, 3001, 506, 'success',
                         '2026-12-17 11:00:00', '2026-12-17 11:03:00', NULL, NULL, 'manual',
                         '2026-12-17 11:04:00', NULL, NULL),
                        (7, 1, 10, 1, 100, 3001, 507, 'running',
                         '2026-12-17 12:00:00', NULL, NULL, 0, 'manual',
                         '2026-12-17 12:01:00', NULL, NULL),
                        (8, 1, 10, 1, 100, 3001, 508, 'success',
                         '2026-12-17 12:05:00', '2026-12-17 12:05:00', NULL, 0, 'manual',
                         '2026-12-17 12:06:00', NULL, NULL)
                    """);
        }
        LocalDateTime recent7dStart = LocalDateTime.of(2026, 12, 11, 0, 0);
        LocalDateTime tomorrowStart = LocalDateTime.of(2026, 12, 18, 0, 0);
        Method slowest = PortalRunMapper.class.getMethod("selectSlowestRuns",
                Collection.class, LocalDateTime.class, LocalDateTime.class, int.class);
        Map<String, Object> params = mapOf("spaceIds", List.of(1L, 2L),
                "from", recent7dStart, "to", tomorrowStart, "limit", 10);

        // Expected order by effective duration_ms DESC:
        // run 5 (600000ms via start/end fallback from 0), run 1 (300000ms), run 6 (180000ms via fallback from NULL),
        // run 2 (120000ms), run 3 (61000ms); run 7 (no end_time) & run 8 (0ms) excluded.
        assertEquals(List.of(5L, 1L, 6L, 2L, 3L), queryLongColumn(slowest, params, "run_id"));
        assertEquals(List.of(600000L, 300000L, 180000L, 120000L, 61000L), queryLongColumn(slowest, params, "duration_ms"));
    }

    @Test
    void storageHistoryIndexBaselineAndWindowQueriesWorkInDuckDb() throws Exception {
        Method before = PortalRunMapper.class.getMethod("selectLatestStorageBefore", Collection.class, LocalDateTime.class);
        LocalDateTime cutoff = LocalDateTime.of(2026, 11, 18, 0, 0);
        assertTrue(queryLongColumn(before, mapOf("tableIds", List.of(), "before", cutoff), "data_size").isEmpty());
        // Table 10 has two rows at max_time 2026-11-15 09:00:00 (id=2 -> 140, id=6 -> 150), ordered by id ASC so last wins (150)
        assertEquals(List.of(140L, 150L), queryLongColumn(before, mapOf("tableIds", List.of(10L, 20L), "before", cutoff), "data_size"));

        Method window = PortalRunMapper.class.getMethod("selectTableStorageHistory",
                Collection.class, LocalDateTime.class, LocalDateTime.class);
        assertTrue(queryLongColumn(window, mapOf("tableIds", List.of(), "from", cutoff,
                "to", LocalDateTime.of(2026, 12, 18, 0, 0)), "data_size").isEmpty());
        assertEquals(List.of(200L, 250L, 500L), queryLongColumn(window, mapOf("tableIds", List.of(10L, 20L),
                "from", cutoff, "to", LocalDateTime.of(2026, 12, 18, 0, 0)), "data_size"));
    }

    private List<String> queryPageKeys(Method method, Map<String, Object> params) throws Exception {
        BoundSql bound = expandDynamicSql(method, params);
        List<String> keys = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(bound.getSql())) {
            bindParams(ps, bound, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Object runId = rs.getObject("run_id");
                    keys.add(runId != null ? "run:" + runId : "local:" + rs.getObject("local_log_id"));
                }
            }
        }
        return keys;
    }

    private Map<String, Long> queryStringLongMap(Method method, Map<String, Object> params) throws Exception {
        BoundSql bound = expandDynamicSql(method, params);
        Map<String, Long> map = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(bound.getSql())) {
            bindParams(ps, bound, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) map.put(rs.getString(1), rs.getLong(2));
            }
        }
        return map;
    }

    private int queryCount(Method method, Map<String, Object> params) throws Exception {
        BoundSql bound = expandDynamicSql(method, params);
        int count = 0;
        try (PreparedStatement ps = conn.prepareStatement(bound.getSql())) {
            bindParams(ps, bound, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) count++;
            }
        }
        return count;
    }

    private List<Long> queryLongColumn(Method method, Map<String, Object> params, Object col) throws Exception {
        BoundSql bound = expandDynamicSql(method, params);
        List<Long> values = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(bound.getSql())) {
            bindParams(ps, bound, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) values.add(col instanceof Integer idx ? rs.getLong(idx) : rs.getLong((String) col));
            }
        }
        return values;
    }

    private BoundSql expandDynamicSql(Method method, Map<String, Object> params) {
        String raw = String.join("\n", method.getAnnotation(Select.class).value());
        XNode node = new XPathParser(raw).evalNode("/script");
        SqlSource source = new XMLScriptBuilder(mybatisConfig, node).parseScriptNode();
        return source.getBoundSql(params);
    }

    private void bindParams(PreparedStatement ps, BoundSql bound, Map<String, Object> params) throws Exception {
        List<ParameterMapping> mappings = bound.getParameterMappings();
        for (int i = 0; i < mappings.size(); i++) {
            String prop = mappings.get(i).getProperty();
            Object val = bound.hasAdditionalParameter(prop) ? bound.getAdditionalParameter(prop) : params.get(prop);
            if (val instanceof LocalDateTime ldt) ps.setTimestamp(i + 1, Timestamp.valueOf(ldt));
            else ps.setObject(i + 1, val);
        }
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) map.put((String) kv[i], kv[i + 1]);
        return map;
    }
}
