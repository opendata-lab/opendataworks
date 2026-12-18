package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.ibatis.annotations.*;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.mapping.SqlSource;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.*;

/**
 * 用内存 DuckDB 直接执行 {@link NotificationMapper} 与 {@link SpaceDatasourceMapper#updateRoIsolationState}
 * 注解中的真实生产 SQL（动态 SQL 先由 MyBatis XMLLanguageDriver/BoundSql 展开空集合和多值分支）。
 */
@DisplayName("通知与只读隔离状态 Mapper SQL(DuckDB)")
class NotificationMapperSqlTest {
    private static final Pattern PARAM = Pattern.compile("#\\{[^}]+}");
    private Connection conn;

    @BeforeEach
    void setUp() throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        conn = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE notification_event (
                        id BIGINT, category VARCHAR, object_type VARCHAR, object_id BIGINT,
                        space_id BIGINT, occurrence_key VARCHAR, occurred_at TIMESTAMP,
                        detail_code VARCHAR, history_id BIGINT
                    )""");
            st.execute("""
                    CREATE TABLE notification_recipient_rel (
                        event_id BIGINT, user_id BIGINT, read_at TIMESTAMP
                    )""");
            st.execute("""
                    CREATE TABLE notification_preference (
                        user_id BIGINT, category VARCHAR, enabled INTEGER
                    )""");
            st.execute("""
                    CREATE TABLE space_datasource (
                        id BIGINT, ro_isolated INTEGER, ro_unisolated_since TIMESTAMP
                    )""");
            st.execute("""
                    INSERT INTO notification_event VALUES
                        (10, 'RUN_FAILED', 'RUN', 100, 1, 'RUN_FAILED:100:20261217010000000000', '2026-12-17 01:00:00', NULL, NULL),
                        (11, 'METADATA', 'SPACE_SOURCE', 200, 1, 'METADATA:SPACE_SOURCE:200:metadata:all::501', '2026-12-17 02:00:00', NULL, 501),
                        (12, 'METADATA', 'SPACE_SOURCE', 200, 1, 'METADATA:SPACE_SOURCE:200:metadata:all::502', '2026-12-17 03:00:00', NULL, 502)
                    """);
            st.execute("""
                    INSERT INTO notification_recipient_rel VALUES
                        (10, 5, NULL),
                        (11, 5, '2026-12-17 02:05:00'),
                        (12, 5, NULL),
                        (10, 6, NULL)
                    """);
            st.execute("INSERT INTO notification_preference VALUES (5, 'RUN_FAILED', 0), (6, 'RUN_FAILED', 1)");
            st.execute("INSERT INTO space_datasource VALUES (1, 0, '2026-12-17 01:00:00'), (2, 1, NULL)");
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        if (conn != null) conn.close();
    }

    @Test
    void inboxAndMarkReadPreserveFirstReadAtAndHandleEmptyOrMultiBatch() throws Exception {
        String inboxSql = toJdbc(selectSql(NotificationMapper.class, "selectInboxRows", Long.class));
        try (PreparedStatement ps = conn.prepareStatement(inboxSql)) {
            ps.setLong(1, 5L);
            try (ResultSet rs = ps.executeQuery()) {
                List<Long> ids = new ArrayList<>();
                while (rs.next()) ids.add(rs.getLong("event_id"));
                assertEquals(List.of(12L, 11L, 10L), ids);
            }
        }

        // First markRead sets read_at; second markRead preserves original read_at
        String markSql = toJdbc(updateSql(NotificationMapper.class, "markRead", Long.class, Long.class, LocalDateTime.class));
        Timestamp t1 = Timestamp.valueOf("2026-12-17 04:00:00");
        Timestamp t2 = Timestamp.valueOf("2026-12-17 05:00:00");
        try (PreparedStatement ps = conn.prepareStatement(markSql)) {
            ps.setTimestamp(1, t1); ps.setLong(2, 10L); ps.setLong(3, 5L);
            assertEquals(1, ps.executeUpdate());
            ps.setTimestamp(1, t2); ps.setLong(2, 10L); ps.setLong(3, 5L);
            assertEquals(1, ps.executeUpdate());
        }
        String singleSql = toJdbc(selectSql(NotificationMapper.class, "selectInboxRowByEventId", Long.class, Long.class));
        try (PreparedStatement ps = conn.prepareStatement(singleSql)) {
            ps.setLong(1, 5L); ps.setLong(2, 10L);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(t1, rs.getTimestamp("read_at"));
            }
        }

        // Dynamic markReadBatch: empty collection updates 0 rows, multi-value updates only unread rows
        String batchScript = updateSql(NotificationMapper.class, "markReadBatch", Long.class, Collection.class, LocalDateTime.class);
        assertEquals(0, execDynamicUpdate(batchScript, Map.of("userId", 5L, "eventIds", List.of(), "readAt", t2)));
        assertEquals(1, execDynamicUpdate(batchScript, Map.of("userId", 5L, "eventIds", List.of(10L, 11L, 12L), "readAt", t2)));
    }

    @Test
    void disabledPreferencesAndMetadataHistoryPurgeExpandDynamicSql() throws Exception {
        String disabledScript = selectSql(NotificationMapper.class, "selectDisabledUserIds", String.class, Collection.class);
        assertTrue(execDynamicSelectLongs(disabledScript, Map.of("category", "RUN_FAILED", "userIds", List.of())).isEmpty());
        assertEquals(List.of(5L), execDynamicSelectLongs(disabledScript, Map.of("category", "RUN_FAILED", "userIds", List.of(5L, 6L))));

        // Preference upsert (update then insert)
        String updPref = toJdbc(updateSql(NotificationMapper.class, "updatePreference", Long.class, String.class, int.class));
        String insPref = toJdbc(insertSql(NotificationMapper.class, "insertPreference", Long.class, String.class, int.class));
        try (PreparedStatement ps = conn.prepareStatement(updPref)) {
            ps.setInt(1, 0); ps.setLong(2, 5L); ps.setString(3, "QUALITY");
            assertEquals(0, ps.executeUpdate());
        }
        try (PreparedStatement ps = conn.prepareStatement(insPref)) {
            ps.setLong(1, 5L); ps.setString(2, "QUALITY"); ps.setInt(3, 0);
            assertEquals(1, ps.executeUpdate());
        }

        // Metadata history cleanup deletes recipients & events only for given historyIds
        String delRec = deleteSql(NotificationMapper.class, "deleteRecipientsByMetadataHistoryIds", Collection.class);
        String delEvt = deleteSql(NotificationMapper.class, "deleteEventsByMetadataHistoryIds", Collection.class);
        assertEquals(0, execDynamicUpdate(delRec, Map.of("historyIds", List.of())));
        assertEquals(0, execDynamicUpdate(delEvt, Map.of("historyIds", List.of())));
        assertEquals(1, execDynamicUpdate(delRec, Map.of("historyIds", List.of(501L))));
        assertEquals(1, execDynamicUpdate(delEvt, Map.of("historyIds", List.of(501L))));
    }

    @Test
    void roIsolationConditionalUpdatePreservesOriginalTimestampAndClearsOnRecovery() throws Exception {
        String sql = toJdbc(updateSql(SpaceDatasourceMapper.class, "updateRoIsolationState", Long.class, int.class, LocalDateTime.class));
        Timestamp tOrig = Timestamp.valueOf("2026-12-17 01:00:00");
        Timestamp tLater = Timestamp.valueOf("2026-12-17 06:00:00");
        // false -> false preserves original timestamp
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, 0); ps.setInt(2, 0); ps.setTimestamp(3, tLater); ps.setLong(4, 1L);
            assertEquals(1, ps.executeUpdate());
        }
        assertEquals(tOrig, queryTimestamp("SELECT ro_unisolated_since FROM space_datasource WHERE id = 1"));
        // false -> true clears timestamp
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, 1); ps.setInt(2, 1); ps.setNull(3, Types.TIMESTAMP); ps.setLong(4, 1L);
            assertEquals(1, ps.executeUpdate());
        }
        assertNull(queryTimestamp("SELECT ro_unisolated_since FROM space_datasource WHERE id = 1"));
        // true -> false sets new timestamp
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, 0); ps.setInt(2, 0); ps.setTimestamp(3, tLater); ps.setLong(4, 2L);
            assertEquals(1, ps.executeUpdate());
        }
        assertEquals(tLater, queryTimestamp("SELECT ro_unisolated_since FROM space_datasource WHERE id = 2"));
    }

    private Timestamp queryTimestamp(String sql) throws Exception {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            assertTrue(rs.next());
            return rs.getTimestamp(1);
        }
    }

    private int execDynamicUpdate(String script, Map<String, Object> params) throws Exception {
        BoundSql bound = expand(script, params);
        try (PreparedStatement ps = conn.prepareStatement(bound.getSql())) {
            bindParams(ps, bound, params);
            return ps.executeUpdate();
        }
    }

    private List<Long> execDynamicSelectLongs(String script, Map<String, Object> params) throws Exception {
        BoundSql bound = expand(script, params);
        try (PreparedStatement ps = conn.prepareStatement(bound.getSql())) {
            bindParams(ps, bound, params);
            try (ResultSet rs = ps.executeQuery()) {
                List<Long> res = new ArrayList<>();
                while (rs.next()) res.add(rs.getLong(1));
                return res;
            }
        }
    }

    private static BoundSql expand(String script, Map<String, Object> params) {
        Configuration cfg = new Configuration();
        SqlSource src = new XMLLanguageDriver().createSqlSource(cfg, script, Map.class);
        return src.getBoundSql(params);
    }

    private static void bindParams(PreparedStatement ps, BoundSql bound, Map<String, Object> params) throws Exception {
        List<ParameterMapping> mappings = bound.getParameterMappings();
        for (int i = 0; i < mappings.size(); i++) {
            String prop = mappings.get(i).getProperty();
            Object val = bound.hasAdditionalParameter(prop) ? bound.getAdditionalParameter(prop) : params.get(prop);
            if (val instanceof LocalDateTime dt) ps.setTimestamp(i + 1, Timestamp.valueOf(dt));
            else ps.setObject(i + 1, val);
        }
    }

    private static String selectSql(Class<?> type, String name, Class<?>... args) throws Exception {
        Method m = type.getMethod(name, args);
        return String.join("\n", m.getAnnotation(Select.class).value());
    }

    private static String updateSql(Class<?> type, String name, Class<?>... args) throws Exception {
        Method m = type.getMethod(name, args);
        return String.join("\n", m.getAnnotation(Update.class).value());
    }

    private static String insertSql(Class<?> type, String name, Class<?>... args) throws Exception {
        Method m = type.getMethod(name, args);
        return String.join("\n", m.getAnnotation(Insert.class).value());
    }

    private static String deleteSql(Class<?> type, String name, Class<?>... args) throws Exception {
        Method m = type.getMethod(name, args);
        return String.join("\n", m.getAnnotation(Delete.class).value());
    }

    private static String toJdbc(String sql) {
        Matcher m = PARAM.matcher(sql);
        return m.replaceAll("?");
    }
}
