package com.onedata.portal.mapper;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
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

/** 内存 DuckDB 执行 PortalSearchMapper 生产 SQL（含动态 SQL 空集合与多值分支）。 */
class PortalSearchMapperSqlTest {

    private SqlSession session;
    private Configuration config;
    private PortalSearchMapper mapper;

    @BeforeEach
    void setUp() throws SQLException {
        config = DuckDbMyBatisTestHelper.newConfiguration(PortalSearchMapper.class);
        session = DuckDbMyBatisTestHelper.openSession(config);
        mapper = session.getMapper(PortalSearchMapper.class);
        try (var st = session.getConnection().createStatement()) {
            st.execute("CREATE TABLE space(id BIGINT, name VARCHAR)");
            st.execute("INSERT INTO space VALUES (1,'销售'),(2,'分析'),(3,'财务')");
            st.execute("CREATE TABLE doris_cluster(id BIGINT, cluster_name VARCHAR, source_type VARCHAR, deleted INTEGER)");
            st.execute("INSERT INTO doris_cluster VALUES (10,'主集群','DORIS',0),(20,'备集群','MYSQL',0),(30,'已删集群','DORIS',1)");
            st.execute("CREATE TABLE space_datasource(id BIGINT, space_id BIGINT, cluster_id BIGINT, name VARCHAR, status VARCHAR)");
            st.execute("INSERT INTO space_datasource VALUES "
                    + "(101,1,10,'交易库A','active'),(102,2,10,'订单库B','active'),"
                    + "(103,2,20,'分析库B','active'),(104,1,20,'停用源','inactive'),(105,3,30,'删集群源','active')");
            st.execute("""
                    CREATE TABLE data_table(
                        id BIGINT, cluster_id BIGINT, db_name VARCHAR, table_name VARCHAR,
                        table_comment VARCHAR, layer VARCHAR, business_domain VARCHAR,
                        data_domain VARCHAR, owner VARCHAR, status VARCHAR, doris_update_time TIMESTAMP, deleted INTEGER)
                    """);
            st.execute("""
                    INSERT INTO data_table VALUES
                    (1,10,'dw','dw.orders','订单明细','DWD','交易','订单','王','active','2026-12-28 03:12:00',0),
                    (2,20,'dw','orders','同表异源',NULL,NULL,NULL,'李','active',NULL,0),
                    (3,10,'dw','legacy','订单旧表','ODS','交易','订单','张','deprecated',NULL,0),
                    (4,10,'dw','deleted_orders','订单已删','ODS','交易','订单','张','active',NULL,1),
                    (5,10,NULL,'no_db_orders','无库名','ODS','交易','订单','张','active',NULL,0),
                    (6,30,'dw','orders_gone','删集群表','ODS','交易','订单','张','active',NULL,0)
                    """);
            st.execute("CREATE TABLE data_field(id BIGINT, table_id BIGINT, field_name VARCHAR, field_comment VARCHAR, deleted INTEGER)");
            st.execute("INSERT INTO data_field VALUES (1,1,'secret_amt','敏感订单额',0),(2,1,'removed_col','订单',1)");
            st.execute("CREATE TABLE data_workflow(id BIGINT, space_id BIGINT, workflow_name VARCHAR, description VARCHAR, status VARCHAR, created_by VARCHAR, deleted INTEGER)");
            st.execute("INSERT INTO data_workflow VALUES (11,1,'订单日批','定义里不查SQL','online','u1',0),(12,2,'订单小时批','desc','online','u2',0),(13,1,'订单已删','desc','offline','u1',1),(14,3,'财务订单','desc','online','u3',0)");
            st.execute("CREATE TABLE data_task(id BIGINT, space_id BIGINT, task_name VARCHAR, task_desc VARCHAR, dolphin_node_type VARCHAR, owner VARCHAR, status VARCHAR, deleted INTEGER)");
            st.execute("INSERT INTO data_task VALUES (21,1,'同步订单','desc','SQL','u1','published',0),(22,2,'聚合订单','desc','SHELL','u2','draft',0),(23,1,'删任务订单','desc','SQL','u1','draft',1)");
        }
    }

