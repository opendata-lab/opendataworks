package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 用内存 DuckDB 验证两件事：
 * <ol>
 *   <li>锁死 {@link DorisClusterMapper#findActiveEndpointConflict} 生产注解 SQL 契约；
 *   <li>读取真实 Flyway 迁移 {@code V67__doris_cluster_active_endpoint_unique_key.sql}，
 *       验证其虚拟生成列表达式与「仅活跃行唯一、排除软删除、区分 PostgreSQL 数据库」语义，
 *       并证明存量库存在多条软删除重复记录时唯一索引仍可成功创建。
 * </ol>
 */
@DisplayName("数据源活跃端点唯一键 SQL 与 V67 迁移语义(DuckDB)")
class DorisClusterEndpointSqlTest {

    private static final String V67_RELATIVE =
            "app/src/main/resources/db/migration/V67__doris_cluster_active_endpoint_unique_key.sql";

    private Connection conn;

    @BeforeEach
    void setUp() throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        conn = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement st = conn.createStatement()) {
            st.execute(
                    "CREATE TABLE doris_cluster ("
                            + "id BIGINT PRIMARY KEY, "
                            + "cluster_name VARCHAR, "
                            + "source_type VARCHAR, "
                            + "database_name VARCHAR, "
                            + "fe_host VARCHAR, "
                            + "fe_port INTEGER, "
                            + "deleted INTEGER)");

            // 已删除的重复历史记录（同坐标两条 deleted=1），模拟存量库历史软删除重复行
            st.execute(
                    "INSERT INTO doris_cluster VALUES "
                            + "(1, '旧 Doris-1', 'DORIS', NULL, '10.0.0.10', 9030, 1), "
                            + "(2, '旧 Doris-2', 'DORIS', '', '10.0.0.10', 9030, 1)");
            // 软删除后同坐标重建的活跃 Doris
            st.execute(
                    "INSERT INTO doris_cluster VALUES "
                            + "(3, '新 Doris', 'DORIS', 'ignored_db', '10.0.0.10', 9030, 0)");
            // 同主机同端口的活跃 MySQL（不同 source_type）
            st.execute(
                    "INSERT INTO doris_cluster VALUES "
                            + "(4, '业务 MySQL', 'MYSQL', 'legacy_opt', '10.0.0.10', 9030, 0)");
            // 同一 PostgreSQL 实例上的两个不同数据库，以及一个已删除的同库历史记录
            st.execute(
                    "INSERT INTO doris_cluster VALUES "
                            + "(5, 'PG 订单库旧记录', 'POSTGRESQL', 'orders', 'pg.internal', 5432, 1), "
                            + "(6, 'PG 订单库', 'POSTGRESQL', 'orders', 'pg.internal', 5432, 0), "
                            + "(7, 'PG 报表库', 'POSTGRESQL', 'analytics', 'pg.internal', 5432, 0)");
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        if (conn != null) {
            conn.close();
        }
    }

    @Test
    @DisplayName("findActiveEndpointConflict 忽略已删除行、区分类型与 PG 数据库并排除自身")
    void findActiveEndpointConflictMatchesOnlyActiveRows() throws Exception {
        // 1. 活跃 Doris 冲突（忽略大小写与非 PG 引擎的 database_name）
        ConflictRow dorisConflict = queryConflict("DORIS", "10.0.0.10", 9030, "", null);
        assertNotNull(dorisConflict);
        assertEquals(3L, dorisConflict.id);
        assertEquals("新 Doris", dorisConflict.clusterName);

        // 2. 更新自身时传入 excludeId，不报冲突
        assertNull(queryConflict("DORIS", "10.0.0.10", 9030, "", 3L));

        // 3. 活跃 MySQL 即使库里曾填过可选 database_name，也按空串参与唯一性判定
        ConflictRow mysqlConflict = queryConflict("MYSQL", "10.0.0.10", 9030, "", null);
        assertNotNull(mysqlConflict);
        assertEquals(4L, mysqlConflict.id);
        assertEquals("业务 MySQL", mysqlConflict.clusterName);

        // 4. PostgreSQL 同主机同端口不同库不冲突，同库冲突（主机大小写不敏感）
        assertNull(queryConflict("POSTGRESQL", "PG.INTERNAL", 5432, "billing", null));

        ConflictRow pgOrders = queryConflict("POSTGRESQL", "PG.INTERNAL", 5432, "orders", null);
        assertNotNull(pgOrders);
        assertEquals(6L, pgOrders.id);
        assertEquals("PG 订单库", pgOrders.clusterName);

        // 5. 更新 PG 报表库为 orders 时（excludeId=7）命中 PG 订单库（id=6）
        ConflictRow pgUpdateCollision =
                queryConflict("POSTGRESQL", "pg.internal", 5432, "orders", 7L);
        assertNotNull(pgUpdateCollision);
        assertEquals(6L, pgUpdateCollision.id);
        assertEquals("PG 订单库", pgUpdateCollision.clusterName);

        // 6. 软删除 PG 订单库后，同坐标不再冲突
        try (Statement st = conn.createStatement()) {
            st.execute("UPDATE doris_cluster SET deleted = 1 WHERE id = 6");
        }
        assertNull(queryConflict("POSTGRESQL", "pg.internal", 5432, "orders", null));
    }

    @Test
    @DisplayName("V67 迁移结构与生成列表达式允许存量软删除重复行、区分 PG 数据库并拦截活跃重复")
    void v66MigrationExpressionsAndActiveOnlyUniqueness() throws Exception {
        String v67Sql = Files.readString(resolveV67Path(), StandardCharsets.UTF_8);

        assertTrue(v67Sql.contains("DROP INDEX `uk_cluster_host_port`"), "应删除旧唯一索引");
        assertTrue(
                v67Sql.contains("ADD UNIQUE KEY `uk_doris_cluster_active_endpoint`"),
                "应创建新的活跃端点唯一索引");

        String activeFlagExpr = extractGeneratedExpr(v67Sql, "active_flag");
        String endpointDbExpr = extractGeneratedExpr(v67Sql, "endpoint_database_name");

        // 用 V67 的真实生成列表达式在 DuckDB 中物化校验表，模拟存量库（含多条软删除重复行）建唯一索引
        try (Statement st = conn.createStatement()) {
            st.execute(
                    "CREATE TABLE doris_cluster_migrated AS "
                            + "SELECT id, source_type, fe_host, fe_port, "
                            + endpointDbExpr
                            + " AS endpoint_database_name, "
                            + activeFlagExpr
                            + " AS active_flag "
                            + "FROM doris_cluster");

            // 存量库含 id=1,2 两条同坐标软删除记录与 id=3 活跃记录，建唯一索引必须成功
            st.execute(
                    "CREATE UNIQUE INDEX uk_doris_cluster_active_endpoint "
                            + "ON doris_cluster_migrated "
                            + "(source_type, fe_host, fe_port, endpoint_database_name, active_flag)");

            // 校验已删除行 active_flag 为 NULL，活跃行为 1
            try (ResultSet rs =
                    st.executeQuery(
                            "SELECT id, endpoint_database_name, active_flag "
                                    + "FROM doris_cluster_migrated ORDER BY id")) {
                while (rs.next()) {
                    long id = rs.getLong("id");
                    String endpointDb = rs.getString("endpoint_database_name");
                    Object activeFlag = rs.getObject("active_flag");
                    if (id == 1L || id == 2L || id == 5L) {
                        assertNull(activeFlag, "已删除记录 active_flag 必须为 NULL: id=" + id);
                    } else {
                        assertEquals(1, ((Number) activeFlag).intValue(), "活跃记录 active_flag 必须为 1: id=" + id);
                    }
                    if (id == 3L || id == 4L) {
                        assertEquals("", endpointDb, "非 PG 引擎 endpoint_database_name 必须为空串: id=" + id);
                    } else if (id == 6L) {
                        assertEquals("orders", endpointDb);
                    } else if (id == 7L) {
                        assertEquals("analytics", endpointDb);
                    }
                }
            }

            // 活跃重复（同 DORIS、同 PG 库、同 MYSQL）必须被唯一索引拒绝
            assertThrows(
                    SQLException.class,
                    () ->
                            exec(
                                    "INSERT INTO doris_cluster_migrated VALUES "
                                            + "(100, 'DORIS', '10.0.0.10', 9030, '', 1)"));
            assertThrows(
                    SQLException.class,
                    () ->
                            exec(
                                    "INSERT INTO doris_cluster_migrated VALUES "
                                            + "(101, 'POSTGRESQL', 'pg.internal', 5432, 'orders', 1)"));

            // PG 同主机同端口新库允许插入
            exec(
                    "INSERT INTO doris_cluster_migrated VALUES "
                            + "(102, 'POSTGRESQL', 'pg.internal', 5432, 'crm', 1)");

            // 再插入一条软删除同坐标记录允许共存（active_flag IS NULL）
            exec(
                    "INSERT INTO doris_cluster_migrated VALUES "
                            + "(103, 'DORIS', '10.0.0.10', 9030, '', NULL)");

            // 软删除活跃记录 id=3（active_flag 置 NULL）后，同坐标可重新添加新记录 id=104
            exec("UPDATE doris_cluster_migrated SET active_flag = NULL WHERE id = 3");
            exec(
                    "INSERT INTO doris_cluster_migrated VALUES "
                            + "(104, 'DORIS', '10.0.0.10', 9030, '', 1)");
        }
    }

    private void exec(String sql) throws SQLException {
        try (Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }

    private ConflictRow queryConflict(
            String sourceType, String feHost, int fePort, String databaseName, Long excludeId)
            throws Exception {
        String sql =
                annotatedSql()
                        .replace("#{sourceType}", "?")
                        .replace("#{feHost}", "?")
                        .replace("#{fePort}", "?")
                        .replace("#{databaseName}", "?")
                        .replace("#{excludeId}", "?");
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, sourceType);
            ps.setString(2, feHost);
            ps.setInt(3, fePort);
            ps.setString(4, databaseName);
            if (excludeId == null) {
                ps.setNull(5, Types.BIGINT);
                ps.setNull(6, Types.BIGINT);
            } else {
                ps.setLong(5, excludeId);
                ps.setLong(6, excludeId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new ConflictRow(rs.getLong("id"), rs.getString("cluster_name"));
            }
        }
    }

    private static String annotatedSql() throws NoSuchMethodException {
        Select select =
                DorisClusterMapper.class
                        .getMethod(
                                "findActiveEndpointConflict",
                                String.class,
                                String.class,
                                Integer.class,
                                String.class,
                                Long.class)
                        .getAnnotation(Select.class);
        return String.join("\n", select.value());
    }

    private static Path resolveV67Path() {
        Path fromCore = Paths.get("..", V67_RELATIVE).normalize();
        if (Files.exists(fromCore)) {
            return fromCore;
        }
        Path fromBackend = Paths.get(V67_RELATIVE).normalize();
        if (Files.exists(fromBackend)) {
            return fromBackend;
        }
        Path fromRepoRoot = Paths.get("backend", V67_RELATIVE).normalize();
        assertTrue(Files.exists(fromRepoRoot), "找不到迁移文件: " + V67_RELATIVE);
        return fromRepoRoot;
    }

    private static String extractGeneratedExpr(String sql, String columnName) {
        Pattern pattern =
                Pattern.compile(
                        "ADD COLUMN `"
                                + Pattern.quote(columnName)
                                + "`\\s+[A-Z]+(?:\\(\\d+\\))?\\s+GENERATED ALWAYS AS \\((.+?)\\)\\s+VIRTUAL",
                        Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
        Matcher matcher = pattern.matcher(sql);
        assertTrue(matcher.find(), "V67 中未找到虚拟生成列定义: " + columnName);
        return matcher.group(1).replace("`", "").trim();
    }

    private static final class ConflictRow {
        private final long id;
        private final String clusterName;

        private ConflictRow(long id, String clusterName) {
            this.id = id;
            this.clusterName = clusterName;
        }
    }
}
