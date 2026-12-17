package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.dto.TableSearchResult;
import com.onedata.portal.mapper.DataTableMapper;
import java.sql.SQLException;
import java.util.List;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GlobalTableSearchTest {
    private final DatasourceSubjectAccessService access = mock(DatasourceSubjectAccessService.class);
    private SqlSession session;
    private DataTableQueryService service;

    @BeforeEach
    void setUp() throws SQLException {
        PrincipalContextHolder.setContext(CurrentPrincipal.service(9L));
        PrincipalContextHolder.bindSpace(7L);
        // 由 MyBatis 直接执行生产 @Select，同时校验参数绑定和结果映射。
        var db = new UnpooledDataSource("org.duckdb.DuckDBDriver", "jdbc:duckdb:", null, null);
        var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), db));
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(DataTableMapper.class);
        session = new SqlSessionFactoryBuilder().build(config).openSession(true);
        service = new DataTableQueryService(null, null, null, null, null, null,
                session.getMapper(DataTableMapper.class), null, null, null, access, null);
        try (var s = session.getConnection().createStatement()) {
            s.execute("CREATE TABLE space_datasource(space_id BIGINT, cluster_id BIGINT, name VARCHAR, status VARCHAR)");
            s.execute("INSERT INTO space_datasource VALUES (7,1,'甲','active'),(7,2,'乙','active'),(7,3,'丙','active')");
            s.execute("CREATE TABLE doris_cluster(id BIGINT, cluster_name VARCHAR, deleted INTEGER)");
            s.execute("INSERT INTO doris_cluster VALUES (1,'生产',0),(2,'分析',0),(3,'其他',0)");
            s.execute("""
                    CREATE TABLE data_table(id BIGINT, cluster_id BIGINT, db_name VARCHAR, table_name VARCHAR,
                        table_comment VARCHAR, layer VARCHAR, owner VARCHAR, status VARCHAR, deleted INTEGER)
                    """);
            s.execute("""
                    CREATE TABLE data_field(id BIGINT, table_id BIGINT, field_name VARCHAR,
                        field_comment VARCHAR, deleted INTEGER)
                    """);
        }
    }

    @AfterEach
    void close() {
        PrincipalContextHolder.clear();
        session.close();
    }

    private void seed() throws SQLException {
        try (var s = session.getConnection().createStatement()) {
            s.execute("""
                    INSERT INTO data_table VALUES
                    (1,1,'dw','dw.orders','销售','DWD','王','active',0),
                    (2,2,'dw','orders','订单金额汇总','ODS','张','active',0),
                    (3,3,'dw','orders','订单金额','DWD','李','inactive',0),
                    (4,3,'dw','old','订单金额','DWD','李','deprecated',0),
                    (5,3,'dw','gone','订单金额','DWD','李','active',1),
                    (6,3,'dw','other',NULL,'DWD','李','active',0)
                    """);
            s.execute("""
                    INSERT INTO data_field VALUES
                    (1,1,'amount','订单金额（元）',0),(2,1,'amount_usd','订单金额（美元）',0),
                    (3,1,'secret','订单金额原始值',0),(4,6,'removed','订单金额',1)
                    """);
        }
    }

    @Test
    void matchesOnlyVisibleFieldsAndActiveTables() throws SQLException {
        seed();
        when(access.isVisible(anyLong(), anyString(), anyString())).thenReturn(true);
        when(access.isColumnVisible(eq(1L), eq("dw"), eq("orders"), startsWith("amount"))).thenReturn(true);
        var results = service.globalSearch(" 订单金额 ");
        assertEquals(2, results.size());
        var detail = results.stream().filter(r -> r.clusterId() == 1).findFirst().orElseThrow();
        assertEquals(List.of(new TableSearchResult.Field("amount", false, "订单金额（元）"),
                new TableSearchResult.Field("amount_usd", false, "订单金额（美元）")), detail.fields());
        assertTrue(results.stream().anyMatch(r -> "订单金额汇总".equals(r.tableComment())));
        assertTrue(service.globalSearch("原始值").isEmpty());
        var names = service.globalSearch("ORDERS");
        assertEquals(2, names.size());
        assertTrue(names.stream().allMatch(TableSearchResult::tableNameHit));
        assertTrue(service.globalSearch("_").get(0).fields().get(0).fieldNameHit());
        assertTrue(service.globalSearch("%").isEmpty());
        verify(access, never()).isVisible(eq(3L), anyString(), anyString());
    }

    @Test
    void eachPrincipalSeesOnlyTheirTableIncludingAdmin() throws SQLException {
        seed();
        when(access.isVisible(anyLong(), eq("dw"), eq("orders"))).thenAnswer(call ->
                PrincipalContextHolder.require().getSubjectId().equals(call.getArgument(0)));
        when(access.isColumnVisible(1L, "dw", "orders", "amount")).thenReturn(true);
        for (long id : List.of(1L, 2L)) {
            var user = new CurrentPrincipal(String.valueOf(id), "u" + id, id == 1 ? "admin" : "user", "local");
            var results = PrincipalContextHolder.runWith(user, () -> { PrincipalContextHolder.bindSpace(7L); return service.globalSearch("订单金额"); });
            assertEquals(List.of(id), results.stream().map(TableSearchResult::tableId).toList());
        }
    }

    @Test
    void failedEnumerationDoesNotHideOtherSources() throws SQLException {
        seed();
        when(access.isVisible(1L, "dw", "orders")).thenThrow(new RuntimeException(new SQLException()));
        when(access.isVisible(2L, "dw", "orders")).thenReturn(true);
        assertEquals(List.of(2L), service.globalSearch("订单金额").stream().map(TableSearchResult::tableId).toList());
    }

    @Test
    void searchesFiveThousandTablesAndFiftyThousandFields() throws SQLException {
        try (var s = session.getConnection().createStatement()) {
            s.execute("""
                    INSERT INTO data_table SELECT i, 1 + i % 3, 'dw', 't_' || i, '销售', 'DWD', '王', 'active', 0
                    FROM range(5000) AS t(i)
                    """);
            s.execute("""
                    INSERT INTO data_field SELECT i, i // 10, 'f_' || i,
                    CASE WHEN i % 100 = 0 THEN '订单金额' ELSE '其他字段' END, 0 FROM range(50000) AS f(i)
                    """);
        }
        when(access.isVisible(anyLong(), anyString(), anyString())).thenReturn(true);
        when(access.isColumnVisible(anyLong(), anyString(), anyString(), anyString())).thenReturn(true);
        long start = System.nanoTime();
        var results = service.globalSearch("订单金额");
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.println("Global search (DuckDB, mocked visibility): " + ms + " ms");
        assertEquals(500, results.size());
        assertTrue(ms < 1000, "耗时 " + ms + " ms");
    }
}
