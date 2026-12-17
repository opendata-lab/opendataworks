package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** 用内存 DuckDB 锁死数据源删除引用检查、元数据软删与按库名解析的生产 SQL 契约。 */
class DatasourceDeleteSqlTest {
    private Connection conn;

    @BeforeEach
    void setUp() throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        conn = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE doris_cluster (id BIGINT, cluster_name VARCHAR, deleted INTEGER)");
            st.execute("CREATE TABLE space_datasource(space_id BIGINT, cluster_id BIGINT, name VARCHAR, status VARCHAR)");
            st.execute("INSERT INTO space_datasource VALUES (7,2,'sales','active'),(7,3,'crm','active'),(8,3,'other','active')");
            st.execute("CREATE TABLE data_table (id BIGINT, cluster_id BIGINT, db_name VARCHAR, table_name VARCHAR, table_comment VARCHAR, layer VARCHAR, owner VARCHAR, status VARCHAR, deleted INTEGER)");
            st.execute("CREATE TABLE data_field (id BIGINT, table_id BIGINT, field_name VARCHAR, field_comment VARCHAR, deleted INTEGER)");
            st.execute("CREATE TABLE data_task (id BIGINT, task_name VARCHAR, sync_config_json VARCHAR, deleted INTEGER, space_id BIGINT)");
            st.execute("CREATE TABLE table_task_relation (id BIGINT, table_id BIGINT, task_id BIGINT, deleted INTEGER)");
            st.execute("CREATE TABLE data_workflow (id BIGINT, workflow_name VARCHAR, deleted INTEGER, space_id BIGINT)");
            st.execute("CREATE TABLE workflow_task_relation (id BIGINT, workflow_id BIGINT, task_id BIGINT, deleted INTEGER)");
            st.execute("INSERT INTO doris_cluster VALUES (1, 'old-pg', 1), (2, 'active-pg', 0), (3, 'other-mysql', 0)");
            st.execute("INSERT INTO data_table VALUES (10, 1, 'sales', 'orders', 'old', 'ODS', 'u', 'active', 0),"
                    + "(20, 2, 'sales', 'orders', 'active orders', 'ODS', 'u', 'active', 0),"
                    + "(30, 3, 'crm', 'users', 'crm users', 'ODS', 'u', 'active', 0)");
            st.execute("INSERT INTO data_field VALUES (100, 20, 'order_id', 'id', 0), (101, 30, 'user_id', 'id', 0)");
            st.execute("INSERT INTO data_workflow VALUES (1, 'wf_sales', 0, 7), (2, 'wf_deleted', 1, 7)");
            st.execute("INSERT INTO data_task VALUES (101, 't_read', NULL, 0, 7), (102, 't_deleted', NULL, 1, 7), (103, 't_sync', '{\"source\":{\"tableId\":20}}', 0, 8)");
            st.execute("INSERT INTO workflow_task_relation VALUES (1, 1, 101, 0), (2, 2, 103, 0)");
            st.execute("INSERT INTO table_task_relation VALUES (1, 20, 101, 0), (2, 20, 102, 0), (3, 30, 103, 1), (4, 20, 103, 0)");
        }
    }

    @AfterEach
    void tearDown() throws Exception { if (conn != null) conn.close(); }

    @Test
    void referencingTasksAndActiveClusterLookupSqlContract() throws Exception {
        String refSql = sql(DorisClusterMapper.class, "selectReferencingTasksByTableRelation", Long.class, Long.class)
                .replace("#{clusterId}", "?").replace("#{spaceId}", "?");
        List<String> refs = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(refSql)) {
            ps.setLong(1, 2L);
            ps.setLong(2, 7L);
            ps.setLong(3, 7L);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) refs.add(rs.getLong("task_id") + ":" + rs.getString("task_name") + ":" + rs.getString("workflow_name"));
            }
        }
        assertEquals(List.of("101:t_read:wf_sales"), refs);

        String batch = sql(DorisClusterMapper.class, "selectActiveBatchSyncTasks", Long.class)
                .replace("#{spaceId}", "?");
        try (PreparedStatement ps = conn.prepareStatement(batch)) {
            for (long spaceId : List.of(7L, 8L)) {
                ps.setLong(1, spaceId);
                ps.setLong(2, spaceId);
                try (ResultSet rs = ps.executeQuery()) { assertEquals(spaceId == 8, rs.next()); }
            }
        }

        String dbSql = sql(DataTableMapper.class, "selectActiveClusterIdsByDbName", String.class).replace("#{dbName}", "?");
        List<Long> clusterIds = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(dbSql)) {
            ps.setString(1, "sales");
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) clusterIds.add(rs.getLong(1)); }
        }
        assertEquals(List.of(2L), clusterIds);
    }

    @Test
    void spaceSearchFiltersBeforeLimitAndUsesTheLocalName() throws Exception {
        String search = sql(DataTableMapper.class, "searchCandidates", String.class, Long.class)
                .replace("#{spaceId}", "?").replace("#{keyword}", "''");
        try (var q = conn.prepareStatement(search + " LIMIT 1")) {
            q.setLong(1, 8L);
            try (var rows = q.executeQuery()) {
                org.junit.jupiter.api.Assertions.assertTrue(rows.next());
                assertEquals(30L, rows.getLong("table_id"));
                assertEquals("other", rows.getString("cluster_name"));
            }
        }
    }

    @Test
    void softDeleteByClusterRemovesOnlyThatClustersTablesAndFieldsFromSearch() throws Exception {
        String searchSql = sql(DataTableMapper.class, "searchCandidates", String.class, Long.class).replace("#{spaceId}", "7").replace("#{keyword}", "?");
        assertEquals(1, countSearch(searchSql, "orders"));
        assertEquals(1, execUpdate(DataFieldMapper.class, "softDeleteByClusterId", 2L));
        assertEquals(1, execUpdate(DataTableMapper.class, "softDeleteByClusterId", 2L));
        assertEquals(0, countSearch(searchSql, "orders"));
        assertEquals(1, countSearch(searchSql, "users"));
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM data_field WHERE deleted = 0")) {
            rs.next();
            assertEquals(1, rs.getInt(1));
        }
    }

    private int execUpdate(Class<?> type, String method, long clusterId) throws Exception {
        String u = String.join("\n", type.getMethod(method, Long.class).getAnnotation(Update.class).value()).replace("#{clusterId}", "?");
        try (PreparedStatement ps = conn.prepareStatement(u)) { ps.setLong(1, clusterId); return ps.executeUpdate(); }
    }

    private int countSearch(String sql, String keyword) throws Exception {
        long params = sql.chars().filter(ch -> ch == '?').count();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 1; i <= params; i++) ps.setString(i, keyword);
            try (ResultSet rs = ps.executeQuery()) { int n = 0; while (rs.next()) n++; return n; }
        }
    }

    private static String sql(Class<?> type, String method, Class<?>... params) throws NoSuchMethodException {
        return String.join("\n", type.getMethod(method, params).getAnnotation(Select.class).value());
    }
}
