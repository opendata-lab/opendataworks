package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.dto.dolphin.DolphinTaskInstance;
import com.onedata.portal.dto.execution.TaskInstanceLogChunk;
import com.onedata.portal.dto.execution.WorkflowExecutionPage;
import com.onedata.portal.dto.execution.WorkflowInstanceExecution;
import com.onedata.portal.dto.execution.WorkflowTaskInstanceExecution;
import com.onedata.portal.dto.workflow.WorkflowInstanceSummary;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.TaskExecutionLog;
import com.onedata.portal.entity.WorkflowInstanceCache;
import com.onedata.portal.entity.WorkflowRun;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.TaskExecutionLogMapper;
import com.onedata.portal.mapper.WorkflowInstanceCacheMapper;
import com.onedata.portal.mapper.WorkflowRunMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WorkflowExecutionMonitorServiceTest {

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, DataWorkflow.class);
        TableInfoHelper.initTableInfo(assistant, WorkflowTaskRelation.class);
        TableInfoHelper.initTableInfo(assistant, TaskExecutionLog.class);
    }

    @Mock
    private DataWorkflowMapper dataWorkflowMapper;
    @Mock
    private WorkflowTaskRelationMapper workflowTaskRelationMapper;
    @Mock
    private DataTaskMapper dataTaskMapper;
    @Mock
    private TaskExecutionLogMapper executionLogMapper;
    @Mock
    private DolphinSchedulerService dolphinSchedulerService;
    @Mock
    private WorkflowInstanceCacheService workflowInstanceCacheService;

    private WorkflowExecutionMonitorService service;

    @BeforeEach
    void setUp() {
        service = new WorkflowExecutionMonitorService(
                dataWorkflowMapper,
                workflowTaskRelationMapper,
                dataTaskMapper,
                executionLogMapper,
                dolphinSchedulerService,
                workflowInstanceCacheService);
    }

    @Test
    void firstLogPageCountsBodyLinesWithoutCountingDolphinHeader() {
        String content = "[LOG-PATH]: /task.log, [HOST]:  worker\r\nfirst\r\n\r\n";
        when(dataWorkflowMapper.selectById(10L)).thenReturn(workflow());
        when(dolphinSchedulerService.getTaskInstanceLogAtTarget(null, 3001L, 9001L, 456L, 0, 2)).thenReturn(content);

        assertEquals(new TaskInstanceLogChunk(content, 2, true), service.getTaskInstanceLog(10L, 9001L, 456L, 0, 2));
    }

    @Test
    void laterLogPageAdvancesByReturnedLinesAndClampsLimit() {
        String content = "last line\n";
        when(dataWorkflowMapper.selectById(10L)).thenReturn(workflow());
        when(dolphinSchedulerService.getTaskInstanceLogAtTarget(null, 3001L, 9001L, 456L, 1000, 5000)).thenReturn(content);

        // Fewer lines than the limit can be a byte-capped chunk, so more may follow.
        assertEquals(new TaskInstanceLogChunk(content, 1001, true),
                service.getTaskInstanceLog(10L, 9001L, 456L, 1000, 6000));
    }

    @Test
    void emptyLogPageMarksTheEnd() {
        when(dataWorkflowMapper.selectById(10L)).thenReturn(workflow());
        when(dolphinSchedulerService.getTaskInstanceLogAtTarget(null, 3001L, 9001L, 456L, 1001, 1000)).thenReturn("");

        assertEquals(new TaskInstanceLogChunk("", 1001, false),
                service.getTaskInstanceLog(10L, 9001L, 456L, 1001, null));
    }

    @Test
    void headerOnlyLogUsesDefaultLimitAndKeepsOffsetAtZero() {
        String content = "[LOG-PATH]: /task.log, [HOST]:  worker\n";
        when(dataWorkflowMapper.selectById(10L)).thenReturn(workflow());
        when(dolphinSchedulerService.getTaskInstanceLogAtTarget(null, 3001L, 9001L, 456L, 0, 1000)).thenReturn(content);

        assertEquals(new TaskInstanceLogChunk(content, 0, false),
                service.getTaskInstanceLog(10L, 9001L, 456L, 0, null));
    }

    @Test
    void includesScheduledInstancesDeduplicatesPlatformTriggerAndKeepsPreSubmitFailure() {
        DataWorkflow workflow = workflow();
        workflow.setStatus("online");
        when(dataWorkflowMapper.selectList(any())).thenReturn(Collections.singletonList(workflow));
        when(workflowTaskRelationMapper.selectList(any()))
                .thenReturn(Collections.singletonList(relation()));

        TaskExecutionLog matchedPlatformLog = localLog(1L, "9001", "running", "manual");
        TaskExecutionLog preSubmitFailure = localLog(2L, null, "failed", "manual");
        preSubmitFailure.setErrorMessage("submit failed");
        when(executionLogMapper.selectList(any()))
                .thenReturn(Arrays.asList(matchedPlatformLog, preSubmitFailure));

        WorkflowInstanceSummary platformInstance = workflowInstance(9001L, "SUCCESS", "START_PROCESS");
        WorkflowInstanceSummary scheduledInstance = workflowInstance(9002L, "SUCCESS", "SCHEDULER");
        when(dolphinSchedulerService.listRecentProjectInstancesAtTarget(null, 50))
                .thenReturn(Arrays.asList(platformInstance, scheduledInstance));

        WorkflowExecutionPage page = service.listWorkflowInstances(java.util.Set.of(1L), null, null, false, 1, 20);

        assertEquals(3, page.getTotal());
        assertEquals(3L, page.getStatistics().get("totalExecutions"));
        assertEquals(1, page.getRecords().stream()
                .filter(item -> Long.valueOf(9001L).equals(item.getInstanceId()))
                .count());

        WorkflowInstanceExecution scheduled = findByInstanceId(page.getRecords(), 9002L);
        assertTrue(scheduled.isWorkflowOnline());
        assertEquals("dolphin", scheduled.getSource());
        assertEquals("schedule", scheduled.getTriggerType());

        WorkflowInstanceExecution platform = findByInstanceId(page.getRecords(), 9001L);
        assertEquals("platform", platform.getSource());
        assertEquals("manual", platform.getTriggerType());

        WorkflowInstanceExecution failure = page.getRecords().stream()
                .filter(item -> Long.valueOf(2L).equals(item.getLocalExecutionLogId()))
                .findFirst()
                .orElseThrow(AssertionError::new);
        assertNull(failure.getInstanceId());
        assertFalse(failure.getExpandable());
        assertEquals("submit failed", failure.getErrorMessage());
        // 全局路径只读不写：缓存由 WorkflowExecutionSyncJob 维护。
        verify(workflowInstanceCacheService, never()).replaceCache(any(), any());
    }

    @Test
    void queriesDolphinOncePerConfigRegardlessOfWorkflowCount() {
        DataWorkflow first = workflow();
        DataWorkflow second = workflow();
        second.setId(11L);
        second.setWorkflowName("workflow-11");
        second.setWorkflowCode(3002L);
        when(dataWorkflowMapper.selectList(any())).thenReturn(Arrays.asList(first, second));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(dolphinSchedulerService.listRecentProjectInstancesAtTarget(null, 50))
                .thenReturn(Arrays.asList(
                        instanceOf(3001L, 9001L, "SUCCESS", "SCHEDULER"),
                        instanceOf(3002L, 9002L, "SUCCESS", "SCHEDULER")));

        WorkflowExecutionPage page = service.listWorkflowInstances(java.util.Set.of(1L), null, null, false, 1, 20);

        assertEquals(2, page.getTotal());
        assertEquals("workflow-10", findByInstanceId(page.getRecords(), 9001L).getWorkflowName());
        assertEquals("workflow-11", findByInstanceId(page.getRecords(), 9002L).getWorkflowName());
        verify(dolphinSchedulerService, times(1)).listRecentProjectInstancesAtTarget(null, 50);
        verify(dolphinSchedulerService, never()).listWorkflowInstances(any(), any(), anyInt());
    }

    @Test
    void dropsProjectInstancesThatBelongToUnmanagedWorkflows() {
        DataWorkflow workflow = workflow();
        when(dataWorkflowMapper.selectList(any())).thenReturn(Collections.singletonList(workflow));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(dolphinSchedulerService.listRecentProjectInstancesAtTarget(null, 50))
                .thenReturn(Arrays.asList(
                        instanceOf(3001L, 9001L, "SUCCESS", "SCHEDULER"),
                        instanceOf(8888L, 9999L, "SUCCESS", "SCHEDULER")));

        WorkflowExecutionPage page = service.listWorkflowInstances(java.util.Set.of(1L), null, null, false, 1, 20);

        assertEquals(1, page.getTotal());
        assertEquals(9001L, page.getRecords().get(0).getInstanceId());
    }

    @Test
    void fallsBackToCrossWorkflowCacheWhenProjectQueryFails() {
        DataWorkflow workflow = workflow();
        when(dataWorkflowMapper.selectList(any())).thenReturn(Collections.singletonList(workflow));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(dolphinSchedulerService.listRecentProjectInstancesAtTarget(null, 50))
                .thenThrow(new RuntimeException("offline"));
        when(workflowInstanceCacheService.listRecentAcrossWorkflows(List.of(workflow), 50))
                .thenReturn(Collections.singletonList(cachedInstance()));

        WorkflowExecutionPage page = service.listWorkflowInstances(java.util.Set.of(1L), null, "running", false, 1, 10);

        assertEquals(1, page.getTotal());
        assertEquals("cache", page.getRecords().get(0).getExecutionSource());
        assertEquals("schedule", page.getRecords().get(0).getTriggerType());
    }

    @Test
    void fallsBackToWorkflowCacheWhenDolphinIsUnavailable() {
        DataWorkflow workflow = workflow();
        when(dataWorkflowMapper.selectList(any())).thenReturn(Collections.singletonList(workflow));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(dolphinSchedulerService.listWorkflowInstancesAtTarget(null, 3001L, 100))
                .thenThrow(new RuntimeException("offline"));
        when(workflowInstanceCacheService.listRecent(workflow, 100))
                .thenReturn(Collections.singletonList(cachedInstance()));

        WorkflowExecutionPage page = service.listWorkflowInstances(java.util.Set.of(1L), 10L, "running", true, 1, 10);

        assertEquals(1, page.getTotal());
        assertEquals("cache", page.getRecords().get(0).getExecutionSource());
        assertEquals("schedule", page.getRecords().get(0).getTriggerType());
    }

    @Test
    void carriesScheduleTimeAndDolphinDeepLink() {
        DataWorkflow workflow = workflow();
        workflow.setProjectCode(777L);
        when(dataWorkflowMapper.selectList(any())).thenReturn(Collections.singletonList(workflow));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(dolphinSchedulerService.listRecentProjectInstancesAtTarget(null, 50))
                .thenReturn(Collections.singletonList(WorkflowInstanceSummary.builder()
                        .instanceId(9001L)
                        .workflowCode(3001L)
                        .state("SUCCESS")
                        .commandType("COMPLEMENT_DATA")
                        .scheduleTime("2026-07-20 00:00:00")
                        .startTime("2026-07-31 10:00:00")
                        .endTime("2026-07-31 10:05:00")
                        .build()));
        when(dolphinSchedulerService.getWebuiBaseUrlAtTarget(null)).thenReturn("http://ds.local/");

        WorkflowExecutionPage page = service.listWorkflowInstances(java.util.Set.of(1L), null, null, false, 1, 10);

        WorkflowInstanceExecution record = page.getRecords().get(0);
        assertEquals(LocalDateTime.of(2026, 7, 20, 0, 0), record.getScheduleTime());
        assertEquals("backfill", record.getTriggerType());
        assertEquals("http://ds.local/ui/projects/777/workflow/instances/9001?code=3001",
                record.getDolphinInstanceUrl());
    }

    @Test
    void leavesDeepLinkNullWhenWebuiIsNotConfigured() {
        DataWorkflow workflow = workflow();
        workflow.setProjectCode(777L);
        when(dataWorkflowMapper.selectList(any())).thenReturn(Collections.singletonList(workflow));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(dolphinSchedulerService.listRecentProjectInstancesAtTarget(null, 50))
                .thenReturn(Collections.singletonList(
                        instanceOf(3001L, 9001L, "SUCCESS", "SCHEDULER")));
        when(dolphinSchedulerService.getWebuiBaseUrlAtTarget(null)).thenReturn(null);

        WorkflowExecutionPage page = service.listWorkflowInstances(java.util.Set.of(1L), null, null, false, 1, 10);

        assertNull(page.getRecords().get(0).getDolphinInstanceUrl());
    }

    @Test
    void expandsDolphinTaskInstancesAndMapsPlatformTaskId() {
        DataWorkflow workflow = workflow();
        when(dataWorkflowMapper.selectById(10L)).thenReturn(workflow);
        when(workflowTaskRelationMapper.selectList(any()))
                .thenReturn(Collections.singletonList(relation()));

        DataTask task = new DataTask();
        task.setId(1L);
        task.setTaskName("platform-task");
        task.setDolphinTaskCode(7001L);
        when(dataTaskMapper.selectBatchIds(any()))
                .thenReturn(Collections.singletonList(task));

        DolphinTaskInstance instance = new DolphinTaskInstance();
        instance.setId(8001L);
        instance.setFlag("NO");
        instance.setTaskCode(7001L);
        instance.setName("dolphin-task");
        instance.setState("FAILURE");
        instance.setHost("worker-1");
        instance.setRetryTimes(2);
        instance.setStartTime("2026-07-31 10:00:00");
        instance.setEndTime("2026-07-31 10:01:00");
        when(dolphinSchedulerService.verifiedTasks(null, 3001L, 9001L))
                .thenReturn(Collections.singletonList(instance));

        List<WorkflowTaskInstanceExecution> result = service.listTaskInstances(10L, 9001L);

        assertEquals(1, result.size());
        assertEquals(1L, result.get(0).getPlatformTaskId());
        assertEquals("NO", result.get(0).getFlag());
        assertEquals("platform-task", result.get(0).getTaskName());
        assertEquals("failed", result.get(0).getStatus());
        assertEquals(60, result.get(0).getDurationSeconds());
        assertTrue(result.get(0).getRetryTimes() == 2);
    }

    @Test
    void sameDefinitionCodeInTwoProjectsHasSeparateOwnersCacheAndSync() {
        DataWorkflow a = workflow(), b = workflow();
        a.setSpaceId(1L);
        a.setProjectCode(11L);
        b.setId(20L);
        b.setSpaceId(2L);
        b.setProjectCode(22L);
        var first = new com.onedata.portal.entity.DolphinConfig();
        first.setProjectCode("11");
        var second = new com.onedata.portal.entity.DolphinConfig();
        second.setProjectCode("22");
        when(dataWorkflowMapper.selectList(any())).thenReturn(List.of(a, b));
        when(dolphinSchedulerService.target(a)).thenReturn(first);
        when(dolphinSchedulerService.target(b)).thenReturn(second);
        var one = workflowInstance(1L, "SUCCESS", "SCHEDULER");
        var two = workflowInstance(2L, "SUCCESS", "SCHEDULER");
        when(dolphinSchedulerService.listRecentProjectInstancesAtTarget(first, 50))
                .thenReturn(List.of(one)).thenThrow(new RuntimeException("offline"));
        when(dolphinSchedulerService.listRecentProjectInstancesAtTarget(second, 50)).thenReturn(List.of(two));
        var page = service.listWorkflowInstances(java.util.Set.of(1L, 2L), null, null, false, 1, 10);
        assertEquals(a.getId(), findByInstanceId(page.getRecords(), 1L).getWorkflowId());
        assertEquals(b.getId(), findByInstanceId(page.getRecords(), 2L).getWorkflowId());
        var cached = cachedInstance();
        cached.setSpaceId(1L);
        when(workflowInstanceCacheService.listRecentAcrossWorkflows(List.of(a), 50)).thenReturn(List.of(cached));
        page = service.listWorkflowInstances(java.util.Set.of(1L, 2L), null, null, false, 1, 10);
        assertEquals(2, page.getTotal());
        assertEquals(a.getId(), findByInstanceId(page.getRecords(), 9100L).getWorkflowId());
        when(dolphinSchedulerService.listWorkflowInstancesAtTarget(first, 3001L, 10)).thenReturn(List.of(one));
        when(dolphinSchedulerService.listWorkflowInstancesAtTarget(second, 3001L, 10)).thenReturn(List.of(two));
        new com.onedata.portal.scheduled.WorkflowExecutionSyncJob(dataWorkflowMapper, workflowInstanceCacheService,
                dolphinSchedulerService, org.mockito.Mockito.mock(com.onedata.portal.service.freshness.WorkflowFreshnessTrigger.class))
                .syncRecentInstances();
        verify(workflowInstanceCacheService).replaceCache(a, List.of(one));
        verify(workflowInstanceCacheService).replaceCache(b, List.of(two));
    }

    @Test
    void singleWorkflowQueryCapturesTargetAndObservedAtBeforeDolphinCallSoLateRunningCannotOverwriteNewerFailed() {
        DataWorkflow wf = workflow();
        wf.setSpaceId(1L);
        wf.setDolphinConfigId(20L);
        wf.setProjectCode(777L);
        DolphinConfig target = new DolphinConfig();
        target.setId(20L);
        target.setProjectCode("777");

        Map<String, WorkflowRun> store = new HashMap<>();
        AtomicLong idSeq = new AtomicLong(1L);
        WorkflowRunMapper runMapper = org.mockito.Mockito.mock(WorkflowRunMapper.class);
        when(runMapper.selectByIdentity(any(), any(), any(), any(), any())).thenAnswer(inv -> {
            String key = WorkflowRunService.identityKey(
                    inv.getArgument(0), inv.getArgument(1), inv.getArgument(2),
                    inv.getArgument(3), inv.getArgument(4));
            return store.get(key);
        });
        when(runMapper.insert(any(WorkflowRun.class))).thenAnswer(inv -> {
            WorkflowRun run = inv.getArgument(0);
            run.setId(idSeq.getAndIncrement());
            store.put(WorkflowRunService.identityKey(
                    run.getDolphinConfigId(), run.getProjectCode(), run.getWorkflowId(),
                    run.getWorkflowCode(), run.getInstanceId()), run);
            return 1;
        });

        LocalDateTime t1 = LocalDateTime.of(2026, 12, 17, 11, 0, 0);
        LocalDateTime t2 = LocalDateTime.of(2026, 12, 17, 11, 0, 5);
        Clock t1Clock = Clock.fixed(t1.atZone(ZoneId.of("UTC")).toInstant(), ZoneId.of("UTC"));
        WorkflowRunService runService = new WorkflowRunService(runMapper, dolphinSchedulerService, null, t1Clock);
        WorkflowInstanceCacheMapper cacheMapper = org.mockito.Mockito.mock(WorkflowInstanceCacheMapper.class);
        WorkflowInstanceCacheService realCacheService = org.mockito.Mockito.spy(
                new WorkflowInstanceCacheService(cacheMapper, runService));

        WorkflowExecutionMonitorService monitor = new WorkflowExecutionMonitorService(
                dataWorkflowMapper, workflowTaskRelationMapper, dataTaskMapper, executionLogMapper,
                dolphinSchedulerService, realCacheService, runService);

        when(dataWorkflowMapper.selectList(any())).thenReturn(List.of(wf));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(dolphinSchedulerService.target(wf)).thenReturn(target);

        WorkflowInstanceSummary lateRunning = WorkflowInstanceSummary.builder()
                .instanceId(9001L).workflowCode(3001L).state("RUNNING_EXECUTION")
                .commandType("SCHEDULER").startTime("2026-12-17 10:59:00").endTime(null).build();
        WorkflowInstanceSummary newerFailed = WorkflowInstanceSummary.builder()
                .instanceId(9001L).workflowCode(3001L).state("FAILURE")
                .commandType("SCHEDULER").startTime("2026-12-17 10:59:00").endTime("2026-12-17 11:00:04").build();

        when(dolphinSchedulerService.listWorkflowInstancesAtTarget(target, 3001L, 100)).thenAnswer(inv -> {
            runService.recordObservation(wf, target, newerFailed, t2);
            return List.of(lateRunning);
        });

        monitor.listWorkflowInstances(java.util.Set.of(1L), 10L, null, true, 1, 20);

        WorkflowRun stored = runMapper.selectByIdentity(20L, 777L, 10L, 3001L, 9001L);
        assertEquals("failed", stored.getState());
        assertEquals(t2, stored.getObservedAt());
        assertEquals(t2, stored.getFirstFailedAt());
        verify(realCacheService).replaceCache(wf, target, List.of(lateRunning), t1);
        verify(runMapper, never()).updateObservationIfFresher(any(), any(), any());
    }

    private DataWorkflow workflow() {
        DataWorkflow workflow = new DataWorkflow();
        workflow.setId(10L);
        workflow.setWorkflowName("workflow-10");
        workflow.setWorkflowCode(3001L);
        workflow.setDolphinConfigId(20L);
        return workflow;
    }

    private WorkflowTaskRelation relation() {
        WorkflowTaskRelation relation = new WorkflowTaskRelation();
        relation.setWorkflowId(10L);
        relation.setTaskId(1L);
        return relation;
    }

    private TaskExecutionLog localLog(Long id, String executionId, String status, String triggerType) {
        TaskExecutionLog log = new TaskExecutionLog();
        log.setId(id);
        log.setTaskId(1L);
        log.setExecutionId(executionId);
        log.setStatus(status);
        log.setTriggerType(triggerType);
        log.setStartTime(LocalDateTime.of(2026, 7, 31, 10, id.intValue()));
        return log;
    }

    private WorkflowInstanceSummary workflowInstance(Long id, String state, String commandType) {
        return instanceOf(3001L, id, state, commandType);
    }

    private WorkflowInstanceSummary instanceOf(Long workflowCode, Long id, String state, String commandType) {
        return WorkflowInstanceSummary.builder()
                .instanceId(id)
                .workflowCode(workflowCode)
                .state(state)
                .commandType(commandType)
                .startTime("2026-07-31 10:00:00")
                .endTime("2026-07-31 10:05:00")
                .build();
    }

    private WorkflowInstanceCache cachedInstance() {
        WorkflowInstanceCache cache = new WorkflowInstanceCache();
        cache.setWorkflowId(10L);
        cache.setInstanceId(9100L);
        cache.setState("RUNNING_EXECUTION");
        cache.setTriggerType("SCHEDULER");
        cache.setStartTime(Date.from(
                LocalDateTime.of(2026, 7, 31, 10, 0)
                        .atZone(ZoneId.systemDefault())
                        .toInstant()));
        return cache;
    }

    private WorkflowInstanceExecution findByInstanceId(List<WorkflowInstanceExecution> records, Long id) {
        return records.stream()
                .filter(item -> id.equals(item.getInstanceId()))
                .findFirst()
                .orElseThrow(AssertionError::new);
    }
}
