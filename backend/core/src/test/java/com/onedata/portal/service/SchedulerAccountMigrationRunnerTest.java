package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.dto.dolphin.DolphinDatasource;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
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
import com.onedata.portal.service.dolphin.DolphinOpenApiClient;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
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
    private DolphinConfigService dolphinConfigService;
    private DolphinOpenApiClient openApiClient;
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
        dolphinConfigService = mock(DolphinConfigService.class);
        openApiClient = mock(DolphinOpenApiClient.class);
        runner = new SchedulerAccountMigrationRunner(
                sources,
                clusters,
                spaces,
                tasks,
                tableRelations,
                workflowTaskRelations,
                workflows,
                syncService,
                dolphinConfigService,
                openApiClient);
    }

    @Test
    void runsOnlyOnceWhenAlreadyCompleted() {
        when(sources.selectSchedulerMigrationCompleted()).thenReturn(1);
        runner.run(new DefaultApplicationArguments());
        verifyNoInteractions(syncService, tasks, tableRelations, clusters, dolphinConfigService, openApiClient);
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

    @Test
    @SuppressWarnings("unchecked")
    void infersUniqueDefaultDatabaseLogsConflictsAndNeverOverwritesExistingValue() {
        when(sources.selectSchedulerMigrationCompleted()).thenReturn(0);
        when(sources.selectPendingImportClusterIds()).thenReturn(List.of());

        Space s1 = space(1L, 100L);
        when(spaces.selectList(null)).thenReturn(List.of(s1));

        DolphinConfig cfg = new DolphinConfig();
        cfg.setId(100L);
        when(dolphinConfigService.resolveActiveOrTargetConfig(100L)).thenReturn(cfg);

        // Source 101: unique database inferred from two legacy datasources (one via connectionParams JSON)
        SpaceDatasource uniqueSource = source(101L, 1L, 10L, "doris_unique");
        // Source 102: conflicting databases across legacy datasources -> WARN listing candidates, no update
        SpaceDatasource conflictSource = source(102L, 1L, 20L, "mysql_conflict");
        // Source 103: legacy datasource missing in Dolphin -> WARN, no update
        SpaceDatasource missingSource = source(103L, 1L, 30L, "mysql_missing");
        // Source 104: already has default_database set -> never overwritten, no lookup
        SpaceDatasource presetSource = source(104L, 1L, 40L, "doris_preset");
        presetSource.setDefaultDatabase("already_set_db");

        when(sources.selectList(any())).thenReturn(List.of(uniqueSource, conflictSource, missingSource, presetSource));
        when(syncService.sync(any())).thenReturn(true);

        when(clusters.selectById(10L)).thenReturn(endpoint(10L, "DORIS"));
        when(clusters.selectById(20L)).thenReturn(endpoint(20L, "MYSQL"));
        when(clusters.selectById(30L)).thenReturn(endpoint(30L, "MYSQL"));
        when(clusters.selectById(40L)).thenReturn(endpoint(40L, "DORIS"));

        DataTask t1 = sqlTask(1L, 1L, "t_unique_a", "legacy_doris_a", "DORIS");
        DataTask t2 = sqlTask(2L, 1L, "t_unique_b", "legacy_doris_b", "DORIS");
        DataTask t3 = sqlTask(3L, 1L, "t_conf_a", "legacy_mysql_sales", "MYSQL");
        DataTask t4 = sqlTask(4L, 1L, "t_conf_b", "legacy_mysql_mart", "MYSQL");
        DataTask t5 = sqlTask(5L, 1L, "t_missing", "legacy_gone", "MYSQL");
        DataTask t6 = sqlTask(6L, 1L, "t_preset", "legacy_preset", "DORIS");
        when(tasks.selectList(any())).thenReturn(List.of(t1, t2, t3, t4, t5, t6));
        when(workflowTaskRelations.selectList(any())).thenReturn(List.of());

        when(tableRelations.selectCount(any())).thenReturn(1L);
        when(tableRelations.selectClusterIdsByTaskId(1L)).thenReturn(List.of(10L));
        when(tableRelations.selectClusterIdsByTaskId(2L)).thenReturn(List.of(10L));
        when(tableRelations.selectClusterIdsByTaskId(3L)).thenReturn(List.of(20L));
        when(tableRelations.selectClusterIdsByTaskId(4L)).thenReturn(List.of(20L));
        when(tableRelations.selectClusterIdsByTaskId(5L)).thenReturn(List.of(30L));
        when(tableRelations.selectClusterIdsByTaskId(6L)).thenReturn(List.of(40L));

        DolphinDatasource dsUniqueA = new DolphinDatasource();
        dsUniqueA.setName("legacy_doris_a");
        dsUniqueA.setDatabase("sales_dw");
        DolphinDatasource dsUniqueB = new DolphinDatasource();
        dsUniqueB.setName("legacy_doris_b");
        dsUniqueB.setConnectionParams("{\"database\":\"sales_dw\",\"user\":\"u\"}");
        DolphinDatasource dsConfA = new DolphinDatasource();
        dsConfA.setName("legacy_mysql_sales");
        dsConfA.setDatabase("crm_sales");
        DolphinDatasource dsConfB = new DolphinDatasource();
        dsConfB.setName("legacy_mysql_mart");
        dsConfB.setDatabase("crm_mart");

        when(openApiClient.findDatasourceByName(eq(cfg), eq("legacy_doris_a"))).thenReturn(dsUniqueA);
        when(openApiClient.findDatasourceByName(eq(cfg), eq("legacy_doris_b"))).thenReturn(dsUniqueB);
        when(openApiClient.findDatasourceByName(eq(cfg), eq("legacy_mysql_sales"))).thenReturn(dsConfA);
        when(openApiClient.findDatasourceByName(eq(cfg), eq("legacy_mysql_mart"))).thenReturn(dsConfB);
        when(openApiClient.findDatasourceByName(eq(cfg), eq("legacy_gone"))).thenReturn(null);

        Logger logger = (Logger) LoggerFactory.getLogger(SchedulerAccountMigrationRunner.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            runner.run(new DefaultApplicationArguments());
        } finally {
            logger.detachAppender(appender);
        }

        // Only source 101 should have default_database updated to sales_dw
        ArgumentCaptor<LambdaUpdateWrapper<SpaceDatasource>> sourceUpdateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(sources, times(1)).update(isNull(), sourceUpdateCaptor.capture());
        LambdaUpdateWrapper<SpaceDatasource> updateWrapper = sourceUpdateCaptor.getValue();
        String whereClause = updateWrapper.getSqlSegment();
        assertTrue(whereClause.contains("default_database IS NULL"));
        assertTrue(updateWrapper.getSqlSet().contains("default_database"));
        assertTrue(updateWrapper.getParamNameValuePairs().values().contains(101L));
        assertTrue(updateWrapper.getParamNameValuePairs().values().contains("sales_dw"));
        assertEquals("sales_dw", uniqueSource.getDefaultDatabase());
        assertNull(conflictSource.getDefaultDatabase());
        assertNull(missingSource.getDefaultDatabase());
        assertEquals("already_set_db", presetSource.getDefaultDatabase());

        // Existing value never triggers a Dolphin lookup
        verify(openApiClient, never()).findDatasourceByName(eq(cfg), eq("legacy_preset"));

        // Conflicts and missing legacy datasource are logged at WARN listing candidates per space datasource
        List<String> warnMessages = appender.list.stream()
                .filter(e -> e.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
        assertTrue(warnMessages.stream().anyMatch(m -> m.contains("spaceDatasourceId=102")
                && m.contains("candidates=crm_sales,crm_mart")));
        assertTrue(warnMessages.stream().anyMatch(m -> m.contains("spaceDatasourceId=103")
                && m.contains("missingLegacyDatasources=legacy_gone")));
        assertFalse(warnMessages.stream().anyMatch(m -> m.contains("spaceDatasourceId=101")));
        assertFalse(warnMessages.stream().anyMatch(m -> m.contains("spaceDatasourceId=104")));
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
