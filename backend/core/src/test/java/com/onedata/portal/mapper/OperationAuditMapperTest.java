package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.*;

import com.onedata.portal.mapper.OperationAuditMapper.QueryFilter;
import java.lang.reflect.Method;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.mapping.SqlSource;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.*;

/** 用内存 DuckDB 执行 {@link OperationAuditMapper} 真实生产 SQL，验证空间过滤、计数、同秒排序与 180 天清理。 */
@DisplayName("操作审计 Mapper SQL (DuckDB)")
class OperationAuditMapperTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 28, 10, 0, 0);
    private Connection conn;

    @BeforeEach
    void setUp() throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        conn = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE operation_audit (
                        id BIGINT, request_id VARCHAR, occurred_at TIMESTAMP,
                        actor_type VARCHAR, actor_id BIGINT, actor_name VARCHAR,
                        on_behalf_id BIGINT, on_behalf_name VARCHAR,
                        source VARCHAR, tool_name VARCHAR, ip VARCHAR,
                        space_id BIGINT, space_name VARCHAR,
                        category VARCHAR, action VARCHAR,
                        object_type VARCHAR, object_id VARCHAR, object_name VARCHAR,
                        result VARCHAR, reason_code VARCHAR, changes VARCHAR, summary VARCHAR
                    )""");
            st.execute("""
                    INSERT INTO operation_audit VALUES
                        (101, 'req-101', '2026-12-28 09:30:00', 'USER', 5, 'zhangmin', NULL, NULL,
                         'PORTAL', NULL, '10.0.0.1', 1, '交易', 'MEMBER', 'MEMBER_UPDATE_ROLE',
                         'SPACE_MEMBER', 'USER:10', '李雷', 'SUCCESS', NULL, NULL, NULL),
                        (102, 'req-102', '2026-12-28 09:30:00', 'SERVICE', 9, 'svc-agent', 5, 'zhangmin',
                         'MCP', 'odw_publish_workflow', '10.0.0.2', 1, '交易', 'WORKFLOW', 'WORKFLOW_PUBLISH',
                         'WORKFLOW', '88', 'dws_trade_daily', 'DENIED', 'FORBIDDEN', NULL, NULL),
                        (103, 'req-103', '2026-12-28 09:30:00', 'USER', 6, 'wangfang', NULL, NULL,
                         'PORTAL', NULL, '10.0.0.3', 1, '交易', 'EXPORT', 'DATA_EXPORT',
                         'TABLE', '12', 'ods_order_raw', 'FAILED', 'TIMEOUT', NULL, NULL),
                        (104, 'req-104', '2026-12-28 09:31:00', 'USER', 5, 'zhangmin', NULL, NULL,
                         'PORTAL', NULL, '10.0.0.1', 2, '用户', 'MEMBER', 'MEMBER_ADD',
                         'SPACE_MEMBER', 'USER:11', '韩梅梅', 'SUCCESS', NULL, NULL, NULL),
                        (105, 'req-105', '2026-12-28 09:32:00', 'SYSTEM', NULL, '系统', NULL, NULL,
                         'SYSTEM', NULL, NULL, NULL, NULL, 'TABLE', 'TABLE_AUTO_PURGE',
                         'TABLE', '99', 'ods_tmp', 'SUCCESS', NULL, NULL, NULL),
                        (106, 'req-keep-180', '2026-07-01 10:00:00', 'USER', 5, 'zhangmin', NULL, NULL,
                         'PORTAL', NULL, '10.0.0.1', 1, '交易', 'MEMBER', 'MEMBER_ADD',
                         'SPACE_MEMBER', 'USER:12', '边界表', 'SUCCESS', NULL, NULL, NULL),
                        (107, 'req-drop-180', '2026-07-01 09:59:59', 'USER', 5, 'zhangmin', NULL, NULL,
                         'PORTAL', NULL, '10.0.0.1', 1, '交易', 'MEMBER', 'MEMBER_ADD',
                         'SPACE_MEMBER', 'USER:13', '过期表', 'SUCCESS', NULL, NULL, NULL)
                    """);
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        if (conn != null) conn.close();
    }

    @Test
    void spaceFilteringCountsAndSameSecondOrdering() throws Exception {
        String pageSql = selectSql("selectPage", QueryFilter.class);
        String countsSql = selectSql("selectCounts", QueryFilter.class);

        // Space 1 in last 7 days: ids 103, 102, 101 all share 09:30:00 -> ordered by id DESC
        QueryFilter f = new QueryFilter();
        f.setFrom(NOW.minusDays(7));
        f.setSpaceId(1L);
        f.setCurrentUserId(5L);
        f.setQuick("all");
        f.setLimit(20);
        f.setOffset(0);

        assertEquals(List.of(103L, 102L, 101L), queryIds(pageSql, Map.of("q", f)));
        long[] counts = queryCounts(countsSql, Map.of("q", f));
        assertArrayEquals(new long[]{3, 2, 2}, counts); // all=3, bad(FAILED+DENIED)=2, mine(actor=5 + onBehalf=5)=2

        // quick=bad returns 103 (FAILED) and 102 (DENIED), while counts remain unaffected by quick
        f.setQuick("bad");
        assertEquals(List.of(103L, 102L), queryIds(pageSql, Map.of("q", f)));
        assertArrayEquals(new long[]{3, 2, 2}, queryCounts(countsSql, Map.of("q", f)));

        // quick=mine matches direct USER 5 (101) AND delegated on_behalf_id=5 (102)
        f.setQuick("mine");
        assertEquals(List.of(102L, 101L), queryIds(pageSql, Map.of("q", f)));

        // Platform-only filter matches space_id IS NULL (105)
        QueryFilter platformOnly = new QueryFilter();
        platformOnly.setFrom(NOW.minusDays(7));
        platformOnly.setPlatformOnly(true);
        platformOnly.setCurrentUserId(5L);
        platformOnly.setQuick("all");
        platformOnly.setLimit(20);
        platformOnly.setOffset(0);
        assertEquals(List.of(105L), queryIds(pageSql, Map.of("q", platformOnly)));

        // Keyword q matches request_id or object_name, and actor matches actor_name or on_behalf_name
        QueryFilter search = new QueryFilter();
        search.setFrom(NOW.minusDays(7));
        search.setActorPattern("%zhangmin%");
        search.setQPattern("%dws_trade%");
        search.setCurrentUserId(5L);
        search.setQuick("all");
        search.setLimit(20);
        search.setOffset(0);
        assertEquals(List.of(102L), queryIds(pageSql, Map.of("q", search)));

        // Keyset cursor pagination handles same-second ties deterministically (after 102 -> only 101)
        QueryFilter cursor = new QueryFilter();
        cursor.setFrom(NOW.minusDays(7));
        cursor.setSpaceId(1L);
        cursor.setCurrentUserId(5L);
        cursor.setQuick("all");
        cursor.setCursorOccurredAt(LocalDateTime.of(2026, 12, 28, 9, 30, 0));
        cursor.setCursorId(102L);
        cursor.setLimit(20);
        cursor.setOffset(0);
        assertEquals(List.of(101L), queryIds(pageSql, Map.of("q", cursor)));
    }

    @Test
    void retention180DayBoundaryForListDetailAndBatchPurge() throws Exception {
        LocalDateTime cutoff = NOW.minusDays(180); // 2026-07-01 10:00:00
        String pageSql = selectSql("selectPage", QueryFilter.class);
        String detailSql = selectSql("selectVisibleById", Long.class, Long.class, LocalDateTime.class);
        String expiredSql = selectSql("selectExpiredIds", LocalDateTime.class, int.class);
        String deleteSql = deleteSql("deleteByIds", Collection.class);

        // List with from=cutoff includes exact 180d (106) and excludes 180d+1s (107)
        QueryFilter f = new QueryFilter();
        f.setFrom(cutoff);
        f.setSpaceId(1L);
        f.setCurrentUserId(5L);
        f.setQuick("all");
        f.setLimit(20);
        f.setOffset(0);
        assertEquals(List.of(103L, 102L, 101L, 106L), queryIds(pageSql, Map.of("q", f)));

        // Detail: 106 visible in space 1, 107 invisible (too old), 104 invisible in space 1 (wrong space)
        assertEquals(List.of(106L), queryIds(detailSql, params("id", 106L, "spaceId", 1L, "minOccurredAt", cutoff)));
        assertTrue(queryIds(detailSql, params("id", 107L, "spaceId", 1L, "minOccurredAt", cutoff)).isEmpty());
        assertTrue(queryIds(detailSql, params("id", 104L, "spaceId", 1L, "minOccurredAt", cutoff)).isEmpty());
        assertEquals(List.of(104L), queryIds(detailSql, params("id", 104L, "spaceId", null, "minOccurredAt", cutoff)));

        // Purge selects only 107 (< cutoff); deleteByIds handles empty safely and removes 107 while keeping 106
        List<Long> expired = querySimpleLongs(expiredSql, cutoff, 100);
        assertEquals(List.of(107L), expired);
        assertEquals(0, execUpdate(deleteSql, Map.of("ids", List.of())));
        assertEquals(1, execUpdate(deleteSql, Map.of("ids", expired)));
        assertTrue(querySimpleLongs(expiredSql, cutoff, 100).isEmpty());
        assertEquals(List.of(106L), queryIds(detailSql, params("id", 106L, "spaceId", 1L, "minOccurredAt", cutoff)));
    }

    @Test
    void selectLatestSoftDeleteSpacePicksNewestSuccessfulSoftDeleteWithSpace() throws Exception {
        try (Statement st = conn.createStatement()) {
            st.execute("""
                    INSERT INTO operation_audit VALUES
                        (201, 'r201', '2026-12-20 10:00:00', 'USER', 5, 'alice', NULL, NULL,
                         'PORTAL', NULL, '10.0.0.1', 1, '旧空间', 'TABLE', 'TABLE_SOFT_DELETE',
                         'TABLE', '55', 'dw.t1', 'SUCCESS', NULL, NULL, NULL),
                        (202, 'r202', '2026-12-20 10:05:00', 'USER', 5, 'alice', NULL, NULL,
                         'PORTAL', NULL, '10.0.0.1', 2, '新空间', 'TABLE', 'TABLE_SOFT_DELETE',
                         'TABLE', '55', 'dw.t1', 'SUCCESS', NULL, NULL, NULL),
                        (203, 'r203', '2026-12-20 10:10:00', 'USER', 5, 'alice', NULL, NULL,
                         'PORTAL', NULL, '10.0.0.1', 3, '失败空间', 'TABLE', 'TABLE_SOFT_DELETE',
                         'TABLE', '55', 'dw.t1', 'FAILED', 'INTERNAL_ERROR', NULL, NULL)""");
        }
        String sql = selectSql("selectLatestSoftDeleteSpace", String.class).replaceAll("#\\{[^}]+}", "?");
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, "55");
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(2L, rs.getLong("space_id"));
                assertEquals("新空间", rs.getString("space_name"));
            }
            ps.setString(1, "999");
            try (ResultSet rs = ps.executeQuery()) {
                assertFalse(rs.next());
            }
        }
    }

    private static Map<String, Object> params(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private List<Long> queryIds(String script, Map<String, Object> params) throws Exception {
        Configuration cfg = new Configuration();
        BoundSql bound = expand(cfg, script, params);
        try (PreparedStatement ps = conn.prepareStatement(bound.getSql())) {
            bind(cfg, ps, bound, params);
            try (ResultSet rs = ps.executeQuery()) {
                List<Long> ids = new ArrayList<>();
                while (rs.next()) ids.add(rs.getLong("id"));
                return ids;
            }
        }
    }

    private long[] queryCounts(String script, Map<String, Object> params) throws Exception {
        Configuration cfg = new Configuration();
        BoundSql bound = expand(cfg, script, params);
        try (PreparedStatement ps = conn.prepareStatement(bound.getSql())) {
            bind(cfg, ps, bound, params);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return new long[]{rs.getLong("all_count"), rs.getLong("bad_count"), rs.getLong("mine_count")};
            }
        }
    }

    private List<Long> querySimpleLongs(String sql, LocalDateTime cutoff, int limit) throws Exception {
        String jdbcSql = sql.replaceAll("#\\{[^}]+}", "?");
        try (PreparedStatement ps = conn.prepareStatement(jdbcSql)) {
            ps.setTimestamp(1, Timestamp.valueOf(cutoff));
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                List<Long> ids = new ArrayList<>();
                while (rs.next()) ids.add(rs.getLong(1));
                return ids;
            }
        }
    }

    private int execUpdate(String script, Map<String, Object> params) throws Exception {
        Configuration cfg = new Configuration();
        BoundSql bound = expand(cfg, script, params);
        try (PreparedStatement ps = conn.prepareStatement(bound.getSql())) {
            bind(cfg, ps, bound, params);
            return ps.executeUpdate();
        }
    }

    private static BoundSql expand(Configuration cfg, String script, Map<String, Object> params) {
        SqlSource src = new XMLLanguageDriver().createSqlSource(cfg, script, Map.class);
        return src.getBoundSql(params);
    }

    private static void bind(Configuration cfg, PreparedStatement ps, BoundSql bound, Map<String, Object> params)
            throws Exception {
        MetaObject meta = cfg.newMetaObject(params);
        List<ParameterMapping> mappings = bound.getParameterMappings();
        for (int i = 0; i < mappings.size(); i++) {
            String prop = mappings.get(i).getProperty();
            Object val = bound.hasAdditionalParameter(prop) ? bound.getAdditionalParameter(prop) : meta.getValue(prop);
            if (val instanceof LocalDateTime dt) ps.setTimestamp(i + 1, Timestamp.valueOf(dt));
            else ps.setObject(i + 1, val);
        }
    }

    private static String selectSql(String name, Class<?>... args) throws Exception {
        Method m = OperationAuditMapper.class.getMethod(name, args);
        return String.join("\n", m.getAnnotation(Select.class).value());
    }

    private static String deleteSql(String name, Class<?>... args) throws Exception {
        Method m = OperationAuditMapper.class.getMethod(name, args);
        return String.join("\n", m.getAnnotation(Delete.class).value());
    }
}
