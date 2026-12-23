package com.onedata.portal.scheduled;

import com.onedata.portal.dto.workflow.WorkflowInstanceSummary;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.WorkflowRun;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.service.DolphinSchedulerService;
import com.onedata.portal.service.WorkflowInstanceCacheService;
import com.onedata.portal.service.WorkflowRunService;
import com.onedata.portal.service.quality.QualityAfterRunTrigger;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 新鲜度触发的「新变为成功」判定：手动/定时触发、补数排除、已知成功去重、取最近实例。
 */
class WorkflowExecutionSyncJobTest {

    private final WorkflowExecutionSyncJob job = new WorkflowExecutionSyncJob(null, null, null, null);

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 23, 9, 0, 0);

    private WorkflowInstanceSummary instance(long id, String state, String endTime) {
        return WorkflowInstanceSummary.builder().instanceId(id).state(state).commandType("SCHEDULER").endTime(endTime).build();
    }

    private List<Long> pick(List<WorkflowInstanceSummary> instances) {
        return job.recentSuccesses(instances, NOW).stream().map(WorkflowInstanceSummary::getInstanceId).toList();
    }

    @Test
    void everySuccessEndedInTheLastDayIsOfferedOldestFirst() {
        // 打开工作流详情会刷新运行记录缓存，所以不再和缓存比「新变为成功」，去重交给质量结果表
        assertEquals(List.of(3L, 4L, 5L), pick(Arrays.asList(
            instance(5L, "SUCCESS", "2026-12-23 08:00:00"),
            instance(3L, "SUCCESS", "2026-12-22 10:00:00"),
            instance(4L, "SUCCESS", "2026-12-23 01:00:00"))));
    }

    @Test
    void skipsOlderNonSuccessAndUnknownEndTime() {
        assertEquals(List.of(), pick(Arrays.asList(
            instance(1L, "SUCCESS", "2026-12-22 08:59:59"),
            instance(2L, "RUNNING_EXECUTION", null),
            instance(3L, "FAILURE", "2026-12-23 08:00:00"),
            instance(4L, "SUCCESS", null))));
    }

    @Test
    void rechecksOutOfWindowUnresolvedRunUsingLegacyWorkflowTarget() {
        DataWorkflowMapper workflowMapper = mock(DataWorkflowMapper.class);
        WorkflowInstanceCacheService cacheService = mock(WorkflowInstanceCacheService.class);
        DolphinSchedulerService dolphin = mock(DolphinSchedulerService.class);
        QualityAfterRunTrigger freshness = mock(QualityAfterRunTrigger.class);
        WorkflowRunService runService = mock(WorkflowRunService.class);

        DataWorkflow legacyWf = new DataWorkflow();
        legacyWf.setId(20L);
        legacyWf.setSpaceId(1L);
        legacyWf.setDolphinConfigId(9L);
        legacyWf.setProjectCode(900L);
        legacyWf.setWorkflowCode(4001L);
        legacyWf.setStatus("online");

        DolphinConfig legacyCfg = new DolphinConfig();
        legacyCfg.setId(9L);
        legacyCfg.setProjectCode("900");

        WorkflowRun outOfWindowFailed = new WorkflowRun();
        outOfWindowFailed.setId(77L);
        outOfWindowFailed.setSpaceId(1L);
        outOfWindowFailed.setWorkflowId(20L);
        outOfWindowFailed.setDolphinConfigId(9L);
        outOfWindowFailed.setProjectCode(900L);
        outOfWindowFailed.setWorkflowCode(4001L);
        outOfWindowFailed.setInstanceId(500L);
        outOfWindowFailed.setState("failed");

        LocalDateTime now = LocalDateTime.of(2026, 12, 17, 9, 0, 0);
        WorkflowInstanceSummary verifiedSuccess = WorkflowInstanceSummary.builder()
                .instanceId(500L).workflowCode(4001L).state("SUCCESS").commandType("SCHEDULER").build();
        when(runService.listUnresolvedRuns(200)).thenReturn(List.of(outOfWindowFailed));
        when(workflowMapper.selectById(20L)).thenReturn(legacyWf);
        when(dolphin.target(legacyWf)).thenReturn(legacyCfg);
        when(runService.resolveProjectCode(legacyWf, legacyCfg)).thenReturn(900L);
        when(runService.now()).thenReturn(now);
        when(dolphin.fetchVerifiedInstanceAtTarget(legacyCfg, 4001L, 500L)).thenReturn(verifiedSuccess);

        WorkflowExecutionSyncJob syncJob = new WorkflowExecutionSyncJob(
                workflowMapper, cacheService, dolphin, freshness, runService);
        syncJob.recheckUnresolvedRuns(new HashSet<>(), new HashMap<>());

        verify(dolphin).fetchVerifiedInstanceAtTarget(legacyCfg, 4001L, 500L);
        verify(runService).recordObservation(legacyWf, legacyCfg, verifiedSuccess, now);
    }

    @Test
    void skipsUnresolvedRecheckWhenTargetChangedOrVerificationFails() {
        DataWorkflowMapper workflowMapper = mock(DataWorkflowMapper.class);
        WorkflowInstanceCacheService cacheService = mock(WorkflowInstanceCacheService.class);
        DolphinSchedulerService dolphin = mock(DolphinSchedulerService.class);
        QualityAfterRunTrigger freshness = mock(QualityAfterRunTrigger.class);
        WorkflowRunService runService = mock(WorkflowRunService.class);

        DataWorkflow changedWf = new DataWorkflow();
        changedWf.setId(21L);
        changedWf.setSpaceId(1L);
        changedWf.setDolphinConfigId(2L);
        changedWf.setProjectCode(200L);
        changedWf.setWorkflowCode(4002L);

        DolphinConfig newCfg = new DolphinConfig();
        newCfg.setId(2L);
        newCfg.setProjectCode("200");

        WorkflowRun runWithOldTarget = new WorkflowRun();
        runWithOldTarget.setId(88L);
        runWithOldTarget.setWorkflowId(21L);
        runWithOldTarget.setDolphinConfigId(1L);
        runWithOldTarget.setProjectCode(100L);
        runWithOldTarget.setWorkflowCode(4002L);
        runWithOldTarget.setInstanceId(600L);

        DataWorkflow unreachableWf = new DataWorkflow();
        unreachableWf.setId(22L);
        unreachableWf.setSpaceId(1L);
        unreachableWf.setDolphinConfigId(1L);
        unreachableWf.setProjectCode(100L);
        unreachableWf.setWorkflowCode(4003L);

        DolphinConfig cfg1 = new DolphinConfig();
        cfg1.setId(1L);
        cfg1.setProjectCode("100");

        WorkflowRun runUnreachable = new WorkflowRun();
        runUnreachable.setId(89L);
        runUnreachable.setWorkflowId(22L);
        runUnreachable.setDolphinConfigId(1L);
        runUnreachable.setProjectCode(100L);
        runUnreachable.setWorkflowCode(4003L);
        runUnreachable.setInstanceId(601L);

        when(runService.listUnresolvedRuns(200)).thenReturn(List.of(runWithOldTarget, runUnreachable));
        when(workflowMapper.selectById(21L)).thenReturn(changedWf);
        when(workflowMapper.selectById(22L)).thenReturn(unreachableWf);
        when(dolphin.target(changedWf)).thenReturn(newCfg);
        when(dolphin.target(unreachableWf)).thenReturn(cfg1);
        when(runService.resolveProjectCode(changedWf, newCfg)).thenReturn(200L);
        when(runService.resolveProjectCode(unreachableWf, cfg1)).thenReturn(100L);
        when(runService.now()).thenReturn(LocalDateTime.of(2026, 12, 17, 9, 5, 0));
        when(dolphin.fetchVerifiedInstanceAtTarget(cfg1, 4003L, 601L))
                .thenThrow(new IllegalStateException("无法核对工作流实例，请刷新后重试"));

        WorkflowExecutionSyncJob syncJob = new WorkflowExecutionSyncJob(
                workflowMapper, cacheService, dolphin, freshness, runService);
        syncJob.recheckUnresolvedRuns(new HashSet<>(), new HashMap<>());

        verify(dolphin, never()).fetchVerifiedInstanceAtTarget(eq(newCfg), any(Long.class), eq(600L));
        verify(runService, never()).recordObservation(any(), any(), any(), any());
    }
}
