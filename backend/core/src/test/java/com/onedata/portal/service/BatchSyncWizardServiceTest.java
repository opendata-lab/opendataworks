package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.task.BatchSyncWizard.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.lineage.TaskLineageWriteService;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.*;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.*;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

class BatchSyncWizardServiceTest {
    private final SpaceAccessService spaces = mock(SpaceAccessService.class);
    private final DataTableService visibility = mock(DataTableService.class);
    private final DorisClusterService clusters = mock(DorisClusterService.class);
    private final WorkflowService workflows = mock(WorkflowService.class);
    private final DataTaskMapper taskMapper = mock(DataTaskMapper.class);
    private final TableTaskRelationMapper links = mock(TableTaskRelationMapper.class);
    private final DataLineageMapper lineage = mock(DataLineageMapper.class);
    private final WorkflowTableWriterGuard writers = new WorkflowTableWriterGuard(mock(DataWorkflowMapper.class), links);
    private final List<DataTask> inserted = new ArrayList<>();
    private final List<Row> rows = LongStream.rangeClosed(1, 10).mapToObj(i ->
            new Row(i, null, i == 1 ? "append" : null, true)).collect(Collectors.toList());
    private SqlSession session;
    private JdbcTemplate db;
    private BatchSyncWizardService wizard;
    private DataTaskService tasks;
    private Long workflowId;
    private String newName;

