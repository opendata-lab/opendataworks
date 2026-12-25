package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.portal.ObjectRef;
import com.onedata.portal.dto.portal.PortalSearchDtos.*;
import com.onedata.portal.mapper.PortalSearchMapper;
import com.onedata.portal.mapper.UserObjectMapper;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PortalSearchServiceTest {

    private final SpaceAccessService spaces = mock(SpaceAccessService.class);
    private final DatasourceSubjectAccessService datasourceAccess = mock(DatasourceSubjectAccessService.class);
    private SqlSession session;
    private UserObjectMapper userObjectMapper;
    private PortalSearchService service;

    @BeforeEach
    void setUp() throws SQLException {
        var config = com.onedata.portal.mapper.DuckDbMyBatisTestHelper.newConfiguration(
                PortalSearchMapper.class, UserObjectMapper.class);
        session = com.onedata.portal.mapper.DuckDbMyBatisTestHelper.openSession(config);
        userObjectMapper = session.getMapper(UserObjectMapper.class);
        service = new PortalSearchService(
                spaces, datasourceAccess, session.getMapper(PortalSearchMapper.class), userObjectMapper);

        when(spaces.inSpace(anyLong(), any())).thenAnswer(inv -> {
            Long sid = inv.getArgument(0);
            Supplier<?> supplier = inv.getArgument(1);
            return PrincipalContextHolder.runWith(PrincipalContextHolder.require(), () -> {
                PrincipalContextHolder.bindSpace(sid);
                return supplier.get();
            });
        });

        try (var st = session.getConnection().createStatement()) {
            st.execute("CREATE TABLE space(id BIGINT, name VARCHAR)");
            st.execute("INSERT INTO space VALUES (1,'空间A'),(2,'空间B'),(3,'空间C')");
            st.execute("CREATE TABLE doris_cluster(id BIGINT, cluster_name VARCHAR, deleted INTEGER)");
            st.execute("INSERT INTO doris_cluster VALUES (10,'集群1',0),(20,'集群2',0),(30,'故障集群',0)");
            st.execute("CREATE TABLE space_datasource(id BIGINT, space_id BIGINT, cluster_id BIGINT, name VARCHAR, status VARCHAR)");
            st.execute("INSERT INTO space_datasource VALUES "
                    + "(101,1,10,'A别名-主库','active'),(102,2,10,'B别名-主库','active'),"
                    + "(103,2,20,'B别名-二库','active'),(104,3,20,'C独享库','active'),(105,1,30,'故障源','active')");
            st.execute("""
                    CREATE TABLE data_table(
                        id BIGINT, cluster_id BIGINT, db_name VARCHAR, table_name VARCHAR,
                        table_comment VARCHAR, layer VARCHAR, business_domain VARCHAR,
                        data_domain VARCHAR, owner VARCHAR, status VARCHAR, deleted INTEGER)
                    """);
            st.execute("""
                    INSERT INTO data_table VALUES
                    (1,10,'dw','dw.orders','订单明细','DWD','交易域','订单','王','active',0),
                    (2,20,'dw','orders','同表异源订单',NULL,NULL,NULL,'李','active',0),
                    (3,30,'dw','broken_orders','故障源表','ODS','交易域','订单','赵','active',0)
                    """);
            st.execute("CREATE TABLE data_field(id BIGINT, table_id BIGINT, field_name VARCHAR, field_comment VARCHAR, deleted INTEGER)");
            st.execute("INSERT INTO data_field VALUES (1,1,'secret_margin','敏感毛利',0),(2,1,'amount','订单金额',0)");
            st.execute("CREATE TABLE data_workflow(id BIGINT, space_id BIGINT, workflow_name VARCHAR, description VARCHAR, status VARCHAR, created_by VARCHAR, deleted INTEGER)");
            st.execute("INSERT INTO data_workflow VALUES (11,1,'订单日批','desc','online','u1',0),(12,2,'订单小时批','desc','online','u2',0),(13,3,'C空间订单流程','desc','online','u3',0)");
            st.execute("CREATE TABLE data_task(id BIGINT, space_id BIGINT, task_name VARCHAR, task_desc VARCHAR, dolphin_node_type VARCHAR, owner VARCHAR, status VARCHAR, deleted INTEGER)");
            st.execute("INSERT INTO data_task VALUES (21,1,'订单同步任务','desc','SQL','u1','published',0)");
            st.execute("""
                    CREATE TABLE user_object_rel(
                        user_id BIGINT, space_id BIGINT, object_type VARCHAR, object_id BIGINT,
                        last_visited_at TIMESTAMP, favorited_at TIMESTAMP,
                        PRIMARY KEY (user_id, space_id, object_type, object_id))
                    """);
        }
        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "analyst", "user", "local"));
    }

    @AfterEach
    void tearDown() {
        PrincipalContextHolder.clear();
        session.close();
    }

    @Test
    void mergesSameTableAcrossSpacesKeepsSameNameDifferentSourcesSeparateAndSkipsBrokenSource() {
        when(spaces.readable(null)).thenReturn(Set.of(1L, 2L));
        when(datasourceAccess.isVisible(10L, "dw", "orders")).thenReturn(true);
        when(datasourceAccess.isVisible(20L, "dw", "orders")).thenReturn(true);
        when(datasourceAccess.isVisible(30L, "dw", "broken_orders"))
                .thenThrow(new RuntimeException(new SQLException("boom")));
        when(datasourceAccess.isColumnVisible(10L, "dw", "orders", "amount")).thenReturn(true);
        userObjectMapper.insertRow(5L, 2L, ObjectRef.TABLE, 1L, null, LocalDateTime.now());

        SearchResponse resp = service.search("results", "订单", "all", "all", null, null, null, null, 1, 20);
        // 2 张表（表1跨A/B合并为一行，表2同名异源独立一行，表3故障源跳过）+ 2 工作流 + 1 任务
        assertEquals(new SearchCounts(5, 2, 2, 1), resp.counts());
        assertEquals(5, resp.total());

        SearchItem shared = resp.items().stream().filter(i -> "1".equals(i.ref().id())).findFirst().orElseThrow();
        assertEquals(2, shared.spaces().size());
        assertEquals("A别名-主库", shared.spaces().get(0).sourceName());
        assertEquals("B别名-主库", shared.spaces().get(1).sourceName());
        assertFalse(shared.spaces().get(0).favorite());
        assertTrue(shared.spaces().get(1).favorite());

        // 同名异源不合并
        long ordersCount = resp.items().stream()
                .filter(i -> ObjectRef.TABLE.equals(i.ref().type()) && "orders".equals(i.name())).count();
        assertEquals(2, ordersCount);

        // 切到 workflow 页签仍保留全部类型计数
        SearchResponse wfOnly = service.search("results", "订单", "workflow", "all", null, null, null, null, 1, 20);
        assertEquals(new SearchCounts(5, 2, 2, 1), wfOnly.counts());
        assertEquals(2, wfOnly.total());
    }

    @Test
    void hiddenColumnOnlyHitAppearsOnlyInAuthorizedSpace() {
        when(spaces.readable(null)).thenReturn(Set.of(1L, 2L));
        when(spaces.readable(1L)).thenReturn(Set.of(1L));
        when(spaces.readable(2L)).thenReturn(Set.of(2L));
        when(datasourceAccess.isVisible(10L, "dw", "orders")).thenReturn(true);
        // 敏感列仅在空间 2 可见
        when(datasourceAccess.isColumnVisible(10L, "dw", "orders", "secret_margin"))
                .thenAnswer(inv -> Long.valueOf(2L).equals(PrincipalContextHolder.spaceId()));

        // 单空间 A 搜敏感字段 -> 隐藏字段不能单独触发结果
        SearchResponse inA = service.search("results", "敏感毛利", "all", "space", "1", null, null, null, 1, 20);
        assertEquals(0, inA.total());

        // 全范围搜敏感字段 -> 出现表 1，默认上下文指向有命中的空间 2，空间 1 不带字段命中
        SearchResponse inAll = service.search("results", "敏感毛利", "all", "all", null, null, null, null, 1, 20);
        assertEquals(1, inAll.total());
        SearchItem item = inAll.items().get(0);
        assertEquals("2", item.ref().spaceId());
        SpaceItem sp1 = item.spaces().stream().filter(s -> "1".equals(s.spaceId())).findFirst().orElseThrow();
        SpaceItem sp2 = item.spaces().stream().filter(s -> "2".equals(s.spaceId())).findFirst().orElseThrow();
        assertTrue(sp1.matchedFields().isEmpty());
        assertTrue(sp1.hitTypes().isEmpty());
        assertEquals(1, sp2.matchedFields().size());
        assertEquals("secret_margin", sp2.matchedFields().get(0).fieldName());

        // 按空间 A 的 sourceId=101 筛选敏感字段 -> 不应泄漏空间 B 的命中
        SearchResponse bySourceA = service.search("results", "敏感毛利", "table", "all", null, "101", null, null, 1, 20);
        assertEquals(0, bySourceA.total());

        // 目录非空关键词时：源/库节点计数、数据源选项与点开列表使用同一逐空间命中规则（仅含空间 B 的 source 102）
        CatalogTreeResponse filteredTree = service.catalogTree(null, "敏感毛利");
        assertEquals(1, filteredTree.totalTables());
        assertEquals(List.of("102"), filteredTree.sources().stream().map(CatalogTreeNode::sourceId).toList());
        CatalogTablesResponse filteredTables = service.catalogTables(null, null, null, null, null, null, null, "敏感毛利", 1, 20);
        assertEquals(List.of("102"), filteredTables.facets().sources().stream().map(SourceOption::id).toList());

        // suggest 模式跳过 facets 构建
        SearchResponse suggest = service.search("suggest", "敏感毛利", "all", "all", null, null, null, null, 1, 20);
        assertNull(suggest.facets());
        assertEquals(1, suggest.items().size());
    }

    @Test
    void catalogTreeAndTablesShareVisibleSetAndClassifyEmptyDomains() {
        when(spaces.readable(null)).thenReturn(Set.of(1L, 2L));
        when(datasourceAccess.isVisible(10L, "dw", "orders")).thenReturn(true);
        when(datasourceAccess.isVisible(20L, "dw", "orders")).thenReturn(true);
        when(datasourceAccess.isVisible(30L, "dw", "broken_orders")).thenReturn(false);

        CatalogTreeResponse tree = service.catalogTree(null, null);
        assertEquals(2, tree.totalTables());
        // 三个活跃源（101, 102, 103）各自成节点
        assertEquals(3, tree.sources().size());
        assertTrue(tree.layers().stream().anyMatch(n -> "DWD".equals(n.label()) && n.count() == 1));
        assertTrue(tree.layers().stream().anyMatch(n -> PortalSearchService.UNLAYERED.equals(n.label()) && n.count() == 1));
        assertTrue(tree.domains().stream().anyMatch(n -> "交易域".equals(n.label()) && n.count() == 1));
        assertTrue(tree.domains().stream().anyMatch(n -> PortalSearchService.UNCLASSIFIED_DOMAIN.equals(n.label()) && n.count() == 1));

        CatalogTablesResponse unclassified = service.catalogTables(
                null, null, null, null, PortalSearchService.UNCLASSIFIED_DOMAIN, null, null, null, 1, 20);
        assertEquals(1, unclassified.total());
        assertEquals("2", unclassified.items().get(0).ref().id());

        CatalogTablesResponse unlayered = service.catalogTables(
                null, null, null, PortalSearchService.UNLAYERED, null, null, null, null, 1, 20);
        assertEquals(1, unlayered.total());
        assertEquals("2", unlayered.items().get(0).ref().id());

        // 核对 spaceId 与 sourceId 归属：sourceId=103 属于空间 2，传 spaceId=1 必须拒绝
        when(spaces.readable(1L)).thenReturn(Set.of(1L));
        assertThrows(IllegalArgumentException.class,
                () -> service.catalogTables("1", "103", null, null, null, null, null, null, 1, 20));
    }

    @Test
    void emptyScopePlatformAdminWithoutMembershipsAndInvalidScopes() {
        // 无成员资格的平台管理员 -> readable(null) 为空，返回空集合，不放大范围
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "admin", "admin", "local"));
        when(spaces.readable(null)).thenReturn(Set.of());
        assertEquals(0, service.search("results", "订单", "all", "all", null, null, null, null, 1, 20).total());
        assertEquals(0, service.catalogTree(null, null).totalTables());
        assertEquals(0, service.catalogTables(null, null, null, null, null, null, null, null, 1, 20).total());

        // 空词不发全量检索
        when(spaces.readable(null)).thenReturn(Set.of(1L));
        assertEquals(0, service.search("results", "   ", "all", "all", null, null, null, null, 1, 20).total());
        verifyNoInteractions(datasourceAccess);

        // 矛盾或缺失范围拒绝
        assertThrows(IllegalArgumentException.class,
                () -> service.search("results", "订单", "all", "all", "1", null, null, null, 1, 20));
        assertThrows(IllegalArgumentException.class,
                () -> service.search("results", "订单", "all", "current", null, null, null, null, 1, 20));
        when(spaces.readable(99L)).thenThrow(new ForbiddenException("无权访问"));
        assertThrows(ForbiddenException.class,
                () -> service.search("results", "订单", "all", "space", "99", null, null, null, 1, 20));
    }

    @Test
    void ranksNameMatchesAboveCommentAndFieldOnlyHits() throws SQLException {
        try (var st = session.getConnection().createStatement()) {
            st.execute("""
                    INSERT INTO data_table VALUES
                    (31,10,'dw','a_payments','支付流水',NULL,NULL,NULL,'王','active',0),
                    (32,10,'dw','b_dim_user','下单用户 Order 来源',NULL,NULL,NULL,'王','active',0),
                    (33,10,'dw','fact_order','订单事实',NULL,NULL,NULL,'王','active',0),
                    (34,10,'dw','order_items','订单明细项',NULL,NULL,NULL,'王','active',0),
                    (35,10,'dw','ORDER','订单',NULL,NULL,NULL,'王','active',0)
                    """);
            st.execute("INSERT INTO data_field VALUES (31,31,'order_id','订单号',0)");
            st.execute("INSERT INTO data_workflow VALUES (14,1,'order','desc','online','u1',0)");
        }
        when(spaces.readable(null)).thenReturn(Set.of(1L));
        when(datasourceAccess.isVisible(eq(10L), eq("dw"), anyString())).thenReturn(true);
        when(datasourceAccess.isColumnVisible(eq(10L), eq("dw"), anyString(), anyString())).thenReturn(true);

        SearchResponse tables = service.search("results", "order", "table", "all", null, null, null, null, 1, 20);
        // 名称完全相同 > 名称开头 > 名称包含 > 描述包含 > 只命中字段（字母序在后者前面也一样）
        assertEquals(List.of("ORDER", "order_items", "orders", "fact_order", "b_dim_user", "a_payments"),
                tables.items().stream().map(SearchItem::name).toList());

        // 「全部」里名称完全相同的工作流排在只命中字段的表前面
        List<String> all = service.search("results", "order", "all", "all", null, null, null, null, 1, 20)
                .items().stream().map(SearchItem::name).toList();
        assertTrue(all.indexOf("order") < all.indexOf("a_payments"), all.toString());
        assertTrue(all.indexOf("ORDER") < all.indexOf("order"), "同一档里表在前：" + all);
    }
}