    @AfterEach
    void tearDown() {
        session.close();
    }

    @Test
    void searchAndCatalogTableCandidatesRespectActiveAndSpaceSource() {
        var searchA = mapper.searchTableCandidates("订单", 1L);
        assertEquals(1, searchA.size());
        assertEquals(1L, searchA.get(0).tableId());
        assertEquals(101L, searchA.get(0).sourceId());
        assertEquals("交易库A", searchA.get(0).sourceName());
        assertTrue(searchA.get(0).tableCommentHit());
        assertEquals("secret_amt", searchA.get(0).fieldName());

        var catalogB = mapper.listCatalogTableCandidates(2L);
        assertEquals(List.of(1L, 2L), catalogB.stream().map(PortalSearchMapper.CatalogTableCandidate::tableId).toList());
        assertEquals(List.of(102L, 103L), catalogB.stream().map(PortalSearchMapper.CatalogTableCandidate::sourceId).toList());
    }

    @Test
    void dynamicWorkflowTaskAndSpaceQueriesHandleEmptyAndMultiSpaceLists() {
        // 验证 BoundSql 空集合与多值展开
        BoundSql emptyWfSql = config.getMappedStatement(PortalSearchMapper.class.getName() + ".searchWorkflows")
                .getBoundSql(Map.of("keyword", "订单", "spaceIds", List.of()));
        assertTrue(emptyWfSql.getSql().contains("1 = 0"));
        assertTrue(mapper.searchWorkflows("订单", List.of()).isEmpty());
        assertTrue(mapper.searchTasks("订单", List.of()).isEmpty());
        assertTrue(mapper.selectSpaceNames(List.of()).isEmpty());

        BoundSql multiWfSql = config.getMappedStatement(PortalSearchMapper.class.getName() + ".searchWorkflows")
                .getBoundSql(Map.of("keyword", "订单", "spaceIds", List.of(1L, 2L)));
        assertTrue(multiWfSql.getSql().contains("IN"));

        var wfs = mapper.searchWorkflows("订单", List.of(1L, 2L));
        assertEquals(List.of(12L, 11L), wfs.stream().map(PortalSearchMapper.WorkflowCandidate::id).toList());

        var tasks = mapper.searchTasks("订单", List.of(1L, 2L));
        assertEquals(List.of(21L, 22L), tasks.stream().map(PortalSearchMapper.TaskCandidate::id).toList());

        var names = mapper.selectSpaceNames(List.of(1L, 2L));
        assertEquals(2, names.size());
    }

    @Test
    void activeSourceQueriesFilterInactiveAndDeletedClusters() {
        assertNotNull(mapper.findActiveSpaceSource(101L));
        assertNull(mapper.findActiveSpaceSource(104L));
        assertNull(mapper.findActiveSpaceSource(105L));
        assertEquals(102L, mapper.findActiveSpaceSourceByCluster(2L, 10L).id());
        assertNull(mapper.findActiveSpaceSourceByCluster(1L, 20L));
    }

    @Test
    void catalogTableMetaHandlesEmptyAndBatchIds() {
        BoundSql emptySql = config.getMappedStatement(PortalSearchMapper.class.getName() + ".selectCatalogTableMeta")
                .getBoundSql(Map.of("tableIds", List.of()));
        assertTrue(emptySql.getSql().contains("1 = 0"));
        assertTrue(mapper.selectCatalogTableMeta(List.of()).isEmpty());

        var rows = mapper.selectCatalogTableMeta(List.of(1L, 2L, 4L, 6L));
        assertEquals(2, rows.size());
        var first = rows.stream().filter(r -> r.tableId().equals(1L)).findFirst().orElseThrow();
        assertEquals("DORIS", first.sourceType());
        assertNotNull(first.dorisUpdateTime());
        var second = rows.stream().filter(r -> r.tableId().equals(2L)).findFirst().orElseThrow();
        assertEquals("MYSQL", second.sourceType());
        assertNull(second.dorisUpdateTime());
    }
}
