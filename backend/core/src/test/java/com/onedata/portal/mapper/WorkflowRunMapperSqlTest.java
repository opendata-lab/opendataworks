package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.*;

import com.onedata.portal.entity.WorkflowRun;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 用内存 DuckDB 直接执行 {@link WorkflowRunMapper} 和 {@link DataWorkflowMapper#updateOwnerUserId}
 * 注解中的真实生产 SQL，锁住查询条件、乐观时间守卫与单列责任人更新契约。
 */
@DisplayName("可信运行状态与流程责任人 Mapper SQL(DuckDB)")
class WorkflowRunMapperSqlTest {

    private static final Pattern PARAM_PATTERN = Pattern.compile("#\\{[^}]+}");

    private Connection conn;

    @BeforeEach
    void setUp() throws Exception {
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
                    INSERT INTO data_workflow VALUES
                        (10, 1, 'wf_active', 5, 0),
                        (11, 2, 'wf_other_space', NULL, 0),
                        (12, 1, 'wf_deleted', 5, 1)
                    """);
            st.execute("""
                    INSERT INTO workflow_run VALUES
                        (1, 1, 10, 1, 100, 3001, 500, 'failed',
                         '2026-12-17 01:00:00', '2026-12-17 01:05:00', '2026-12-17 00:00:00', 300000, 'schedule',
                         '2026-12-17 01:06:00', '2026-12-17 01:06:00', NULL),
                        (2, 2, 11, 2, 200, 3001, 500, 'success',
                         '2026-12-17 01:00:00', '2026-12-17 01:04:00', '2026-12-17 00:00:00', 240000, 'schedule',
                         '2026-12-17 01:05:00', NULL, NULL),
                        (3, 1, 10, 1, 100, 3001, 501, 'running',
                         '2026-12-17 02:00:00', NULL, '2026-12-17 00:00:00', NULL, 'manual',
                         '2026-12-17 02:01:00', NULL, NULL),
                        (4, 1, 10, 1, 100, 3001, 502, 'killed',
                         '2026-12-17 02:10:00', '2026-12-17 02:12:00', NULL, 120000, 'manual',
                         '2026-12-17 02:13:00', '2026-12-17 02:05:00', NULL),
                        (5, 1, 10, 1, 100, 3001, 503, 'killed',
                         '2026-12-17 02:20:00', '2026-12-17 02:21:00', NULL, 60000, 'manual',
                         '2026-12-17 02:22:00', NULL, NULL),
                        (6, 1, 10, 1, 100, 3001, 504, 'success',
                         '2026-12-17 02:30:00', '2026-12-17 02:35:00', NULL, 300000, 'schedule',
                         '2026-12-17 02:36:00', '2026-12-17 01:00:00', '2026-12-17 02:36:00'),
                        (7, 1, 12, 1, 100, 3002, 505, 'failed',
                         '2026-12-17 00:30:00', '2026-12-17 00:35:00', NULL, 300000, 'schedule',
                         '2026-12-17 00:36:00', '2026-12-17 00:36:00', NULL)
                    """);
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        if (conn != null) {
            conn.close();
        }
    }

    @Test
    void selectByIdentitySeparatesTwoEnvironmentsWithSameInstanceId() throws Exception {
        String sql = toJdbcSql(selectSql(WorkflowRunMapper.class, "selectByIdentity",
                Long.class, Long.class, Long.class, Long.class, Long.class));
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, 1L);
            ps.setLong(2, 100L);
            ps.setLong(3, 10L);
            ps.setLong(4, 3001L);
            ps.setLong(5, 500L);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(1L, rs.getLong("id"));
                assertEquals("failed", rs.getString("state"));
                assertFalse(rs.next());
            }
        }
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, 2L);
            ps.setLong(2, 200L);
            ps.setLong(3, 11L);
            ps.setLong(4, 3001L);
            ps.setLong(5, 500L);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(2L, rs.getLong("id"));
                assertEquals("success", rs.getString("state"));
                assertFalse(rs.next());
            }
        }
    }

    @Test
    void selectUnresolvedRunsFiltersActiveAndUnrecoveredAndExcludesDeletedWorkflows() throws Exception {
        String sql = toJdbcSql(selectSql(WorkflowRunMapper.class, "selectUnresolvedRuns", int.class));
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, 10);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong("id"));
                }
            }
        }
        // id=1 (failed), id=3 (running), id=4 (killed but unrecovered first_failed_at)
        // excludes id=2 (success), id=5 (killed without failure), id=6 (recovered success), id=7 (deleted workflow)
        assertEquals(List.of(1L, 3L, 4L), ids);
    }

    @Test
    void updateObservationIfFresherRejectsStaleOrConcurrentMismatchAndAcceptsMatchingFresher() throws Exception {
        String sql = toJdbcSql(updateSql(WorkflowRunMapper.class, "updateObservationIfFresher",
                WorkflowRun.class, LocalDateTime.class, String.class));

        // 1. Stale observed_at (01:05 < 01:06) -> 0 rows updated
        assertEquals(0, execObservationUpdate(sql, "success", "2026-12-17 01:05:00",
                "2026-12-17 01:05:00", "2026-12-17 01:06:00", "2026-12-17 01:05:00",
                1L, "2026-12-17 01:06:00", "failed"));

        // 2. Mismatched expectedObservedAt (01:00 != 01:06) even when incoming observed_at (01:10) is fresher -> 0 rows
        assertEquals(0, execObservationUpdate(sql, "success", "2026-12-17 01:09:00",
                "2026-12-17 01:10:00", "2026-12-17 01:06:00", "2026-12-17 01:10:00",
                1L, "2026-12-17 01:00:00", "failed"));

        // 3. Mismatched expectedState (running != failed) even when expectedObservedAt matches -> 0 rows
        assertEquals(0, execObservationUpdate(sql, "success", "2026-12-17 01:09:00",
                "2026-12-17 01:10:00", "2026-12-17 01:06:00", "2026-12-17 01:10:00",
                1L, "2026-12-17 01:06:00", "running"));

        // 4. Matching expectedObservedAt (01:06), matching expectedState (failed), fresher observed_at (01:10) -> 1 row
        assertEquals(1, execObservationUpdate(sql, "success", "2026-12-17 01:09:00",
                "2026-12-17 01:10:00", "2026-12-17 01:06:00", "2026-12-17 01:10:00",
                1L, "2026-12-17 01:06:00", "failed"));

        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT state, recovered_at FROM workflow_run WHERE id = 1")) {
            assertTrue(rs.next());
            assertEquals("success", rs.getString("state"));
            assertEquals(Timestamp.valueOf("2026-12-17 01:10:00"), rs.getTimestamp("recovered_at"));
        }
    }

    private int execObservationUpdate(String sql, String state, String endTime, String observedAt,
                                      String firstFailedAt, String recoveredAt,
                                      long id, String expectedObservedAt, String expectedState) throws Exception {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, state);
            ps.setTimestamp(2, Timestamp.valueOf("2026-12-17 01:00:00"));
            ps.setTimestamp(3, Timestamp.valueOf(endTime));
            ps.setTimestamp(4, Timestamp.valueOf("2026-12-17 00:00:00"));
            ps.setLong(5, 540000L);
            ps.setString(6, "schedule");
            ps.setTimestamp(7, Timestamp.valueOf(observedAt));
            ps.setTimestamp(8, Timestamp.valueOf(firstFailedAt));
            ps.setTimestamp(9, Timestamp.valueOf(recoveredAt));
            ps.setLong(10, id);
            ps.setTimestamp(11, Timestamp.valueOf(expectedObservedAt));
            ps.setString(12, expectedState);
            ps.setTimestamp(13, Timestamp.valueOf(observedAt));
            return ps.executeUpdate();
        }
    }

    @Test
    void v78OwnerBackfillExcludesPortalUiPlaceholderAndBlank() throws Exception {
        Path migration = Path.of("../app/src/main/resources/db/migration/V78__portal_runs.sql");
        if (!Files.exists(migration)) {
            migration = Path.of("app/src/main/resources/db/migration/V78__portal_runs.sql");
        }
        String sqlText = Files.readString(migration);
        Matcher updateMatcher = Pattern.compile(
                "UPDATE\\s+data_workflow\\s+w\\s+(JOIN[\\s\\S]+?)\\s+SET[\\s\\S]+?WHERE\\s+([\\s\\S]+?);",
                Pattern.CASE_INSENSITIVE).matcher(sqlText);
        assertTrue(updateMatcher.find(), "V78 owner backfill UPDATE statement not found");
        String selectSql = "SELECT w.id, u.id AS matched_owner FROM data_workflow w "
                + updateMatcher.group(1) + " WHERE " + updateMatcher.group(2) + " ORDER BY w.id";

        try (Statement st = conn.createStatement()) {
            st.execute("ALTER TABLE data_workflow ADD COLUMN created_by VARCHAR");
            st.execute("DELETE FROM data_workflow");
            st.execute("""
                    CREATE TABLE sys_user (
                        id BIGINT,
                        username VARCHAR,
                        account_type VARCHAR,
                        enabled INTEGER,
                        deleted INTEGER
                    )
                    """);
            st.execute("""
                    CREATE TABLE space_member_rel (
                        space_id BIGINT,
                        subject_type VARCHAR,
                        subject_id BIGINT,
                        role VARCHAR
                    )
                    """);
            st.execute("""
                    INSERT INTO sys_user VALUES
                        (101, 'alice', 'USER', 1, 0),
                        (102, 'portal-ui', 'USER', 1, 0),
                        (103, 'PORTAL-UI', 'USER', 1, 0),
                        (104, 'viewer_u', 'USER', 1, 0)
                    """);
            st.execute("""
                    INSERT INTO space_member_rel VALUES
                        (1, 'USER', 101, 'DEVELOPER'),
                        (1, 'USER', 102, 'DEVELOPER'),
                        (1, 'USER', 103, 'ADMIN'),
                        (1, 'USER', 104, 'VIEWER')
                    """);
            st.execute("""
                    INSERT INTO data_workflow (id, space_id, workflow_name, owner_user_id, deleted, created_by) VALUES
                        (1, 1, 'wf_alice', NULL, 0, 'alice'),
                        (2, 1, 'wf_alice_trimmed', NULL, 0, '  alice  '),
                        (3, 1, 'wf_placeholder_lower', NULL, 0, 'portal-ui'),
                        (4, 1, 'wf_placeholder_trimmed', NULL, 0, '  portal-ui  '),
                        (5, 1, 'wf_placeholder_upper', NULL, 0, 'PORTAL-UI'),
                        (6, 1, 'wf_blank', NULL, 0, '   '),
                        (7, 1, 'wf_null', NULL, 0, NULL),
                        (8, 1, 'wf_viewer', NULL, 0, 'viewer_u'),
                        (9, 1, 'wf_existing_owner', 999, 0, 'alice')
                    """);

            Map<Long, Long> matched = new LinkedHashMap<>();
            try (ResultSet rs = st.executeQuery(selectSql)) {
                while (rs.next()) {
                    matched.put(rs.getLong("id"), rs.getLong("matched_owner"));
                }
            }
            assertEquals(Map.of(1L, 101L, 2L, 101L), matched);
        }
    }

    @Test
    void updateOwnerUserIdUpdatesTransfersClearsAndRespectsSpaceAndDeleted() throws Exception {
        String sql = toJdbcSql(updateSql(DataWorkflowMapper.class, "updateOwnerUserId",
                Long.class, Long.class, Long.class));

        // Wrong space -> 0 rows
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, 9L);
            ps.setLong(2, 10L);
            ps.setLong(3, 2L);
            assertEquals(0, ps.executeUpdate());
        }
        // Soft-deleted workflow -> 0 rows
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, 9L);
            ps.setLong(2, 12L);
            ps.setLong(3, 1L);
            assertEquals(0, ps.executeUpdate());
        }
        // Transfer owner in matching space -> 1 row
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, 8L);
            ps.setLong(2, 10L);
            ps.setLong(3, 1L);
            assertEquals(1, ps.executeUpdate());
        }
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT workflow_name, owner_user_id FROM data_workflow WHERE id = 10")) {
            assertTrue(rs.next());
            assertEquals("wf_active", rs.getString("workflow_name"));
            assertEquals(8L, rs.getLong("owner_user_id"));
        }
        // Clear owner to NULL -> 1 row
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setNull(1, Types.BIGINT);
            ps.setLong(2, 10L);
            ps.setLong(3, 1L);
            assertEquals(1, ps.executeUpdate());
        }
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT owner_user_id FROM data_workflow WHERE id = 10")) {
            assertTrue(rs.next());
            assertNull(rs.getObject("owner_user_id"));
        }
    }

    private static String selectSql(Class<?> mapper, String methodName, Class<?>... params) throws Exception {
        Method method = mapper.getMethod(methodName, params);
        return String.join("\n", method.getAnnotation(Select.class).value());
    }

    private static String updateSql(Class<?> mapper, String methodName, Class<?>... params) throws Exception {
        Method method = mapper.getMethod(methodName, params);
        return String.join("\n", method.getAnnotation(Update.class).value());
    }

    private static String toJdbcSql(String mybatisSql) {
        Matcher matcher = PARAM_PATTERN.matcher(mybatisSql);
        return matcher.replaceAll("?");
    }
}
