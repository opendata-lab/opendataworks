package com.onedata.portal.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.Space;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.entity.TableTaskRelation;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.mapper.SpaceMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

class SchedulerAccountMigrationRunnerTest {
    static {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, SpaceDatasource.class);
        TableInfoHelper.initTableInfo(assistant, DataTask.class);
        TableInfoHelper.initTableInfo(assistant, TableTaskRelation.class);
        TableInfoHelper.initTableInfo(assistant, WorkflowTaskRelation.class);
    }

    private SpaceDatasourceMapper sources;
    private DorisClusterMapper clusters;
    private SpaceMapper spaces;
    private DataTaskMapper tasks;
    private TableTaskRelationMapper tableRelations;
    private WorkflowTaskRelationMapper workflowTaskRelations;
    private DataWorkflowMapper workflows;
    private DolphinDatasourceSyncService syncService;
    private SchedulerAccountMigrationRunner runner;

    @BeforeEach
    void setUp() {
        sources = mock(SpaceDatasourceMapper.class);
        clusters = mock(DorisClusterMapper.class);
        spaces = mock(SpaceMapper.class);
        tasks = mock(DataTaskMapper.class);
        tableRelations = mock(TableTaskRelationMapper.class);
        workflowTaskRelations = mock(WorkflowTaskRelationMapper.class);
        workflows = mock(DataWorkflowMapper.class);
        syncService = mock(DolphinDatasourceSyncService.class);
        runner = new SchedulerAccountMigrationRunner(
                sources, clusters, spaces, tasks, tableRelations, workflowTaskRelations, workflows, syncService);
    }

    @Test
    void runsOnlyOnceWhenAlreadyCompleted() {
        when(sources.selectSchedulerMigrationCompleted()).thenReturn(1);
        runner.run(new DefaultApplicationArguments());
        verifyNoInteractions(syncService, tasks, tableRelations, clusters);
        verify(sources, never()).markSchedulerMigrationCompleted();
    }

    @Test
    @SuppressWarnings("unchecked")
    void syncsSourcesAndMigratesTasksRespectingEnvironmentAndStrictFallback() {
        when(sources.selectSchedulerMigrationCompleted()).thenReturn(0);
        when(sources.selectPendingImportClusterIds()).thenReturn(List.of());

        Space s1 = space(1L, 100L);
        Space s2 = space(2L, 100L);
        when(spaces.selectList(null)).thenReturn(List.of(s1, s2));

        // Space 1 has 3 sources; Space 2 has only 1 DORIS source (eligible for single-source fallback)
        SpaceDatasource s1Doris = source(101L, 1L, 10L, "prod_doris");
        SpaceDatasource s1Mysql1 = source(102L, 1L, 20L, "mysql_a");
        SpaceDatasource s1Mysql2 = source(103L, 1L, 21L, "mysql_b");
        SpaceDatasource s2Doris = source(201L, 2L, 10L, "s2_doris");
        when(sources.selectList(any())).thenReturn(List.of(s1Doris, s1Mysql1, s1Mysql2, s2Doris));
        when(syncService.sync(any())).thenReturn(true);

        when(clusters.selectById(10L)).thenReturn(endpoint(10L, "DORIS"));
        when(clusters.selectById(20L)).thenReturn(endpoint(20L, "MYSQL"));
        when(clusters.selectById(21L)).thenReturn(endpoint(21L, "MYSQL"));

        // Task 1 (space 1): matched uniquely by table_task_relation cluster_id=20 -> s1Mysql1
        DataTask t1 = sqlTask(1L, 1L, "by_table_cluster", "legacy_mysql", "MYSQL");
        // Task 2 (space 1): tables span cluster 10 and 20 -> ambiguous -> unmatched
        DataTask t2 = sqlTask(2L, 1L, "multi_cluster", "legacy_any", "DORIS");
        // Task 3 (space 2): no table relations, space 2 has ONLY 1 source and type matches -> s2Doris
        DataTask t3 = sqlTask(3L, 2L, "fallback_single_source", "legacy_doris", "DORIS");
        // Task 4 (space 1): no table relations, space 1 has 3 sources -> not eligible for single-source fallback -> unmatched
        DataTask t4 = sqlTask(4L, 1L, "no_rel_multi_sources", "legacy_doris2", "DORIS");
        // Task 5 (space 1): workflow bound to DIFFERENT dolphinConfigId=999 -> env mismatch -> unmatched
        DataTask t5 = sqlTask(5L, 1L, "env_mismatch_task", "legacy_other_env", "DORIS");
        when(tasks.selectList(any())).thenReturn(List.of(t1, t2, t3, t4, t5));

        WorkflowTaskRelation rel5 = new WorkflowTaskRelation();
        rel5.setTaskId(5L);
        rel5.setWorkflowId(50L);
        when(workflowTaskRelations.selectList(any())).thenReturn(List.of(rel5));
        DataWorkflow wf5 = new DataWorkflow();
        wf5.setId(50L);
        wf5.setDolphinConfigId(999L);
        when(workflows.selectBatchIds(any())).thenReturn(List.of(wf5));

        when(tableRelations.selectCount(any())).thenReturn(1L, 2L, 0L, 0L);
        when(tableRelations.selectClusterIdsByTaskId(1L)).thenReturn(List.of(20L));
        when(tableRelations.selectClusterIdsByTaskId(2L)).thenReturn(List.of(10L, 20L));
        when(tableRelations.selectClusterIdsByTaskId(3L)).thenReturn(List.of());
        when(tableRelations.selectClusterIdsByTaskId(4L)).thenReturn(List.of());

        runner.run(new DefaultApplicationArguments());

        verify(syncService).sync(101L);
        verify(syncService).sync(102L);
        verify(syncService).sync(103L);
        verify(syncService).sync(201L);
        // Only t1 and t3 should be updated
        verify(tasks, times(2)).update(isNull(), any(LambdaUpdateWrapper.class));
        verify(sources).markSchedulerMigrationCompleted();
    }

    private Space space(Long id, Long dolphinConfigId) {
        Space s = new Space();
        s.setId(id);
        s.setDolphinConfigId(dolphinConfigId);
        return s;
    }

    private SpaceDatasource source(Long id, Long spaceId, Long clusterId, String name) {
        SpaceDatasource sd = new SpaceDatasource();
        sd.setId(id);
        sd.setSpaceId(spaceId);
        sd.setClusterId(clusterId);
        sd.setName(name);
        return sd;
    }

    private DorisCluster endpoint(Long id, String type) {
        DorisCluster c = new DorisCluster();
        c.setId(id);
        c.setSourceType(type);
        return c;
    }

    private DataTask sqlTask(Long id, Long spaceId, String name, String dsName, String dsType) {
        DataTask t = new DataTask();
        t.setId(id);
        t.setSpaceId(spaceId);
        t.setTaskName(name);
        t.setDolphinNodeType("SQL");
        t.setDatasourceName(dsName);
        t.setDatasourceType(dsType);
        return t;
    }
}
