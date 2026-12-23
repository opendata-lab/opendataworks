package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 内存 DuckDB 契约测试：反射生产 Mapper 注解里的真实 SQL 并在 DuckDB 上执行验证。
 */
class BackupMapperSqlTest {

    private Connection conn;

    @BeforeEach
    void setUp() throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        conn = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE backup_policy (id BIGINT, minio_config_id BIGINT)");
            st.execute("CREATE TABLE backup_repository (id BIGINT, cluster_id BIGINT, minio_config_id BIGINT, status VARCHAR)");
            st.execute("CREATE TABLE backup_scope (id BIGINT, cluster_id BIGINT, db_name VARCHAR, enabled INTEGER, active_run_id BIGINT)");
            st.execute("CREATE TABLE backup_run (id BIGINT, scope_id BIGINT, cluster_id BIGINT, db_name VARCHAR, repo_id BIGINT, "
                    + "biz_date DATE, run_type VARCHAR, attempt INTEGER, round_id BIGINT, status VARCHAR, step VARCHAR, empty_run INTEGER, finished_at TIMESTAMP)");
            st.execute("CREATE TABLE backup_item (run_id BIGINT, table_name VARCHAR, item_kind VARCHAR, status VARCHAR)");

            st.execute("INSERT INTO backup_policy VALUES (1, 10)");
            st.execute("INSERT INTO backup_repository VALUES (1, 1, 10, 'ACTIVE'), (2, 1, 11, 'RETIRED')");
            st.execute("INSERT INTO backup_scope VALUES (100, 1, 'sales', 1, NULL), (101, 1, 'finance', 0, NULL)");
            st.execute("INSERT INTO backup_run VALUES "
                    + "(1, 100, 1, 'sales', 1, DATE '2026-12-20', 'FULL', 1, 1, 'SUCCESS', 'DONE', 0, TIMESTAMP '2026-12-20 01:10:00'),"
                    + "(2, 100, 1, 'sales', 1, DATE '2026-12-21', 'DELTA', 1, 1, 'FAILED', 'DONE', 0, TIMESTAMP '2026-12-21 01:15:00'),"
                    + "(3, 101, 1, 'finance', 1, DATE '2026-12-21', 'FULL', 1, NULL, 'FAILED', 'DONE', 0, TIMESTAMP '2026-12-21 01:20:00')");
            st.execute("INSERT INTO backup_item VALUES (1, 'orders', 'WHOLE', 'SUCCESS'), (2, 'orders', 'PARTITIONS', 'FAILED')");
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        if (conn != null) conn.close();
    }

    private static String selectSql(Class<?> mapper, String methodName, Class<?>... params) throws Exception {
        Method m = mapper.getMethod(methodName, params);
        return String.join("\n", m.getAnnotation(Select.class).value());
    }

    private static String updateSql(Class<?> mapper, String methodName, Class<?>... params) throws Exception {
        Method m = mapper.getMethod(methodName, params);
        return String.join("\n", m.getAnnotation(Update.class).value());
    }

    @Test
    void backupRunAndItemQueriesExecuteAccuratelyInDuckDb() throws Exception {
        // findLatestSuccessFull
        String fullSql = selectSql(BackupRunMapper.class, "findLatestSuccessFull", Long.class, Long.class)
                .replace("#{scopeId}", "?").replace("#{repoId}", "?");
        try (PreparedStatement ps = conn.prepareStatement(fullSql)) {
            ps.setLong(1, 100L);
            ps.setLong(2, 1L);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(1L, rs.getLong("id"));
            }
        }

        // findLatestFailedRunsForEnabledScopes -> only enabled scope 100 (run 2), excludes disabled scope 101 (run 3);
        // a retry still queued (run 4, PENDING) does not count as recovery
        try (Statement st = conn.createStatement()) {
            st.execute("INSERT INTO backup_run VALUES (4, 100, 1, 'sales', 1, DATE '2026-12-21', 'DELTA', 2, 1, 'PENDING', 'INIT', 0, NULL)");
        }
        String failedSql = selectSql(BackupRunMapper.class, "findLatestFailedRunsForEnabledScopes");
        List<Long> failedIds = new ArrayList<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(failedSql)) {
            while (rs.next()) failedIds.add(rs.getLong("id"));
        }
        assertEquals(List.of(2L), failedIds);
        try (Statement st = conn.createStatement()) {
            st.execute("DELETE FROM backup_run WHERE id = 4");
        }

        // listSuccessItemsInRound -> only SUCCESS items from SUCCESS runs (run 1, not failed run 2)
        String itemsSql = selectSql(BackupItemMapper.class, "listSuccessItemsInRound", Long.class, Long.class)
                .replace("#{scopeId}", "?").replace("#{roundId}", "?");
        List<Long> itemRunIds = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(itemsSql)) {
            ps.setLong(1, 100L);
            ps.setLong(2, 1L);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) itemRunIds.add(rs.getLong("run_id"));
            }
        }
        assertEquals(List.of(1L), itemRunIds);

        // searchRuns by table keyword matches run via EXISTS(backup_item)
        String searchSql = selectSql(BackupRunMapper.class, "searchRuns",
                        Long.class, String.class, String.class, int.class, int.class)
                .replace("#{clusterId}", "?")
                .replace("#{status}", "?")
                .replace("#{keyword}", "?")
                .replace("#{limit}", "?")
                .replace("#{offset}", "?");
        try (PreparedStatement ps = conn.prepareStatement(searchSql)) {
            ps.setObject(1, 1L);
            ps.setObject(2, 1L);
            ps.setString(3, "FAILED");
            ps.setString(4, "FAILED");
            ps.setString(5, "FAILED");
            ps.setString(6, "%ord%");
            ps.setString(7, "%ord%");
            ps.setString(8, "%ord%");
            ps.setString(9, "%ord%");
            ps.setInt(10, 10);
            ps.setInt(11, 0);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(2L, rs.getLong("id"));
                assertFalse(rs.next());
            }
        }

        // advanceStep conditional update
        String advSql = updateSql(BackupRunMapper.class, "advanceStep",
                        Long.class, String.class, String.class, String.class)
                .replace("#{nextStep}", "?").replace("#{nextStatus}", "?")
                .replace("#{id}", "?").replace("#{expectedStep}", "?");
        try (PreparedStatement ps = conn.prepareStatement(advSql)) {
            ps.setString(1, "POLLING");
            ps.setString(2, "RUNNING");
            ps.setLong(3, 1L);
            ps.setString(4, "INIT"); // mismatch -> 0 rows
            assertEquals(0, ps.executeUpdate());
        }
    }

    @Test
    void referenceGuardSqlCountsOnlyNonRetiredReposAndPolicy() throws Exception {
        String minioRefSql = selectSql(MinioConfigMapper.class, "countBackupReferences", Long.class)
                .replace("#{id}", "?");
        try (PreparedStatement ps = conn.prepareStatement(minioRefSql)) {
            ps.setLong(1, 10L);
            ps.setLong(2, 10L);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1)); // 1 active repo + 1 policy
            }
        }
        try (PreparedStatement ps = conn.prepareStatement(minioRefSql)) {
            ps.setLong(1, 11L);
            ps.setLong(2, 11L);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1)); // RETIRED repo ignored
            }
        }

        String clusterRefSql = selectSql(DorisClusterMapper.class, "countBackupRepositories", Long.class)
                .replace("#{id}", "?");
        try (PreparedStatement ps = conn.prepareStatement(clusterRefSql)) {
            ps.setLong(1, 1L);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1)); // only ACTIVE repo
            }
        }
    }
}
