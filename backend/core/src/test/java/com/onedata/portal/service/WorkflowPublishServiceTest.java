package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.dto.workflow.WorkflowApprovalRequest;
import com.onedata.portal.dto.workflow.WorkflowPublishPreviewResponse;
import com.onedata.portal.dto.workflow.WorkflowPublishRepairRequest;
import com.onedata.portal.dto.workflow.WorkflowPublishRepairResponse;
import com.onedata.portal.dto.workflow.WorkflowPublishRequest;
import com.onedata.portal.dto.workflow.runtime.RuntimeDiffFieldChange;
import com.onedata.portal.dto.workflow.runtime.RuntimeDiffSummary;
import com.onedata.portal.dto.workflow.runtime.RuntimeRelationChange;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskChange;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskDefinition;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskEdge;
import com.onedata.portal.dto.workflow.runtime.RuntimeWorkflowDefinition;
import com.onedata.portal.dto.workflow.runtime.RuntimeWorkflowSchedule;
import com.onedata.portal.dto.DolphinDatasourceOption;
import com.onedata.portal.dto.DolphinTaskGroupOption;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.TableTaskRelation;
import com.onedata.portal.entity.WorkflowPublishRecord;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.entity.WorkflowVersion;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.mapper.WorkflowPublishRecordMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import com.onedata.portal.mapper.WorkflowVersionMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import com.onedata.portal.dto.workflow.WorkflowPublishRepairIssue;
import com.onedata.portal.service.lineage.TaskLineageConsistencyChecker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WorkflowPublishServiceTest {

    @Mock
    private WorkflowPublishRecordMapper publishRecordMapper;

    @Mock
    private WorkflowVersionMapper workflowVersionMapper;

    @Mock
    private DataWorkflowMapper dataWorkflowMapper;

    @Mock
    private DataTaskMapper dataTaskMapper;

    @Mock
    private WorkflowTaskRelationMapper workflowTaskRelationMapper;

    @Mock
    private TableTaskRelationMapper tableTaskRelationMapper;

    @Mock
    private DolphinRuntimeDefinitionService runtimeDefinitionService;

    @Mock
    private WorkflowRuntimeDiffService runtimeDiffService;

    @Mock
    private WorkflowDeployService workflowDeployService;

    @Mock
    private DolphinSchedulerService dolphinSchedulerService;

    @Mock
    private WorkflowService workflowService;

    @Mock
    private WorkflowDefinitionAssembler workflowDefinitionAssembler;

    @Mock
    private WorkflowVersionService workflowVersionService;

    @Mock
    private com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @InjectMocks
    private WorkflowPublishService service;

    static {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, WorkflowTaskRelation.class);
        TableInfoHelper.initTableInfo(assistant, TableTaskRelation.class);
        TableInfoHelper.initTableInfo(assistant, WorkflowPublishRecord.class);
    }

    @Mock
    private com.onedata.portal.service.lineage.TaskLineageConsistencyChecker lineageConsistencyChecker;

    @Mock
    private RuntimeBindingLock runtimeBindingLock;

    @BeforeEach
    void setUp() {
        WorkflowRuntimeDiffService.RuntimeSnapshot snapshot = new WorkflowRuntimeDiffService.RuntimeSnapshot();
        snapshot.setSnapshotJson("{}");
        snapshot.setSnapshotHash("hash");
        snapshot.setSnapshotNode(new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode());
        lenient().when(runtimeDiffService.buildSnapshot(any(), any())).thenReturn(snapshot);
    }

    @Test
    void publishDeployShouldRequireConfirmWhenDiffExists() {
        DataWorkflow workflow = workflow(1L, null, 101L);
        WorkflowVersion version = version(101L, 1);
        mockPreviewInputs(workflow);

        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(workflow);
        when(workflowVersionMapper.selectById(101L)).thenReturn(version);
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(changedDiff());

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");
        request.setRequireApproval(false);
        request.setOperator("tester");
        request.setConfirmDiff(false);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.publish(1L, request));
        assertTrue(ex.getMessage().contains("PUBLISH_DIFF_CONFIRM_REQUIRED"));
        verify(workflowDeployService, never()).deploy(any());
    }

    @Test
    void publishDeployShouldAcquireRuntimeBindingLockBeforeFirstDatabaseRead() {
        when(dataWorkflowMapper.selectById(1L)).thenReturn(null);

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");

        assertThrows(IllegalArgumentException.class, () -> service.publish(1L, request));

        InOrder inOrder = inOrder(runtimeBindingLock, dataWorkflowMapper);
        inOrder.verify(runtimeBindingLock).acquire();
        inOrder.verify(dataWorkflowMapper).selectById(1L);
    }

    @Test
    void approveShouldAcquireRuntimeBindingLockBeforeFirstDatabaseRead() {
        WorkflowPublishRecord pending = new WorkflowPublishRecord();
        pending.setWorkflowId(1L);
        pending.setVersionId(101L);
        pending.setOperation("deploy");
        pending.setStatus("pending_approval");
        when(publishRecordMapper.selectById(99L)).thenReturn(pending);

        DataWorkflow workflow = workflow(1L, null, 101L);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowVersionMapper.selectById(101L)).thenReturn(version(101L, 1));
        when(workflowDeployService.deploy(workflow))
                .thenReturn(new WorkflowDeployService.DeploymentResult(90001L, 11L, 1, false));

        WorkflowApprovalRequest request = new WorkflowApprovalRequest();
        request.setApproved(true);
        request.setApprover("reviewer");

        WorkflowPublishRecord approved = service.approve(1L, 99L, request);

        assertEquals("success", approved.getStatus());
        InOrder inOrder = inOrder(runtimeBindingLock, publishRecordMapper);
        inOrder.verify(runtimeBindingLock).acquire();
        inOrder.verify(publishRecordMapper).selectById(99L);
    }

    @Test
    void publishDeployShouldSucceedWhenDiffConfirmed() {
        DataWorkflow workflow = workflow(1L, null, 101L);
        WorkflowVersion version = version(101L, 2);
        mockPreviewInputs(workflow);

        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(workflow);
        when(workflowVersionMapper.selectById(101L)).thenReturn(version);
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(changedDiff());

        WorkflowDeployService.DeploymentResult result =
                new WorkflowDeployService.DeploymentResult(90001L, 11L, 1, false);
        when(workflowDeployService.deploy(eq(workflow))).thenReturn(result);

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");
        request.setRequireApproval(false);
        request.setOperator("tester");
        request.setConfirmDiff(true);

        WorkflowPublishRecord record = service.publish(1L, request);
        assertEquals("success", record.getStatus());
        assertEquals(90001L, record.getEngineWorkflowCode());
    }

    @Test
    void publishDeployShouldUseSyncedCurrentVersionAsPublishVersion() {
        DataWorkflow storedWorkflow = workflow(1L, null, 101L);
        DataWorkflow syncedWorkflow = workflow(1L, null, 202L);
        WorkflowVersion version = version(202L, 4);
        mockPreviewInputs(syncedWorkflow);

        when(dataWorkflowMapper.selectById(1L)).thenReturn(storedWorkflow);
        when(workflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(syncedWorkflow);
        when(workflowVersionMapper.selectById(202L)).thenReturn(version);
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(noiseOnlyDiff());

        WorkflowDeployService.DeploymentResult result =
                new WorkflowDeployService.DeploymentResult(90002L, 11L, 1, false);
        when(workflowDeployService.deploy(eq(syncedWorkflow))).thenReturn(result);

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");
        request.setRequireApproval(false);
        request.setOperator("tester");
        request.setConfirmDiff(false);

        WorkflowPublishRecord record = service.publish(1L, request);
        assertEquals("success", record.getStatus());
        assertEquals(202L, record.getVersionId());
        verify(workflowService).syncCurrentVersion(1L, "tester", "publish_auto_save");
        verify(workflowVersionMapper).selectById(202L);
        verify(workflowVersionMapper, never()).selectById(101L);
        verify(workflowDeployService).deploy(eq(syncedWorkflow));
    }

    @Test
    void previewPublishShouldTreatNeverPublishedWorkflowAsFirstDeployEvenWithStaleWorkflowCode() {
        DataWorkflow workflow = workflow(1L, 5001L, 101L);
        workflow.setPublishStatus("never");
        mockPreviewInputs(workflow);

        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);

        WorkflowPublishPreviewResponse preview = service.previewPublish(1L);

        assertTrue(Boolean.TRUE.equals(preview.getCanPublish()));
        assertTrue(preview.getWarnings().stream()
                .anyMatch(issue -> "PUBLISH_FIRST_DEPLOY".equals(issue.getCode())));
        verify(runtimeDefinitionService, never()).loadRuntimeDefinitionFromExport(any(Long.class), any(Long.class));
        verify(runtimeDefinitionService, never()).loadRuntimeDefinitionFromExport(
                any(Long.class), any(Long.class), any(Long.class));
    }

    @Test
    void publishOnlineShouldUseLastPublishedVersionWhenRequestVersionAbsent() {
        DataWorkflow workflow = workflow(1L, 90001L, 101L);
        workflow.setLastPublishedVersionId(88L);
        workflow.setStatus("offline");
        WorkflowVersion publishedVersion = version(88L, 3);

        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowVersionMapper.selectById(88L)).thenReturn(publishedVersion);

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("online");
        request.setRequireApproval(false);
        request.setOperator("tester");

        WorkflowPublishRecord record = service.publish(1L, request);

        assertEquals("success", record.getStatus());
        assertEquals(88L, record.getVersionId());
        verify(workflowVersionMapper, times(1)).selectById(88L);
        verify(workflowVersionMapper, never()).selectById(101L);
    }

    @Test
    void publishDeployShouldRejectMismatchingVersionIdBeforeAutoSaveAndWithoutSendingToDolphin() {
        DataWorkflow storedWorkflow = workflow(1L, null, 101L);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(storedWorkflow);

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");
        request.setVersionId(99L);
        request.setRequireApproval(false);
        request.setOperator("tester");
        request.setConfirmDiff(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.publish(1L, request));

        assertEquals("部署只能发布当前定义；要部署历史版本请先回滚到该版本", ex.getMessage());
        verify(workflowService, never()).syncCurrentVersion(any(), any(), any());
        verify(publishRecordMapper, never()).insert(any());
        verify(workflowDeployService, never()).deploy(any());
    }

    @Test
    void publishDeployShouldRejectWhenAutoSaveProducesNewerVersionThanRequestedVersionId() {
        DataWorkflow storedWorkflow = workflow(1L, null, 101L);
        DataWorkflow syncedWorkflow = workflow(1L, null, 202L);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(storedWorkflow);
        when(workflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(syncedWorkflow);

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");
        request.setVersionId(101L);
        request.setRequireApproval(false);
        request.setOperator("tester");
        request.setConfirmDiff(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.publish(1L, request));

        assertEquals("部署只能发布当前定义；要部署历史版本请先回滚到该版本", ex.getMessage());
        verify(publishRecordMapper, never()).insert(any());
        verify(workflowDeployService, never()).deploy(any());
    }

    @Test
    void publishDeployShouldSucceedWhenRequestVersionIdMatchesCurrentVersion() {
        DataWorkflow storedWorkflow = workflow(1L, null, 202L);
        DataWorkflow syncedWorkflow = workflow(1L, null, 202L);
        WorkflowVersion version = version(202L, 4);
        mockPreviewInputs(syncedWorkflow);

        when(dataWorkflowMapper.selectById(1L)).thenReturn(storedWorkflow);
        when(workflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(syncedWorkflow);
        when(workflowVersionMapper.selectById(202L)).thenReturn(version);
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(noiseOnlyDiff());
        WorkflowDeployService.DeploymentResult result =
                new WorkflowDeployService.DeploymentResult(90004L, 11L, 1, false);
        when(workflowDeployService.deploy(eq(syncedWorkflow))).thenReturn(result);

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");
        request.setVersionId(202L);
        request.setRequireApproval(false);
        request.setOperator("tester");
        request.setConfirmDiff(false);

        WorkflowPublishRecord record = service.publish(1L, request);

        assertEquals("success", record.getStatus());
        assertEquals(202L, record.getVersionId());
        verify(workflowDeployService).deploy(eq(syncedWorkflow));
    }

    @Test
    void publishOnlineAndOfflineShouldRejectVersionIdDifferentFromLastPublishedVersion() {
        DataWorkflow workflow = workflow(1L, 90001L, 101L);
        workflow.setLastPublishedVersionId(88L);
        workflow.setStatus("offline");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);

        for (String op : Arrays.asList("online", "offline")) {
            WorkflowPublishRequest mismatch = new WorkflowPublishRequest();
            mismatch.setOperation(op);
            mismatch.setVersionId(101L);
            mismatch.setOperator("tester");

            IllegalArgumentException ex =
                    assertThrows(IllegalArgumentException.class, () -> service.publish(1L, mismatch));
            assertEquals("上线/下线只能操作当前已发布版本；要发布新版本或历史版本请先执行部署", ex.getMessage());
        }
        assertEquals(88L, workflow.getLastPublishedVersionId());
        verify(publishRecordMapper, never()).insert(any());

        // 传入与 lastPublishedVersionId 一致的 versionId 时允许上线
        WorkflowVersion publishedVersion = version(88L, 3);
        when(workflowVersionMapper.selectById(88L)).thenReturn(publishedVersion);
        WorkflowPublishRequest matching = new WorkflowPublishRequest();
        matching.setOperation("online");
        matching.setVersionId(88L);
        matching.setOperator("tester");
        WorkflowPublishRecord record = service.publish(1L, matching);
        assertEquals("success", record.getStatus());
        assertEquals(88L, record.getVersionId());
        assertEquals(88L, workflow.getLastPublishedVersionId());
    }

    @Test
    void previewPublishShouldExposeReadableDiffAcrossWorkflowScheduleTasksAndEdges() {
        WorkflowPublishService previewService = buildPreviewServiceWithRealDiff();

        DataWorkflow workflow = workflow(1L, 5001L, 101L);
        workflow.setWorkflowName("wf_platform");
        workflow.setDescription("platform description");
        workflow.setGlobalParams("[{\"prop\":\"k\",\"value\":\"platform\"}]");
        workflow.setDolphinScheduleId(900L);
        workflow.setScheduleState("ONLINE");
        workflow.setScheduleCron("0 0 1 * * ? *");
        workflow.setScheduleTimezone("Asia/Shanghai");
        workflow.setScheduleStartTime(LocalDateTime.of(2026, 2, 24, 1, 0, 0));
        workflow.setScheduleEndTime(LocalDateTime.of(2026, 8, 24, 1, 0, 0));
        workflow.setScheduleWorkerGroup("wg_platform");
        workflow.setScheduleTenantCode("tenant_platform");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);

        WorkflowTaskRelation relA = new WorkflowTaskRelation();
        relA.setWorkflowId(workflow.getId());
        relA.setTaskId(10L);
        WorkflowTaskRelation relB = new WorkflowTaskRelation();
        relB.setWorkflowId(workflow.getId());
        relB.setTaskId(20L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Arrays.asList(relA, relB));

        DataTask taskA = new DataTask();
        taskA.setId(10L);
        taskA.setTaskName("platform_task_a");
        taskA.setTaskSql("INSERT INTO dwd.order_user SELECT * FROM ods.order_src");
        taskA.setTaskDesc("task-a");
        taskA.setDolphinNodeType("SQL");
        taskA.setDolphinTaskCode(1001L);
        taskA.setDatasourceName("doris_ds");
        taskA.setDatasourceType("DORIS");

        DataTask taskB = new DataTask();
        taskB.setId(20L);
        taskB.setTaskName("platform_task_b");
        taskB.setTaskSql("INSERT INTO dws.order_user_di SELECT * FROM dwd.order_user");
        taskB.setTaskDesc("task-b");
        taskB.setDolphinNodeType("SQL");
        taskB.setDolphinTaskCode(2002L);
        taskB.setDatasourceName("doris_ds");
        taskB.setDatasourceType("DORIS");
        when(dataTaskMapper.selectBatchIds(any())).thenReturn(Arrays.asList(taskA, taskB));

        TableTaskRelation relReadA = tableTaskRelation(10L, 401L, "read");
        TableTaskRelation relReadB = tableTaskRelation(20L, 501L, "read");
        TableTaskRelation relWriteA = tableTaskRelation(10L, 501L, "write");
        TableTaskRelation relWriteB = tableTaskRelation(20L, 601L, "write");
        when(tableTaskRelationMapper.selectList(any()))
                .thenReturn(Arrays.asList(relReadA, relReadB), Arrays.asList(relWriteA, relWriteB));

        RuntimeWorkflowDefinition runtimeDefinition = new RuntimeWorkflowDefinition();
        runtimeDefinition.setProjectCode(11L);
        runtimeDefinition.setWorkflowCode(5001L);
        runtimeDefinition.setWorkflowName("wf_runtime");
        runtimeDefinition.setDescription("runtime description");
        runtimeDefinition.setGlobalParams("[{\"prop\":\"k\",\"value\":\"runtime\"}]");
        runtimeDefinition.setSchedule(runtimeSchedule(
                "0 15 2 * * ? *",
                "UTC",
                "wg_runtime",
                "tenant_runtime"));
        runtimeDefinition.setTasks(Arrays.asList(
                runtimeTask(1001L,
                        "platform_task_a",
                        "INSERT INTO dwd.order_user SELECT user_id FROM ods.order_src",
                        Arrays.asList(401L),
                        Arrays.asList(501L)),
                runtimeTask(3003L,
                        "runtime_task_c",
                        "INSERT INTO ads.order_user SELECT * FROM dwd.order_user",
                        Arrays.asList(501L),
                        Arrays.asList(701L))));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExport(11L, 5001L))
                .thenReturn(runtimeDefinition);

        WorkflowPublishPreviewResponse preview = previewService.previewPublish(1L);

        assertTrue(preview.getErrors().isEmpty(), "预检不应返回错误");
        assertTrue(Boolean.TRUE.equals(preview.getCanPublish()), "预检应允许发布");
        assertTrue(Boolean.TRUE.equals(preview.getRequireConfirm()), "有差异时应要求确认");
        assertNotNull(preview.getDiffSummary(), "差异摘要不能为空");
        assertTrue(Boolean.TRUE.equals(preview.getDiffSummary().getChanged()), "应识别到变更");

        assertTrue(preview.getDiffSummary().getWorkflowFieldChanges().stream()
                .anyMatch(item -> item.contains("workflow.workflowName")
                        && item.contains("wf_runtime")
                        && item.contains("wf_platform")));
        assertTrue(preview.getDiffSummary().getWorkflowFieldChanges().stream()
                .anyMatch(item -> item.contains("workflow.description")));
        assertTrue(preview.getDiffSummary().getWorkflowFieldChanges().stream()
                .anyMatch(item -> item.contains("workflow.globalParams")));

        assertTrue(preview.getDiffSummary().getScheduleChanges().stream()
                .anyMatch(item -> item.contains("schedule.crontab")));
        assertTrue(preview.getDiffSummary().getScheduleChanges().stream()
                .anyMatch(item -> item.contains("schedule.timezoneId")));
        assertTrue(preview.getDiffSummary().getScheduleChanges().stream()
                .anyMatch(item -> item.contains("schedule.workerGroup")));
        assertTrue(preview.getDiffSummary().getScheduleChanges().stream()
                .anyMatch(item -> item.contains("schedule.tenantCode")));

        assertTrue(preview.getDiffSummary().getTaskModified().stream()
                .anyMatch(item -> item.contains("platform_task_a") && item.contains("sql")));
        assertTrue(preview.getDiffSummary().getTaskAdded().stream()
                .anyMatch(item -> item.contains("platform_task_b") && item.contains("taskCode=2002")));
        assertTrue(preview.getDiffSummary().getTaskRemoved().stream()
                .anyMatch(item -> item.contains("runtime_task_c") && item.contains("taskCode=3003")));

        assertTrue(preview.getDiffSummary().getEdgeAdded().stream()
                .anyMatch(item -> item.contains("platform_task_a")
                        && item.contains("platform_task_b")
                        && item.contains("1001->2002")));
        assertTrue(preview.getDiffSummary().getEdgeRemoved().stream()
                .anyMatch(item -> item.contains("platform_task_a")
                        && item.contains("runtime_task_c")
                        && item.contains("1001->3003")));
        assertFalse(preview.getDiffSummary().getEdgeAdded().isEmpty(), "应识别边新增");
        assertFalse(preview.getDiffSummary().getEdgeRemoved().isEmpty(), "应识别边删除");
    }

    @Test
    void previewPublishShouldIgnoreRuntimeManagedNoiseFields() {
        DataWorkflow workflow = workflow(1L, 5001L, 101L);
        workflow.setWorkflowName("wf_platform");
        workflow.setDescription("platform description");
        workflow.setGlobalParams("[{\"prop\":\"k\",\"value\":\"platform\"}]");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        mockPreviewInputs(workflow);

        RuntimeWorkflowDefinition runtimeDefinition = new RuntimeWorkflowDefinition();
        runtimeDefinition.setProjectCode(11L);
        runtimeDefinition.setWorkflowCode(5001L);
        runtimeDefinition.setWorkflowName("wf_platform");
        runtimeDefinition.setDescription("platform description");
        runtimeDefinition.setGlobalParams("[{\"prop\":\"k\",\"value\":\"platform\"}]");
        runtimeDefinition.setSchedule(runtimeSchedule(
                "0 0 1 * * ? *",
                "Asia/Shanghai",
                "default",
                "default"));
        runtimeDefinition.setTasks(Collections.singletonList(
                runtimeTask(10001L,
                        "task_a",
                        "INSERT INTO dws.t1 SELECT * FROM ods.t1",
                        Collections.emptyList(),
                        Collections.emptyList())));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExport(11L, 5001L))
                .thenReturn(runtimeDefinition);

        RuntimeDiffSummary diff = new RuntimeDiffSummary();
        diff.setChanged(true);

        RuntimeTaskChange modified = new RuntimeTaskChange();
        modified.setTaskCode(10001L);
        modified.setTaskName("task_a");
        modified.setFieldChanges(Arrays.asList(
                fieldChange("task.datasourceId", "10", null),
                fieldChange("task.datasourceName", "doris_ds", "doris_ds_platform"),
                fieldChange("task.inputTableIds", "[]", "[1,2]"),
                fieldChange("task.outputTableIds", "[]", "[3]"),
                fieldChange("task.taskGroupId", "0", null),
                fieldChange("task.taskGroupName", null, "tg-default"),
                fieldChange("task.taskPriority", "MEDIUM", "LOW"),
                fieldChange("task.taskVersion", "2", "1")));
        diff.setTaskModified(Collections.singletonList(modified));
        diff.setScheduleChanges(Arrays.asList(
                fieldChange("schedule.scheduleId", "901", null),
                fieldChange("schedule.releaseState", "ONLINE", "OFFLINE"),
                fieldChange("schedule.failureStrategy", "CONTINUE", null),
                fieldChange("schedule.warningType", "NONE", null),
                fieldChange("schedule.warningGroupId", "0", null),
                fieldChange("schedule.processInstancePriority", "MEDIUM", null),
                fieldChange("schedule.environmentCode", "-1", null),
                fieldChange("schedule.workerGroup", "default", null),
                fieldChange("schedule.tenantCode", "default", null)));
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(diff);

        WorkflowPublishPreviewResponse preview = service.previewPublish(1L);

        assertNotNull(preview.getDiffSummary());
        assertTrue(Boolean.TRUE.equals(preview.getDiffSummary().getChanged()), "非噪声调度字段应触发变更确认");
        assertFalse(preview.getDiffSummary().getTaskModified().isEmpty(), "taskPriority 变更应保留");
        assertTrue(preview.getDiffSummary().getTaskModified().stream()
                .flatMap(item -> item.getFieldChanges() == null
                        ? java.util.stream.Stream.empty()
                        : item.getFieldChanges().stream())
                .anyMatch(item -> "task.datasourceId".equals(item.getField())), "应保留 task.datasourceId 差异");
        assertTrue(preview.getDiffSummary().getTaskModified().stream()
                .flatMap(item -> item.getFieldChanges() == null
                        ? java.util.stream.Stream.empty()
                        : item.getFieldChanges().stream())
                .anyMatch(item -> "task.datasourceName".equals(item.getField())), "应保留 task.datasourceName 差异");
        assertTrue(preview.getDiffSummary().getTaskModified().stream()
                .flatMap(item -> item.getFieldChanges() == null
                        ? java.util.stream.Stream.empty()
                        : item.getFieldChanges().stream())
                .anyMatch(item -> "task.taskGroupId".equals(item.getField())), "应保留 task.taskGroupId 差异");
        assertTrue(preview.getDiffSummary().getTaskModified().stream()
                .flatMap(item -> item.getFieldChanges() == null
                        ? java.util.stream.Stream.empty()
                        : item.getFieldChanges().stream())
                .anyMatch(item -> "task.taskGroupName".equals(item.getField())), "应保留 task.taskGroupName 差异");
        assertTrue(preview.getDiffSummary().getTaskModified().stream()
                .flatMap(item -> item.getFieldChanges() == null
                        ? java.util.stream.Stream.empty()
                        : item.getFieldChanges().stream())
                .anyMatch(item -> "task.taskPriority".equals(item.getField())), "应保留 task.taskPriority 差异");
        assertFalse(preview.getDiffSummary().getScheduleChanges().isEmpty(), "调度差异应保留并提示修复");
        assertTrue(preview.getDiffSummary().getScheduleChanges().stream()
                .anyMatch(item -> item.contains("schedule.failureStrategy")));
        assertTrue(preview.getDiffSummary().getScheduleChanges().stream()
                .anyMatch(item -> item.contains("schedule.scheduleId")), "应保留 schedule.scheduleId 差异");
        assertTrue(preview.getRepairIssues().isEmpty(), "普通发布差异应走发布确认，不应触发元数据修复步骤");
        assertTrue(Boolean.TRUE.equals(preview.getRequireConfirm()), "存在调度差异时应要求确认");
    }

    @Test
    void previewPublishShouldKeepSqlDiffForConfirmButNotTreatItAsRepairIssue() {
        DataWorkflow workflow = workflow(1L, 5001L, 101L);
        workflow.setWorkflowName("wf_platform");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        mockPreviewInputs(workflow);

        RuntimeWorkflowDefinition runtimeDefinition = new RuntimeWorkflowDefinition();
        runtimeDefinition.setProjectCode(11L);
        runtimeDefinition.setWorkflowCode(5001L);
        runtimeDefinition.setWorkflowName("wf_platform");
        runtimeDefinition.setTasks(Collections.singletonList(
                runtimeTask(10001L,
                        "task_a",
                        "INSERT INTO dws.t1 SELECT * FROM ods.runtime_t1",
                        Collections.emptyList(),
                        Collections.emptyList())));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExport(11L, 5001L))
                .thenReturn(runtimeDefinition);

        RuntimeDiffSummary diff = new RuntimeDiffSummary();
        diff.setChanged(true);
        RuntimeTaskChange modified = new RuntimeTaskChange();
        modified.setTaskCode(10001L);
        modified.setTaskName("task_a");
        modified.setFieldChanges(Collections.singletonList(
                fieldChange("task.sql",
                        "INSERT INTO dws.t1 SELECT * FROM ods.runtime_t1",
                        "INSERT INTO dws.t1 SELECT * FROM ods.t1")));
        diff.setTaskModified(Collections.singletonList(modified));
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(diff);

        WorkflowPublishPreviewResponse preview = service.previewPublish(1L);

        assertTrue(Boolean.TRUE.equals(preview.getRequireConfirm()), "SQL 变更仍应进入发布确认");
        assertTrue(preview.getRepairIssues().isEmpty(), "SQL 变更不应触发元数据修复");
        assertTrue(preview.getDiffSummary().getTaskModified().stream()
                .flatMap(item -> item.getFieldChanges() == null
                        ? java.util.stream.Stream.empty()
                        : item.getFieldChanges().stream())
                .anyMatch(item -> "task.sql".equals(item.getField())), "SQL 变更应保留在发布确认中");
    }

    @Test
    void previewPublishShouldTreatOnlyNoiseDiffAsNoChange() {
        DataWorkflow workflow = workflow(1L, 5001L, 101L);
        workflow.setWorkflowName("wf_platform");
        workflow.setDescription("platform description");
        workflow.setGlobalParams("[{\"prop\":\"k\",\"value\":\"platform\"}]");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        mockPreviewInputs(workflow);

        RuntimeWorkflowDefinition runtimeDefinition = new RuntimeWorkflowDefinition();
        runtimeDefinition.setProjectCode(11L);
        runtimeDefinition.setWorkflowCode(5001L);
        runtimeDefinition.setWorkflowName("wf_platform");
        runtimeDefinition.setDescription("platform description");
        runtimeDefinition.setGlobalParams("[{\"prop\":\"k\",\"value\":\"platform\"}]");
        runtimeDefinition.setSchedule(runtimeSchedule(
                "0 0 1 * * ? *",
                "Asia/Shanghai",
                "default",
                "default"));
        runtimeDefinition.setTasks(Collections.singletonList(
                runtimeTask(10001L,
                        "task_a",
                        "INSERT INTO dws.t1 SELECT * FROM ods.t1",
                        Collections.emptyList(),
                        Collections.emptyList())));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExport(11L, 5001L))
                .thenReturn(runtimeDefinition);

        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(noiseOnlyDiff());

        WorkflowPublishPreviewResponse preview = service.previewPublish(1L);
        assertNotNull(preview.getDiffSummary());
        assertFalse(Boolean.TRUE.equals(preview.getDiffSummary().getChanged()), "仅噪声字段不应视为变更");
        assertFalse(Boolean.TRUE.equals(preview.getRequireConfirm()), "仅噪声字段不应要求确认发布");
        assertTrue(preview.getDiffSummary().getTaskModified().isEmpty(), "噪声任务字段应被过滤");
        assertTrue(preview.getDiffSummary().getScheduleChanges().isEmpty(), "噪声调度字段应被过滤");
        assertTrue(preview.getRepairIssues().isEmpty(), "仅噪声字段时不应产生修复提示");
    }

    @Test
    void previewPublishShouldIgnoreScheduleChangesWhenBeforeAfterEqual() {
        DataWorkflow workflow = workflow(1L, 5001L, 101L);
        workflow.setWorkflowName("wf_platform");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        mockPreviewInputs(workflow);

        RuntimeWorkflowDefinition runtimeDefinition = new RuntimeWorkflowDefinition();
        runtimeDefinition.setProjectCode(11L);
        runtimeDefinition.setWorkflowCode(5001L);
        runtimeDefinition.setWorkflowName("wf_platform");
        runtimeDefinition.setTasks(Collections.singletonList(
                runtimeTask(10001L, "task_a", "select 1", Collections.emptyList(), Collections.emptyList())));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExport(11L, 5001L))
                .thenReturn(runtimeDefinition);

        RuntimeDiffSummary diff = new RuntimeDiffSummary();
        diff.setChanged(true);
        diff.setScheduleChanges(Collections.singletonList(
                fieldChange("schedule.failureStrategy", null, null)));
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(diff);

        WorkflowPublishPreviewResponse preview = service.previewPublish(1L);
        assertNotNull(preview.getDiffSummary());
        assertTrue(preview.getDiffSummary().getScheduleChanges().isEmpty(), "before/after 一致的字段不应保留");
        assertFalse(Boolean.TRUE.equals(preview.getDiffSummary().getChanged()), "无真实差异时不应标记变更");
        assertFalse(Boolean.TRUE.equals(preview.getRequireConfirm()), "无真实差异时不应要求确认");
        assertTrue(preview.getRepairIssues().isEmpty(), "无真实差异时不应产生修复提示");
    }

    @Test
    void previewPublishShouldIgnoreScheduleDiffWhenRuntimeScheduleMissing() {
        DataWorkflow workflow = workflow(1L, 5001L, 101L);
        workflow.setWorkflowName("wf_platform");
        workflow.setScheduleCron("0 0 1 * * ? *");
        workflow.setScheduleTimezone("Asia/Shanghai");
        workflow.setScheduleFailureStrategy("CONTINUE");
        workflow.setScheduleWarningType("NONE");
        workflow.setScheduleWarningGroupId(0L);
        workflow.setScheduleProcessInstancePriority("MEDIUM");
        workflow.setScheduleWorkerGroup("default");
        workflow.setScheduleTenantCode("default");
        workflow.setScheduleEnvironmentCode(-1L);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        mockPreviewInputs(workflow);

        RuntimeWorkflowDefinition runtimeDefinition = new RuntimeWorkflowDefinition();
        runtimeDefinition.setProjectCode(11L);
        runtimeDefinition.setWorkflowCode(5001L);
        runtimeDefinition.setWorkflowName("wf_platform");
        runtimeDefinition.setDescription(workflow.getDescription());
        runtimeDefinition.setGlobalParams(workflow.getGlobalParams());
        runtimeDefinition.setTasks(Collections.singletonList(
                runtimeTask(10001L, "task_a", "INSERT INTO dws.t1 SELECT * FROM ods.t1",
                        Collections.emptyList(), Collections.emptyList())));
        runtimeDefinition.setSchedule(null);
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExport(11L, 5001L))
                .thenReturn(runtimeDefinition);

        RuntimeDiffSummary diff = new RuntimeDiffSummary();
        diff.setChanged(true);
        diff.setScheduleChanges(Arrays.asList(
                fieldChange("schedule.crontab", null, "0 0 1 * * ? *"),
                fieldChange("schedule.workerGroup", null, "default"),
                fieldChange("schedule.tenantCode", null, "default")));
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(diff);

        WorkflowPublishPreviewResponse preview = service.previewPublish(1L);
        assertNotNull(preview.getDiffSummary());
        assertTrue(preview.getDiffSummary().getScheduleChanges().isEmpty(), "运行态无调度时不应提示 schedule 差异");
        assertFalse(Boolean.TRUE.equals(preview.getDiffSummary().getChanged()), "仅 schedule 空跑差异不应标记变更");
        assertFalse(Boolean.TRUE.equals(preview.getRequireConfirm()), "仅 schedule 空跑差异不应要求确认");
        assertTrue(preview.getRepairIssues().stream().noneMatch(item -> item.getField() != null
                && item.getField().startsWith("schedule.")), "运行态无调度时不应出现 schedule 修复提示");
    }

    @Test
    void previewPublishShouldAlignRuntimeEntryEdgesBeforeDiff() {
        WorkflowPublishService previewService = buildPreviewServiceWithRealDiff();
        DataWorkflow workflow = workflow(1L, 5001L, 101L);
        workflow.setWorkflowName("wf_platform");
        workflow.setDefinitionJson("{\"taskDefinitionList\":["
                + "{\"taskCode\":1001,\"taskParams\":{\"datasourceId\":10}},"
                + "{\"taskCode\":2002,\"taskParams\":{\"datasourceId\":10}}]}");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);

        WorkflowTaskRelation relA = new WorkflowTaskRelation();
        relA.setWorkflowId(workflow.getId());
        relA.setTaskId(10L);
        WorkflowTaskRelation relB = new WorkflowTaskRelation();
        relB.setWorkflowId(workflow.getId());
        relB.setTaskId(20L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Arrays.asList(relA, relB));

        DataTask taskA = new DataTask();
        taskA.setId(10L);
        taskA.setTaskName("task_a");
        taskA.setTaskSql("INSERT INTO dwd.order_user SELECT * FROM ods.order_src");
        taskA.setTaskDesc("task-a");
        taskA.setDolphinNodeType("SQL");
        taskA.setDolphinTaskCode(1001L);
        taskA.setDatasourceName("doris_ds");
        taskA.setDatasourceType("DORIS");

        DataTask taskB = new DataTask();
        taskB.setId(20L);
        taskB.setTaskName("task_b");
        taskB.setTaskSql("INSERT INTO dws.order_user_di SELECT * FROM dwd.order_user");
        taskB.setTaskDesc("task-b");
        taskB.setDolphinNodeType("SQL");
        taskB.setDolphinTaskCode(2002L);
        taskB.setDatasourceName("doris_ds");
        taskB.setDatasourceType("DORIS");
        when(dataTaskMapper.selectBatchIds(any())).thenReturn(Arrays.asList(taskA, taskB));

        TableTaskRelation relReadA = tableTaskRelation(10L, 401L, "read");
        TableTaskRelation relReadB = tableTaskRelation(20L, 501L, "read");
        TableTaskRelation relWriteA = tableTaskRelation(10L, 501L, "write");
        TableTaskRelation relWriteB = tableTaskRelation(20L, 601L, "write");
        when(tableTaskRelationMapper.selectList(any()))
                .thenReturn(Arrays.asList(relReadA, relReadB), Arrays.asList(relWriteA, relWriteB));

        RuntimeWorkflowDefinition runtimeDefinition = new RuntimeWorkflowDefinition();
        runtimeDefinition.setProjectCode(11L);
        runtimeDefinition.setWorkflowCode(5001L);
        runtimeDefinition.setWorkflowName("wf_platform");
        runtimeDefinition.setReleaseState("draft");
        RuntimeTaskDefinition runtimeTaskA = runtimeTask(1001L,
                "task_a",
                "INSERT INTO dwd.order_user SELECT * FROM ods.order_src",
                Arrays.asList(401L),
                Arrays.asList(501L));
        runtimeTaskA.setDescription("task-a");
        runtimeTaskA.setDatasourceName("doris_ds");
        runtimeTaskA.setDatasourceType("DORIS");
        RuntimeTaskDefinition runtimeTaskB = runtimeTask(2002L,
                "task_b",
                "INSERT INTO dws.order_user_di SELECT * FROM dwd.order_user",
                Arrays.asList(501L),
                Arrays.asList(601L));
        runtimeTaskB.setDescription("task-b");
        runtimeTaskB.setDatasourceName("doris_ds");
        runtimeTaskB.setDatasourceType("DORIS");
        runtimeDefinition.setTasks(Arrays.asList(
                runtimeTaskA,
                runtimeTaskB));
        runtimeDefinition.setExplicitEdges(Arrays.asList(
                new RuntimeTaskEdge(0L, 1001L),
                new RuntimeTaskEdge(1001L, 2002L)));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExport(11L, 5001L))
                .thenReturn(runtimeDefinition);

        WorkflowPublishPreviewResponse preview = previewService.previewPublish(1L);
        assertNotNull(preview.getDiffSummary());
        assertTrue(preview.getDiffSummary().getEdgeAdded().isEmpty(), "仅入口边差异不应产生边新增");
        assertTrue(preview.getDiffSummary().getEdgeRemoved().isEmpty(), "仅入口边差异不应产生边删除");
        assertFalse(Boolean.TRUE.equals(preview.getDiffSummary().getChanged()), "仅入口边差异不应触发结构变更");
        assertFalse(Boolean.TRUE.equals(preview.getRequireConfirm()), "仅入口边差异不应要求确认");
    }

    @Test
    void previewPublishShouldNotSilenceUnexpectedEntryEdgeDiff() {
        DataWorkflow workflow = workflow(1L, 5001L, 101L);
        workflow.setWorkflowName("wf_platform");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        mockPreviewInputs(workflow);

        RuntimeWorkflowDefinition runtimeDefinition = new RuntimeWorkflowDefinition();
        runtimeDefinition.setProjectCode(11L);
        runtimeDefinition.setWorkflowCode(5001L);
        runtimeDefinition.setWorkflowName("wf_platform");
        runtimeDefinition.setTasks(Collections.singletonList(
                runtimeTask(10001L, "task_a", "select 1", Collections.emptyList(), Collections.emptyList())));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExport(11L, 5001L))
                .thenReturn(runtimeDefinition);

        RuntimeDiffSummary diff = new RuntimeDiffSummary();
        diff.setChanged(true);
        RuntimeRelationChange entryEdge = new RuntimeRelationChange();
        entryEdge.setPreTaskCode(0L);
        entryEdge.setPostTaskCode(10001L);
        entryEdge.setEntryEdge(true);
        diff.setEdgeRemoved(Collections.singletonList(entryEdge));
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(diff);

        WorkflowPublishPreviewResponse preview = service.previewPublish(1L);
        assertNotNull(preview.getDiffSummary());
        assertFalse(preview.getDiffSummary().getEdgeRemoved().isEmpty(), "异常入口边差异不应被静默吞掉");
        assertTrue(Boolean.TRUE.equals(preview.getDiffSummary().getChanged()), "存在边差异时应标记变更");
        assertTrue(Boolean.TRUE.equals(preview.getRequireConfirm()), "存在边差异时应要求确认");
    }

    @Test
    void publishDeployShouldProceedWithoutConfirmWhenOnlyNoiseDiffExists() {
        DataWorkflow workflow = workflow(1L, 5001L, 101L);
        WorkflowVersion version = version(101L, 2);
        mockPreviewInputs(workflow);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(workflow);
        when(workflowVersionMapper.selectById(101L)).thenReturn(version);

        RuntimeWorkflowDefinition runtimeDefinition = new RuntimeWorkflowDefinition();
        runtimeDefinition.setProjectCode(11L);
        runtimeDefinition.setWorkflowCode(5001L);
        runtimeDefinition.setWorkflowName("wf_test");
        runtimeDefinition.setDescription("desc");
        runtimeDefinition.setGlobalParams("[]");
        runtimeDefinition.setSchedule(runtimeSchedule(
                "0 0 1 * * ? *",
                "Asia/Shanghai",
                "default",
                "default"));
        runtimeDefinition.setTasks(Collections.singletonList(
                runtimeTask(10001L,
                        "task_a",
                        "INSERT INTO dws.t1 SELECT * FROM ods.t1",
                        Collections.emptyList(),
                        Collections.emptyList())));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExport(11L, 5001L))
                .thenReturn(runtimeDefinition);

        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(noiseOnlyDiff());

        WorkflowDeployService.DeploymentResult result =
                new WorkflowDeployService.DeploymentResult(90001L, 11L, 1, false);
        when(workflowDeployService.deploy(eq(workflow))).thenReturn(result);

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");
        request.setRequireApproval(false);
        request.setOperator("tester");
        request.setConfirmDiff(false);

        WorkflowPublishRecord record = service.publish(1L, request);
        assertEquals("success", record.getStatus());
        assertEquals(90001L, record.getEngineWorkflowCode());
        verify(workflowDeployService, times(1)).deploy(eq(workflow));
    }

    @Test
    void repairPublishMetadataShouldUpdateWorkflowAndTaskRuntimeFields() {
        DataWorkflow workflow = workflow(1L, 5001L, 101L);
        workflow.setDolphinScheduleId(null);
        workflow.setScheduleCron("0 0 1 * * ? *");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);

        RuntimeWorkflowDefinition runtimeDefinition = new RuntimeWorkflowDefinition();
        runtimeDefinition.setProjectCode(11L);
        runtimeDefinition.setWorkflowCode(5001L);
        runtimeDefinition.setSchedule(runtimeSchedule(
                "0 15 2 * * ? *",
                "UTC",
                "wg_runtime",
                "tenant_runtime"));
        RuntimeTaskDefinition runtimeTask = runtimeTask(10001L,
                "task_a",
                "INSERT INTO dws.t1 SELECT * FROM ods.t1",
                Collections.emptyList(),
                Collections.emptyList());
        runtimeTask.setTaskVersion(3);
        runtimeTask.setTaskGroupName("group_runtime");
        runtimeDefinition.setTasks(Collections.singletonList(runtimeTask));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExport(11L, 5001L)).thenReturn(runtimeDefinition);

        WorkflowTaskRelation relation = new WorkflowTaskRelation();
        relation.setWorkflowId(1L);
        relation.setTaskId(10L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(relation));

        DataTask task = new DataTask();
        task.setId(10L);
        task.setDolphinTaskCode(10001L);
        task.setDolphinTaskVersion(1);
        task.setDatasourceName("doris_old");
        task.setDatasourceType("MYSQL");
        task.setTaskGroupName("group_old");
        when(dataTaskMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(task));

        WorkflowPublishRepairRequest request = new WorkflowPublishRepairRequest();
        request.setOperator("tester");
        WorkflowPublishRepairResponse response = service.repairPublishMetadata(1L, request);

        assertTrue(Boolean.TRUE.equals(response.getRepaired()));
        assertEquals(1, response.getUpdatedTaskCount());
        assertTrue(response.getUpdatedWorkflowFields().contains("schedule.crontab"));
        verify(dataWorkflowMapper, times(1)).updateById(any(DataWorkflow.class));
        verify(dataTaskMapper, times(1)).updateById(any(DataTask.class));
    }

    @Test
    void repairPublishMetadataShouldResolveIdsFromCatalogWhenFirstDeploy() {
        WorkflowPublishService publishService = buildPreviewServiceWithRealDiff();
        DataWorkflow workflow = workflow(1L, null, 101L);
        workflow.setDefinitionJson("{\"taskDefinitionList\":[{\"taskCode\":10001,\"taskGroupName\":\"tg_a\","
                + "\"taskParams\":{\"datasourceName\":\"ds_a\",\"type\":\"MYSQL\"}}]}");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);

        DolphinDatasourceOption datasourceOption = new DolphinDatasourceOption();
        datasourceOption.setId(501L);
        datasourceOption.setName("ds_a");
        datasourceOption.setType("MYSQL");
        when(dolphinSchedulerService.listDatasources(null, null))
                .thenReturn(Collections.singletonList(datasourceOption));

        DolphinTaskGroupOption groupOption = new DolphinTaskGroupOption();
        groupOption.setId(71);
        groupOption.setName("tg_a");
        when(dolphinSchedulerService.listTaskGroups(null))
                .thenReturn(Collections.singletonList(groupOption));

        WorkflowPublishRepairRequest request = new WorkflowPublishRepairRequest();
        request.setOperator("tester");
        WorkflowPublishRepairResponse response = publishService.repairPublishMetadata(1L, request);

        assertTrue(Boolean.TRUE.equals(response.getRepaired()));
        assertTrue(response.getUpdatedWorkflowFields().contains("definition.taskDefinitionList"));
        assertTrue(workflow.getDefinitionJson().contains("\"datasourceId\":501"));
        assertTrue(workflow.getDefinitionJson().contains("\"taskGroupId\":71"));
        verify(dataWorkflowMapper, times(1)).updateById(any(DataWorkflow.class));
        verify(workflowService, times(1)).normalizeAndPersistMetadata(1L, "tester");
    }

    @Test
    void repairPublishMetadataShouldOverwriteStaleTaskGroupIdFromTargetCatalog() {
        WorkflowPublishService publishService = buildPreviewServiceWithRealDiff();
        DataWorkflow workflow = workflow(1L, null, 101L);
        workflow.setDolphinConfigId(2L);
        workflow.setPublishStatus("never");
        workflow.setDefinitionJson("{\"taskDefinitionList\":[{\"taskCode\":10001,\"taskGroupId\":12,"
                + "\"taskGroupName\":\"tg_a\",\"taskParams\":{}}]}");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(dolphinSchedulerService.listDatasources(null, null, 2L))
                .thenReturn(Collections.emptyList());

        DolphinTaskGroupOption groupOption = new DolphinTaskGroupOption();
        groupOption.setId(71);
        groupOption.setName("tg_a");
        when(dolphinSchedulerService.listTaskGroups(null, 2L))
                .thenReturn(Collections.singletonList(groupOption));

        WorkflowPublishRepairRequest request = new WorkflowPublishRepairRequest();
        request.setOperator("tester");
        WorkflowPublishRepairResponse response = publishService.repairPublishMetadata(1L, request);

        assertTrue(Boolean.TRUE.equals(response.getRepaired()));
        assertTrue(workflow.getDefinitionJson().contains("\"taskGroupId\":71"));
        verify(dataWorkflowMapper, times(1)).updateById(any(DataWorkflow.class));
        verify(workflowService, times(1)).normalizeAndPersistMetadata(1L, "tester");
    }

    @Test
    void repairPublishMetadataShouldOverwriteWrongDatasourceTypeFromCatalog() {
        WorkflowPublishService publishService = buildPreviewServiceWithRealDiff();
        DataWorkflow workflow = workflow(1L, null, 101L);
        workflow.setDefinitionJson("{\"taskDefinitionList\":[{\"taskCode\":10001,\"taskGroupId\":71,"
                + "\"taskParams\":{\"datasourceId\":501,\"datasource\":501,\"datasourceName\":\"ds_a\","
                + "\"datasourceType\":\"DORIS\",\"type\":\"DORIS\"}}]}");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);

        DolphinDatasourceOption datasourceOption = new DolphinDatasourceOption();
        datasourceOption.setId(501L);
        datasourceOption.setName("ds_a");
        datasourceOption.setType("OCEANBASE");
        when(dolphinSchedulerService.listDatasources(null, null))
                .thenReturn(Collections.singletonList(datasourceOption));
        when(dolphinSchedulerService.listTaskGroups(null))
                .thenReturn(Collections.singletonList(new DolphinTaskGroupOption()));

        WorkflowPublishRepairRequest request = new WorkflowPublishRepairRequest();
        request.setOperator("tester");
        WorkflowPublishRepairResponse response = publishService.repairPublishMetadata(1L, request);

        assertTrue(Boolean.TRUE.equals(response.getRepaired()));
        assertTrue(workflow.getDefinitionJson().contains("\"datasourceType\":\"OCEANBASE\""));
        assertTrue(workflow.getDefinitionJson().contains("\"type\":\"OCEANBASE\""));
        verify(dataWorkflowMapper, times(1)).updateById(any(DataWorkflow.class));
        verify(workflowService, times(1)).normalizeAndPersistMetadata(1L, "tester");
    }

    @Test
    void repairPublishMetadataShouldFailFastWhenCatalogUnavailable() {
        WorkflowPublishService publishService = buildPreviewServiceWithRealDiff();
        DataWorkflow workflow = workflow(1L, null, 101L);
        workflow.setDefinitionJson("{\"taskDefinitionList\":[{\"taskCode\":10001,\"taskGroupName\":\"tg_a\","
                + "\"taskParams\":{\"datasourceName\":\"ds_a\",\"type\":\"MYSQL\"}}]}");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(dolphinSchedulerService.listDatasources(null, null))
                .thenThrow(new RuntimeException("401 Unauthorized"));

        WorkflowPublishRepairRequest request = new WorkflowPublishRepairRequest();
        request.setOperator("tester");
        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> publishService.repairPublishMetadata(1L, request));

        assertTrue(exception.getMessage().contains("无法读取 Dolphin 数据源目录"));
        verify(workflowService, never()).normalizeAndPersistMetadata(1L, "tester");
    }

    @Test
    void repairPublishMetadataShouldFailFastWhenDatasourceCatalogEmpty() {
        WorkflowPublishService publishService = buildPreviewServiceWithRealDiff();
        DataWorkflow workflow = workflow(1L, null, 101L);
        workflow.setDefinitionJson("{\"taskDefinitionList\":[{\"taskCode\":10001,\"taskGroupName\":\"tg_a\","
                + "\"taskParams\":{\"datasourceName\":\"ds_a\",\"type\":\"MYSQL\"}}]}");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(dolphinSchedulerService.listDatasources(null, null))
                .thenReturn(Collections.emptyList());
        when(dolphinSchedulerService.listTaskGroups(null))
                .thenReturn(Collections.singletonList(new DolphinTaskGroupOption()));

        WorkflowPublishRepairRequest request = new WorkflowPublishRepairRequest();
        request.setOperator("tester");
        BusinessException exception = assertThrows(BusinessException.class,
                () -> publishService.repairPublishMetadata(1L, request));

        assertTrue(exception.getMessage().contains("Dolphin 数据源目录为空"));
        verify(workflowService, never()).normalizeAndPersistMetadata(1L, "tester");
    }

    @Test
    void repairPublishMetadataShouldFailWhenBlockingIdsStillMissing() {
        WorkflowPublishService publishService = buildPreviewServiceWithRealDiff();
        DataWorkflow workflow = workflow(1L, null, 101L);
        workflow.setDefinitionJson("{\"taskDefinitionList\":[{\"taskCode\":10001,\"taskGroupName\":\"tg_missing\","
                + "\"taskParams\":{\"datasourceName\":\"ds_missing\",\"type\":\"MYSQL\"}}]}");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        mockPreviewInputs(workflow);

        DolphinDatasourceOption datasourceOption = new DolphinDatasourceOption();
        datasourceOption.setId(501L);
        datasourceOption.setName("ds_other");
        datasourceOption.setType("MYSQL");
        when(dolphinSchedulerService.listDatasources(null, null))
                .thenReturn(Collections.singletonList(datasourceOption));

        DolphinTaskGroupOption groupOption = new DolphinTaskGroupOption();
        groupOption.setId(71);
        groupOption.setName("tg_other");
        when(dolphinSchedulerService.listTaskGroups(null))
                .thenReturn(Collections.singletonList(groupOption));

        WorkflowPublishRepairRequest request = new WorkflowPublishRepairRequest();
        request.setOperator("tester");
        BusinessException exception = assertThrows(BusinessException.class,
                () -> publishService.repairPublishMetadata(1L, request));

        assertTrue(exception.getMessage().contains("元数据修复未完成"));
        assertTrue(exception.getMessage().contains("datasourceId"));
        verify(workflowService, times(1)).normalizeAndPersistMetadata(1L, "tester");
    }

    @Test
    void repairPublishMetadataShouldClearStaleDatasourceIdWhenFirstDeployHasNoNameMatch() {
        WorkflowPublishService publishService = buildPreviewServiceWithRealDiff();
        DataWorkflow workflow = workflow(1L, null, 101L);
        workflow.setDolphinConfigId(2L);
        workflow.setPublishStatus("never");
        workflow.setDefinitionJson("{\"taskDefinitionList\":[{\"taskCode\":10001,"
                + "\"taskParams\":{\"datasourceId\":501,\"datasource\":501,\"datasourceName\":\"ds_missing\",\"type\":\"MYSQL\"}}]}");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);

        WorkflowTaskRelation relation = new WorkflowTaskRelation();
        relation.setWorkflowId(1L);
        relation.setTaskId(10L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(relation));

        DataTask task = new DataTask();
        task.setId(10L);
        task.setTaskName("task_a");
        task.setTaskSql("INSERT INTO dws.t1 SELECT * FROM ods.t1");
        task.setDolphinNodeType("SQL");
        task.setDolphinTaskCode(10001L);
        task.setDatasourceName("ds_missing");
        when(dataTaskMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(task));
        when(tableTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());

        DolphinDatasourceOption differentNameSameId = new DolphinDatasourceOption();
        differentNameSameId.setId(501L);
        differentNameSameId.setName("ds_other");
        differentNameSameId.setType("DORIS");
        when(dolphinSchedulerService.listDatasources(null, null, 2L))
                .thenReturn(Collections.singletonList(differentNameSameId));
        when(dolphinSchedulerService.listTaskGroups(null, 2L))
                .thenReturn(Collections.emptyList());

        WorkflowPublishRepairRequest request = new WorkflowPublishRepairRequest();
        request.setOperator("tester");
        BusinessException exception = assertThrows(BusinessException.class,
                () -> publishService.repairPublishMetadata(1L, request));

        assertFalse(workflow.getDefinitionJson().contains("\"datasourceId\":501"));
        assertFalse(workflow.getDefinitionJson().contains("\"datasource\":501"));
        assertTrue(exception.getMessage().contains("task_a"), exception.getMessage());
        assertTrue(exception.getMessage().contains("ds_missing"), exception.getMessage());
    }

    @Test
    void previewPublishShouldExposeRepairIssueWhenTaskIdsMissing() {
        WorkflowPublishService previewService = buildPreviewServiceWithRealDiff();
        DataWorkflow workflow = workflow(1L, null, 101L);
        workflow.setDefinitionJson("{\"taskDefinitionList\":[{\"taskCode\":10001,\"taskGroupName\":\"tg_a\","
                + "\"taskParams\":{\"datasourceName\":\"ds_a\",\"type\":\"MYSQL\"}}]}");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        mockPreviewInputs(workflow);

        WorkflowPublishPreviewResponse preview = previewService.previewPublish(1L);
        assertTrue(Boolean.TRUE.equals(preview.getCanPublish()));
        assertTrue(preview.getErrors().isEmpty());
        assertTrue(preview.getRepairIssues().stream()
                .anyMatch(item -> "task.datasourceId".equals(item.getField())));
    }

    @Test
    void previewSurfacesConsistencyIssuesInRepairIssuesWithoutBlockingInWarnMode() {
        DataWorkflow workflow = workflow(1L, 5001L, 101L);
        mockPreviewInputs(workflow);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(noiseOnlyDiff());
        WorkflowPublishRepairIssue missing = new WorkflowPublishRepairIssue();
        missing.setCode(TaskLineageConsistencyChecker.CODE_SQL_RELATION_MISSING);
        missing.setRepairable(false);
        missing.setMessage("缺少输入表");
        when(lineageConsistencyChecker.checkWorkflow(any(), eq(true)))
                .thenReturn(new java.util.ArrayList<>(java.util.Collections.singletonList(missing)));
        when(lineageConsistencyChecker.hasBlockingIssue(any())).thenReturn(false);

        WorkflowPublishPreviewResponse preview = service.previewPublish(1L);

        // warn 模式：问题可见，但不夺走既有工作流的发布能力。
        assertTrue(preview.getRepairIssues().stream().anyMatch(issue ->
                TaskLineageConsistencyChecker.CODE_SQL_RELATION_MISSING.equals(issue.getCode())));
        assertTrue(Boolean.TRUE.equals(preview.getCanPublish()));
        assertTrue(preview.getErrors().isEmpty());
    }

    @Test
    void previewSetsCanPublishFalseWhenBlockingModeFindsMissingLineage() {
        DataWorkflow workflow = workflow(1L, 5001L, 101L);
        mockPreviewInputs(workflow);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(noiseOnlyDiff());
        WorkflowPublishRepairIssue missing = new WorkflowPublishRepairIssue();
        missing.setCode(TaskLineageConsistencyChecker.CODE_SQL_RELATION_MISSING);
        missing.setRepairable(false);
        missing.setMessage("缺少输入表");
        when(lineageConsistencyChecker.checkWorkflow(any(), eq(true)))
                .thenReturn(new java.util.ArrayList<>(java.util.Collections.singletonList(missing)));
        when(lineageConsistencyChecker.hasBlockingIssue(any())).thenReturn(true);

        WorkflowPublishPreviewResponse preview = service.previewPublish(1L);

        // 走 errors 才能让两个前端入口既有的 canPublish 门禁生效。
        assertTrue(Boolean.FALSE.equals(preview.getCanPublish()));
        assertTrue(preview.getErrors().stream().anyMatch(issue ->
                TaskLineageConsistencyChecker.CODE_SQL_RELATION_MISSING.equals(issue.getCode())));
    }

    @Test
    void deployRecheckBlocksMissingLineageEvenWhenPreviewWasBypassed() {
        DataWorkflow workflow = workflow(1L, null, 101L);
        mockPreviewInputs(workflow);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(workflow);
        WorkflowPublishRepairIssue missing = new WorkflowPublishRepairIssue();
        missing.setCode(TaskLineageConsistencyChecker.CODE_SQL_RELATION_MISSING);
        missing.setRepairable(false);
        missing.setMessage("缺少输入表");
        when(lineageConsistencyChecker.checkWorkflow(any(), eq(false)))
                .thenReturn(new java.util.ArrayList<>(java.util.Collections.singletonList(missing)));
        when(lineageConsistencyChecker.hasBlockingIssue(any())).thenReturn(true);

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");
        request.setRequireApproval(false);
        request.setOperator("tester");
        request.setConfirmDiff(true);

        assertThrows(BusinessException.class, () -> service.publish(1L, request));
        // 部署前就被拦下，不应触达 Dolphin。
        verify(workflowDeployService, never()).deploy(any());
    }

    @Test
    void deployRecheckSkipsDefinitionDriftBecauseSyncAlreadyRebuiltIt() {
        DataWorkflow workflow = workflow(1L, null, 101L);
        WorkflowVersion version = version(101L, 3);
        mockPreviewInputs(workflow);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(workflow);
        when(workflowVersionMapper.selectById(101L)).thenReturn(version);
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(noiseOnlyDiff());
        WorkflowPublishRepairIssue drift = new WorkflowPublishRepairIssue();
        drift.setCode(TaskLineageConsistencyChecker.CODE_DEFINITION_DRIFT);
        drift.setRepairable(true);
        when(lineageConsistencyChecker.checkWorkflow(any(), eq(true)))
                .thenReturn(new java.util.ArrayList<>(java.util.Collections.singletonList(drift)));
        when(lineageConsistencyChecker.checkWorkflow(any(), eq(false)))
                .thenReturn(new java.util.ArrayList<>());
        when(lineageConsistencyChecker.hasBlockingIssue(any())).thenReturn(false);
        WorkflowDeployService.DeploymentResult result =
                new WorkflowDeployService.DeploymentResult(90003L, 11L, 1, false);
        when(workflowDeployService.deploy(eq(workflow))).thenReturn(result);

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");
        request.setRequireApproval(false);
        request.setOperator("tester");
        request.setConfirmDiff(true);

        WorkflowPublishRecord record = service.publish(1L, request);

        // 定义漂移不会阻断 deploy：syncCurrentVersion 已经按关系表重建了 definitionJson。
        assertEquals("success", record.getStatus());
        // 阻断性复检必须传 includeDefinitionDrift=false。
        verify(lineageConsistencyChecker).checkWorkflow(any(), eq(false));
    }

    @Test
    void previewPublishShouldSetCanPublishFalseWhenBatchSyncPrecheckFails() {
        DataWorkflow workflow = workflow(1L, null, 101L);
        mockPreviewInputs(workflow);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(noiseOnlyDiff());

        com.onedata.portal.dto.workflow.runtime.RuntimeSyncIssue batchSyncIssue =
                com.onedata.portal.dto.workflow.runtime.RuntimeSyncIssue.error(
                        WorkflowDeployService.CODE_BATCH_SYNC_PRECHECK_FAILED,
                        "批同步任务[sync_orders] 的目标表[ods.ods_orders] 在数据源[doris_dw]中物理不存在");
        when(workflowDeployService.precheckBatchSync(eq(workflow), any()))
                .thenReturn(Collections.singletonList(batchSyncIssue));

        WorkflowPublishPreviewResponse preview = service.previewPublish(1L);

        assertFalse(Boolean.TRUE.equals(preview.getCanPublish()));
        assertTrue(preview.getErrors().stream()
                .anyMatch(e -> WorkflowDeployService.CODE_BATCH_SYNC_PRECHECK_FAILED.equals(e.getCode())
                        && e.getMessage().contains("ods.ods_orders")));
    }

    @ParameterizedTest
    @CsvSource({
        "PUBLISH_BATCH_SYNC_PRECHECK_FAILED, 批同步任务缺少全局参数 biz_date, true",
        "PUBLISH_BATCH_SYNC_PRECHECK_ERROR, 物理表校验失败：数据源不可用, false"
    })
    void publishDeployShouldBlockBeforeDeployWhenBatchSyncPrecheckFailsEvenIfPreviewBypassed(
            String code, String message, boolean correctable) {
        DataWorkflow workflow = workflow(1L, null, 101L);
        mockPreviewInputs(workflow);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(workflow);

        com.onedata.portal.dto.workflow.runtime.RuntimeSyncIssue batchSyncIssue =
                com.onedata.portal.dto.workflow.runtime.RuntimeSyncIssue.error(
                        code, message);
        when(workflowDeployService.precheckBatchSync(eq(workflow), any()))
                .thenReturn(Collections.singletonList(batchSyncIssue));

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");
        request.setRequireApproval(false);
        request.setOperator("tester");
        request.setConfirmDiff(true);

        Class<? extends RuntimeException> expected = correctable ? BusinessException.class : IllegalStateException.class;
        RuntimeException ex = assertThrows(expected, () -> service.publish(1L, request));
        assertTrue(ex.getMessage().contains(message));
        verify(publishRecordMapper, never()).insert(any());
        verify(workflowDeployService, never()).deploy(any());
    }

    @Test
    void publishDeployShouldProbeEachPhysicalTableAtMostOnceAcrossPrecheckAndDeploy() {
        BatchSyncConfigService batchSyncConfigService = org.mockito.Mockito.mock(BatchSyncConfigService.class);
        DorisConnectionService dorisConnectionService = org.mockito.Mockito.mock(DorisConnectionService.class);
        com.fasterxml.jackson.databind.ObjectMapper realMapper = new com.fasterxml.jackson.databind.ObjectMapper();

        WorkflowDeployService realDeployService = new WorkflowDeployService(
                workflowTaskRelationMapper,
                dataTaskMapper,
                tableTaskRelationMapper,
                dolphinSchedulerService,
                dataWorkflowMapper,
                realMapper,
                batchSyncConfigService,
                new SeaTunnelConfigRenderer(),
                dorisConnectionService);

        WorkflowPublishService publishWithRealDeploy = new WorkflowPublishService(
                publishRecordMapper,
                workflowVersionMapper,
                dataWorkflowMapper,
                dataTaskMapper,
                workflowTaskRelationMapper,
                tableTaskRelationMapper,
                runtimeDefinitionService,
                runtimeDiffService,
                realDeployService,
                dolphinSchedulerService,
                workflowService,
                workflowDefinitionAssembler,
                workflowVersionService,
                lineageConsistencyChecker,
                runtimeBindingLock,
                realMapper);

        com.onedata.portal.entity.DolphinConfig targetConfig = new com.onedata.portal.entity.DolphinConfig();
        targetConfig.setId(2L);
        targetConfig.setConfigName("prod-dolphin");
        targetConfig.setWorkerGroup("wg-prod");
        targetConfig.setSeatunnelEnvironmentCode(888001L);
        when(dolphinSchedulerService.getConfig(2L)).thenReturn(targetConfig);
        when(dolphinSchedulerService.getProjectCode(2L, true)).thenReturn(11L);

        DataWorkflow workflow = workflow(1L, null, 101L);
        workflow.setDolphinConfigId(2L);
        workflow.setGlobalParams("[{\"prop\":\"biz_date\",\"direct\":\"IN\",\"type\":\"VARCHAR\",\"value\":\"$[yyyy-MM-dd-1]\"}]");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(workflow);
        when(workflowVersionMapper.selectById(101L)).thenReturn(version(101L, 1));
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(noiseOnlyDiff());

        WorkflowTaskRelation rel = new WorkflowTaskRelation();
        rel.setWorkflowId(1L);
        rel.setTaskId(10L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(rel));

        DataTask syncTask = new DataTask();
        syncTask.setId(10L);
        syncTask.setTaskName("sync_once");
        syncTask.setTaskDesc("desc");
        syncTask.setEngine("dolphin");
        syncTask.setDolphinNodeType("SEATUNNEL");
        syncTask.setSyncConfigJson("{\"canonical\":true}");
        syncTask.setDolphinTaskCode(10001L);
        syncTask.setDolphinTaskVersion(1);
        syncTask.setDolphinFlag("YES");
        syncTask.setPriority(5);
        syncTask.setRetryTimes(1);
        syncTask.setRetryInterval(1);
        syncTask.setTimeoutSeconds(120);
        when(dataTaskMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(syncTask));
        when(tableTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());

        com.onedata.portal.entity.DorisCluster mysql = new com.onedata.portal.entity.DorisCluster();
        mysql.setId(10L);
        mysql.setClusterName("mysql_order");
        mysql.setSourceType("MYSQL");
        mysql.setFeHost("10.0.1.10");
        mysql.setFePort(3306);
        mysql.setUsername("meta_u");
        mysql.setConnectionOptions(Collections.singletonMap("syncUsername", "mysql_sync"));

        com.onedata.portal.entity.DorisCluster doris = new com.onedata.portal.entity.DorisCluster();
        doris.setId(20L);
        doris.setClusterName("doris_dw");
        doris.setSourceType("DORIS");
        doris.setFeHost("10.0.2.20");
        doris.setFePort(9030);
        doris.setUsername("meta_d");
        doris.setConnectionOptions(Collections.singletonMap("syncUsername", "doris_sync"));

        com.onedata.portal.entity.DataTable src = new com.onedata.portal.entity.DataTable();
        src.setId(101L);
        src.setClusterId(10L);
        src.setDbName("shop");
        src.setTableName("orders");

        com.onedata.portal.entity.DataTable tgt = new com.onedata.portal.entity.DataTable();
        tgt.setId(202L);
        tgt.setClusterId(20L);
        tgt.setDbName("ods");
        tgt.setTableName("ods_orders");
        tgt.setTableModel("UNIQUE");

        List<com.onedata.portal.dto.task.BatchSyncConfig.ColumnMapping> cols = Collections.singletonList(
                new com.onedata.portal.dto.task.BatchSyncConfig.ColumnMapping("id", "id"));
        BatchSyncConfigService.CanonicalConfig canonical = new BatchSyncConfigService.CanonicalConfig();
        BatchSyncConfigService.CanonicalSource cs = new BatchSyncConfigService.CanonicalSource();
        cs.setTableId(101L);
        canonical.setSource(cs);
        BatchSyncConfigService.CanonicalTarget ct = new BatchSyncConfigService.CanonicalTarget();
        ct.setTableId(202L);
        ct.setWriteMode("append");
        canonical.setTarget(ct);
        canonical.setColumns(cols);

        when(batchSyncConfigService.resolveAndValidateStored(syncTask.getSyncConfigJson())).thenReturn(
                new BatchSyncConfigService.ResolvedBatchSyncConfig(
                        canonical, "{}", new com.onedata.portal.dto.task.BatchSyncConfig(),
                        mysql, doris, src, tgt, cols));
        when(dorisConnectionService.tableExistsAsSystem(10L, "shop", "orders")).thenReturn(true);
        when(dorisConnectionService.tableExistsAsSystem(20L, "ods", "ods_orders")).thenReturn(true);
        when(dorisConnectionService.queryDorisTimeZoneAsSystem(20L)).thenReturn("Etc/UTC");

        when(dolphinSchedulerService.buildTaskDefinitionAtTarget(
                any(), any(Long.class), any(Integer.class), any(), any(), any(),
                any(), any(Integer.class), any(Integer.class), any(Integer.class),
                any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(Collections.singletonMap("ok", true));
        when(dolphinSchedulerService.buildRelation(any(Long.class), any(Integer.class), any(Long.class), any(Integer.class)))
                .thenReturn(new DolphinSchedulerService.TaskRelationPayload());
        when(dolphinSchedulerService.buildLocation(any(Long.class), any(Integer.class), any(Integer.class)))
                .thenReturn(new DolphinSchedulerService.TaskLocationPayload());
        when(dolphinSchedulerService.syncWorkflow(
                eq(2L), any(Long.class), any(), any(), any(), any(), any(), any()))
                .thenReturn(90123L);

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");
        request.setRequireApproval(false);
        request.setOperator("tester");
        request.setConfirmDiff(true);

        WorkflowPublishRecord record = publishWithRealDeploy.publish(1L, request);

        assertEquals("success", record.getStatus());
        verify(dorisConnectionService, times(1)).tableExistsAsSystem(10L, "shop", "orders");
        verify(dorisConnectionService, times(1)).tableExistsAsSystem(20L, "ods", "ods_orders");
        verify(dorisConnectionService, times(1)).queryDorisTimeZoneAsSystem(20L);
    }

    private WorkflowPublishService buildPreviewServiceWithRealDiff() {
        return new WorkflowPublishService(
                publishRecordMapper,
                workflowVersionMapper,
                dataWorkflowMapper,
                dataTaskMapper,
                workflowTaskRelationMapper,
                tableTaskRelationMapper,
                runtimeDefinitionService,
                new WorkflowRuntimeDiffService(new com.fasterxml.jackson.databind.ObjectMapper()),
                workflowDeployService,
                dolphinSchedulerService,
                workflowService,
                workflowDefinitionAssembler,
                workflowVersionService,
                lineageConsistencyChecker,
                runtimeBindingLock,
                new com.fasterxml.jackson.databind.ObjectMapper());
    }

    @Test
    void publishDeployShouldPersistActualBatchSyncPayloadIntoNewDraftVersionInPlace() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper realMapper = new com.fasterxml.jackson.databind.ObjectMapper();
        WorkflowDefinitionAssembler realAssembler = new WorkflowDefinitionAssembler(
                realMapper, dolphinSchedulerService, dataTaskMapper, tableTaskRelationMapper, null);
        WorkflowPublishService realSnapshotPublishService = new WorkflowPublishService(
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
                workflowService,
                realAssembler,
                workflowVersionService,
                lineageConsistencyChecker,
                runtimeBindingLock,
                realMapper);

        DataWorkflow workflow = workflow(1L, null, 101L);
        String draftSnapshot = seatunnelDraftSnapshot(10001L, "{\"source\":{\"tableId\":101},\"target\":{\"tableId\":202,\"writeMode\":\"append\"}}");
        workflow.setDefinitionJson(draftSnapshot);
        WorkflowVersion v1 = version(101L, 1);
        v1.setStructureSnapshot(draftSnapshot);
        mockSeatunnelPreviewInputs(workflow, 10001L);

        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(workflow);
        when(workflowVersionMapper.selectById(101L)).thenReturn(v1);
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(noiseOnlyDiff());
        when(publishRecordMapper.selectCount(any())).thenReturn(0L);

        WorkflowDeployService.DeployedBatchSyncPayload deployedPayload =
                deployedBatchSyncPayload(10001L, 9001L, "env { parallelism = 1 }");
        WorkflowDeployService.DeploymentResult deployResult = WorkflowDeployService.DeploymentResult.builder()
                .workflowCode(90010L)
                .projectCode(11L)
                .taskCount(1)
                .existingWorkflow(false)
                .batchSyncPayloadsByTaskCode(Collections.singletonMap(10001L, deployedPayload))
                .build();
        when(workflowDeployService.deploy(eq(workflow))).thenReturn(deployResult);
        when(workflowVersionService.replaceSnapshot(eq(101L), any())).thenAnswer(inv -> {
            v1.setStructureSnapshot(inv.getArgument(1));
            return v1;
        });

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");
        request.setRequireApproval(false);
        request.setOperator("tester");
        request.setConfirmDiff(true);

        WorkflowPublishRecord record = realSnapshotPublishService.publish(1L, request);

        assertEquals("success", record.getStatus());
        assertEquals(101L, record.getVersionId());
        assertEquals(101L, workflow.getLastPublishedVersionId());
        verify(workflowVersionService).replaceSnapshot(eq(101L), any());
        verify(workflowVersionService, never()).createVersion(any(), any(), any(), any(), any());
        assertTrue(v1.getStructureSnapshot().contains("\"environmentCode\":9001"));
        assertTrue(v1.getStructureSnapshot().contains("env { parallelism = 1 }"));
    }

    @Test
    void publishDeployShouldCreateNewVersionAndIsolateBaselinesWhenDeployedPayloadChangesOnSameDraft() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper realMapper = new com.fasterxml.jackson.databind.ObjectMapper();
        WorkflowDefinitionAssembler realAssembler = new WorkflowDefinitionAssembler(
                realMapper, dolphinSchedulerService, dataTaskMapper, tableTaskRelationMapper, null);
        WorkflowPublishService realSnapshotPublishService = new WorkflowPublishService(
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
                workflowService,
                realAssembler,
                workflowVersionService,
                lineageConsistencyChecker,
                runtimeBindingLock,
                realMapper);

        DataWorkflow workflow = workflow(1L, 90010L, 101L);
        workflow.setLastPublishedVersionId(101L);
        workflow.setPublishStatus("published");
        String draftSnapshot = seatunnelDraftSnapshot(10001L, "{\"source\":{\"tableId\":101},\"target\":{\"tableId\":202,\"writeMode\":\"append\"}}");
        String v1PublishedSnapshot = realAssembler.applyDeployedBatchSyncPayloads(
                draftSnapshot,
                Collections.singletonMap(10001L, deployedBatchSyncPayload(10001L, 9001L, "env { parallelism = 1 }")));
        WorkflowVersion v1 = version(101L, 1);
        v1.setStructureSnapshot(v1PublishedSnapshot);
        mockSeatunnelPreviewInputs(workflow, 10001L);

        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(workflow);
        when(workflowVersionMapper.selectById(101L)).thenReturn(v1);
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExport(11L, 90010L))
                .thenReturn(new RuntimeWorkflowDefinition());
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(noiseOnlyDiff());

        WorkflowDeployService.DeployedBatchSyncPayload secondPayload =
                deployedBatchSyncPayload(10001L, 9002L, "env { parallelism = 4 }");
        WorkflowDeployService.DeploymentResult deployResult = WorkflowDeployService.DeploymentResult.builder()
                .workflowCode(90010L)
                .projectCode(11L)
                .taskCount(1)
                .existingWorkflow(true)
                .batchSyncPayloadsByTaskCode(Collections.singletonMap(10001L, secondPayload))
                .build();
        when(workflowDeployService.deploy(eq(workflow))).thenReturn(deployResult);

        WorkflowVersion v2 = version(102L, 2);
        when(workflowVersionService.createVersion(eq(1L), any(), any(), eq("publish_deploy"), eq("tester")))
                .thenAnswer(inv -> {
                    v2.setStructureSnapshot(inv.getArgument(1));
                    return v2;
                });

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");
        request.setRequireApproval(false);
        request.setOperator("tester");
        request.setConfirmDiff(true);

        WorkflowPublishRecord record = realSnapshotPublishService.publish(1L, request);

        assertEquals("success", record.getStatus());
        assertEquals(102L, record.getVersionId());
        assertEquals(102L, workflow.getLastPublishedVersionId());
        assertEquals(102L, workflow.getCurrentVersionId());
        verify(workflowVersionService, never()).replaceSnapshot(any(), any());
        verify(workflowVersionService).createVersion(eq(1L), any(), any(), eq("publish_deploy"), eq("tester"));
        assertTrue(v1.getStructureSnapshot().contains("\"environmentCode\":9001"), "历史发布版本基线必须保持不变");
        assertTrue(v2.getStructureSnapshot().contains("\"environmentCode\":9002"), "新发布版本应记录新下发载荷");
        assertTrue(v2.getStructureSnapshot().contains("env { parallelism = 4 }"));
    }

    @Test
    void publishDeployFailureShouldPreserveLastSuccessfulBaseline() {
        DataWorkflow workflow = workflow(1L, 90010L, 102L);
        workflow.setLastPublishedVersionId(101L);
        workflow.setPublishStatus("published");
        WorkflowVersion v2 = version(102L, 2);
        v2.setStructureSnapshot("{}");
        mockPreviewInputs(workflow);

        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(workflow);
        when(workflowVersionMapper.selectById(102L)).thenReturn(v2);
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExport(11L, 90010L))
                .thenReturn(new RuntimeWorkflowDefinition());
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(noiseOnlyDiff());
        when(workflowDeployService.deploy(eq(workflow)))
                .thenThrow(new IllegalStateException("Dolphin unavailable"));

        WorkflowPublishRequest request = new WorkflowPublishRequest();
        request.setOperation("deploy");
        request.setRequireApproval(false);
        request.setOperator("tester");
        request.setConfirmDiff(true);

        assertThrows(IllegalStateException.class, () -> service.publish(1L, request));
        assertEquals(101L, workflow.getLastPublishedVersionId(), "发布失败时必须保留上次成功发布基线");
        verify(workflowVersionService, never()).replaceSnapshot(any(), any());
        verify(workflowVersionService, never()).createVersion(any(), any(), any(), any(), any());
    }

    @Test
    void approveHistoricalVersionShouldNeverOverwriteHistoricalSnapshotWithNewDeployedPayload() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper realMapper = new com.fasterxml.jackson.databind.ObjectMapper();
        WorkflowDefinitionAssembler realAssembler = new WorkflowDefinitionAssembler(
                realMapper, dolphinSchedulerService, dataTaskMapper, tableTaskRelationMapper, null);
        WorkflowPublishService realSnapshotPublishService = new WorkflowPublishService(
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
                workflowService,
                realAssembler,
                workflowVersionService,
                lineageConsistencyChecker,
                runtimeBindingLock,
                realMapper);

        WorkflowPublishRecord pending = new WorkflowPublishRecord();
        pending.setId(99L);
        pending.setWorkflowId(1L);
        pending.setVersionId(101L);
        pending.setOperation("deploy");
        pending.setStatus("pending_approval");
        when(publishRecordMapper.selectById(99L)).thenReturn(pending);

        // 当前版本与审批版本一致（101L），但 101L 已有历史发布基线，再次部署载荷变化时新建 v2 保留历史快照
        DataWorkflow workflow = workflow(1L, 90010L, 101L);
        workflow.setLastPublishedVersionId(101L);
        String historicalSnapshot = seatunnelDraftSnapshot(10001L, "{\"source\":{\"tableId\":101},\"target\":{\"tableId\":202,\"writeMode\":\"append\"}}");
        WorkflowVersion historicalVersion = version(101L, 1);
        historicalVersion.setStructureSnapshot(historicalSnapshot);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowVersionMapper.selectById(101L)).thenReturn(historicalVersion);

        WorkflowDeployService.DeployedBatchSyncPayload deployedPayload =
                deployedBatchSyncPayload(10001L, 9009L, "env { parallelism = 8 }");
        WorkflowDeployService.DeploymentResult deployResult = WorkflowDeployService.DeploymentResult.builder()
                .workflowCode(90010L)
                .projectCode(11L)
                .taskCount(1)
                .existingWorkflow(true)
                .batchSyncPayloadsByTaskCode(Collections.singletonMap(10001L, deployedPayload))
                .build();
        when(workflowDeployService.deploy(eq(workflow))).thenReturn(deployResult);

        WorkflowVersion v3 = version(103L, 3);
        when(workflowVersionService.createVersion(eq(1L), any(), any(), eq("publish_deploy"), eq("reviewer")))
                .thenAnswer(inv -> {
                    v3.setStructureSnapshot(inv.getArgument(1));
                    return v3;
                });

        WorkflowApprovalRequest approval = new WorkflowApprovalRequest();
        approval.setApproved(true);
        approval.setApprover("reviewer");

        WorkflowPublishRecord approved = realSnapshotPublishService.approve(1L, 99L, approval);

        assertEquals("success", approved.getStatus());
        assertEquals(103L, approved.getVersionId());
        assertEquals(103L, workflow.getLastPublishedVersionId());
        verify(workflowVersionService, never()).replaceSnapshot(eq(101L), any());
        assertEquals(historicalSnapshot, historicalVersion.getStructureSnapshot(), "历史版本快照不得被覆写");
        assertTrue(v3.getStructureSnapshot().contains("\"environmentCode\":9009"));
    }

    @Test
    void approveShouldRejectWhenCurrentVersionChangedSinceApprovalRequest() throws Exception {
        WorkflowPublishRecord pending = new WorkflowPublishRecord();
        pending.setId(99L);
        pending.setWorkflowId(1L);
        pending.setVersionId(101L);
        pending.setOperation("deploy");
        pending.setStatus("pending_approval");
        when(publishRecordMapper.selectById(99L)).thenReturn(pending);

        DataWorkflow workflow = workflow(1L, 90010L, 102L);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowVersionMapper.selectById(101L)).thenReturn(version(101L, 1));

        WorkflowApprovalRequest approval = new WorkflowApprovalRequest();
        approval.setApproved(true);
        approval.setApprover("reviewer");

        assertThrows(WorkflowPublishService.StaleApprovalException.class, () -> service.approve(1L, 99L, approval));
        verify(workflowDeployService, never()).deploy(any());
        assertEquals("rejected", pending.getStatus(), "版本已漂移时应将待审批记录标记为 rejected 避免阻塞界面发布");
        verify(publishRecordMapper).updateById(pending);
        org.springframework.transaction.annotation.Transactional tx = WorkflowPublishService.class
                .getMethod("approve", Long.class, Long.class, WorkflowApprovalRequest.class)
                .getAnnotation(org.springframework.transaction.annotation.Transactional.class);
        assertNotNull(tx);
        assertTrue(Arrays.asList(tx.noRollbackFor()).contains(WorkflowPublishService.StaleApprovalException.class),
                "approve 必须配置 noRollbackFor = StaleApprovalException，确保 rejected 状态提交落库");
    }

    @Test
    void approveShouldRejectAndMarkRecordRejectedWhenDraftContentChangedWithoutVersionBump() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper realMapper = new com.fasterxml.jackson.databind.ObjectMapper();
        when(objectMapper.readTree(org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(inv -> realMapper.readTree((String) inv.getArgument(0)));
        when(objectMapper.createObjectNode()).thenAnswer(inv -> realMapper.createObjectNode());
        when(objectMapper.writeValueAsString(any()))
                .thenAnswer(inv -> realMapper.writeValueAsString(inv.getArgument(0)));

        WorkflowPublishRecord pending = new WorkflowPublishRecord();
        pending.setId(99L);
        pending.setWorkflowId(1L);
        pending.setVersionId(102L);
        pending.setOperation("deploy");
        pending.setStatus("pending_approval");
        when(publishRecordMapper.selectById(99L)).thenReturn(pending);

        DataWorkflow workflow = workflow(1L, 90010L, 102L);
        workflow.setLastPublishedVersionId(101L);
        // 单任务保存改写了 definitionJson，但 currentVersionId 仍停留在 102L
        workflow.setDefinitionJson(
                seatunnelDraftSnapshot(10001L, "{\"source\":{\"tableId\":101,\"where\":\"status = 2\"},\"target\":{\"tableId\":202,\"writeMode\":\"append\"}}"));
        WorkflowVersion v2 = version(102L, 2);
        v2.setStructureSnapshot(
                seatunnelDraftSnapshot(10001L, "{\"source\":{\"tableId\":101,\"where\":\"status = 1\"},\"target\":{\"tableId\":202,\"writeMode\":\"append\"}}"));

        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowVersionMapper.selectById(102L)).thenReturn(v2);

        WorkflowApprovalRequest approval = new WorkflowApprovalRequest();
        approval.setApproved(true);
        approval.setApprover("reviewer");

        assertThrows(WorkflowPublishService.StaleApprovalException.class, () -> service.approve(1L, 99L, approval));
        verify(workflowDeployService, never()).deploy(any());
        assertEquals("rejected", pending.getStatus(), "内容哈希不匹配时应将待审批记录标记为 rejected");
        assertTrue(pending.getLog() != null && pending.getLog().contains("变更"), "应记录驳回原因");
        verify(publishRecordMapper).updateById(pending);
    }

    @Test
    void publishOnlineShouldAcceptLegacyWorkflowWithoutLastPublishedVersionIdAndNeverMutateLastPublishedVersionId() {
        DataWorkflow workflow = workflow(1L, 90001L, 101L);
        workflow.setLastPublishedVersionId(null);
        workflow.setStatus("offline");
        WorkflowVersion currentVersion = version(101L, 1);

        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowVersionMapper.selectById(101L)).thenReturn(currentVersion);

        // 1) 遗留关联导入无 lastPublishedVersionId 时，传入 currentVersionId 应放行且不写入 lastPublishedVersionId
        WorkflowPublishRequest withCurrent = new WorkflowPublishRequest();
        withCurrent.setOperation("online");
        withCurrent.setVersionId(101L);
        withCurrent.setOperator("tester");
        WorkflowPublishRecord rec1 = service.publish(1L, withCurrent);
        assertEquals("success", rec1.getStatus());
        assertEquals(101L, rec1.getVersionId());
        assertNull(workflow.getLastPublishedVersionId(), "online 不得改写 lastPublishedVersionId");

        // 2) 省略 versionId 上线时同样不得将草稿标记为 lastPublishedVersionId
        WorkflowPublishRequest withoutVersion = new WorkflowPublishRequest();
        withoutVersion.setOperation("online");
        withoutVersion.setOperator("tester");
        WorkflowPublishRecord rec2 = service.publish(1L, withoutVersion);
        assertEquals("success", rec2.getStatus());
        assertNull(workflow.getLastPublishedVersionId(), "online 省略 versionId 时不得改写 lastPublishedVersionId");

        // 3) 传入其他 versionId 仍应拒绝
        WorkflowPublishRequest mismatch = new WorkflowPublishRequest();
        mismatch.setOperation("online");
        mismatch.setVersionId(99L);
        mismatch.setOperator("tester");
        assertThrows(IllegalArgumentException.class, () -> service.publish(1L, mismatch));
    }

    @Test
    void firstPublishShouldPersistPostDeployCodesIntoPublishedSnapshot() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper realMapper = new com.fasterxml.jackson.databind.ObjectMapper();
        WorkflowDefinitionAssembler realAssembler = new WorkflowDefinitionAssembler(
                realMapper, dolphinSchedulerService, dataTaskMapper, tableTaskRelationMapper, null);
        WorkflowPublishService realSnapshotPublishService = new WorkflowPublishService(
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
                workflowService,
                realAssembler,
                workflowVersionService,
                lineageConsistencyChecker,
                runtimeBindingLock,
                realMapper);

        DataWorkflow workflow = workflow(1L, null, 101L);
        workflow.setProjectCode(null);
        workflow.setPublishStatus("never");
        WorkflowVersion v1 = version(101L, 1);
        v1.setStructureSnapshot("{\"schemaVersion\":3,\"processDefinition\":{\"code\":null,\"workflowCode\":null,\"projectCode\":null,\"name\":\"wf_test\",\"publishStatus\":\"never\"},"
                + "\"taskDefinitionList\":[{\"code\":10001,\"taskCode\":10001,\"name\":\"sync_orders\",\"taskName\":\"sync_orders\",\"taskType\":\"SEATUNNEL\",\"nodeType\":\"SEATUNNEL\","
                + "\"taskParams\":{},\"inputTableIds\":[101],\"outputTableIds\":[202],"
                + "\"xPlatformTaskMeta\":{\"taskId\":10,\"dolphinTaskCode\":10001,\"syncConfig\":{\"source\":{\"tableId\":101},\"target\":{\"tableId\":202,\"writeMode\":\"append\"}}}}],"
                + "\"processTaskRelationList\":[{\"preTaskCode\":0,\"postTaskCode\":10001}],\"schedule\":{},"
                + "\"xPlatformWorkflowMeta\":{\"workflowId\":1,\"workflowCode\":null,\"projectCode\":null,\"workflowName\":\"wf_test\",\"publishStatus\":\"never\"}}");

        mockSeatunnelPreviewInputs(workflow, 10001L);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowService.syncCurrentVersion(1L, "tester", "publish_auto_save")).thenReturn(workflow);
        when(workflowVersionMapper.selectById(101L)).thenReturn(v1);
        when(runtimeDiffService.buildDiff(any(), any())).thenReturn(noiseOnlyDiff());
        when(workflowDeployService.deploy(eq(workflow))).thenReturn(
                WorkflowDeployService.DeploymentResult.builder()
                        .workflowCode(90010L)
                        .projectCode(11L)
                        .taskCount(1)
                        .existingWorkflow(false)
                        .batchSyncPayloadsByTaskCode(Collections.singletonMap(
                                10001L, deployedBatchSyncPayload(10001L, 9001L, "env { parallelism = 1 }")))
                        .build());
        when(workflowVersionService.replaceSnapshot(eq(101L), any())).thenAnswer(inv -> {
            v1.setStructureSnapshot(inv.getArgument(1));
            return v1;
        });

        WorkflowPublishRequest req = new WorkflowPublishRequest();
        req.setOperation("deploy");
        req.setOperator("tester");
        req.setConfirmDiff(true);
        realSnapshotPublishService.publish(1L, req);

        com.fasterxml.jackson.databind.JsonNode snap = realMapper.readTree(v1.getStructureSnapshot());
        assertEquals(90010L, snap.path("processDefinition").path("workflowCode").asLong());
        assertEquals(90010L, snap.path("processDefinition").path("code").asLong());
        assertEquals(11L, snap.path("processDefinition").path("projectCode").asLong());
        assertEquals(90010L, snap.path("xPlatformWorkflowMeta").path("workflowCode").asLong());
        assertEquals(11L, snap.path("xPlatformWorkflowMeta").path("projectCode").asLong());
    }

    @Test
    void previewPublishShouldNotLeakRawScriptWhenSeatunnelChangedToShellInDolphin() throws Exception {
        WorkflowPublishService previewService = buildPreviewServiceWithRealDiff();

        DataWorkflow workflow = workflow(1L, 90010L, 101L);
        workflow.setLastPublishedVersionId(101L);
        workflow.setPublishStatus("published");
        mockSeatunnelPreviewInputs(workflow, 10001L);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(workflow);
        when(workflowDeployService.previewBatchSyncPayloads(eq(workflow), any()))
                .thenReturn(Collections.singletonMap(
                        10001L, deployedBatchSyncPayload(10001L, 9001L, "env { parallelism = 1 }")));

        String leakedShellScript = "env { password = \"PreviewShellSecret77\" }";
        RuntimeWorkflowDefinition runtimeDef = new RuntimeWorkflowDefinition();
        runtimeDef.setProjectCode(11L);
        runtimeDef.setWorkflowCode(90010L);
        runtimeDef.setWorkflowName("wf_test");
        RuntimeTaskDefinition shellTask = new RuntimeTaskDefinition();
        shellTask.setTaskCode(10001L);
        shellTask.setTaskName("sync_orders");
        shellTask.setNodeType("SHELL");
        shellTask.setSql(leakedShellScript);
        shellTask.setTaskParams(Collections.singletonMap("rawScript", leakedShellScript));
        runtimeDef.setTasks(Collections.singletonList(shellTask));
        runtimeDef.setExplicitEdges(Collections.singletonList(new RuntimeTaskEdge(0L, 10001L)));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExport(11L, 90010L)).thenReturn(runtimeDef);

        WorkflowPublishPreviewResponse preview = previewService.previewPublish(1L);

        String serialized = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(preview);
        assertFalse(serialized.contains("PreviewShellSecret77"), "发布预检差异不得泄露被换型节点的脚本明文: " + serialized);
        assertTrue(serialized.contains("task.nodeType"), "发布预检差异应显示节点类型变更");
        assertTrue(serialized.contains("sha256:"), "发布预检差异应仅显示脚本摘要哈希");
    }

    private String seatunnelDraftSnapshot(Long taskCode, String canonicalSyncJson) {
        return "{\"schemaVersion\":3,\"processDefinition\":{\"name\":\"wf_test\"},"
                + "\"taskDefinitionList\":[{\"code\":" + taskCode + ",\"taskCode\":" + taskCode
                + ",\"name\":\"sync_orders\",\"taskName\":\"sync_orders\",\"taskType\":\"SEATUNNEL\",\"nodeType\":\"SEATUNNEL\","
                + "\"taskParams\":{},\"inputTableIds\":[101],\"outputTableIds\":[202],"
                + "\"xPlatformTaskMeta\":{\"taskId\":10,\"dolphinTaskCode\":" + taskCode
                + ",\"syncConfig\":" + canonicalSyncJson + "}}],"
                + "\"processTaskRelationList\":[{\"preTaskCode\":0,\"postTaskCode\":" + taskCode + "}],\"schedule\":{}}";
    }

    private WorkflowDeployService.DeployedBatchSyncPayload deployedBatchSyncPayload(
            Long taskCode, Long envCode, String rawScript) {
        java.util.Map<String, Object> params = new java.util.LinkedHashMap<>();
        params.put("localParams", Collections.emptyList());
        params.put("resourceList", Collections.emptyList());
        params.put("startupScript", "seatunnel.sh");
        params.put("useCustom", true);
        params.put("rawScript", rawScript);
        params.put("deployMode", "local");
        params.put("others", "");
        return WorkflowDeployService.DeployedBatchSyncPayload.builder()
                .taskCode(taskCode)
                .environmentCode(envCode)
                .taskParams(params)
                .rawScript(rawScript)
                .canonicalSyncConfigJson("{\"source\":{\"tableId\":101},\"target\":{\"tableId\":202,\"writeMode\":\"append\"}}")
                .build();
    }

    private void mockSeatunnelPreviewInputs(DataWorkflow workflow, Long taskCode) {
        WorkflowTaskRelation relation = new WorkflowTaskRelation();
        relation.setWorkflowId(workflow.getId());
        relation.setTaskId(10L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(relation));

        DataTask task = new DataTask();
        task.setId(10L);
        task.setTaskName("sync_orders");
        task.setDolphinNodeType("SEATUNNEL");
        task.setSyncConfigJson("{\"source\":{\"tableId\":101},\"target\":{\"tableId\":202,\"writeMode\":\"append\"}}");
        task.setTaskDesc("desc");
        task.setDolphinTaskCode(taskCode);
        task.setDolphinTaskVersion(1);
        task.setDolphinFlag("YES");
        when(dataTaskMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(task));
        when(tableTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
    }

    private void mockPreviewInputs(DataWorkflow workflow) {
        WorkflowTaskRelation relation = new WorkflowTaskRelation();
        relation.setWorkflowId(workflow.getId());
        relation.setTaskId(10L);
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(relation));

        DataTask task = new DataTask();
        task.setId(10L);
        task.setTaskName("task_a");
        task.setTaskSql("INSERT INTO dws.t1 SELECT * FROM ods.t1");
        task.setDolphinNodeType("SQL");
        task.setTaskDesc("desc");
        task.setDolphinTaskCode(10001L);
        when(dataTaskMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(task));

        when(tableTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
    }

    private DataWorkflow workflow(Long id, Long workflowCode, Long currentVersionId) {
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(id);
        workflow.setWorkflowName("wf_test");
        workflow.setProjectCode(11L);
        workflow.setWorkflowCode(workflowCode);
        workflow.setCurrentVersionId(currentVersionId);
        workflow.setStatus("draft");
        return workflow;
    }

    private WorkflowVersion version(Long id, Integer versionNo) {
        WorkflowVersion version = new WorkflowVersion();
        version.setId(id);
        version.setVersionNo(versionNo);
        return version;
    }

    private com.onedata.portal.dto.workflow.runtime.RuntimeDiffSummary changedDiff() {
        com.onedata.portal.dto.workflow.runtime.RuntimeDiffSummary diff =
                new com.onedata.portal.dto.workflow.runtime.RuntimeDiffSummary();
        diff.setChanged(true);
        com.onedata.portal.dto.workflow.runtime.RuntimeTaskChange taskChange =
                new com.onedata.portal.dto.workflow.runtime.RuntimeTaskChange();
        taskChange.setTaskCode(10001L);
        taskChange.setTaskName("task_a");
        diff.setTaskAdded(Collections.singletonList(taskChange));
        return diff;
    }

    private RuntimeDiffSummary noiseOnlyDiff() {
        RuntimeDiffSummary diff = new RuntimeDiffSummary();
        diff.setChanged(true);
        RuntimeTaskChange modified = new RuntimeTaskChange();
        modified.setTaskCode(10001L);
        modified.setTaskName("task_a");
        modified.setFieldChanges(Arrays.asList(
                fieldChange("task.inputTableIds", "[]", "[1]"),
                fieldChange("task.outputTableIds", "[]", "[2]"),
                fieldChange("task.taskVersion", "1", "2")));
        diff.setTaskModified(Collections.singletonList(modified));
        diff.setScheduleChanges(Arrays.asList(
                fieldChange("schedule.releaseState", "OFFLINE", "ONLINE")));
        return diff;
    }

    private RuntimeDiffFieldChange fieldChange(String field, String before, String after) {
        RuntimeDiffFieldChange change = new RuntimeDiffFieldChange();
        change.setField(field);
        change.setBefore(before);
        change.setAfter(after);
        return change;
    }

    private TableTaskRelation tableTaskRelation(Long taskId, Long tableId, String relationType) {
        TableTaskRelation relation = new TableTaskRelation();
        relation.setTaskId(taskId);
        relation.setTableId(tableId);
        relation.setRelationType(relationType);
        return relation;
    }

    private RuntimeWorkflowSchedule runtimeSchedule(String cron, String timezone, String workerGroup, String tenantCode) {
        RuntimeWorkflowSchedule schedule = new RuntimeWorkflowSchedule();
        schedule.setScheduleId(901L);
        schedule.setReleaseState("ONLINE");
        schedule.setCrontab(cron);
        schedule.setTimezoneId(timezone);
        schedule.setStartTime("2026-02-24 02:15:00");
        schedule.setEndTime("2026-08-24 02:15:00");
        schedule.setWorkerGroup(workerGroup);
        schedule.setTenantCode(tenantCode);
        return schedule;
    }

    private RuntimeTaskDefinition runtimeTask(Long code,
            String name,
            String sql,
            List<Long> inputTableIds,
            List<Long> outputTableIds) {
        RuntimeTaskDefinition task = new RuntimeTaskDefinition();
        task.setTaskCode(code);
        task.setTaskName(name);
        task.setNodeType("SQL");
        task.setDatasourceId(10L);
        task.setDatasourceName("doris_ds");
        task.setDatasourceType("DORIS");
        task.setSql(sql);
        task.setInputTableIds(inputTableIds);
        task.setOutputTableIds(outputTableIds);
        return task;
    }
}
