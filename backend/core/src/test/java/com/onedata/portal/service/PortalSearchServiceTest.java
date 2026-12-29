package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.config.DorisAuditAccessSyncProperties;
import com.onedata.portal.dto.portal.ObjectRef;
import com.onedata.portal.dto.portal.PortalSearchDtos.*;
import com.onedata.portal.entity.DorisAuditAccessCheckpoint;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DorisAuditAccessCheckpointMapper;
import com.onedata.portal.mapper.PortalSearchMapper;
import com.onedata.portal.mapper.TableAccessDailyMapper;
import com.onedata.portal.mapper.TableAccessUserDailyMapper;
import com.onedata.portal.mapper.UserObjectMapper;
import java.io.InputStream;
import java.sql.CallableStatement;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PortalSearchServiceTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-12-28T04:00:00Z"), ZoneId.of("Asia/Shanghai"));

    private final SpaceAccessService spaces = mock(SpaceAccessService.class);
    private final DatasourceSubjectAccessService datasourceAccess = mock(DatasourceSubjectAccessService.class);
    private final DorisAuditAccessCheckpointMapper checkpointMapper = mock(DorisAuditAccessCheckpointMapper.class);
    private SqlSession session;
    private PortalSearchMapper searchMapper;
    private UserObjectMapper userObjectMapper;
    private TableAccessDailyMapper dailyMapper;
    private DorisTableAccessService tableAccessService;
    private PortalSearchService service;

    @BeforeEach
    void setUp() throws Exception {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), DorisAuditAccessCheckpoint.class);
        var config = com.onedata.portal.mapper.DuckDbMyBatisTestHelper.newConfiguration(
                PortalSearchMapper.class, UserObjectMapper.class);
        config.getTypeHandlerRegistry().register(LocalDate.class, new BaseTypeHandler<LocalDate>() {
            @Override public void setNonNullParameter(PreparedStatement ps, int i, LocalDate p, JdbcType jt) throws SQLException { ps.setDate(i, Date.valueOf(p)); }
            @Override public LocalDate getNullableResult(ResultSet rs, String col) throws SQLException { Date d = rs.getDate(col); return d == null ? null : d.toLocalDate(); }
            @Override public LocalDate getNullableResult(ResultSet rs, int idx) throws SQLException { Date d = rs.getDate(idx); return d == null ? null : d.toLocalDate(); }
            @Override public LocalDate getNullableResult(CallableStatement cs, int idx) throws SQLException { Date d = cs.getDate(idx); return d == null ? null : d.toLocalDate(); }
        });
        try (InputStream xml = getClass().getClassLoader().getResourceAsStream("mapper/TableAccessDailyMapper.xml")) {
            assertNotNull(xml);
            new XMLMapperBuilder(xml, config, "mapper/TableAccessDailyMapper.xml", config.getSqlFragments()).parse();
        }
        session = com.onedata.portal.mapper.DuckDbMyBatisTestHelper.openSession(config);
        searchMapper = spy(session.getMapper(PortalSearchMapper.class));
        userObjectMapper = session.getMapper(UserObjectMapper.class);
        dailyMapper = spy(session.getMapper(TableAccessDailyMapper.class));
        tableAccessService = new DorisTableAccessService(
                new DorisAuditAccessSyncProperties(),
                mock(DataTableMapper.class),
                checkpointMapper,
                dailyMapper,
                mock(TableAccessUserDailyMapper.class),
                new TableAccessSummaryCache());
        service = new PortalSearchService(
                spaces, datasourceAccess, searchMapper, userObjectMapper, tableAccessService, FIXED_CLOCK);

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
            st.execute("CREATE TABLE doris_cluster(id BIGINT, cluster_name VARCHAR, source_type VARCHAR, deleted INTEGER)");
            st.execute("INSERT INTO doris_cluster VALUES (10,'集群1','DORIS',0),(20,'集群2','DORIS',0),(30,'故障集群','DORIS',0)");
            st.execute("CREATE TABLE space_datasource(id BIGINT, space_id BIGINT, cluster_id BIGINT, name VARCHAR, status VARCHAR)");
            st.execute("INSERT INTO space_datasource VALUES "
                    + "(101,1,10,'A别名-主库','active'),(102,2,10,'B别名-主库','active'),"
                    + "(103,2,20,'B别名-二库','active'),(104,3,20,'C独享库','active'),(105,1,30,'故障源','active')");
            st.execute("""
                    CREATE TABLE data_table(
                        id BIGINT, cluster_id BIGINT, db_name VARCHAR, table_name VARCHAR,
                        table_comment VARCHAR, layer VARCHAR, business_domain VARCHAR,
                        data_domain VARCHAR, owner VARCHAR, status VARCHAR, doris_update_time TIMESTAMP, deleted INTEGER)
                    """);
            st.execute("""
                    INSERT INTO data_table VALUES
                    (1,10,'dw','dw.orders','订单明细','DWD','交易域','订单','王','active','2026-12-28 03:00:00',0),
                    (2,20,'dw','orders','同表异源订单',NULL,NULL,NULL,'李','active','2026-12-28 08:00:00',0),
                    (3,30,'dw','broken_orders','故障源表','ODS','交易域','订单','赵','active',NULL,0)
                    """);
            st.execute("""
                    CREATE TABLE table_access_daily(
                        cluster_id BIGINT, access_date DATE, db_name VARCHAR, table_name VARCHAR,
                        total_access_count BIGINT, last_access_time TIMESTAMP)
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
                    (31,10,'dw','a_payments','支付流水',NULL,NULL,NULL,'王','active',NULL,0),
                    (32,10,'dw','b_dim_user','下单用户 Order 来源',NULL,NULL,NULL,'王','active',NULL,0),
                    (33,10,'dw','fact_order','订单事实',NULL,NULL,NULL,'王','active',NULL,0),
                    (34,10,'dw','order_items','订单明细项',NULL,NULL,NULL,'王','active',NULL,0),
                    (35,10,'dw','ORDER','订单',NULL,NULL,NULL,'王','active',NULL,0)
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

    @Test
    void catalogHeatSortingBoundariesPartialCoveragePagingMaxFavoritesAndBatchCalls() throws Exception {
        try (var st = session.getConnection().createStatement()) {
            st.execute("INSERT INTO doris_cluster VALUES (40,'MySQL源','MYSQL',0),(50,'未采集Doris','DORIS',0)");
            st.execute("INSERT INTO space_datasource VALUES (106,1,40,'MySQL库','active'),(107,1,50,'未采集源','active')");
            st.execute("""
                    INSERT INTO data_table VALUES
                    (4,10,'dw','tie_table','同分表','DWD','交易域','订单','王','active','2026-12-27 01:00:00',0),
                    (5,10,'dw','zero_table','零访问表','DWD','交易域','订单','王','active',NULL,0),
                    (6,10,'dw','secret_hot','无权高频表','DWD','交易域','订单','王','active','2026-12-28 09:00:00',0),
                    (7,40,'dw','mysql_users','非Doris表','ODS','交易域','订单','王','active','2026-12-26 00:00:00',0),
                    (8,50,'dw','unsynced_tbl','无覆盖Doris','ODS','交易域','订单','王','active','2026-12-25 00:00:00',0)
                    """);
            // 固定日期 2026-12-28 -> 30日含今天窗口起点为 2026-11-29；2026-11-28 必须排除
            st.execute("""
                    INSERT INTO table_access_daily VALUES
                    (10,'2026-11-28','dw','orders',999,'2026-11-28 23:59:00'),
                    (10,'2026-11-29','dw','orders',3,'2026-11-29 10:00:00'),
                    (10,'2026-12-28','dw','orders',2,'2026-12-28 09:00:00'),
                    (10,'2026-12-20','dw','tie_table',5,'2026-12-20 08:00:00'),
                    (10,'2026-12-28','dw','secret_hot',50000,'2026-12-28 10:00:00'),
                    (20,'2026-12-25','dw','orders',12,'2026-12-25 11:00:00')
                    """);
        }
        when(spaces.readable(null)).thenReturn(Set.of(1L, 2L));
        when(datasourceAccess.isVisible(anyLong(), eq("dw"), anyString())).thenAnswer(inv -> {
            String tbl = inv.getArgument(2);
            return !"broken_orders".equals(tbl) && !"secret_hot".equals(tbl);
        });
        when(datasourceAccess.isColumnVisible(10L, "dw", "orders", "secret_margin"))
                .thenAnswer(inv -> Long.valueOf(2L).equals(PrincipalContextHolder.spaceId()));

        DorisAuditAccessCheckpoint cp10 = new DorisAuditAccessCheckpoint();
        cp10.setClusterId(10L);
        cp10.setSyncStatus("READY");
        cp10.setCoverageStart(LocalDateTime.of(2026, 11, 1, 0, 0));
        cp10.setLastSyncedAt(LocalDateTime.of(2026, 12, 28, 11, 55));

        DorisAuditAccessCheckpoint cp20 = new DorisAuditAccessCheckpoint();
        cp20.setClusterId(20L);
        cp20.setSyncStatus("READY");
        cp20.setCoverageStart(LocalDateTime.of(2026, 12, 15, 0, 0));
        cp20.setLastSyncedAt(LocalDateTime.of(2026, 12, 28, 11, 55));
        when(checkpointMapper.selectList(any())).thenReturn(List.of(cp10, cp20));

        // 1. 热度降序：12 -> 5(id=1) -> 5(id=4) -> 0(id=5) -> null(id=7) -> null(id=8)，无权高频表不计入
        CatalogTablesResponse hotDesc = service.catalogTables(
                null, null, null, null, null, null, null, null, 1, 20, false, "hot_desc");
        assertEquals(List.of("2", "1", "4", "5", "7", "8"),
                hotDesc.items().stream().map(i -> i.ref().id()).toList());
        assertEquals(12L, hotDesc.maxAccessCount30d());
        assertEquals(5L, hotDesc.metrics().get("1").accessCount30d());
        assertFalse(hotDesc.metrics().get("1").partialAccessStats());
        assertEquals(12L, hotDesc.metrics().get("2").accessCount30d());
        assertTrue(hotDesc.metrics().get("2").partialAccessStats());
        assertEquals(0L, hotDesc.metrics().get("5").accessCount30d());
        assertNull(hotDesc.metrics().get("7").accessCount30d());
        assertEquals("UNSUPPORTED", hotDesc.metrics().get("7").status());
        assertNull(hotDesc.metrics().get("8").accessCount30d());
        assertEquals("UNAVAILABLE", hotDesc.metrics().get("8").status());

        // 验证批量调用次数：元数据 1 次、检查点 1 次、聚合 1 次且仅查已同步 Doris 源
        verify(searchMapper, times(1)).selectCatalogTableMeta(anyList());
        verify(checkpointMapper, times(1)).selectList(any());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> clustersCaptor = ArgumentCaptor.forClass(List.class);
        verify(dailyMapper, times(1)).selectDashboardAggregates(
                clustersCaptor.capture(), eq(LocalDate.of(2026, 11, 29)), eq(LocalDate.of(2026, 11, 29)));
        assertEquals(Set.of(10L, 20L), Set.copyOf(clustersCaptor.getValue()));

        // 2. 热度升序 + 分页：未知仍置底，第一页不含最热表，maxAccessCount30d 仍为全结果最大值 12，metrics 仅含本页
        CatalogTablesResponse hotAscP1 = service.catalogTables(
                null, null, null, null, null, null, null, null, 1, 2, false, "hot_asc");
        assertEquals(List.of("5", "1"), hotAscP1.items().stream().map(i -> i.ref().id()).toList());
        assertEquals(Set.of("5", "1"), hotAscP1.metrics().keySet());
        assertEquals(12L, hotAscP1.maxAccessCount30d());
        CatalogTablesResponse hotAscAll = service.catalogTables(
                null, null, null, null, null, null, null, null, 1, 20, false, "hot_asc");
        assertEquals(List.of("5", "1", "4", "2", "7", "8"),
                hotAscAll.items().stream().map(i -> i.ref().id()).toList());

        // 3. 最近更新降序（缺失置底）与表名升序（同值按 ID）
        CatalogTablesResponse byUpdated = service.catalogTables(
                null, null, null, null, null, null, null, null, 1, 20, false, "updated_desc");
        assertEquals(List.of("2", "1", "4", "7", "8", "5"),
                byUpdated.items().stream().map(i -> i.ref().id()).toList());
        CatalogTablesResponse byName = service.catalogTables(
                null, null, null, null, null, null, null, null, 1, 20, false, "name");
        assertEquals(List.of("7", "1", "2", "4", "8", "5"),
                byName.items().stream().map(i -> i.ref().id()).toList());

        // 4. 非法排序枚举拒绝
        assertThrows(IllegalArgumentException.class,
                () -> service.catalogTables(null, null, null, null, null, null, null, null, 1, 20, false, "invalid"));

        // 5. 收藏与字段命中必须在同一空间：仅收藏空间1，但敏感列仅空间2可见 -> 不可命中
        userObjectMapper.insertRow(5L, 1L, ObjectRef.TABLE, 1L, null, LocalDateTime.of(2026, 12, 28, 10, 0));
        CatalogTablesResponse mismatch = service.catalogTables(
                null, null, null, null, null, null, null, "敏感毛利", 1, 20, true, "default");
        assertEquals(0, mismatch.total());
        assertTrue(mismatch.metrics().isEmpty());
        assertNull(mismatch.maxAccessCount30d());

        // 空间2也收藏后，命中空间2且 ref/favorite 沿用空间2
        userObjectMapper.insertRow(5L, 2L, ObjectRef.TABLE, 1L, null, LocalDateTime.of(2026, 12, 28, 10, 5));
        CatalogTablesResponse matched = service.catalogTables(
                null, null, null, null, null, null, null, "敏感毛利", 1, 20, true, "hot_desc");
        assertEquals(1, matched.total());
        assertEquals("2", matched.items().get(0).ref().spaceId());
        assertTrue(matched.items().get(0).favorite());
        assertEquals(1, matched.items().get(0).spaces().size());
    }
}
