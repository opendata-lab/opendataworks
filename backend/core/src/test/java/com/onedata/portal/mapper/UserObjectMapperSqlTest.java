package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 内存 DuckDB 执行 UserObjectMapper 生产 SQL（按列更新、置空清理、排序与动态空间过滤）。 */
class UserObjectMapperSqlTest {

    private SqlSession session;
    private Configuration config;
    private UserObjectMapper mapper;

    @BeforeEach
    void setUp() throws SQLException {
        config = DuckDbMyBatisTestHelper.newConfiguration(UserObjectMapper.class);
        session = DuckDbMyBatisTestHelper.openSession(config);
        mapper = session.getMapper(UserObjectMapper.class);
        try (var st = session.getConnection().createStatement()) {
            st.execute("""
                    CREATE TABLE user_object_rel(
                        user_id BIGINT NOT NULL,
                        space_id BIGINT NOT NULL,
                        object_type VARCHAR NOT NULL,
                        object_id BIGINT NOT NULL,
                        last_visited_at TIMESTAMP,
                        favorited_at TIMESTAMP,
                        PRIMARY KEY (user_id, space_id, object_type, object_id))
                    """);
        }
    }

    @AfterEach
    void tearDown() {
        session.close();
    }

    @Test
    void columnUpdatesPreserveOtherColumnAndDeleteWhenBothNull() {
        LocalDateTime t1 = LocalDateTime.of(2026, 12, 17, 10, 0, 0);
        LocalDateTime t2 = LocalDateTime.of(2026, 12, 17, 11, 0, 0);
        LocalDateTime t3 = LocalDateTime.of(2026, 12, 17, 12, 0, 0);

        // 仅收藏未访问
        assertEquals(0, mapper.enableFavorite(5L, 1L, "TABLE", 100L, t1));
        assertEquals(1, mapper.insertRow(5L, 1L, "TABLE", 100L, null, t1));
        // 重复收藏保持原 favorited_at
        assertEquals(1, mapper.enableFavorite(5L, 1L, "TABLE", 100L, t2));
        var row = mapper.findOne(5L, 1L, "TABLE", 100L);
        assertNull(row.lastVisitedAt());
        assertEquals(t1, row.favoritedAt());

        // 取消收藏后两时间均空 -> 可删除
        assertEquals(1, mapper.clearFavorite(5L, 1L, "TABLE", 100L));
        assertEquals(1, mapper.deleteIfEmpty(5L, 1L, "TABLE", 100L));
        assertNull(mapper.findOne(5L, 1L, "TABLE", 100L));

        // 同时访问并收藏 -> 取消收藏保留访问时间且 deleteIfEmpty 不删行
        assertEquals(1, mapper.insertRow(5L, 1L, "WORKFLOW", 200L, t1, null));
        assertEquals(1, mapper.enableFavorite(5L, 1L, "WORKFLOW", 200L, t2));
        assertEquals(1, mapper.updateVisit(5L, 1L, "WORKFLOW", 200L, t3));
        assertEquals(1, mapper.clearFavorite(5L, 1L, "WORKFLOW", 200L));
        assertEquals(0, mapper.deleteIfEmpty(5L, 1L, "WORKFLOW", 200L));
        var kept = mapper.findOne(5L, 1L, "WORKFLOW", 200L);
        assertEquals(t3, kept.lastVisitedAt());
        assertNull(kept.favoritedAt());
    }

    @Test
    void listRecentFavoritesAndSpaceFilterExpandDynamicSql() {
        LocalDateTime t1 = LocalDateTime.of(2026, 12, 17, 9, 0, 0);
        LocalDateTime t2 = LocalDateTime.of(2026, 12, 17, 10, 0, 0);
        LocalDateTime t3 = LocalDateTime.of(2026, 12, 17, 11, 0, 0);
        mapper.insertRow(5L, 1L, "TABLE", 10L, t1, t2);
        mapper.insertRow(5L, 2L, "TABLE", 20L, t2, t1);
        mapper.insertRow(5L, 99L, "TABLE", 99L, t3, t3); // 已退出空间，不应出现在可读空间分页内
        mapper.insertRow(6L, 1L, "TABLE", 30L, t2, t2);

        BoundSql emptyRecentSql = config.getMappedStatement(UserObjectMapper.class.getName() + ".listRecent")
                .getBoundSql(Map.of("userId", 5L, "spaceIds", List.of(), "limit", 10, "offset", 0));
        assertTrue(emptyRecentSql.getSql().contains("1 = 0"));
        assertTrue(mapper.listRecent(5L, List.of(), 10, 0).isEmpty());
        assertTrue(mapper.listFavorites(5L, List.of(), 10, 0).isEmpty());

        assertEquals(List.of(20L, 10L), mapper.listRecent(5L, List.of(1L, 2L), 10, 0).stream().map(UserObjectMapper.Row::objectId).toList());
        assertEquals(List.of(10L), mapper.listRecent(5L, List.of(1L, 2L), 1, 1).stream().map(UserObjectMapper.Row::objectId).toList());
        assertEquals(List.of(10L, 20L), mapper.listFavorites(5L, List.of(1L, 2L), 10, 0).stream().map(UserObjectMapper.Row::objectId).toList());
        assertEquals(List.of(20L), mapper.listFavorites(5L, List.of(1L, 2L), 1, 1).stream().map(UserObjectMapper.Row::objectId).toList());

        BoundSql emptySql = config.getMappedStatement(UserObjectMapper.class.getName() + ".listFavoritesInSpaces")
                .getBoundSql(Map.of("userId", 5L, "spaceIds", List.of()));
        assertTrue(emptySql.getSql().contains("1 = 0"));
        assertTrue(mapper.listFavoritesInSpaces(5L, List.of()).isEmpty());

        var inSpace1 = mapper.listFavoritesInSpaces(5L, List.of(1L));
        assertEquals(List.of(10L), inSpace1.stream().map(UserObjectMapper.Row::objectId).toList());
    }
}
