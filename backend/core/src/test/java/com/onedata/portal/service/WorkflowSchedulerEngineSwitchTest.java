package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.DolphinDatasourceOption;
import com.onedata.portal.dto.DolphinTaskGroupOption;
import com.onedata.portal.dto.workflow.WorkflowPublishRequest;
import com.onedata.portal.dto.workflow.WorkflowSchedulerEngineRequest;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.mapper.TaskExecutionLogMapper;
import com.onedata.portal.mapper.WorkflowPublishRecordMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import com.onedata.portal.mapper.WorkflowVersionMapper;
import com.onedata.portal.service.lineage.TaskLineageConsistencyChecker;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WorkflowSchedulerEngineSwitchTest {

    static {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, DataWorkflow.class);
        TableInfoHelper.initTableInfo(assistant, WorkflowTaskRelation.class);
        TableInfoHelper.initTableInfo(assistant, DataTask.class);
        TableInfoHelper.initTableInfo(assistant, com.onedata.portal.entity.TableTaskRelation.class);
    }

    @Mock
    private DataWorkflowMapper dataWorkflowMapper;
    @Mock
    private WorkflowTaskRelationMapper workflowTaskRelationMapper;
    @Mock
    private DolphinSchedulerService dolphinSchedulerService;
    @Mock
    private DataTaskMapper dataTaskMapper;
    @Mock
    private TableTaskRelationMapper tableTaskRelationMapper;
    @Mock
    private TaskExecutionLogMapper taskExecutionLogMapper;
    @Mock
    private WorkflowTopologyService workflowTopologyService;
    @Mock
    private DolphinConfigService dolphinConfigService;
    @Mock
    private WorkflowQueryService workflowQueryService;
    @Mock
    private WorkflowTaskRelationService workflowTaskRelationService;
    @Mock
    private WorkflowCommandService workflowCommandService;
    @Mock
    private RuntimeBindingLock runtimeBindingLock;

    private WorkflowService workflowService;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper();
        WorkflowDefinitionAssembler workflowDefinitionAssembler =
                new WorkflowDefinitionAssembler(
                        objectMapper,
                        dolphinSchedulerService,
                        dataTaskMapper,
                        tableTaskRelationMapper,
                        workflowTaskRelationService);
        WorkflowExecutionService workflowExecutionService = new WorkflowExecutionService(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class),
                dataWorkflowMapper,
                workflowTaskRelationMapper,
                taskExecutionLogMapper,
                dolphinSchedulerService,
                dolphinConfigService,
                runtimeBindingLock,
                workflowDefinitionAssembler);
        workflowService = new WorkflowService(
                dataWorkflowMapper,
                workflowTaskRelationMapper,
                workflowTopologyService,
                workflowQueryService,
                workflowTaskRelationService,
                workflowExecutionService,
                workflowCommandService,
                workflowDefinitionAssembler);
    }

    @Test
    void switchSchedulerEngineShouldResetRuntimeBindingAndKeepPlatformDefinition() throws Exception {
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setDolphinConfigId(1L);
        workflow.setWorkflowCode(5001L);
        workflow.setProjectCode(11L);
        workflow.setWorkflowName("wf_order");
        workflow.setStatus("online");
        workflow.setPublishStatus("published");
        workflow.setLastPublishedVersionId(88L);
        workflow.setCurrentVersionId(99L);
        workflow.setDefinitionJson("{\"processDefinition\":{\"code\":5001,\"workflowCode\":5001,\"projectCode\":11,"
                + "\"name\":\"wf_order\",\"taskGroupName\":\"tg_default\"},"
                + "\"taskDefinitionList\":[{\"taskCode\":1001,\"taskGroupId\":12,"
                + "\"taskGroupName\":\"tg_default\",\"taskParams\":{}}],"
                + "\"schedule\":{\"id\":900,\"scheduleId\":900,\"dolphinScheduleId\":900,"
                + "\"crontab\":\"0 0 1 * * ? *\",\"scheduleState\":\"ONLINE\"},"
                + "\"xPlatformWorkflowMeta\":{\"workflowCode\":5001,\"projectCode\":11}}");
        workflow.setDolphinScheduleId(900L);
        workflow.setScheduleState("ONLINE");
        workflow.setScheduleCron("0 0 1 * * ? *");

        DolphinConfig target = new DolphinConfig();
        target.setId(2L);
        target.setConfigName("new-dolphin");
        target.setIsActive(true);
        target.setProjectName("new_project");

        WorkflowSchedulerEngineRequest request = new WorkflowSchedulerEngineRequest();
        request.setDolphinConfigId(2L);
        request.setOperator("tester");

        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(dolphinConfigService.getEnabledConfig(2L)).thenReturn(target);
        when(dolphinSchedulerService.testConnection(2L)).thenReturn(true);
        when(dolphinSchedulerService.getProjectCode(2L, true)).thenReturn(22L);
        DolphinTaskGroupOption targetGroup = new DolphinTaskGroupOption();
        targetGroup.setId(71);
        targetGroup.setName("tg_default");
        when(dolphinSchedulerService.listTaskGroups(null, 2L))
                .thenReturn(Collections.singletonList(targetGroup));

        DataWorkflow result = workflowService.switchSchedulerEngine(1L, request);

        InOrder inOrder = inOrder(runtimeBindingLock, dataWorkflowMapper);
        inOrder.verify(runtimeBindingLock).acquire();
        inOrder.verify(dataWorkflowMapper).selectById(1L);

        assertEquals(Long.valueOf(2L), result.getDolphinConfigId());
        assertNull(result.getWorkflowCode());
        assertEquals(Long.valueOf(22L), result.getProjectCode());
        assertNull(result.getDolphinScheduleId());
        assertEquals("OFFLINE", result.getScheduleState());
        assertEquals("offline", result.getStatus());
        assertEquals("never", result.getPublishStatus());
        assertNull(result.getLastPublishedVersionId());
        assertEquals(Long.valueOf(99L), result.getCurrentVersionId());
        assertEquals("0 0 1 * * ? *", result.getScheduleCron());

        ArgumentCaptor<LambdaUpdateWrapper<DataWorkflow>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(dataWorkflowMapper).update(eq(null), wrapperCaptor.capture());
        verify(dataWorkflowMapper, never()).updateById(org.mockito.ArgumentMatchers.any());

        String sqlSet = wrapperCaptor.getValue().getSqlSet();
        assertTrue(sqlSet.contains("workflow_code"), sqlSet);
        assertTrue(sqlSet.contains("dolphin_schedule_id"), sqlSet);
        assertTrue(sqlSet.contains("last_published_version_id"), sqlSet);

        JsonNode root = new ObjectMapper().readTree(result.getDefinitionJson());
        JsonNode processDefinition = root.path("processDefinition");
        assertFalse(processDefinition.has("code"));
        assertFalse(processDefinition.has("workflowCode"));
        assertFalse(processDefinition.has("processDefinitionCode"));
        assertEquals(22L, processDefinition.path("projectCode").asLong());
        assertFalse(root.path("xPlatformWorkflowMeta").has("workflowCode"));
        assertEquals(22L, root.path("xPlatformWorkflowMeta").path("projectCode").asLong());
        assertFalse(root.path("schedule").has("id"));
        assertFalse(root.path("schedule").has("scheduleId"));
        assertFalse(root.path("schedule").has("dolphinScheduleId"));
        assertEquals("OFFLINE", root.path("schedule").path("scheduleState").asText());
        assertEquals(71, root.path("taskDefinitionList").get(0).path("taskGroupId").asInt());
    }

    @Test
    void switchSchedulerEngineShouldReResolveDatasourceByNameInTargetCatalog() throws Exception {
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setDolphinConfigId(1L);
        workflow.setWorkflowCode(5001L);
        workflow.setProjectCode(11L);
        workflow.setWorkflowName("wf_order");
        workflow.setStatus("online");
        workflow.setPublishStatus("published");
        workflow.setDefinitionJson("{\"processDefinition\":{\"code\":5001,\"workflowCode\":5001,\"projectCode\":11,\"name\":\"wf_order\"},"
                + "\"taskDefinitionList\":[{\"taskCode\":1001,\"taskType\":\"SQL\",\"nodeType\":\"SQL\","
                + "\"taskParams\":{\"datasourceId\":10,\"datasource\":10,\"datasourceName\":\"ds_shared\","
                + "\"datasourceType\":\"MYSQL\",\"type\":\"MYSQL\"}}],"
                + "\"schedule\":{\"id\":900,\"scheduleState\":\"ONLINE\"}}");

        DolphinConfig target = new DolphinConfig();
        target.setId(2L);
        target.setConfigName("env-b");
        target.setIsActive(true);
        target.setProjectName("proj_b");

        WorkflowSchedulerEngineRequest request = new WorkflowSchedulerEngineRequest();
        request.setDolphinConfigId(2L);
        request.setOperator("tester");

        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(dolphinConfigService.getEnabledConfig(2L)).thenReturn(target);
        when(dolphinSchedulerService.testConnection(2L)).thenReturn(true);
        when(dolphinSchedulerService.getProjectCode(2L, true)).thenReturn(22L);

        DolphinDatasourceOption targetDs = new DolphinDatasourceOption();
        targetDs.setId(201L);
        targetDs.setName("ds_shared");
        targetDs.setType("DORIS");
        when(dolphinSchedulerService.listDatasources(null, null, 2L))
                .thenReturn(Collections.singletonList(targetDs));

        DataWorkflow result = workflowService.switchSchedulerEngine(1L, request);

        JsonNode taskParams = new ObjectMapper().readTree(result.getDefinitionJson())
                .path("taskDefinitionList").get(0).path("taskParams");
        assertEquals(201L, taskParams.path("datasourceId").asLong());
        assertEquals(201L, taskParams.path("datasource").asLong());
        assertEquals("ds_shared", taskParams.path("datasourceName").asText());
        assertEquals("DORIS", taskParams.path("datasourceType").asText());
        assertEquals("DORIS", taskParams.path("type").asText());
    }

    @Test
    void switchSchedulerEngineShouldClearUnmatchedDatasourceIdAndBlockPublishWithReadableMessage() throws Exception {
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setDolphinConfigId(1L);
        workflow.setWorkflowCode(5001L);
        workflow.setProjectCode(11L);
        workflow.setWorkflowName("wf_order");
        workflow.setStatus("online");
        workflow.setPublishStatus("published");
        workflow.setCurrentVersionId(99L);
        workflow.setDefinitionJson("{\"processDefinition\":{\"code\":5001,\"workflowCode\":5001,\"projectCode\":11,\"name\":\"wf_order\"},"
                + "\"taskDefinitionList\":["
                + "{\"taskCode\":1001,\"taskName\":\"task_unmatched\",\"taskType\":\"SQL\",\"nodeType\":\"SQL\","
                + "\"taskParams\":{\"datasourceId\":10,\"datasource\":10,\"datasourceName\":\"ds_only_in_a\","
                + "\"datasourceType\":\"MYSQL\",\"type\":\"MYSQL\"}},"
                + "{\"taskCode\":2002,\"taskName\":\"task_sync\",\"taskType\":\"SEATUNNEL\",\"nodeType\":\"SEATUNNEL\","
                + "\"taskParams\":{}}"
                + "]}");

        DolphinConfig target = new DolphinConfig();
        target.setId(2L);
        target.setConfigName("env-b");
        target.setIsActive(true);
        target.setProjectName("proj_b");

        WorkflowSchedulerEngineRequest request = new WorkflowSchedulerEngineRequest();
        request.setDolphinConfigId(2L);
        request.setOperator("tester");

        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(dolphinConfigService.getEnabledConfig(2L)).thenReturn(target);
        when(dolphinSchedulerService.testConnection(2L)).thenReturn(true);
        when(dolphinSchedulerService.getProjectCode(2L, true)).thenReturn(22L);

        // 目标环境 B 存在同数值 ID=10 的不同数据源，但没有同名数据源 ds_only_in_a
        DolphinDatasourceOption unrelatedSameId = new DolphinDatasourceOption();
        unrelatedSameId.setId(10L);
        unrelatedSameId.setName("ds_other_in_b");
        unrelatedSameId.setType("POSTGRESQL");
        when(dolphinSchedulerService.listDatasources(null, null, 2L))
                .thenReturn(Collections.singletonList(unrelatedSameId));

        DataWorkflow switched = workflowService.switchSchedulerEngine(1L, request);

        JsonNode taskList = new ObjectMapper().readTree(switched.getDefinitionJson()).path("taskDefinitionList");
        JsonNode sqlTaskParams = taskList.get(0).path("taskParams");
        assertFalse(sqlTaskParams.has("datasourceId"), "目标环境无同名数据源时必须清除旧 datasourceId");
        assertFalse(sqlTaskParams.has("datasource"), "目标环境无同名数据源时必须清除旧 datasource");
        assertEquals("ds_only_in_a", sqlTaskParams.path("datasourceName").asText());
        assertEquals("MYSQL", sqlTaskParams.path("datasourceType").asText(), "不得按旧 ID 误匹配目标环境其他数据源类型");

        JsonNode seatunnelTaskParams = taskList.get(1).path("taskParams");
        assertFalse(seatunnelTaskParams.has("datasourceId"));
        assertFalse(seatunnelTaskParams.has("datasource"));

        // 切换后直接发布必须被现有发布校验拦住，并明确指出任务名和数据源名
        WorkflowPublishRecordMapper publishRecordMapper = mock(WorkflowPublishRecordMapper.class);
        WorkflowVersionMapper workflowVersionMapper = mock(WorkflowVersionMapper.class);
        DolphinRuntimeDefinitionService runtimeDefinitionService = mock(DolphinRuntimeDefinitionService.class);
        WorkflowRuntimeDiffService runtimeDiffService = new WorkflowRuntimeDiffService(new ObjectMapper());
        WorkflowDeployService workflowDeployService = mock(WorkflowDeployService.class);
        WorkflowService mockWorkflowService = mock(WorkflowService.class);
        WorkflowVersionService workflowVersionService = mock(WorkflowVersionService.class);
        TaskLineageConsistencyChecker lineageConsistencyChecker = mock(TaskLineageConsistencyChecker.class);

        WorkflowPublishService publishService = new WorkflowPublishService(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class),
                publishRecordMapper,
                workflowVersionMapper,
                dataWorkflowMapper,
                dataTaskMapper,
                workflowTaskRelationMapper,
                tableTaskRelationMapper,
                runtimeDefinitionService,
                runtimeDiffService,
                workflowDeployService,
                dolphinSchedulerService,
                mockWorkflowService,
                null,
                workflowVersionService,
                lineageConsistencyChecker,
                mock(com.onedata.portal.service.lineage.TaskLineageWriteService.class),
                runtimeBindingLock,
                new ObjectMapper());

        WorkflowTaskRelation relSql = new WorkflowTaskRelation();
        relSql.setWorkflowId(1L);
        relSql.setTaskId(101L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(relSql));

        DataTask sqlTask = new DataTask();
        sqlTask.setId(101L);
        sqlTask.setTaskName("task_unmatched");
        sqlTask.setDolphinNodeType("SQL");
        sqlTask.setDolphinTaskCode(1001L);
        sqlTask.setDolphinTaskVersion(1);
        sqlTask.setDatasourceName("ds_only_in_a");
        sqlTask.setDatasourceType("MYSQL");
        sqlTask.setTaskSql("SELECT 1");
        when(dataTaskMapper.selectBatchIds(anyList())).thenReturn(Collections.singletonList(sqlTask));
        when(tableTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(mockWorkflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(switched);

        WorkflowPublishRequest publishRequest = new WorkflowPublishRequest();
        publishRequest.setOperation("deploy");
        publishRequest.setOperator("tester");
        publishRequest.setConfirmDiff(true);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> publishService.publish(1L, publishRequest));
        assertTrue(ex.getMessage().contains("task_unmatched"), ex.getMessage());
        assertTrue(ex.getMessage().contains("ds_only_in_a"), ex.getMessage());
        verify(workflowDeployService, never()).deploy(any());
    }

    @Test
    void switchSchedulerEngineShouldLeaveWorkflowUnchangedWhenTargetEnvIsSame() throws Exception {
        String originalDefinition = "{\"processDefinition\":{\"code\":5001,\"workflowCode\":5001,\"projectCode\":11,\"name\":\"wf_order\"},"
                + "\"taskDefinitionList\":[{\"taskCode\":1001,\"taskGroupId\":12,\"taskGroupName\":\"tg_default\","
                + "\"taskParams\":{\"datasourceId\":10,\"datasource\":10,\"datasourceName\":\"ds_shared\","
                + "\"datasourceType\":\"MYSQL\",\"type\":\"MYSQL\"}}],"
                + "\"schedule\":{\"id\":900,\"scheduleState\":\"ONLINE\"}}";
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setDolphinConfigId(1L);
        workflow.setWorkflowCode(5001L);
        workflow.setProjectCode(11L);
        workflow.setWorkflowName("wf_order");
        workflow.setStatus("online");
        workflow.setPublishStatus("published");
        workflow.setLastPublishedVersionId(88L);
        workflow.setCurrentVersionId(99L);
        workflow.setDolphinScheduleId(900L);
        workflow.setScheduleState("ONLINE");
        workflow.setDefinitionJson(originalDefinition);

        WorkflowSchedulerEngineRequest request = new WorkflowSchedulerEngineRequest();
        request.setDolphinConfigId(1L);
        request.setOperator("tester");

        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);

        DataWorkflow result = workflowService.switchSchedulerEngine(1L, request);

        assertEquals(Long.valueOf(1L), result.getDolphinConfigId());
        assertEquals(Long.valueOf(5001L), result.getWorkflowCode());
        assertEquals(Long.valueOf(11L), result.getProjectCode());
        assertEquals(Long.valueOf(900L), result.getDolphinScheduleId());
        assertEquals("published", result.getPublishStatus());
        assertEquals("online", result.getStatus());
        assertEquals(originalDefinition, result.getDefinitionJson());
        JsonNode taskNode = new ObjectMapper().readTree(result.getDefinitionJson()).path("taskDefinitionList").get(0);
        assertEquals(12, taskNode.path("taskGroupId").asInt());
        assertEquals(10L, taskNode.path("taskParams").path("datasourceId").asLong());
        assertEquals(10L, taskNode.path("taskParams").path("datasource").asLong());
        verify(dataWorkflowMapper, never()).update(any(), any());
        verifyNoInteractions(dolphinConfigService, dolphinSchedulerService);
    }
}
