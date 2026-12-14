package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.*;

import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.*;
import java.util.*;

/** Runs real {@link DatasourceAccessPermissionMapper} latest-operation SQL on DuckDB. */
class DatasourcePermissionOperationSqlTest {
    private Connection conn;

    @BeforeEach
    void setUp() throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        conn = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement st = conn.createStatement()) {
            st.execute(
                    "CREATE TABLE datasource_permission_operation (id BIGINT, source_id BIGINT,"
                            + " role_id BIGINT, subject_type VARCHAR, subject_id VARCHAR,"
                            + " state VARCHAR, message VARCHAR, steps VARCHAR)");
            st.execute(
                    "INSERT INTO datasource_permission_operation VALUES "
                            + "(1, 1, NULL, 'USER', '7', 'FAILED', '建号失败', '[]'), "
                            + "(2, 1, 101, NULL, NULL, 'PARTIAL', '角色部分授权失败', '[]')");
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "INSERT INTO datasource_permission_operation VALUES "
                                    + "(?, 1, NULL, 'USER', ?, 'SUCCESS', 'ok', '[]')")) {
                for (int i = 3; i <= 125; i++) {
                    ps.setLong(1, i);
                    ps.setString(2, String.valueOf(1000 + i));
                    ps.executeUpdate();
                }
            }
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        conn.close();
    }

    @Test
    void findsMemberAndRoleFailuresBeyond100UnrelatedOperationsWhileHistoryKeepsLimit100()
            throws Exception {
        List<Long> historyIds = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(jdbcSql("listOperations", Object.class))) {
            ps.setLong(1, 1L);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) historyIds.add(rs.getLong("id"));
            }
        }
        assertEquals(100, historyIds.size());
        assertFalse(historyIds.contains(1L) || historyIds.contains(2L));

        assertLatest(
                jdbcSql("findLatestMemberOperation", Object.class, Object.class, Object.class),
                1L,
                "FAILED",
                1L,
                "USER",
                "7");
        assertLatest(
                jdbcSql("findLatestRoleOperation", Object.class, Object.class),
                2L,
                "PARTIAL",
                1L,
                101L);

        try (Statement st = conn.createStatement()) {
            st.execute(
                    "INSERT INTO datasource_permission_operation VALUES "
                            + "(126, 1, NULL, 'USER', '7', 'SUCCESS', '已恢复', '[]')");
        }
        assertLatest(
                jdbcSql("findLatestMemberOperation", Object.class, Object.class, Object.class),
                126L,
                "SUCCESS",
                1L,
                "USER",
                "7");
    }

    private void assertLatest(String sql, long expectedId, String expectedState, Object... args)
            throws Exception {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(expectedId, rs.getLong("id"));
                assertEquals(expectedState, rs.getString("state"));
            }
        }
    }

    private static String jdbcSql(String method, Class<?>... params) throws Exception {
        return DatasourceAccessPermissionMapper.class
                .getMethod(method, params)
                .getAnnotation(Select.class)
                .value()[0]
                .replaceAll("#\\{[^}]+}", "?");
    }
}
