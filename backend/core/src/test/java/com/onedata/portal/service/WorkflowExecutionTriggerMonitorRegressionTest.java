package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.LongNode;
import com.onedata.portal.dto.dolphin.*;
import com.onedata.portal.dto.execution.WorkflowExecutionPage;
import com.onedata.portal.dto.execution.WorkflowInstanceExecution;
import com.onedata.portal.dto.workflow.WorkflowBackfillRequest;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.dolphin.DolphinOpenApiClient;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Regression tests for ODW #610: portal-triggered executions and backfills must show as one
 * row whose status follows the DolphinScheduler process instance.
 */
@ExtendWith(MockitoExtension.class)
class WorkflowExecutionTriggerMonitorRegressionTest {

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, DataWorkflow.class);
        TableInfoHelper.initTableInfo(assistant, WorkflowTaskRelation.class);
        TableInfoHelper.initTableInfo(assistant, TaskExecutionLog.class);
    }

    @Mock private DataWorkflowMapper dataWorkflowMapper;
    @Mock private WorkflowTaskRelationMapper workflowTaskRelationMapper;
    @Mock private DataTaskMapper dataTaskMapper;
    @Mock private TaskExecutionLogMapper taskExecutionLogMapper;
    @Mock private DolphinConfigService dolphinConfigService;
    @Mock private DolphinOpenApiClient openApiClient;
    @Mock private WorkflowInstanceCacheService workflowInstanceCacheService;
    @Mock private RuntimeBindingLock runtimeBindingLock;
    @Mock private WorkflowDefinitionAssembler workflowDefinitionAssembler;

    private final List<TaskExecutionLog> storedLogs = new ArrayList<>();
    private final AtomicLong logIdSeq = new AtomicLong(1L);
    private WorkflowExecutionService executionService;
    private WorkflowExecutionMonitorService monitorService;

    @BeforeEach
    void setUp() {
        storedLogs.clear();
        logIdSeq.set(1L);

        DolphinConfig config = new DolphinConfig();
        config.setId(20L);
        config.setUrl("http://dolphin.local:12345/dolphinscheduler");
        config.setProjectName("demo_proj");
        config.setWorkerGroup("default");
        config.setTenantCode("default");

        DolphinProject project = new DolphinProject();
        project.setCode(777L);
        project.setName("demo_proj");

        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(10L);
        workflow.setWorkflowName("wf_orders");
        workflow.setWorkflowCode(3001L);
        workflow.setProjectCode(777L);
        workflow.setDolphinConfigId(20L);
        workflow.setStatus("online");

        WorkflowTaskRelation relation = new WorkflowTaskRelation();
        relation.setId(1L);
        relation.setWorkflowId(10L);
        relation.setTaskId(101L);
        relation.setIsEntry(true);

        lenient().when(dolphinConfigService.resolveActiveOrTargetConfig(20L)).thenReturn(config);
        lenient().when(openApiClient.getProject(config, "demo_proj")).thenReturn(project);
        lenient().when(dataWorkflowMapper.selectById(10L)).thenReturn(workflow);
        lenient().when(dataWorkflowMapper.selectList(any())).thenReturn(List.of(workflow));
        lenient().when(workflowTaskRelationMapper.selectOne(any())).thenReturn(relation);
        lenient().when(workflowTaskRelationMapper.selectList(any())).thenReturn(List.of(relation));
        lenient().when(taskExecutionLogMapper.insert(any(TaskExecutionLog.class))).thenAnswer(inv -> {
            TaskExecutionLog record = inv.getArgument(0);
            if (record.getId() == null) record.setId(logIdSeq.getAndIncrement());
            storedLogs.add(record);
            return 1;
        });
        lenient().when(taskExecutionLogMapper.updateById(any(TaskExecutionLog.class))).thenReturn(1);
        lenient().when(taskExecutionLogMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(storedLogs));

        DolphinSchedulerService dolphin = new DolphinSchedulerService(
                dolphinConfigService, new ObjectMapper(), openApiClient);
        executionService = new WorkflowExecutionService(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class), dataWorkflowMapper, workflowTaskRelationMapper,
                taskExecutionLogMapper, dolphin, dolphinConfigService, runtimeBindingLock, workflowDefinitionAssembler);
        monitorService = new WorkflowExecutionMonitorService(dataWorkflowMapper, workflowTaskRelationMapper,
                dataTaskMapper, taskExecutionLogMapper, dolphin, workflowInstanceCacheService);
    }

    @Test
    void manualTriggerShowsOneRowFollowingDolphinFinalStatus() {
        // Dolphin 3.2.2 returns a bare triggerCode rather than a processInstanceId -> exec-<ts> fallback.
        when(openApiClient.startProcessInstance(
                any(), eq(777L), eq(3001L), any(), any(), any(), any(), eq("START_PROCESS"), any(), any()))
                .thenReturn(null);

        assertTrue(executionService.executeWorkflow(10L).startsWith("exec-"));
        assertEquals("running", storedLogs.get(0).getStatus());

        mockDolphinInstances(dolphinInstance(9101L, "SUCCESS", "START_PROCESS"));

        assertSingleRow(monitorService.listWorkflowInstances(null, null, false, 1, 20), 9101L, "success", "manual");
        assertSingleRow(monitorService.listWorkflowInstances(10L, null, false, 1, 20), 9101L, "success", "manual");
        assertEquals(0, monitorService.listWorkflowInstances(null, "running", false, 1, 20).getTotal());
    }

    @Test
    void backfillTriggerShowsOneRowFollowingDolphinFinalStatus() {
        when(openApiClient.startProcessInstanceRaw(
                any(), eq(777L), eq(3001L), any(), any(), any(), any(), eq("COMPLEMENT_DATA"),
                any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new LongNode(13895123456789L));

        WorkflowBackfillRequest request = new WorkflowBackfillRequest();
        request.setMode("range");
        request.setStartTime(LocalDate.now().minusDays(2).atStartOfDay()
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        request.setEndTime(LocalDate.now().minusDays(1).atStartOfDay()
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));

        assertEquals("13895123456789", executionService.backfillWorkflow(10L, request));
        mockDolphinInstances(dolphinInstance(9102L, "FAILURE", "COMPLEMENT_DATA"));

        assertSingleRow(monitorService.listWorkflowInstances(null, null, false, 1, 20), 9102L, "failed", "backfill");
        assertSingleRow(monitorService.listWorkflowInstances(10L, null, false, 1, 20), 9102L, "failed", "backfill");
    }

    @Test
    void preSubmitFailureRemainsVisibleInMonitor() {
        when(openApiClient.startProcessInstance(
                any(), eq(777L), eq(3001L), any(), any(), any(), any(), eq("START_PROCESS"), any(), any()))
                .thenThrow(new RuntimeException("dolphin unreachable"));
        mockDolphinInstances();

        assertThrows(RuntimeException.class, () -> executionService.executeWorkflow(10L));

        WorkflowExecutionPage page = monitorService.listWorkflowInstances(null, null, false, 1, 20);
        assertEquals(1, page.getTotal());
        WorkflowInstanceExecution row = page.getRecords().get(0);
        assertNull(row.getInstanceId());
        assertEquals("failed", row.getStatus());
        assertEquals("platform", row.getSource());
        assertFalse(row.getExpandable());
        assertEquals("dolphin unreachable", row.getErrorMessage());
    }

    private void mockDolphinInstances(DolphinProcessInstance... instances) {
        DolphinPageData<DolphinProcessInstance> page = new DolphinPageData<>();
        page.setTotalList(List.of(instances));
        page.setTotal(instances.length);
        page.setTotalPage(1);
        lenient().when(openApiClient.listProcessInstances(any(), eq(777L), anyInt(), anyInt(), any())).thenReturn(page);
    }

    private DolphinProcessInstance dolphinInstance(Long id, String state, String commandType) {
        DolphinProcessInstance instance = new DolphinProcessInstance();
        instance.setId(id);
        instance.setProcessDefinitionCode(3001L);
        instance.setState(state);
        instance.setCommandType(commandType);
        instance.setStartTime("2026-12-13 10:00:00");
        instance.setEndTime("2026-12-13 10:02:00");
        return instance;
    }

    private void assertSingleRow(WorkflowExecutionPage page, Long expectedInstanceId,
            String expectedStatus, String expectedTriggerType) {
        assertEquals(1, page.getTotal());
        assertEquals(0L, page.getStatistics().get("runningCount"));
        WorkflowInstanceExecution row = page.getRecords().get(0);
        assertEquals(expectedInstanceId, row.getInstanceId());
        assertEquals(expectedStatus, row.getStatus());
        assertEquals(expectedTriggerType, row.getTriggerType());
        assertTrue(row.getExpandable());
    }
}
