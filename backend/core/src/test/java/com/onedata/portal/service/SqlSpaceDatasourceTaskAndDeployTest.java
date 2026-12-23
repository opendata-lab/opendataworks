package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.TaskDefinitionRequest;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.lineage.LineageValidationMode;
import com.onedata.portal.service.lineage.TaskLineageConsistencyChecker;
import com.onedata.portal.service.lineage.TaskLineageWriteService;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class SqlSpaceDatasourceTaskAndDeployTest {
    static {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, DataTask.class);
        TableInfoHelper.initTableInfo(assistant, DataWorkflow.class);
        TableInfoHelper.initTableInfo(assistant, SpaceDatasource.class);
        TableInfoHelper.initTableInfo(assistant, WorkflowTaskRelation.class);
        TableInfoHelper.initTableInfo(assistant, TableTaskRelation.class);
    }

    private SpaceAccessService spaces;
    private DataTaskMapper dataTaskMapper;
    private DataTaskIdentityArchiver identityArchiver;
    private DataLineageMapper dataLineageMapper;
    private TaskExecutionLogMapper executionLogMapper;
    private TableTaskRelationMapper tableTaskRelationMapper;
    private WorkflowTaskRelationMapper workflowTaskRelationMapper;
    private DataWorkflowMapper dataWorkflowMapper;
    private DolphinSchedulerService dolphinSchedulerService;
    private DataQueryService dataQueryService;
    private DorisClusterService dorisClusterService;
    private WorkflowService workflowService;
    private TaskLineageWriteService taskLineageWriteService;
    private TaskLineageConsistencyChecker lineageChecker;
    private BatchSyncConfigService batchSyncConfigService;
    private SpaceDatasourceMapper spaceDatasourceMapper;
    private DorisClusterMapper dorisClusterMapper;
    private SpaceMapper spaceMapper;
    private DataTaskService dataTaskService;
    private WorkflowDeployService deployService;

    @BeforeEach
    void setUp() {
        spaces = mock(SpaceAccessService.class);
        dataTaskMapper = mock(DataTaskMapper.class);
        identityArchiver = mock(DataTaskIdentityArchiver.class);
        dataLineageMapper = mock(DataLineageMapper.class);
        executionLogMapper = mock(TaskExecutionLogMapper.class);
        tableTaskRelationMapper = mock(TableTaskRelationMapper.class);
        workflowTaskRelationMapper = mock(WorkflowTaskRelationMapper.class);
        dataWorkflowMapper = mock(DataWorkflowMapper.class);
        dolphinSchedulerService = mock(DolphinSchedulerService.class);
        dataQueryService = mock(DataQueryService.class);
        dorisClusterService = mock(DorisClusterService.class);
        workflowService = mock(WorkflowService.class);
        taskLineageWriteService = mock(TaskLineageWriteService.class);
        lineageChecker = mock(TaskLineageConsistencyChecker.class);
        batchSyncConfigService = mock(BatchSyncConfigService.class);
        spaceDatasourceMapper = mock(SpaceDatasourceMapper.class);
        dorisClusterMapper = mock(DorisClusterMapper.class);
        spaceMapper = mock(SpaceMapper.class);

        dataTaskService = new DataTaskService(
                spaces, dataTaskMapper, identityArchiver, dataLineageMapper, executionLogMapper,
                tableTaskRelationMapper, workflowTaskRelationMapper, dataWorkflowMapper,
                dolphinSchedulerService, dataQueryService, dorisClusterService, workflowService,
                taskLineageWriteService, lineageChecker, batchSyncConfigService, mock(DataTableService.class),
                new WorkflowTableWriterGuard(dataWorkflowMapper, tableTaskRelationMapper), new ObjectMapper());
        dataTaskService.setSpaceDatasourceDependencies(spaceDatasourceMapper, dorisClusterMapper);

        deployService = new WorkflowDeployService(
                workflowTaskRelationMapper, dataTaskMapper, tableTaskRelationMapper,
                dolphinSchedulerService, dataWorkflowMapper, new ObjectMapper(),
                batchSyncConfigService, new SeaTunnelConfigRenderer(), mock(DorisConnectionService.class));
        deployService.setSpaceDatasourceDependencies(spaceDatasourceMapper, dorisClusterMapper, spaceMapper);
    }

    @Test
    void createSqlTaskRequiresSpaceDatasourceAndOverwritesClientDatasourceFields() {
        when(spaces.target(1L, true)).thenReturn(1L);
        DataTask missing = new DataTask();
        missing.setSpaceId(1L);
        missing.setTaskName("t_missing");
        missing.setDolphinNodeType("SQL");
        missing.setDatasourceName("manual_dolphin_ds");
        assertThrows(IllegalArgumentException.class,
                () -> dataTaskService.create(missing, List.of(), List.of(100L), LineageValidationMode.LENIENT));

        // Cross-space datasource rejected
        SpaceDatasource otherSpaceSd = new SpaceDatasource();
        otherSpaceSd.setId(99L);
        otherSpaceSd.setSpaceId(2L);
        otherSpaceSd.setClusterId(7L);
        otherSpaceSd.setName("other_doris");
        when(spaceDatasourceMapper.selectById(99L)).thenReturn(otherSpaceSd);
        DataTask crossSpace = new DataTask();
        crossSpace.setSpaceId(1L);
        crossSpace.setTaskName("t_cross");
        crossSpace.setDolphinNodeType("SQL");
        crossSpace.setSpaceDatasourceId(99L);
        assertThrows(ForbiddenException.class,
                () -> dataTaskService.create(crossSpace, List.of(), List.of(100L), LineageValidationMode.LENIENT));

        // Same-space datasource succeeds and server overwrites datasourceName & datasourceType
        SpaceDatasource ownSd = new SpaceDatasource();
        ownSd.setId(50L);
        ownSd.setSpaceId(1L);
        ownSd.setClusterId(7L);
        ownSd.setName("sales-doris");
        when(spaceDatasourceMapper.selectById(50L)).thenReturn(ownSd);
        DorisCluster endpoint = new DorisCluster();
        endpoint.setId(7L);
        endpoint.setSourceType("DORIS");
        when(dorisClusterMapper.selectById(7L)).thenReturn(endpoint);
        when(dataTaskMapper.selectCount(any())).thenReturn(0L);
        when(dataTaskMapper.insert(any(DataTask.class))).thenAnswer(inv -> {
            inv.getArgument(0, DataTask.class).setId(10L);
            return 1;
        });

        DataTask valid = new DataTask();
        valid.setSpaceId(1L);
        valid.setTaskName("t_valid");
        valid.setEngine("dolphin");
        valid.setDolphinNodeType("SQL");
        valid.setSpaceDatasourceId(50L);
        valid.setDatasourceName("ignored_client_name");
        valid.setDatasourceType("MYSQL");
        valid.setTaskSql("INSERT INTO a SELECT 1");

        dataTaskService.create(valid, List.of(), List.of(100L), LineageValidationMode.LENIENT);

        ArgumentCaptor<DataTask> inserted = ArgumentCaptor.forClass(DataTask.class);
        verify(dataTaskMapper).insert(inserted.capture());
        assertEquals(50L, inserted.getValue().getSpaceDatasourceId());
        assertEquals("odw_s1_ds50", inserted.getValue().getDatasourceName());
        assertEquals("DORIS", inserted.getValue().getDatasourceType());
    }

    @Test
    void mcpCreateTaskResolvesSpaceDatasourceNameToSpaceDatasourceId() {
        when(spaces.target(3L, true)).thenReturn(3L);
        SpaceDatasource sd = new SpaceDatasource();
        sd.setId(66L);
        sd.setSpaceId(3L);
        sd.setClusterId(8L);
        sd.setName("analytics_pg");
        when(spaceDatasourceMapper.selectOne(any())).thenReturn(sd);
        when(spaceDatasourceMapper.selectById(66L)).thenReturn(sd);
        DorisCluster endpoint = new DorisCluster();
        endpoint.setId(8L);
        endpoint.setSourceType("POSTGRESQL");
        when(dorisClusterMapper.selectById(8L)).thenReturn(endpoint);
        when(dataTaskMapper.selectCount(any())).thenReturn(0L);
        when(lineageChecker.findHighConfidenceGap(any(), any(), any()))
                .thenReturn(new TaskLineageConsistencyChecker.HighConfidenceGap());
        when(dataTaskMapper.insert(any(DataTask.class))).thenAnswer(inv -> {
            inv.getArgument(0, DataTask.class).setId(11L);
            return 1;
        });

        TaskDefinitionRequest req = new TaskDefinitionRequest();
        req.setSpaceId(3L);
        Map<String, Object> taskMap = new LinkedHashMap<>();
        taskMap.put("taskName", "mcp_sql");
        taskMap.put("engine", "dolphin");
        taskMap.put("dolphinNodeType", "SQL");
        taskMap.put("datasourceName", "analytics_pg");
        taskMap.put("taskSql", "INSERT INTO t SELECT 1");
        req.setTask(taskMap);
        req.setInputTableIds(List.of());
        req.setOutputTableIds(List.of(200L));

        dataTaskService.createFromDefinition(req, "svc_bot");

        ArgumentCaptor<DataTask> inserted = ArgumentCaptor.forClass(DataTask.class);
        verify(dataTaskMapper).insert(inserted.capture());
        assertEquals(66L, inserted.getValue().getSpaceDatasourceId());
        assertEquals("odw_s3_ds66", inserted.getValue().getDatasourceName());
        assertEquals("POSTGRESQL", inserted.getValue().getDatasourceType());
    }

    @Test
    void deployUsesSyncedSpaceDatasourceDolphinIdAndRejectsUnsyncedOrCrossSpace() {
        DolphinConfig cfg = new DolphinConfig();
        cfg.setId(1L);
        when(dolphinSchedulerService.target(any())).thenReturn(cfg);

        DataWorkflow wf = new DataWorkflow();
        wf.setId(1L);
        wf.setSpaceId(1L);
        wf.setWorkflowName("wf_sched");
        wf.setProjectCode(100L);
        wf.setGlobalParams("[]");

        WorkflowTaskRelation rel = new WorkflowTaskRelation();
        rel.setWorkflowId(1L);
        rel.setTaskId(10L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(List.of(rel));

        DataTask task = new DataTask();
        task.setId(10L);
        task.setSpaceId(1L);
        task.setTaskName("sql_node");
        task.setTaskSql("INSERT INTO a SELECT 1");
        task.setEngine("dolphin");
        task.setDolphinNodeType("SQL");
        task.setDolphinTaskCode(1001L);
        task.setDolphinTaskVersion(1);
        task.setSpaceDatasourceId(50L);
        task.setDatasourceName("odw_s1_doris");
        task.setDatasourceType("DORIS");
        task.setPriority(5);
        task.setRetryTimes(1);
        task.setRetryInterval(1);
        task.setTimeoutSeconds(60);
        when(dataTaskMapper.selectBatchIds(anyList())).thenReturn(List.of(task));
        when(tableTaskRelationMapper.selectList(any())).thenReturn(List.of());

        // 1) Unsynced source -> exact error message
        SpaceDatasource unsynced = new SpaceDatasource();
        unsynced.setId(50L);
        unsynced.setSpaceId(1L);
        unsynced.setClusterId(7L);
        unsynced.setDolphinSyncStatus("FAILED");
        unsynced.setDolphinDatasourceId(null);
        when(spaceDatasourceMapper.selectById(50L)).thenReturn(unsynced);

        BusinessException unsyncedEx = assertThrows(BusinessException.class, () -> deployService.deploy(wf));
        assertEquals("数据源未同步到 Dolphin，请在数据源页重新保存", unsyncedEx.getMessage());

        // 2) Cross-space source -> ForbiddenException
        SpaceDatasource cross = new SpaceDatasource();
        cross.setId(50L);
        cross.setSpaceId(2L);
        cross.setDolphinSyncStatus("SYNCED");
        cross.setDolphinDatasourceId(777L);
        when(spaceDatasourceMapper.selectById(50L)).thenReturn(cross);
        assertThrows(ForbiddenException.class, () -> deployService.deploy(wf));

        // 2b) Environment mismatch (workflow targets config 1, space synced to config 2) -> rejected
        SpaceDatasource synced = new SpaceDatasource();
        synced.setId(50L);
        synced.setSpaceId(1L);
        synced.setClusterId(7L);
        synced.setDolphinSyncStatus("SYNCED");
        synced.setDolphinDatasourceId(888L);
        when(spaceDatasourceMapper.selectById(50L)).thenReturn(synced);
        Space otherEnvSpace = new Space();
        otherEnvSpace.setId(1L);
        otherEnvSpace.setDolphinConfigId(2L);
        when(spaceMapper.selectById(1L)).thenReturn(otherEnvSpace);
        BusinessException envEx = assertThrows(BusinessException.class, () -> deployService.deploy(wf));
        assertTrue(envEx.getMessage().contains("环境不一致"));

        // 3) Synced source in matching env -> passes dolphin_datasource_id directly to Dolphin
        Space matchingSpace = new Space();
        matchingSpace.setId(1L);
        matchingSpace.setDolphinConfigId(1L);
        when(spaceMapper.selectById(1L)).thenReturn(matchingSpace);
        DorisCluster endpoint = new DorisCluster();
        endpoint.setId(7L);
        endpoint.setSourceType("DORIS");
        when(dorisClusterMapper.selectById(7L)).thenReturn(endpoint);
        when(dolphinSchedulerService.buildTaskDefinitionAtTarget(
                eq(cfg), anyLong(), anyInt(), anyString(), any(), anyString(), anyString(),
                anyInt(), anyInt(), anyInt(), anyString(), any(), anyString(), any(), any(), any()))
                .thenReturn(Collections.singletonMap("ok", true));
        when(dolphinSchedulerService.getProjectCodeAtTarget(cfg, true)).thenReturn(100L);
        when(dolphinSchedulerService.syncWorkflowAtTarget(
                eq(cfg), anyLong(), anyString(), any(), anyList(), anyList(), anyList(), any()))
                .thenReturn(9001L);

        deployService.deploy(wf);

        verify(dolphinSchedulerService).buildTaskDefinitionAtTarget(
                eq(cfg), eq(1001L), eq(1), eq("sql_node"), any(), anyString(),
                eq("MEDIUM"), eq(1), eq(1), eq(60),
                eq("SQL"), eq(888L), eq("DORIS"), any(), any(), any());
    }
}