    @BeforeEach void setup() throws Exception {
        var ds = new SingleConnectionDataSource(DriverManager.getConnection("jdbc:duckdb:"), true);
        db = new JdbcTemplate(ds);
        var config = new MybatisConfiguration(new Environment("test", new JdbcTransactionFactory(), ds));
        config.setLocalCacheScope(org.apache.ibatis.session.LocalCacheScope.STATEMENT);
        config.getTypeHandlerRegistry().register(LocalDateTime.class, new org.apache.ibatis.type.LocalDateTimeTypeHandler() {
            public LocalDateTime getNullableResult(ResultSet rs, String column) { return null; }
        });
        config.addMapper(DataTableMapper.class);
        config.addMapper(DataFieldMapper.class);
        config.addMapper(TableTaskRelationMapper.class);
        for (var type : List.of(DataTable.class, DataField.class)) {
            var info = TableInfoHelper.getTableInfo(type);
            db.execute("CREATE TABLE " + info.getTableName() + "(id BIGINT, " + info.getFieldList().stream()
                    .map(f -> f.getColumn() + (f.getPropertyType() == String.class ? " VARCHAR" : " BIGINT"))
                    .collect(Collectors.joining(",")) + ")");
        }
        db.execute("CREATE TABLE data_task(id BIGINT, task_name VARCHAR, dolphin_node_type VARCHAR, space_id BIGINT, deleted INTEGER)");
        db.execute("CREATE TABLE table_task_relation(table_id BIGINT, task_id BIGINT, relation_type VARCHAR, deleted INTEGER)");
        db.execute("CREATE TABLE drafts(kind VARCHAR)");
        for (int i = 1; i <= 10; i++) {
            table(i, 1, "shop", "t" + i, null);
            table(i + 10, 2, "dw", "ods_shop_t" + i, i == 1 ? "UNIQUE" : "DUPLICATE");
        }
        session = new MybatisSqlSessionFactoryBuilder().build(config).openSession(ds.getConnection());
        var tables = session.getMapper(DataTableMapper.class);
        var fields = session.getMapper(DataFieldMapper.class);
        var sync = new BatchSyncConfigService(clusters, tables, fields, mock(DatasourceAdapterRegistry.class),
                new ObjectMapper(), visibility);
        cluster(1L, "MYSQL");
        cluster(2L, "DORIS");
        when(visibility.isVisible(any())).thenReturn(true);
        when(spaces.target(eq(3L), anyBoolean())).thenReturn(3L);
        when(spaces.workflow(7L, true)).thenReturn(3L);
        when(taskMapper.insert(any(DataTask.class))).thenAnswer(inv -> {
            DataTask t = inv.getArgument(0);
            inserted.add(t);
            t.setId(100L + inserted.size());
            return db.update("INSERT INTO drafts VALUES ('task')");
        });
        var bindings = mock(WorkflowTaskRelationMapper.class);
        when(bindings.insert(any(WorkflowTaskRelation.class))).thenAnswer(inv -> db.update("INSERT INTO drafts VALUES ('binding')"));
        when(lineage.insert(any(DataLineage.class))).thenAnswer(inv -> db.update("INSERT INTO drafts VALUES ('lineage')"));
        when(links.insert(any(TableTaskRelation.class))).thenAnswer(inv -> db.update("INSERT INTO drafts VALUES ('link')"));
        var write = new TaskLineageWriteService(lineage, links, bindings, workflows);
        tasks = spy(new DataTaskService(spaces, taskMapper, mock(DataTaskIdentityArchiver.class), lineage,
                null, links, bindings, mock(DataWorkflowMapper.class), null,
                null, clusters, workflows, write, null, sync, visibility, writers, new ObjectMapper()));
        var factory = new ProxyFactory(new BatchSyncWizardService(spaces, clusters, tables, fields,
                session.getMapper(TableTaskRelationMapper.class), visibility, sync, writers, tasks, workflows));
        factory.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(ds), new AnnotationTransactionAttributeSource()));
        wizard = (BatchSyncWizardService) factory.getProxy();
    }

    @AfterEach void close() {
        if (session != null) session.close();
        if (db != null) ((SingleConnectionDataSource) db.getDataSource()).destroy();
    }

    private void table(int id, int cluster, String database, String name, String model) {
        db.update("INSERT INTO data_table(id,cluster_id,db_name,table_name,table_model,key_columns,status,is_synced,deleted)"
                + " VALUES (?,?,?,?,?,'id','active',1,0)", id, cluster, database, name, model);
        db.update("INSERT INTO data_field(id,table_id,field_name,field_type,is_primary,deleted)"
                + " VALUES (1,?,'id','INT',1,0),(2,?,'dt','DATE',0,0)", id, id);
    }

    private void cluster(Long id, String type) {
        var c = new DorisCluster();
        c.setId(id);
        c.setClusterName(type);
        c.setSourceType(type);
        c.setConnectionOptions(Map.of("syncUsername", "private_user"));
        when(clusters.getById(id)).thenReturn(c);
        when(clusters.resolveUniqueByName(type)).thenReturn(c);
    }

    private Request request(Preview confirmed) {
        return new Request(1L, "shop", 2L, "dw", null, null, null, 2, rows, workflowId, newName, 9L, confirmed);
    }

    private Preview preview() { return wizard.preview(3L, request(null)); }

    @Test void tenIndependentDraftsAfterRecollection() throws Exception {
        db.update("UPDATE data_table SET is_synced=0 WHERE id=20");
        var missing = preview();
        assertEquals(10, missing.rows().size());
        assertEquals(9, missing.selectedCount());
        assertTrue(missing.rows().get(9).reason().contains("ods_shop_t10"));
        assertTrue(missing.publishHint().contains("biz_date"));
        assertFalse(new ObjectMapper().writeValueAsString(missing).contains("private_user"));
        assertThrows(IllegalArgumentException.class, () -> wizard.generate(3L, request(missing)));
        db.update("UPDATE data_table SET is_synced=1 WHERE id=20");
        var ready = preview();
        assertEquals(10, ready.selectedCount());
        verifyNoInteractions(workflows, lineage);
        verify(taskMapper, never()).insert(any(DataTask.class));
        var result = wizard.generate(3L, request(ready));
        assertNull(result.workflowId());
        assertEquals(10, result.created().size());
        assertTrue(result.skipped().isEmpty());
        for (int i = 0; i < 10; i++) {
            var task = inserted.get(i);
            assertEquals("draft", task.getStatus());
            assertEquals("9", task.getOwner());
            assertEquals("SEATUNNEL", task.getDolphinNodeType());
            var target = task.getSyncConfig().getTarget();
            assertEquals(i == 0 ? "append" : "overwrite", target.getWriteMode());
            assertNull(target.getPrimaryKeys());
            assertEquals(i == 0 ? null : "dt", target.getPartitionColumn());
            assertFalse(task.getSyncConfigJson().contains("upsert"));
            verify(tasks).create(same(task), eq(List.of(i + 1L)), eq(List.of(i + 11L)));
        }
        verify(lineage, times(10)).insert(argThat((DataLineage l) -> "input".equals(l.getLineageType())));
        verify(lineage, times(10)).insert(argThat((DataLineage l) -> "output".equals(l.getLineageType())));
        verify(links, times(10)).insert(argThat((TableTaskRelation l) -> "read".equals(l.getRelationType())));
        verify(links, times(10)).insert(argThat((TableTaskRelation l) -> "write".equals(l.getRelationType())));
        verifyNoInteractions(workflows);
    }

    @Test void readerSqlAndWarningsRespectSpaceEngineAndLiveReadRelations() {
        db.execute("INSERT INTO data_task VALUES (1,'ok','SEATUNNEL',3,0),(2,'gone','SEATUNNEL',3,1),"
                + "(3,'sql','SQL',3,0),(4,'foreign','SEATUNNEL',4,0)");
        db.execute("INSERT INTO table_task_relation VALUES (1,1,'read',0),(1,2,'read',0),(1,3,'read',0),"
                + "(1,4,'read',0),(2,1,'read',1),(3,1,'write',0)");
        var candidates = wizard.candidates(3L, 1L, "shop");
        assertEquals(List.of(new Node(1L, "ok")), candidates.stream().flatMap(c -> c.existingTasks().stream()).toList());
        assertEquals(List.of("id"), candidates.get(0).primaryKeys());
        doReturn(true).when(tasks).isTaskNameExists("sync_ods_shop_t1", null, 3L);
        db.execute("INSERT INTO data_field(id,table_id,field_name,field_type,deleted) VALUES (3,2,'reason','TEXT',0)");
        rows.set(2, new Row(3L, 12L, null, true));
        var p = preview();
        assertEquals("sync_ods_shop_t1_2", p.rows().get(0).taskName());
        assertTrue(p.rows().get(0).reason().contains("已有节点"));
        assertTrue(p.rows().get(1).reason().contains("reason"));
        assertTrue(p.rows().get(2).reason().contains("重复"));
        rows.set(2, new Row(3L, 12L, null, false));
        workflowId = 7L;
        var bound = wizard.generate(3L, request(preview()));
        assertEquals(1, bound.skipped().size());
        assertTrue(inserted.stream().allMatch(t -> t.getWorkflowId() == 7L));
        verify(workflows, never()).createWorkflow(any());
    }

    @Test void keysSliceVisibilityAndCredentials() {
        rows.set(1, new Row(2L, null, "append", true));
        db.execute("UPDATE data_field SET field_type='INT' WHERE table_id=3 AND field_name='dt'");
        db.execute("UPDATE data_table SET key_columns='dt' WHERE id=11");
        var p = preview();
        assertTrue(p.rows().get(0).reason().contains("不一致"));
        assertTrue(p.rows().get(1).reason().contains("DUPLICATE"));
        assertTrue(p.rows().get(2).reason().contains("切片列"));
        db.execute("UPDATE data_field SET is_primary=0 WHERE table_id=1");
        assertTrue(preview().rows().get(0).reason().contains("源表主键"));
        clusters.getById(1L).setConnectionOptions(Map.of());
        assertTrue(preview().rows().get(0).reason().contains("同步用户名"));
        doThrow(new ForbiddenException("hidden")).when(visibility)
                .requireVisibleColumns(argThat(t -> t.getId() == 1L), anyList());
        assertEquals(9, wizard.candidates(3L, 1L, "shop").size());
        assertThrows(IllegalArgumentException.class, this::preview);
        workflowId = 4L;
        when(spaces.workflow(4L, true)).thenReturn(8L);
        assertThrows(ForbiddenException.class, this::preview);
    }

    @Test void changedColumnsAndWriterConflictBlockBeforeFirstCreate() {
        workflowId = 7L;
        var confirmed = preview();
        db.execute("UPDATE data_field SET field_type='BIGINT' WHERE table_id=20 AND field_name='id'");
        assertThrows(IllegalArgumentException.class, () -> wizard.generate(3L, request(confirmed)));
        when(links.selectWorkflowWriters(7L)).thenReturn(List.of(new TableTaskRelationMapper.Writer(8L, 11L, "dw.t", "old")));
        when(links.selectOtherWorkflowWrittenTables(7L, null, List.of(12L))).thenReturn(List.of("dw.t2"));
        var p = preview();
        assertEquals("block", p.rows().get(0).status());
        assertEquals("warn", p.rows().get(1).status());
        assertTrue(inserted.isEmpty());
    }

    private void newWorkflow() {
        newName = "new";
        when(workflows.createWorkflow(any())).thenAnswer(inv -> {
            db.execute("INSERT INTO drafts VALUES ('workflow'),('version')");
            var draft = new DataWorkflow();
            draft.setId(7L);
            return draft;
        });
    }

    @Test void newWorkflowBindsOnlySelectedRows() {
        newWorkflow();
        rows.set(1, new Row(2L, null, null, false));
        var result = wizard.generate(3L, request(preview()));
        assertEquals(7L, result.workflowId());
        assertEquals(9, result.created().size());
        assertEquals(2L, result.skipped().get(0).sourceTableId());
        assertEquals(9, db.queryForObject("SELECT COUNT(*) FROM drafts WHERE kind='binding'", Integer.class));
        verify(workflows).createWorkflow(argThat(w -> w.getSpaceId() == 3L && "new".equals(w.getWorkflowName())));
    }

    @Test void sixthFailureRollsBackNewWorkflowAndPreviousInserts() {
        newWorkflow();
        doThrow(new IllegalStateException("sixth")).when(tasks).create(any(), eq(List.of(6L)), anyList());
        var confirmed = preview();
        assertEquals("sixth", assertThrows(IllegalStateException.class, () -> wizard.generate(3L, request(confirmed))).getMessage());
        assertEquals(5, inserted.size());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM drafts", Integer.class));
    }
}
