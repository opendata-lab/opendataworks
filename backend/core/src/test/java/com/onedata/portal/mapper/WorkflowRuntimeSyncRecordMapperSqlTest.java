package com.onedata.portal.mapper;

import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用内存 DuckDB 直接跑 {@link WorkflowRuntimeSyncRecordMapper} 注解里的生产 SQL，
 * 锁住运行态同步基线查询契约：按 dolphin_config_id 严格隔离、不命中 NULL/跨环境/失败记录，并按 created_at DESC, id DESC 取最新一条。
 */
@DisplayName("运行态同步记录基线查询 SQL(DuckDB)")
class WorkflowRuntimeSyncRecordMapperSqlTest {

    private Connection conn;

    @BeforeEach
    void setUp() throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        conn = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement st = conn.createStatement()) {
            st.execute(
                    "CREATE TABLE workflow_runtime_sync_record ("
                            + "id BIGINT, "
                            + "workflow_id BIGINT, "
                            + "dolphin_config_id BIGINT, "
                            + "project_code BIGINT, "
                            + "workflow_code BIGINT, "
                            + "snapshot_hash VARCHAR, "
                            + "snapshot_json VARCHAR, "
                            + "diff_json VARCHAR, "
                            + "version_id BIGINT, "
                            + "ingest_mode VARCHAR, "
                            + "raw_definition_json VARCHAR, "
                            + "status VARCHAR, "
                            + "error_code VARCHAR, "
                            + "error_message VARCHAR, "
                            + "operator VARCHAR, "
                            + "created_at TIMESTAMP)");

            // 工作流 50 在旧环境 (config=1) 的最新成功记录
            insertRow(st, 10L, 50L, 1L, 1L, 1001L, "hash_env1", "success", "2026-12-09 12:00:00");
            // 工作流 50 未能推导归属的存量 NULL 记录（时间更新，绝不能被任何具体环境命中）
            insertRow(st, 11L, 50L, null, 1L, 1001L, "hash_null", "success", "2026-12-09 12:05:00");
            // 工作流 50 在目标环境 (config=2) 的失败记录（绝不能作基线）
            insertRow(st, 12L, 50L, 2L, 1L, 1001L, "hash_env2_failed", "failed", "2026-12-09 12:10:00");
            // 其它工作流 60 在目标环境 (config=2) 的成功记录
            insertRow(st, 16L, 60L, 2L, 1L, 2002L, "hash_other_wf", "success", "2026-12-09 13:00:00");
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        if (conn != null) {
            conn.close();
        }
    }

    @Test
    @DisplayName("按 workflowId + dolphinConfigId 查询时不命中旧环境、NULL 和失败记录")
    void selectLatestSuccessByWorkflowAndConfigIsolatesEnvironmentAndNullRows() throws Exception {
        String sql = annotatedSql("selectLatestSuccessByWorkflowAndConfig", Long.class, Long.class);

        // 切到环境 2 且尚无环境 2 成功记录：必须为空，不命中 env1(10)、NULL(11)、failed(12)
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, 50L);
            ps.setLong(2, 2L);
            try (ResultSet rs = ps.executeQuery()) {
                assertFalse(rs.next(), "工作流切到环境 2 后尚无成功记录时，不得命中旧环境或 NULL 记录");
            }
        }

        // 环境 1 仍只命中自身成功记录 (10)，不命中时间更新的 NULL 记录 (11)
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, 50L);
            ps.setLong(2, 1L);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(10L, rs.getLong("id"));
                assertEquals(1L, rs.getLong("dolphin_config_id"));
                assertEquals("hash_env1", rs.getString("snapshot_hash"));
            }
        }

        // 为工作流 50 写入多条环境 2 成功记录：验证按 created_at DESC, id DESC 选出最新一条 (14)
        try (Statement st = conn.createStatement()) {
            insertRow(st, 15L, 50L, 2L, 1L, 1001L, "hash_env2_old", "success", "2026-12-09 10:00:00");
            insertRow(st, 13L, 50L, 2L, 1L, 1001L, "hash_env2_tie_1", "success", "2026-12-09 11:00:00");
            insertRow(st, 14L, 50L, 2L, 1L, 1001L, "hash_env2_tie_2", "success", "2026-12-09 11:00:00");
        }
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, 50L);
            ps.setLong(2, 2L);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(14L, rs.getLong("id"));
                assertEquals(2L, rs.getLong("dolphin_config_id"));
                assertEquals("hash_env2_tie_2", rs.getString("snapshot_hash"));
                assertFalse(rs.next(), "LIMIT 1 应只返回一行");
            }
        }
    }

    @Test
    @DisplayName("按 dolphinConfigId + projectCode + workflowCode 查询时严格隔离不同环境重号与 NULL 行")
    void selectLatestSuccessByCodeAndConfigIsolatesEnvironmentAndNullRows() throws Exception {
        String sql =
                annotatedSql(
                        "selectLatestSuccessByCodeAndConfig", Long.class, Long.class, Long.class);

        // 环境 2 在 (project=1, workflow=1001) 下只有 failed(12)，环境 1 有 success(10)，另有 NULL(11)
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, 2L);
            ps.setLong(2, 1L);
            ps.setLong(3, 1001L);
            try (ResultSet rs = ps.executeQuery()) {
                assertFalse(rs.next(), "环境 2 无成功记录时不得命中环境 1 或 NULL 记录");
            }
        }

        // 环境 1 命中自身记录 (10)
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, 1L);
            ps.setLong(2, 1L);
            ps.setLong(3, 1001L);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(10L, rs.getLong("id"));
                assertEquals(1L, rs.getLong("dolphin_config_id"));
            }
        }

        // 写入环境 2 的同编码成功记录（含同时间戳）
        try (Statement st = conn.createStatement()) {
            insertRow(st, 21L, null, 2L, 1L, 1001L, "hash_env2_code_1", "success", "2026-12-09 11:30:00");
            insertRow(st, 22L, null, 2L, 1L, 1001L, "hash_env2_code_2", "success", "2026-12-09 11:30:00");
        }
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, 2L);
            ps.setLong(2, 1L);
            ps.setLong(3, 1001L);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(22L, rs.getLong("id"));
                assertEquals("hash_env2_code_2", rs.getString("snapshot_hash"));
                assertFalse(rs.next(), "LIMIT 1 应只返回一行");
            }
        }
    }

    private static void insertRow(
            Statement st,
            long id,
            Long workflowId,
            Long dolphinConfigId,
            long projectCode,
            long workflowCode,
            String snapshotHash,
            String status,
            String createdAt)
            throws Exception {
        String wfVal = workflowId == null ? "NULL" : workflowId.toString();
        String cfgVal = dolphinConfigId == null ? "NULL" : dolphinConfigId.toString();
        st.execute(
                String.format(
                        "INSERT INTO workflow_runtime_sync_record VALUES "
                                + "(%d, %s, %s, %d, %d, '%s', '{}', '{}', NULL, 'export_only', '{}', '%s', NULL, NULL, 'tester', TIMESTAMP '%s')",
                        id, wfVal, cfgVal, projectCode, workflowCode, snapshotHash, status, createdAt));
    }

    /** 反射取出 mapper 方法上的真实 @Select SQL，保证测试锁住的是生产注解本身。 */
    private static String annotatedSql(String methodName, Class<?>... paramTypes)
            throws NoSuchMethodException {
        Select select =
                WorkflowRuntimeSyncRecordMapper.class
                        .getMethod(methodName, paramTypes)
                        .getAnnotation(Select.class);
        return String.join("\n", select.value()).replaceAll("#\\{[^}]+}", "?");
    }
}
