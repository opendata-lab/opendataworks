package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.task.BatchSyncConfig;
import com.onedata.portal.dto.workflow.runtime.RuntimeSyncIssue;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.TableTaskRelation;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WorkflowDeployServiceTest {

    static {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, WorkflowTaskRelation.class);
        TableInfoHelper.initTableInfo(assistant, TableTaskRelation.class);
        TableInfoHelper.initTableInfo(assistant, DataTask.class);
        TableInfoHelper.initTableInfo(assistant, DataWorkflow.class);
    }

    @Mock
    private WorkflowTaskRelationMapper workflowTaskRelationMapper;

    @Mock
    private DataTaskMapper dataTaskMapper;

    @Mock
    private TableTaskRelationMapper tableTaskRelationMapper;

    @Mock
    private DolphinSchedulerService dolphinSchedulerService;

    @Mock
    private DataWorkflowMapper workflowMapper;

    @Mock
    private BatchSyncConfigService batchSyncConfigService;

    @Mock
    private DorisConnectionService dorisConnectionService;

    private SeaTunnelConfigRenderer seaTunnelConfigRenderer;
    private WorkflowDeployService service;
    private DolphinConfig defaultConfig;

    @BeforeEach
    void setUp() {
        seaTunnelConfigRenderer = new SeaTunnelConfigRenderer();
        service = new WorkflowDeployService(
                workflowTaskRelationMapper,
                dataTaskMapper,
                tableTaskRelationMapper,
                dolphinSchedulerService,
                workflowMapper,
                new ObjectMapper(),
                batchSyncConfigService,
                seaTunnelConfigRenderer,
                dorisConnectionService);

        // 部署开始前会先定下本次使用的 Dolphin 环境；工作流未绑定时解析当前默认环境
        defaultConfig = new DolphinConfig();
        defaultConfig.setId(1L);
        defaultConfig.setConfigName("default-dolphin");
        defaultConfig.setWorkerGroup("wg-default");
        lenient().when(dolphinSchedulerService.target(any())).thenReturn(defaultConfig);
        lenient().when(dolphinSchedulerService.listTaskGroupsAtTarget(any(), any())).thenAnswer(call -> {
            var group = new com.onedata.portal.dto.DolphinTaskGroupOption();
            group.setId(call.getArgument(0) == defaultConfig ? 77 : 88);
            return java.util.List.of(group);
        });
    }

    @Test
    void deployShouldFailFastWhenTaskRuntimeMetadataMissing() {
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setWorkflowName("wf_test");
        workflow.setProjectCode(11L);
        workflow.setDescription("workflow description");

        WorkflowTaskRelation relation = new WorkflowTaskRelation();
        relation.setWorkflowId(1L);
        relation.setTaskId(10L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(relation));

        DataTask task = new DataTask();
        task.setId(10L);
        task.setTaskName("task_missing_meta");
        task.setEngine("dolphin");
        task.setDolphinTaskCode(null);
        task.setDolphinTaskVersion(null);
        when(dataTaskMapper.selectBatchIds(anyList())).thenReturn(Collections.singletonList(task));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.deploy(workflow));
        assertTrue(ex.getMessage().contains("缺少 Dolphin 元数据"));
        verify(dolphinSchedulerService, never()).getProjectCodeAtTarget(any(), anyBoolean());
        verify(dolphinSchedulerService, never()).syncWorkflowAtTarget(
                eq(defaultConfig),
                anyLong(),
                anyString(),
                anyString(),
                anyList(),
                anyList(),
                anyList(),
                any());
    }

    @Test
    void deployShouldBuildDolphinPayloadFromPersistedMetadata() {
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setWorkflowName("wf_test");
        workflow.setProjectCode(20001L);
        workflow.setDescription("workflow deploy description");
        workflow.setTaskGroupName("tg_default");
        workflow.setGlobalParams("[]");
        workflow.setDefinitionJson("{\"taskDefinitionList\":["
                + "{\"taskCode\":1001,\"taskGroupId\":77,\"taskParams\":{\"datasourceId\":901,\"datasourceType\":\"MYSQL\"}},"
                + "{\"taskCode\":2002,\"taskGroupId\":77,\"taskParams\":{\"datasourceId\":901,\"datasourceType\":\"MYSQL\"}}]}");

        WorkflowTaskRelation relA = new WorkflowTaskRelation();
        relA.setWorkflowId(1L);
        relA.setTaskId(10L);
        WorkflowTaskRelation relB = new WorkflowTaskRelation();
        relB.setWorkflowId(1L);
        relB.setTaskId(20L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Arrays.asList(relA, relB));

        DataTask taskA = new DataTask();
        taskA.setId(10L);
        taskA.setTaskName("task_a");
        taskA.setTaskDesc("desc-a");
        taskA.setTaskSql("INSERT INTO dwd_a SELECT * FROM ods_a");
        taskA.setEngine("dolphin");
        taskA.setDolphinNodeType("SQL");
        taskA.setDolphinTaskCode(1001L);
        taskA.setDolphinTaskVersion(3);
        taskA.setDatasourceName("ds_main");
        taskA.setDatasourceType("DORIS");
        taskA.setTaskGroupName("tg_sql");
        taskA.setDolphinFlag("NO");
        taskA.setPriority(8);
        taskA.setRetryTimes(4);
        taskA.setRetryInterval(6);
        taskA.setTimeoutSeconds(180);

        DataTask taskB = new DataTask();
        taskB.setId(20L);
        taskB.setTaskName("task_b");
        taskB.setTaskDesc("desc-b");
        taskB.setTaskSql("INSERT INTO dws_b SELECT * FROM dwd_a");
        taskB.setEngine("dolphin");
        taskB.setDolphinNodeType("SQL");
        taskB.setDolphinTaskCode(2002L);
        taskB.setDolphinTaskVersion(5);
        taskB.setDatasourceName("ds_main");
        taskB.setDatasourceType("DORIS");
        taskB.setTaskGroupName("tg_sql");
        taskB.setDolphinFlag("YES");
        taskB.setPriority(5);
        taskB.setRetryTimes(2);
        taskB.setRetryInterval(3);
        taskB.setTimeoutSeconds(90);

        when(dataTaskMapper.selectBatchIds(anyList())).thenReturn(Arrays.asList(taskA, taskB));

        TableTaskRelation relWriteA = new TableTaskRelation();
        relWriteA.setTaskId(10L);
        relWriteA.setTableId(501L);
        relWriteA.setRelationType("write");
        TableTaskRelation relReadB = new TableTaskRelation();
        relReadB.setTaskId(20L);
        relReadB.setTableId(501L);
        relReadB.setRelationType("read");
        when(tableTaskRelationMapper.selectList(any())).thenReturn(Arrays.asList(relWriteA, relReadB));

        when(dolphinSchedulerService.buildTaskDefinitionAtTarget(eq(defaultConfig), anyLong(), anyInt(), anyString(),
                anyString(), anyString(), anyString(), anyInt(), anyInt(), anyInt(), anyString(), any(), anyString(),
                anyString(), any(), any()))
                .thenReturn(Collections.singletonMap("ok", true));
        when(dolphinSchedulerService.buildRelation(anyLong(), anyInt(), anyLong(), anyInt()))
                .thenAnswer(invocation -> dolphinRelation(
                        invocation.getArgument(0),
                        invocation.getArgument(1),
                        invocation.getArgument(2),
                        invocation.getArgument(3)));
        when(dolphinSchedulerService.buildLocation(anyLong(), anyInt(), anyInt()))
                .thenAnswer(invocation -> dolphinLocation(invocation.getArgument(0)));
        when(dolphinSchedulerService.syncWorkflowAtTarget(
                eq(defaultConfig),
                anyLong(),
                anyString(),
                anyString(),
                anyList(),
                anyList(),
                anyList(),
                any()))
                .thenReturn(90001L);
        when(dolphinSchedulerService.getProjectCodeAtTarget(defaultConfig, true)).thenReturn(11L);

        WorkflowDeployService.DeploymentResult result = service.deploy(workflow);
        assertEquals(90001L, result.getWorkflowCode());
        assertEquals(11L, result.getProjectCode());
        assertEquals(2, result.getTaskCount());

        ArgumentCaptor<Integer> retryTimesCaptor = ArgumentCaptor.forClass(Integer.class);
        ArgumentCaptor<Integer> retryIntervalCaptor = ArgumentCaptor.forClass(Integer.class);
        ArgumentCaptor<Integer> timeoutCaptor = ArgumentCaptor.forClass(Integer.class);
        ArgumentCaptor<String> priorityCaptor = ArgumentCaptor.forClass(String.class);
        verify(dolphinSchedulerService).buildTaskDefinitionAtTarget(
                eq(defaultConfig),
                eq(1001L), eq(3), eq("task_a"), eq("desc-a"), anyString(),
                priorityCaptor.capture(),
                retryTimesCaptor.capture(),
                retryIntervalCaptor.capture(),
                timeoutCaptor.capture(),
                eq("SQL"), eq(901L), eq("MYSQL"), eq("NO"), eq(77), eq(null));
        assertEquals("HIGH", priorityCaptor.getValue());
        assertEquals(Integer.valueOf(4), retryTimesCaptor.getValue());
        assertEquals(Integer.valueOf(6), retryIntervalCaptor.getValue());
        assertEquals(Integer.valueOf(180), timeoutCaptor.getValue());

        verify(dolphinSchedulerService).buildRelation(1001L, 3, 2002L, 5);
        verify(dolphinSchedulerService).syncWorkflowAtTarget(
                eq(defaultConfig),
                anyLong(),
                eq("wf_test"),
                eq("workflow deploy description"),
                anyList(),
                anyList(),
                anyList(),
                eq("[]"));
        verify(dolphinSchedulerService, never()).checkWorkflowExistsAtTarget(any(), anyLong());
        verify(dolphinSchedulerService, never()).listDatasources(any(), any());
        verify(dolphinSchedulerService, never()).listTaskGroups(any());
    }

    @ParameterizedTest
    @CsvSource({"SHELL, echo hi; exit 3", "PYTHON, print(1+1)"})
    void deployShouldIgnoreStaleWorkflowCodeAndSendOriginalScript(String nodeType, String script) {
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setWorkflowName("wf_switched");
        workflow.setProjectCode(22L);
        workflow.setWorkflowCode(5001L);
        workflow.setPublishStatus("never");
        workflow.setDescription("switched workflow");
        workflow.setGlobalParams("[]");

        WorkflowTaskRelation relation = new WorkflowTaskRelation();
        relation.setWorkflowId(1L);
        relation.setTaskId(10L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(relation));

        DataTask task = new DataTask();
        task.setId(10L);
        task.setTaskName("task_script");
        task.setTaskDesc("desc");
        task.setTaskSql(script);
        task.setEngine("dolphin");
        task.setDolphinNodeType(nodeType);
        task.setDolphinTaskCode(1001L);
        task.setDolphinTaskVersion(1);
        task.setPriority(5);
        task.setRetryTimes(1);
        task.setRetryInterval(1);
        task.setTimeoutSeconds(60);
        when(dataTaskMapper.selectBatchIds(anyList())).thenReturn(Collections.singletonList(task));
        when(tableTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());

        when(dolphinSchedulerService.buildTaskDefinitionAtTarget(eq(defaultConfig), anyLong(), anyInt(), anyString(),
                anyString(), anyString(), anyString(), anyInt(), anyInt(), anyInt(), anyString(), any(), any(), any(),
                any(), any()))
                .thenAnswer(org.mockito.AdditionalAnswers.delegatesTo(
                        new DolphinSchedulerService(null, new ObjectMapper(), null)));
        when(dolphinSchedulerService.buildRelation(anyLong(), anyInt(), anyLong(), anyInt()))
                .thenAnswer(invocation -> dolphinRelation(
                        invocation.getArgument(0),
                        invocation.getArgument(1),
                        invocation.getArgument(2),
                        invocation.getArgument(3)));
        when(dolphinSchedulerService.buildLocation(anyLong(), anyInt(), anyInt()))
                .thenAnswer(invocation -> dolphinLocation(invocation.getArgument(0)));
        when(dolphinSchedulerService.getProjectCodeAtTarget(defaultConfig, true)).thenReturn(22L);
        when(dolphinSchedulerService.syncWorkflowAtTarget(
                eq(defaultConfig),
                anyLong(),
                anyString(),
                anyString(),
                anyList(),
                anyList(),
                anyList(),
                any()))
                .thenReturn(90002L);

        WorkflowDeployService.DeploymentResult result = service.deploy(workflow);

        assertEquals(90002L, result.getWorkflowCode());
        ArgumentCaptor<Long> workflowCodeCaptor = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<List<Map<String, Object>>> definitions = ArgumentCaptor.captor();
        verify(dolphinSchedulerService).syncWorkflowAtTarget(
                eq(defaultConfig),
                workflowCodeCaptor.capture(),
                eq("wf_switched"),
                eq("switched workflow"),
                definitions.capture(),
                anyList(),
                anyList(),
                eq("[]"));
        assertEquals(Long.valueOf(0L), workflowCodeCaptor.getValue());
        Map<String, Object> definition = definitions.getValue().get(0);
        assertEquals(nodeType, definition.get("taskType"));
        assertEquals(script, new ObjectMapper().valueToTree(definition.get("taskParams")).path("rawScript").asText());
        verify(dolphinSchedulerService, never()).checkWorkflowExistsAtTarget(any(), anyLong());
    }

    @Test
    void deployShouldRejectCyclicTaskDependenciesWithoutStackOverflow() {
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setWorkflowName("wf_cycle");

        WorkflowTaskRelation relA = new WorkflowTaskRelation();
        relA.setWorkflowId(1L);
        relA.setTaskId(10L);
        WorkflowTaskRelation relB = new WorkflowTaskRelation();
        relB.setWorkflowId(1L);
        relB.setTaskId(20L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Arrays.asList(relA, relB));

        DataTask taskA = taskWithDolphinIdentity(10L, "task_a", 1001L);
        DataTask taskB = taskWithDolphinIdentity(20L, "task_b", 2002L);
        when(dataTaskMapper.selectBatchIds(anyList())).thenReturn(Arrays.asList(taskA, taskB));

        TableTaskRelation writeA = tableRelation(10L, 501L, "write");
        TableTaskRelation readA = tableRelation(10L, 502L, "read");
        TableTaskRelation writeB = tableRelation(20L, 502L, "write");
        TableTaskRelation readB = tableRelation(20L, 501L, "read");
        when(tableTaskRelationMapper.selectList(any()))
                .thenReturn(Arrays.asList(writeA, readA, writeB, readB));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.deploy(workflow));

        assertTrue(ex.getMessage().contains("循环依赖"));
        assertTrue(ex.getMessage().contains("task_a"));
        assertTrue(ex.getMessage().contains("task_b"));
        verify(dolphinSchedulerService, never()).getProjectCodeAtTarget(any(), anyBoolean());
        verify(dolphinSchedulerService, never()).syncWorkflowAtTarget(
                eq(defaultConfig),
                anyLong(),
                anyString(),
                anyString(),
                anyList(),
                anyList(),
                anyList(),
                any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void deployShouldBuildTaskDefinitionsAgainstBoundNonDefaultDolphinConfig() {
        DolphinConfig boundConfig = new DolphinConfig();
        boundConfig.setId(2L);
        boundConfig.setWorkerGroup("wg-prod");
        when(dolphinSchedulerService.target(any())).thenReturn(boundConfig);

        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setWorkflowName("wf_bound_prod");
        workflow.setDolphinConfigId(2L);
        workflow.setProjectCode(30002L);
        workflow.setDescription("prod deploy");
        workflow.setGlobalParams("[]");
        workflow.setDefinitionJson("{\"taskDefinitionList\":["
                + "{\"taskCode\":1001,\"taskGroupId\":88,\"taskParams\":{\"datasourceId\":902,\"datasourceType\":\"DORIS\"}}]}");

        WorkflowTaskRelation relation = new WorkflowTaskRelation();
        relation.setWorkflowId(1L);
        relation.setTaskId(10L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(relation));

        DataTask task = new DataTask();
        task.setId(10L);
        task.setTaskName("task_prod");
        task.setTaskDesc("desc-prod");
        task.setTaskSql("INSERT INTO dwd_a SELECT 1");
        task.setEngine("dolphin");
        task.setDolphinNodeType("SQL");
        task.setDolphinTaskCode(1001L);
        task.setDolphinTaskVersion(2);
        task.setDatasourceName("ds_prod");
        task.setDatasourceType("DORIS");
        task.setTaskGroupName("tg_prod");
        task.setDolphinFlag("YES");
        task.setPriority(5);
        task.setRetryTimes(1);
        task.setRetryInterval(2);
        task.setTimeoutSeconds(120);
        when(dataTaskMapper.selectBatchIds(anyList())).thenReturn(Collections.singletonList(task));
        when(tableTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());

        DolphinSchedulerService realTaskBuilder = new DolphinSchedulerService(null, new ObjectMapper(), null);
        when(dolphinSchedulerService.buildTaskDefinitionAtTarget(
                any(DolphinConfig.class), anyLong(), anyInt(), anyString(), anyString(), anyString(),
                anyString(), anyInt(), anyInt(), anyInt(), anyString(), any(), anyString(), anyString(), any(), any()))
                .thenAnswer(invocation -> realTaskBuilder.buildTaskDefinitionAtTarget(
                        invocation.getArgument(0),
                        invocation.getArgument(1),
                        invocation.getArgument(2),
                        invocation.getArgument(3),
                        invocation.getArgument(4),
                        invocation.getArgument(5),
                        invocation.getArgument(6),
                        invocation.getArgument(7),
                        invocation.getArgument(8),
                        invocation.getArgument(9),
                        invocation.getArgument(10),
                        invocation.getArgument(11),
                        invocation.getArgument(12),
                        invocation.getArgument(13),
                        invocation.getArgument(14),
                        invocation.getArgument(15)));
        when(dolphinSchedulerService.buildRelation(anyLong(), anyInt(), anyLong(), anyInt()))
                .thenAnswer(invocation -> dolphinRelation(
                        invocation.getArgument(0),
                        invocation.getArgument(1),
                        invocation.getArgument(2),
                        invocation.getArgument(3)));
        when(dolphinSchedulerService.buildLocation(anyLong(), anyInt(), anyInt()))
                .thenAnswer(invocation -> dolphinLocation(invocation.getArgument(0)));
        when(dolphinSchedulerService.getProjectCodeAtTarget(boundConfig, true)).thenReturn(30002L);
        when(dolphinSchedulerService.syncWorkflowAtTarget(
                eq(boundConfig),
                anyLong(),
                anyString(),
                anyString(),
                anyList(),
                anyList(),
                anyList(),
                any()))
                .thenReturn(90009L);

        WorkflowDeployService.DeploymentResult result = service.deploy(workflow);

        assertEquals(90009L, result.getWorkflowCode());
        assertEquals(30002L, result.getProjectCode());
        verify(dolphinSchedulerService).target(workflow);
        verify(dolphinSchedulerService, never()).getConfig(null);
        verify(dolphinSchedulerService, never()).buildTaskDefinition(
                anyLong(), anyInt(), anyString(), anyString(), anyString(),
                anyString(), anyInt(), anyInt(), anyInt(), anyString(), any(), any(), any(), any(), any());

        ArgumentCaptor<DolphinConfig> configCaptor = ArgumentCaptor.forClass(DolphinConfig.class);
        verify(dolphinSchedulerService).buildTaskDefinitionAtTarget(
                configCaptor.capture(),
                eq(1001L), eq(2), eq("task_prod"), eq("desc-prod"), anyString(),
                eq("MEDIUM"), eq(1), eq(2), eq(120),
                eq("SQL"), eq(902L), eq("DORIS"), eq("YES"), eq(88), eq(null));
        assertEquals(2L, configCaptor.getValue().getId());
        assertEquals("wg-prod", configCaptor.getValue().getWorkerGroup());

        ArgumentCaptor<List<Map<String, Object>>> defsCaptor = ArgumentCaptor.forClass(List.class);
        verify(dolphinSchedulerService).syncWorkflowAtTarget(
                eq(boundConfig), eq(0L), eq("wf_bound_prod"), eq("prod deploy"),
                defsCaptor.capture(), anyList(), anyList(), eq("[]"));
        assertEquals(1, defsCaptor.getValue().size());
        assertEquals("wg-prod", defsCaptor.getValue().get(0).get("workerGroup"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void deployShouldRenderSeatunnelWithTargetEnvironmentAndReturnDeployedPayloads() {
        DolphinConfig boundConfig = new DolphinConfig();
        boundConfig.setId(2L);
        boundConfig.setConfigName("prod-dolphin");
        boundConfig.setWorkerGroup("wg-prod");
        boundConfig.setSeatunnelEnvironmentCode(888800001111L);
        when(dolphinSchedulerService.target(any())).thenReturn(boundConfig);

        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setWorkflowName("wf_batch_sync");
        workflow.setDolphinConfigId(2L);
        workflow.setProjectCode(30002L);
        workflow.setDescription("batch sync pipeline");
        workflow.setGlobalParams("[{\"prop\":\"biz_date\",\"direct\":\"IN\",\"type\":\"VARCHAR\",\"value\":\"$[yyyy-MM-dd-1]\"}]");
        workflow.setDefinitionJson("{\"taskDefinitionList\":["
                + "{\"taskCode\":2002,\"taskParams\":{\"datasourceId\":902,\"datasourceType\":\"MYSQL\"}}]}");

        WorkflowTaskRelation relSync = new WorkflowTaskRelation();
        relSync.setWorkflowId(1L);
        relSync.setTaskId(10L);
        WorkflowTaskRelation relSql = new WorkflowTaskRelation();
        relSql.setWorkflowId(1L);
        relSql.setTaskId(20L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Arrays.asList(relSync, relSql));

        DataTask syncTask = seatunnelTask(10L, "sync_mysql_to_doris", 1001L, "{\"source\":{\"tableId\":101},\"target\":{\"tableId\":202,\"writeMode\":\"append\"}}");
        DataTask sqlTask = new DataTask();
        sqlTask.setId(20L);
        sqlTask.setTaskName("agg_doris_sql");
        sqlTask.setTaskDesc("agg");
        sqlTask.setTaskSql("INSERT INTO dws.orders SELECT * FROM ods.ods_orders");
        sqlTask.setEngine("dolphin");
        sqlTask.setDolphinNodeType("SQL");
        sqlTask.setDolphinTaskCode(2002L);
        sqlTask.setDolphinTaskVersion(1);
        sqlTask.setDatasourceName("ds_doris");
        sqlTask.setDatasourceType("MYSQL");
        sqlTask.setDolphinFlag("YES");
        sqlTask.setPriority(5);
        sqlTask.setRetryTimes(1);
        sqlTask.setRetryInterval(1);
        sqlTask.setTimeoutSeconds(120);
        when(dataTaskMapper.selectBatchIds(anyList())).thenReturn(Arrays.asList(syncTask, sqlTask));

        // syncTask writes 202, sqlTask reads 202 -> edge 1001 -> 2002
        when(tableTaskRelationMapper.selectList(any())).thenReturn(Arrays.asList(
                tableRelation(10L, 101L, "read"),
                tableRelation(10L, 202L, "write"),
                tableRelation(20L, 202L, "read"),
                tableRelation(20L, 303L, "write")));

        BatchSyncConfigService.ResolvedBatchSyncConfig resolved = sampleMysqlToDorisAppendResolved();
        when(batchSyncConfigService.resolveAndValidateStored(syncTask.getSyncConfigJson())).thenReturn(resolved);
        when(dorisConnectionService.tableExistsAsSystem(10L, "shop", "orders")).thenReturn(true);
        when(dorisConnectionService.tableExistsAsSystem(20L, "ods", "ods_orders")).thenReturn(true);
        when(dorisConnectionService.queryDorisTimeZoneAsSystem(20L)).thenReturn("Etc/UTC");

        DolphinSchedulerService realTaskBuilder = new DolphinSchedulerService(null, new ObjectMapper(), null);
        when(dolphinSchedulerService.buildTaskDefinitionAtTarget(
                any(DolphinConfig.class), anyLong(), anyInt(), anyString(), anyString(), anyString(),
                anyString(), anyInt(), anyInt(), anyInt(), anyString(), any(), any(), anyString(), any(), any(), any()))
                .thenAnswer(invocation -> realTaskBuilder.buildTaskDefinitionAtTarget(
                        invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                        invocation.getArgument(3), invocation.getArgument(4), invocation.getArgument(5),
                        invocation.getArgument(6), invocation.getArgument(7), invocation.getArgument(8),
                        invocation.getArgument(9), invocation.getArgument(10), invocation.getArgument(11),
                        invocation.getArgument(12), invocation.getArgument(13), invocation.getArgument(14),
                        invocation.getArgument(15), invocation.getArgument(16)));
        when(dolphinSchedulerService.buildTaskDefinitionAtTarget(
                any(DolphinConfig.class), anyLong(), anyInt(), anyString(), anyString(), anyString(),
                anyString(), anyInt(), anyInt(), anyInt(), anyString(), any(), anyString(), anyString(), any(), any()))
                .thenAnswer(invocation -> realTaskBuilder.buildTaskDefinitionAtTarget(
                        invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                        invocation.getArgument(3), invocation.getArgument(4), invocation.getArgument(5),
                        invocation.getArgument(6), invocation.getArgument(7), invocation.getArgument(8),
                        invocation.getArgument(9), invocation.getArgument(10), invocation.getArgument(11),
                        invocation.getArgument(12), invocation.getArgument(13), invocation.getArgument(14),
                        invocation.getArgument(15)));
        when(dolphinSchedulerService.buildRelation(anyLong(), anyInt(), anyLong(), anyInt()))
                .thenAnswer(invocation -> dolphinRelation(
                        invocation.getArgument(0), invocation.getArgument(1),
                        invocation.getArgument(2), invocation.getArgument(3)));
        when(dolphinSchedulerService.buildLocation(anyLong(), anyInt(), anyInt()))
                .thenAnswer(invocation -> dolphinLocation(invocation.getArgument(0)));
        when(dolphinSchedulerService.getProjectCodeAtTarget(boundConfig, true)).thenReturn(30002L);
        when(dolphinSchedulerService.syncWorkflowAtTarget(
                eq(boundConfig), anyLong(), anyString(), anyString(), anyList(), anyList(), anyList(), any()))
                .thenReturn(91001L);

        WorkflowDeployService.DeploymentResult result = service.deploy(workflow);

        assertEquals(91001L, result.getWorkflowCode());
        assertEquals(2, result.getTaskCount());

        // 验证传给任务 5 的实际下发批同步载荷（按 taskCode 索引）
        assertEquals(1, result.getBatchSyncPayloadsByTaskCode().size());
        WorkflowDeployService.DeployedBatchSyncPayload deployedPayload =
                result.getBatchSyncPayloadsByTaskCode().get(1001L);
        assertNotNull(deployedPayload);
        assertEquals(1001L, deployedPayload.getTaskCode());
        assertEquals(888800001111L, deployedPayload.getEnvironmentCode());
        assertEquals("seatunnel.sh", deployedPayload.getTaskParams().get("startupScript"));
        assertEquals(Boolean.TRUE, deployedPayload.getTaskParams().get("useCustom"));
        assertEquals("local", deployedPayload.getTaskParams().get("deployMode"));
        assertEquals(deployedPayload.getRawScript(), deployedPayload.getTaskParams().get("rawScript"));
        assertTrue(deployedPayload.getRawScript().contains("password = ${ODW_DS_10_SYNC_PWD}"));
        assertTrue(deployedPayload.getRawScript().contains("password = ${ODW_DS_20_SYNC_PWD}"));
        assertTrue(deployedPayload.getRawScript().contains("timezone = \"Etc/UTC\""));

        // 验证发送给 Dolphin 的定义：SEATUNNEL 用目标 Environment，SQL 仍用 -1，两者都用 wg-prod
        ArgumentCaptor<List<Map<String, Object>>> defsCaptor = ArgumentCaptor.forClass(List.class);
        verify(dolphinSchedulerService).syncWorkflowAtTarget(
                eq(boundConfig), eq(0L), eq("wf_batch_sync"), eq("batch sync pipeline"),
                defsCaptor.capture(), anyList(), anyList(), anyString());
        List<Map<String, Object>> sentDefs = defsCaptor.getValue();
        assertEquals(2, sentDefs.size());
        assertEquals("SEATUNNEL", sentDefs.get(0).get("taskType"));
        assertEquals(888800001111L, sentDefs.get(0).get("environmentCode"));
        assertEquals("wg-prod", sentDefs.get(0).get("workerGroup"));
        assertEquals("SQL", sentDefs.get(1).get("taskType"));
        assertEquals(-1, sentDefs.get(1).get("environmentCode"));
        assertEquals("wg-prod", sentDefs.get(1).get("workerGroup"));
        verify(dolphinSchedulerService).buildRelation(1001L, 1, 2002L, 1);
    }

    @Test
    void deployShouldBlockBeforeOfflineOrSyncWhenSeatunnelChecksFail() {
        // 已有远端工作流，确保任何批同步检查失败都不会触发 setWorkflowReleaseState(OFFLINE) 或 syncWorkflow
        DolphinConfig configWithoutEnv = new DolphinConfig();
        configWithoutEnv.setId(2L);
        configWithoutEnv.setConfigName("prod-dolphin");
        configWithoutEnv.setWorkerGroup("wg-prod");
        configWithoutEnv.setSeatunnelEnvironmentCode(null);
        when(dolphinSchedulerService.target(any())).thenReturn(configWithoutEnv);

        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setWorkflowName("wf_existing_sync");
        workflow.setDolphinConfigId(2L);
        workflow.setWorkflowCode(70001L);
        workflow.setPublishStatus("published");
        workflow.setGlobalParams("[]"); // overwrite 缺少 biz_date
        workflow.setDefinitionJson("{\"taskDefinitionList\":[{"
                + "\"taskCode\":1001,\"taskName\":\"sync_export\","
                + "\"taskParams\":{\"localParams\":[{\"prop\":\"ODW_INJECT\",\"value\":\"x\"}]}}]}");

        WorkflowTaskRelation rel = new WorkflowTaskRelation();
        rel.setWorkflowId(1L);
        rel.setTaskId(10L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(rel));

        DataTask syncTask = seatunnelTask(10L, "sync_export", 1001L, "{\"canonical\":true}");
        when(dataTaskMapper.selectBatchIds(anyList())).thenReturn(Collections.singletonList(syncTask));
        when(tableTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());

        BatchSyncConfigService.ResolvedBatchSyncConfig overwriteResolved = sampleDorisToPgOverwriteResolved();
        when(batchSyncConfigService.resolveAndValidateStored(syncTask.getSyncConfigJson())).thenReturn(overwriteResolved);
        // 模拟目标物理表被外部删/改名或对元数据账号不可见
        when(dorisConnectionService.tableExistsAsSystem(20L, "ads", "ads_summary")).thenReturn(true);
        when(dorisConnectionService.tableExistsAsSystem(30L, "reporting", "order_summary")).thenReturn(false);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.deploy(workflow));

        assertTrue(ex.getMessage().contains("prod-dolphin"), "应指出缺少 Environment 的 Dolphin 环境: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("biz_date") && ex.getMessage().contains("globalParams") && ex.getMessage().contains("sync_export"),
                "覆盖写缺 biz_date 应给出任务和工作流参数位置: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("ODW_INJECT"), "应拦截任务本地参数 ODW_ 前缀: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("reporting.order_summary")
                        && ex.getMessage().contains("sync_export")
                        && ex.getMessage().contains("pg_crm")
                        && ex.getMessage().contains("pg_meta_reader"),
                "物理表不可见/不存在应给出任务、数据源、表与元数据账号: " + ex.getMessage());

        verify(dolphinSchedulerService, never()).getProjectCodeAtTarget(any(), anyBoolean());
        verify(dolphinSchedulerService, never()).checkWorkflowExistsAtTarget(any(), anyLong());
        verify(dolphinSchedulerService, never()).setWorkflowReleaseStateAtTarget(any(), anyLong(), anyString());
        verify(dolphinSchedulerService, never()).syncWorkflowAtTarget(
                any(), anyLong(), anyString(), anyString(), anyList(), anyList(), anyList(), any());
    }

    @Test
    void deployShouldRejectSameBusinessTableWriteBackCycleBeforeRemoteChanges() {
        // 入仓读业务表 101 -> 写数仓表 202；出仓读数仓表 202 -> 回写同一业务表 101，构成环
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setWorkflowName("wf_roundtrip_cycle");
        workflow.setWorkflowCode(80001L);
        workflow.setPublishStatus("published");

        WorkflowTaskRelation relIn = new WorkflowTaskRelation();
        relIn.setWorkflowId(1L);
        relIn.setTaskId(10L);
        WorkflowTaskRelation relOut = new WorkflowTaskRelation();
        relOut.setWorkflowId(1L);
        relOut.setTaskId(20L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Arrays.asList(relIn, relOut));

        DataTask ingestTask = seatunnelTask(10L, "sync_mysql_to_doris", 1001L, "{}");
        DataTask exportTask = seatunnelTask(20L, "sync_doris_to_mysql", 2002L, "{}");
        when(dataTaskMapper.selectBatchIds(anyList())).thenReturn(Arrays.asList(ingestTask, exportTask));

        when(tableTaskRelationMapper.selectList(any())).thenReturn(Arrays.asList(
                tableRelation(10L, 101L, "read"),
                tableRelation(10L, 202L, "write"),
                tableRelation(20L, 202L, "read"),
                tableRelation(20L, 101L, "write")));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.deploy(workflow));

        assertTrue(ex.getMessage().contains("循环依赖"));
        assertTrue(ex.getMessage().contains("sync_mysql_to_doris"));
        assertTrue(ex.getMessage().contains("sync_doris_to_mysql"));
        verify(dolphinSchedulerService, never()).getProjectCodeAtTarget(any(), anyBoolean());
        verify(dolphinSchedulerService, never()).checkWorkflowExistsAtTarget(any(), anyLong());
        verify(dolphinSchedulerService, never()).setWorkflowReleaseStateAtTarget(any(), anyLong(), anyString());
        verify(dolphinSchedulerService, never()).syncWorkflowAtTarget(
                any(), anyLong(), anyString(), anyString(), anyList(), anyList(), anyList(), any());
    }

    @Test
    void precheckBatchSyncShouldReportPhysicalTableMissingOrInvisibleWithMetadataAccount() {
        defaultConfig.setSeatunnelEnvironmentCode(555001L);
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setWorkflowName("wf_precheck");
        workflow.setGlobalParams("[]");

        DataTask syncTask = seatunnelTask(10L, "sync_orders", 1001L, "{\"canonical\":true}");
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(batchSyncConfigService.resolveAndValidateStored(syncTask.getSyncConfigJson()))
                .thenReturn(sampleMysqlToDorisAppendResolved());
        when(dorisConnectionService.tableExistsAsSystem(10L, "shop", "orders")).thenReturn(false);
        when(dorisConnectionService.tableExistsAsSystem(20L, "ods", "ods_orders")).thenReturn(true);
        when(dorisConnectionService.queryDorisTimeZoneAsSystem(20L)).thenReturn("Asia/Shanghai");

        List<RuntimeSyncIssue> issues = service.precheckBatchSync(workflow, Collections.singletonList(syncTask));

        assertFalse(issues.isEmpty());
        assertTrue(issues.stream().anyMatch(i ->
                i.getMessage().contains("sync_orders")
                        && i.getMessage().contains("shop.orders")
                        && i.getMessage().contains("mysql_order")
                        && i.getMessage().contains("mysql_meta_reader")
                        && i.getMessage().contains("不可见")
                        && i.getMessage().contains("授予元数据访问权限")));
    }

    @Test
    void precheckBatchSyncShouldRequireBizDateArrayParamWheneverRenderedConfigUsesBizDate() {
        defaultConfig.setSeatunnelEnvironmentCode(555001L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(dorisConnectionService.tableExistsAsSystem(10L, "shop", "orders")).thenReturn(true);
        when(dorisConnectionService.tableExistsAsSystem(20L, "ods", "ods_orders")).thenReturn(true);
        when(dorisConnectionService.queryDorisTimeZoneAsSystem(20L)).thenReturn("Asia/Shanghai");

        DataTask appendWithBizDateTask = seatunnelTask(10L, "sync_append_dt", 1001L, "{\"append\":true}");
        when(batchSyncConfigService.resolveAndValidateStored(appendWithBizDateTask.getSyncConfigJson()))
                .thenReturn(sampleMysqlToDorisAppendResolved("biz_date = '${biz_date}'"));

        // 1) append + source.where references ${biz_date}, globalParams empty -> rejected
        DataWorkflow wfEmpty = new DataWorkflow();
        wfEmpty.setId(1L);
        wfEmpty.setWorkflowName("wf_append_no_bizdate");
        wfEmpty.setGlobalParams("[]");
        List<RuntimeSyncIssue> emptyIssues =
                service.precheckBatchSync(wfEmpty, Collections.singletonList(appendWithBizDateTask));
        assertTrue(emptyIssues.stream().anyMatch(i ->
                i.getMessage().contains("sync_append_dt") && i.getMessage().contains("biz_date")),
                "append 引用 ${biz_date} 缺参时应拦截: " + emptyIssues);

        // 2) map-shaped globalParams {"biz_date":"2026-12-07"} must NOT count as defined
        DataWorkflow wfMap = new DataWorkflow();
        wfMap.setId(2L);
        wfMap.setWorkflowName("wf_map_global_params");
        wfMap.setGlobalParams("{\"biz_date\":\"2026-12-07\"}");
        List<RuntimeSyncIssue> mapIssues =
                service.precheckBatchSync(wfMap, Collections.singletonList(appendWithBizDateTask));
        assertTrue(mapIssues.stream().anyMatch(i -> i.getMessage().contains("biz_date")),
                "Map 形态 globalParams 不应视为已定义: " + mapIssues);

        // 3) direct=OUT must NOT count as defined
        DataWorkflow wfOut = new DataWorkflow();
        wfOut.setId(3L);
        wfOut.setWorkflowName("wf_out_global_params");
        wfOut.setGlobalParams("[{\"prop\":\"biz_date\",\"direct\":\"OUT\",\"type\":\"VARCHAR\",\"value\":\"2026-12-07\"}]");
        List<RuntimeSyncIssue> outIssues =
                service.precheckBatchSync(wfOut, Collections.singletonList(appendWithBizDateTask));
        assertTrue(outIssues.stream().anyMatch(i -> i.getMessage().contains("biz_date")),
                "direct=OUT 的 globalParams 不应视为已定义: " + outIssues);

        // 4) Dolphin Property array format with direct=IN -> passes
        DataWorkflow wfValid = new DataWorkflow();
        wfValid.setId(4L);
        wfValid.setWorkflowName("wf_valid_global_params");
        wfValid.setGlobalParams("[{\"prop\":\"biz_date\",\"direct\":\"IN\",\"type\":\"VARCHAR\",\"value\":\"$[yyyy-MM-dd-1]\"}]");
        List<RuntimeSyncIssue> validIssues =
                service.precheckBatchSync(wfValid, Collections.singletonList(appendWithBizDateTask));
        assertTrue(validIssues.isEmpty(), "合法数组格式 globalParams 应通过预检: " + validIssues);
    }

    @Test
    void previewAndPrecheckShouldPassDorisTimeZoneAndCacheWithinScope() {
        defaultConfig.setSeatunnelEnvironmentCode(555001L);
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setWorkflowName("wf_tz_cache");
        workflow.setGlobalParams("[]");

        DataTask taskA = seatunnelTask(10L, "sync_a", 1001L, "{\"a\":true}");
        DataTask taskB = seatunnelTask(11L, "sync_b", 1002L, "{\"b\":true}");
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
        BatchSyncConfigService.ResolvedBatchSyncConfig resolved = sampleMysqlToDorisAppendResolved();
        when(batchSyncConfigService.resolveAndValidateStored(taskA.getSyncConfigJson())).thenReturn(resolved);
        when(batchSyncConfigService.resolveAndValidateStored(taskB.getSyncConfigJson())).thenReturn(resolved);
        when(dorisConnectionService.tableExistsAsSystem(10L, "shop", "orders")).thenReturn(true);
        when(dorisConnectionService.tableExistsAsSystem(20L, "ods", "ods_orders")).thenReturn(true);
        when(dorisConnectionService.queryDorisTimeZoneAsSystem(20L)).thenReturn("Etc/UTC");

        try (WorkflowDeployService.PrecheckCacheScope ignored = service.openPrecheckCacheScope()) {
            Map<Long, WorkflowDeployService.DeployedBatchSyncPayload> preview =
                    service.previewBatchSyncPayloads(workflow, Arrays.asList(taskA, taskB));
            assertEquals(2, preview.size());
            assertTrue(preview.get(1001L).getRawScript().contains("timezone = \"Etc/UTC\""));
            assertTrue(preview.get(1002L).getRawScript().contains("timezone = \"Etc/UTC\""));

            List<RuntimeSyncIssue> issues =
                    service.precheckBatchSync(workflow, Arrays.asList(taskA, taskB));
            assertTrue(issues.isEmpty(), "同作用域预检应复用缓存且无报错: " + issues);
        }

        verify(dorisConnectionService, times(1)).queryDorisTimeZoneAsSystem(20L);
    }

    @Test
    void precheckBatchSyncShouldReportDorisTimeZoneFailureAndSkipWhenTargetProbeFailed() {
        defaultConfig.setSeatunnelEnvironmentCode(555001L);
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setWorkflowName("wf_tz_fail");
        workflow.setGlobalParams("[]");

        DataTask syncTask = seatunnelTask(10L, "sync_orders", 1001L, "{\"canonical\":true}");
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(batchSyncConfigService.resolveAndValidateStored(syncTask.getSyncConfigJson()))
                .thenReturn(sampleMysqlToDorisAppendResolved());
        when(dorisConnectionService.tableExistsAsSystem(10L, "shop", "orders")).thenReturn(true);

        // 1) 目标表存在但读取 @@global.time_zone 失败 -> 报预检错误阻断
        when(dorisConnectionService.tableExistsAsSystem(20L, "ods", "ods_orders")).thenReturn(true);
        when(dorisConnectionService.queryDorisTimeZoneAsSystem(20L))
                .thenThrow(new RuntimeException("读取 Doris 数据源[doris_dw]全局时区(@@global.time_zone)失败: timeout"));
        List<RuntimeSyncIssue> tzIssues =
                service.precheckBatchSync(workflow, Collections.singletonList(syncTask));
        assertTrue(tzIssues.stream().anyMatch(i ->
                WorkflowDeployService.CODE_BATCH_SYNC_PRECHECK_ERROR.equals(i.getCode())
                        && i.getMessage().contains("sync_orders")
                        && i.getMessage().contains("doris_dw")
                        && i.getMessage().contains("@@global.time_zone")),
                "读取 Doris 时区失败应报告明确预检错误: " + tzIssues);

        // 2) 目标库连接探测已抛异常 -> 不重复调用 queryDorisTimeZoneAsSystem
        org.mockito.Mockito.reset(dorisConnectionService);
        when(dorisConnectionService.tableExistsAsSystem(10L, "shop", "orders")).thenReturn(true);
        when(dorisConnectionService.tableExistsAsSystem(20L, "ods", "ods_orders"))
                .thenThrow(new RuntimeException("Communications link failure"));
        List<RuntimeSyncIssue> connIssues =
                service.precheckBatchSync(workflow, Collections.singletonList(syncTask));
        assertEquals(1, connIssues.size(), "目标库连接失败不应重复报时区错误: " + connIssues);
        verify(dorisConnectionService, never()).queryDorisTimeZoneAsSystem(20L);
    }

    private DataTask seatunnelTask(long id, String name, long taskCode, String canonicalJson) {
        DataTask task = new DataTask();
        task.setId(id);
        task.setTaskName(name);
        task.setTaskDesc("desc-" + name);
        task.setEngine("dolphin");
        task.setDolphinNodeType("SEATUNNEL");
        task.setSyncConfigJson(canonicalJson);
        task.setDolphinTaskCode(taskCode);
        task.setDolphinTaskVersion(1);
        task.setDolphinFlag("YES");
        task.setPriority(5);
        task.setRetryTimes(1);
        task.setRetryInterval(1);
        task.setTimeoutSeconds(120);
        return task;
    }

    private BatchSyncConfigService.ResolvedBatchSyncConfig sampleMysqlToDorisAppendResolved() {
        return sampleMysqlToDorisAppendResolved(null);
    }

    private BatchSyncConfigService.ResolvedBatchSyncConfig sampleMysqlToDorisAppendResolved(String where) {
        DorisCluster mysql = new DorisCluster();
        mysql.setId(10L);
        mysql.setClusterName("mysql_order");
        mysql.setSourceType("MYSQL");
        mysql.setFeHost("10.0.1.10");
        mysql.setFePort(3306);
        mysql.setUsername("mysql_meta_reader");
        mysql.setConnectionOptions(Collections.singletonMap("syncUsername", "mysql_sync"));

        DorisCluster doris = new DorisCluster();
        doris.setId(20L);
        doris.setClusterName("doris_dw");
        doris.setSourceType("DORIS");
        doris.setFeHost("10.0.2.20");
        doris.setFePort(9030);
        doris.setUsername("doris_meta_reader");
        doris.setConnectionOptions(Collections.singletonMap("syncUsername", "doris_sync"));

        DataTable src = new DataTable();
        src.setId(101L);
        src.setClusterId(10L);
        src.setDbName("shop");
        src.setTableName("orders");

        DataTable tgt = new DataTable();
        tgt.setId(202L);
        tgt.setClusterId(20L);
        tgt.setDbName("ods");
        tgt.setTableName("ods_orders");
        tgt.setTableModel("UNIQUE");

        List<BatchSyncConfig.ColumnMapping> cols = Arrays.asList(
                new BatchSyncConfig.ColumnMapping("id", "id"),
                new BatchSyncConfig.ColumnMapping("amount", "amount"));

        BatchSyncConfigService.CanonicalConfig canonical = new BatchSyncConfigService.CanonicalConfig();
        BatchSyncConfigService.CanonicalSource cs = new BatchSyncConfigService.CanonicalSource();
        cs.setTableId(101L);
        cs.setWhere(where);
        canonical.setSource(cs);
        BatchSyncConfigService.CanonicalTarget ct = new BatchSyncConfigService.CanonicalTarget();
        ct.setTableId(202L);
        ct.setWriteMode("append");
        canonical.setTarget(ct);
        canonical.setColumns(cols);
        BatchSyncConfig.Settings settings = new BatchSyncConfig.Settings();
        settings.setParallelism(1);
        settings.setBatchSize(1000);
        canonical.setSettings(settings);

        return new BatchSyncConfigService.ResolvedBatchSyncConfig(
                canonical, "{\"source\":{\"tableId\":101},\"target\":{\"tableId\":202,\"writeMode\":\"append\"}}",
                new BatchSyncConfig(), mysql, doris, src, tgt, cols);
    }

    private BatchSyncConfigService.ResolvedBatchSyncConfig sampleDorisToPgOverwriteResolved() {
        DorisCluster doris = new DorisCluster();
        doris.setId(20L);
        doris.setClusterName("doris_dw");
        doris.setSourceType("DORIS");
        doris.setFeHost("10.0.2.20");
        doris.setFePort(9030);
        doris.setUsername("doris_meta_reader");
        Map<String, Object> dorisOpts = new LinkedHashMap<>();
        dorisOpts.put("syncUsername", "doris_sync");
        doris.setConnectionOptions(dorisOpts);

        DorisCluster pg = new DorisCluster();
        pg.setId(30L);
        pg.setClusterName("pg_crm");
        pg.setSourceType("POSTGRESQL");
        pg.setFeHost("10.0.3.30");
        pg.setFePort(5432);
        pg.setDatabaseName("crm_prod");
        pg.setUsername("pg_meta_reader");
        pg.setConnectionOptions(Collections.singletonMap("syncUsername", "pg_sync"));

        DataTable src = new DataTable();
        src.setId(201L);
        src.setClusterId(20L);
        src.setDbName("ads");
        src.setTableName("ads_summary");
        src.setTableModel("UNIQUE");

        DataTable tgt = new DataTable();
        tgt.setId(302L);
        tgt.setClusterId(30L);
        tgt.setDbName("reporting");
        tgt.setTableName("order_summary");

        List<BatchSyncConfig.ColumnMapping> cols = Arrays.asList(
                new BatchSyncConfig.ColumnMapping("biz_date", "biz_date"),
                new BatchSyncConfig.ColumnMapping("total_amt", "total_amount"));

        BatchSyncConfigService.CanonicalConfig canonical = new BatchSyncConfigService.CanonicalConfig();
        BatchSyncConfigService.CanonicalSource cs = new BatchSyncConfigService.CanonicalSource();
        cs.setTableId(201L);
        canonical.setSource(cs);
        BatchSyncConfigService.CanonicalTarget ct = new BatchSyncConfigService.CanonicalTarget();
        ct.setTableId(302L);
        ct.setWriteMode("overwrite");
        ct.setPartitionColumn("biz_date");
        canonical.setTarget(ct);
        canonical.setColumns(cols);
        BatchSyncConfig.Settings settings = new BatchSyncConfig.Settings();
        settings.setParallelism(1);
        settings.setBatchSize(1000);
        canonical.setSettings(settings);

        return new BatchSyncConfigService.ResolvedBatchSyncConfig(
                canonical, "{}", new BatchSyncConfig(), doris, pg, src, tgt, cols);
    }

    private DataTask taskWithDolphinIdentity(long id, String name, long dolphinTaskCode) {
        DataTask task = new DataTask();
        task.setId(id);
        task.setTaskName(name);
        task.setDolphinTaskCode(dolphinTaskCode);
        task.setDolphinTaskVersion(1);
        return task;
    }

    private TableTaskRelation tableRelation(long taskId, long tableId, String relationType) {
        TableTaskRelation relation = new TableTaskRelation();
        relation.setTaskId(taskId);
        relation.setTableId(tableId);
        relation.setRelationType(relationType);
        return relation;
    }

    private DolphinSchedulerService.TaskRelationPayload dolphinRelation(long preCode,
            int preVersion,
            long postCode,
            int postVersion) {
        DolphinSchedulerService.TaskRelationPayload relation = new DolphinSchedulerService.TaskRelationPayload();
        relation.setPreTaskCode(preCode);
        relation.setPreTaskVersion(preVersion);
        relation.setPostTaskCode(postCode);
        relation.setPostTaskVersion(postVersion);
        return relation;
    }

    private DolphinSchedulerService.TaskLocationPayload dolphinLocation(long taskCode) {
        DolphinSchedulerService.TaskLocationPayload payload = new DolphinSchedulerService.TaskLocationPayload();
        payload.setTaskCode(taskCode);
        payload.setX(0);
        payload.setY(0);
        return payload;
    }

    @ParameterizedTest
    @CsvSource({
        "SQL, ds_missing, , 5, 1, 缺少 datasourceId 元数据(数据源=ds_missing)",
        "SQL, , , 5, 1, 缺少 datasourceId 元数据，请",
        "SHELL, , group_missing, 5, 1, 缺少 taskGroupId 元数据(任务组=group_missing)",
        "SHELL, , , , 1, 缺少 priority 元数据",
        "SHELL, , , 5, , 缺少重试/超时元数据",
        ", , , 5, 1, 缺少 dolphinNodeType 元数据"
    })
    void deployShouldReportMissingTaskMetadataAsBusinessError(
            String nodeType, String datasourceName, String groupName, Integer priority, Integer retryTimes,
            String message) {
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(1L);
        workflow.setWorkflowName("wf_missing_metadata");
        workflow.setProjectCode(22L);
        workflow.setPublishStatus("never");

        WorkflowTaskRelation relation = new WorkflowTaskRelation();
        relation.setWorkflowId(1L);
        relation.setTaskId(10L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(relation));

        DataTask task = new DataTask();
        task.setId(10L);
        task.setTaskName("task_missing_metadata");
        task.setTaskSql("SELECT 1");
        task.setEngine("dolphin");
        task.setDolphinNodeType(nodeType);
        task.setDolphinTaskCode(1001L);
        task.setDolphinTaskVersion(1);
        task.setDatasourceName(datasourceName);
        task.setTaskGroupName(groupName);
        task.setDatasourceType("MYSQL");
        task.setPriority(priority);
        task.setRetryTimes(retryTimes);
        task.setRetryInterval(1);
        task.setTimeoutSeconds(60);
        when(dataTaskMapper.selectBatchIds(anyList())).thenReturn(Collections.singletonList(task));
        when(tableTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());

        BusinessException ex = assertThrows(BusinessException.class, () -> service.deploy(workflow));
        assertTrue(ex.getMessage().contains("task_missing_metadata"), ex.getMessage());
        assertTrue(ex.getMessage().contains(message), ex.getMessage());
        verify(dolphinSchedulerService, never()).getProjectCodeAtTarget(any(), anyBoolean());
        verify(dolphinSchedulerService, never()).syncWorkflowAtTarget(
                any(), anyLong(), anyString(), anyString(), anyList(), anyList(), anyList(), any());
    }
}
