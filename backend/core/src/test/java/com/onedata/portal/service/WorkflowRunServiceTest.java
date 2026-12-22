package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.onedata.portal.dto.execution.WorkflowInstanceAction;
import com.onedata.portal.dto.workflow.WorkflowInstanceSummary;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.WorkflowRun;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.WorkflowInstanceCacheMapper;
import com.onedata.portal.mapper.WorkflowRunMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class WorkflowRunServiceTest {

    private WorkflowRunMapper runMapper;
    private DolphinSchedulerService dolphinSchedulerService;
    private List<WorkflowRunService.RunFailedEvent> publishedEvents;
    private Map<String, WorkflowRun> store;
    private AtomicLong idSeq;
    private WorkflowRunService service;

    @BeforeEach
    void setUp() {
        runMapper = mock(WorkflowRunMapper.class);
        dolphinSchedulerService = mock(DolphinSchedulerService.class);
        publishedEvents = new CopyOnWriteArrayList<>();
        store = new HashMap<>();
        idSeq = new AtomicLong(1L);

        when(runMapper.selectByIdentity(any(), any(), any(), any(), any())).thenAnswer(inv -> {
            String key = WorkflowRunService.identityKey(
                    inv.getArgument(0), inv.getArgument(1), inv.getArgument(2),
                    inv.getArgument(3), inv.getArgument(4));
            synchronized (store) {
                WorkflowRun found = store.get(key);
                return found == null ? null : copyOf(found);
            }
        });
        when(runMapper.insert(any(WorkflowRun.class))).thenAnswer(inv -> {
            WorkflowRun run = inv.getArgument(0);
            run.setId(idSeq.getAndIncrement());
            String key = WorkflowRunService.identityKey(
                    run.getDolphinConfigId(), run.getProjectCode(), run.getWorkflowId(),
                    run.getWorkflowCode(), run.getInstanceId());
            synchronized (store) {
                store.put(key, copyOf(run));
            }
            return 1;
        });
        when(runMapper.updateObservationIfFresher(any(WorkflowRun.class), any(), any())).thenAnswer(inv -> {
            WorkflowRun incoming = inv.getArgument(0);
            LocalDateTime expectedObservedAt = inv.getArgument(1);
            String expectedState = inv.getArgument(2);
            synchronized (store) {
                WorkflowRun target = store.values().stream()
                        .filter(r -> r.getId().equals(incoming.getId()))
                        .findFirst().orElse(null);
                if (target == null
                        || !Objects.equals(target.getObservedAt(), expectedObservedAt)
                        || !Objects.equals(target.getState(), expectedState)
                        || target.getObservedAt().isAfter(incoming.getObservedAt())) {
                    return 0;
                }
                target.setState(incoming.getState());
                target.setStartTime(incoming.getStartTime());
                target.setEndTime(incoming.getEndTime());
                target.setScheduleTime(incoming.getScheduleTime());
                target.setDurationMs(incoming.getDurationMs());
                target.setTriggerType(incoming.getTriggerType());
                target.setObservedAt(incoming.getObservedAt());
                target.setFirstFailedAt(incoming.getFirstFailedAt());
                target.setRecoveredAt(incoming.getRecoveredAt());
                return 1;
            }
        });

        ApplicationEventPublisher publisher = event -> {
            if (event instanceof WorkflowRunService.RunFailedEvent e) {
                publishedEvents.add(e);
            }
        };
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-17T08:00:00Z"), ZoneId.of("UTC"));
        service = new WorkflowRunService(runMapper, dolphinSchedulerService, publisher, fixedClock);
    }

    private DataWorkflow workflow(long id, long spaceId, long configId, long projectCode, long workflowCode) {
        DataWorkflow wf = new DataWorkflow();
        wf.setId(id);
        wf.setSpaceId(spaceId);
        wf.setDolphinConfigId(configId);
        wf.setProjectCode(projectCode);
        wf.setWorkflowCode(workflowCode);
        wf.setStatus("online");
        return wf;
    }

    private DolphinConfig target(long configId, long projectCode) {
        DolphinConfig cfg = new DolphinConfig();
        cfg.setId(configId);
        cfg.setProjectCode(String.valueOf(projectCode));
        return cfg;
    }

    private WorkflowInstanceSummary summary(long instanceId, long workflowCode, String state,
                                            String startTime, String endTime) {
        return WorkflowInstanceSummary.builder()
                .instanceId(instanceId)
                .workflowCode(workflowCode)
                .state(state)
                .commandType("SCHEDULER")
                .startTime(startTime)
                .endTime(endTime)
                .scheduleTime("2026-12-17 00:00:00")
                .durationMs(5000L)
                .build();
    }

    private WorkflowRun copyOf(WorkflowRun src) {
        WorkflowRun copy = new WorkflowRun();
        copy.setId(src.getId());
        copy.setSpaceId(src.getSpaceId());
        copy.setWorkflowId(src.getWorkflowId());
        copy.setDolphinConfigId(src.getDolphinConfigId());
        copy.setProjectCode(src.getProjectCode());
        copy.setWorkflowCode(src.getWorkflowCode());
        copy.setInstanceId(src.getInstanceId());
        copy.setState(src.getState());
        copy.setStartTime(src.getStartTime());
        copy.setEndTime(src.getEndTime());
        copy.setScheduleTime(src.getScheduleTime());
        copy.setDurationMs(src.getDurationMs());
        copy.setTriggerType(src.getTriggerType());
        copy.setObservedAt(src.getObservedAt());
        copy.setFirstFailedAt(src.getFirstFailedAt());
        copy.setRecoveredAt(src.getRecoveredAt());
        return copy;
    }

    @Test
    void twoEnvironmentsWithSameInstanceIdNeverCollide() {
        DataWorkflow wfA = workflow(10L, 1L, 1L, 100L, 3001L);
        DataWorkflow wfB = workflow(11L, 2L, 2L, 200L, 3001L);
        LocalDateTime t1 = LocalDateTime.of(2026, 12, 17, 1, 0, 0);
        LocalDateTime t2 = LocalDateTime.of(2026, 12, 17, 1, 5, 0);

        WorkflowRun runA = service.recordObservation(
                wfA, target(1L, 100L), summary(500L, 3001L, "FAILURE", "2026-12-17 00:50:00", "2026-12-17 00:55:00"), t1)
                .orElseThrow();
        WorkflowRun runB = service.recordObservation(
                wfB, target(2L, 200L), summary(500L, 3001L, "SUCCESS", "2026-12-17 00:50:00", "2026-12-17 00:56:00"), t2)
                .orElseThrow();

        assertNotEquals(runA.getId(), runB.getId());
        assertEquals(2, store.size());
        WorkflowRun storedA = runMapper.selectByIdentity(1L, 100L, 10L, 3001L, 500L);
        WorkflowRun storedB = runMapper.selectByIdentity(2L, 200L, 11L, 3001L, 500L);
        assertEquals("failed", storedA.getState());
        assertEquals(t1, storedA.getFirstFailedAt());
        assertNull(storedA.getRecoveredAt());
        assertEquals("success", storedB.getState());
        assertNull(storedB.getFirstFailedAt());
        assertEquals(1, publishedEvents.size());
        assertEquals(runA.getId(), publishedEvents.get(0).runId());
    }

    @Test
    void repeatedFailureRerunAndUnrelatedSuccessDoNotClearUntilOriginalInstanceSucceeds() {
        DataWorkflow wf = workflow(10L, 1L, 1L, 100L, 3001L);
        DolphinConfig cfg = target(1L, 100L);
        LocalDateTime t1 = LocalDateTime.of(2026, 12, 17, 2, 0, 0);
        LocalDateTime t2 = LocalDateTime.of(2026, 12, 17, 2, 5, 0);
        LocalDateTime t3 = LocalDateTime.of(2026, 12, 17, 2, 10, 0);
        LocalDateTime t4 = LocalDateTime.of(2026, 12, 17, 2, 15, 0);
        LocalDateTime t5 = LocalDateTime.of(2026, 12, 17, 2, 20, 0);
        LocalDateTime t6 = LocalDateTime.of(2026, 12, 17, 2, 25, 0);

        // 首次失败 -> 发出一次事件
        service.recordObservation(wf, cfg, summary(500L, 3001L, "FAILURE", "2026-12-17 01:55:00", "2026-12-17 01:59:00"), t1);
        assertEquals(1, publishedEvents.size());
        assertEquals(t1, publishedEvents.get(0).firstFailedAt());

        // 重复同步同一失败 -> 不重复发事件
        service.recordObservation(wf, cfg, summary(500L, 3001L, "FAILURE", "2026-12-17 01:55:00", "2026-12-17 01:59:00"), t2);
        assertEquals(1, publishedEvents.size());

        // 原实例重跑中 -> 保留 firstFailedAt，不恢复
        service.recordObservation(wf, cfg, summary(500L, 3001L, "RUNNING_EXECUTION", "2026-12-17 01:55:00", null), t3);
        WorkflowRun running = runMapper.selectByIdentity(1L, 100L, 10L, 3001L, 500L);
        assertEquals("running", running.getState());
        assertEquals(t1, running.getFirstFailedAt());
        assertNull(running.getRecoveredAt());

        // 重跑再次失败 -> 不发新事件
        service.recordObservation(wf, cfg, summary(500L, 3001L, "FAILURE", "2026-12-17 01:55:00", "2026-12-17 02:14:00"), t4);
        assertEquals(1, publishedEvents.size());

        // 下一周期实例 501 成功 -> 不能清除实例 500 的失败
        service.recordObservation(wf, cfg, summary(501L, 3001L, "SUCCESS", "2026-12-17 02:16:00", "2026-12-17 02:19:00"), t5);
        WorkflowRun stillFailed = runMapper.selectByIdentity(1L, 100L, 10L, 3001L, 500L);
        assertEquals("failed", stillFailed.getState());
        assertNull(stillFailed.getRecoveredAt());

        // 原实例 500 核验成功 -> 标记 recoveredAt
        service.recordObservation(wf, cfg, summary(500L, 3001L, "SUCCESS", "2026-12-17 01:55:00", "2026-12-17 02:24:00"), t6);
        WorkflowRun recovered = runMapper.selectByIdentity(1L, 100L, 10L, 3001L, 500L);
        assertEquals("success", recovered.getState());
        assertEquals(t1, recovered.getFirstFailedAt());
        assertEquals(t6, recovered.getRecoveredAt());
        assertEquals(1, publishedEvents.size());

        // 恢复后再次失败 -> 新失败起点，发出第二次事件
        LocalDateTime t7 = LocalDateTime.of(2026, 12, 17, 2, 30, 0);
        service.recordObservation(wf, cfg, summary(500L, 3001L, "FAILURE", "2026-12-17 01:55:00", "2026-12-17 02:29:00"), t7);
        WorkflowRun relapsed = runMapper.selectByIdentity(1L, 100L, 10L, 3001L, 500L);
        assertEquals("failed", relapsed.getState());
        assertEquals(t7, relapsed.getFirstFailedAt());
        assertNull(relapsed.getRecoveredAt());
        assertEquals(2, publishedEvents.size());
        assertEquals(t7, publishedEvents.get(1).firstFailedAt());
    }

    @Test
    void outOfOrderStaleAndMismatchedWorkflowCodeCannotOverwriteOrFalseRecover() {
        DataWorkflow wf = workflow(10L, 1L, 1L, 100L, 3001L);
        DolphinConfig cfg = target(1L, 100L);
        LocalDateTime t1 = LocalDateTime.of(2026, 12, 17, 3, 0, 0);
        LocalDateTime t2 = LocalDateTime.of(2026, 12, 17, 3, 10, 0);

        // 先收到较新的失败观测
        service.recordObservation(wf, cfg, summary(600L, 3001L, "FAILURE", "2026-12-17 02:50:00", "2026-12-17 02:58:00"), t2);

        // 乱序到达的旧观测（更早 observedAt，即使是 SUCCESS）必须被拒绝
        service.recordObservation(wf, cfg, summary(600L, 3001L, "SUCCESS", "2026-12-17 02:50:00", "2026-12-17 02:59:00"), t1);
        WorkflowRun afterOlderObserved = runMapper.selectByIdentity(1L, 100L, 10L, 3001L, 600L);
        assertEquals("failed", afterOlderObserved.getState());
        assertNull(afterOlderObserved.getRecoveredAt());

        // 即使 observedAt 更新，但 endTime 倒退的旧响应也不能覆盖
        LocalDateTime t3 = LocalDateTime.of(2026, 12, 17, 3, 15, 0);
        service.recordObservation(wf, cfg, summary(600L, 3001L, "SUCCESS", "2026-12-17 02:50:00", "2026-12-17 02:55:00"), t3);
        WorkflowRun afterOlderEnd = runMapper.selectByIdentity(1L, 100L, 10L, 3001L, 600L);
        assertEquals("failed", afterOlderEnd.getState());
        assertNull(afterOlderEnd.getRecoveredAt());

        // workflowCode 不匹配的目标核验失败必须被拒绝
        assertTrue(service.recordObservation(
                wf, cfg, summary(600L, 9999L, "SUCCESS", "2026-12-17 02:50:00", "2026-12-17 03:14:00"), t3).isEmpty());
        WorkflowRun afterMismatch = runMapper.selectByIdentity(1L, 100L, 10L, 3001L, 600L);
        assertEquals("failed", afterMismatch.getState());
        assertNull(afterMismatch.getRecoveredAt());
    }

    @Test
    void cacheClearDoesNotDeleteOrRecoverWorkflowRuns() {
        DataWorkflow wf = workflow(10L, 1L, 9L, 900L, 3001L);
        DolphinConfig legacyTarget = target(9L, 900L);
        when(dolphinSchedulerService.target(wf)).thenReturn(legacyTarget);

        WorkflowInstanceCacheMapper cacheMapper = mock(WorkflowInstanceCacheMapper.class);
        WorkflowInstanceCacheService cacheService = new WorkflowInstanceCacheService(cacheMapper, service);

        LocalDateTime t1 = LocalDateTime.of(2026, 12, 17, 4, 0, 0);
        cacheService.replaceCache(wf, legacyTarget,
                List.of(summary(700L, 3001L, "FAILURE", "2026-12-17 03:50:00", "2026-12-17 03:55:00")), t1);

        // 缓存替换为空或直接清空缓存，只删 workflow_instance_cache，不影响 workflow_run
        cacheService.replaceCache(wf, List.of());
        cacheService.deleteByWorkflowId(10L);

        WorkflowRun stored = runMapper.selectByIdentity(9L, 900L, 10L, 3001L, 700L);
        assertNotNull(stored);
        assertEquals("failed", stored.getState());
        assertEquals(t1, stored.getFirstFailedAt());
        assertNull(stored.getRecoveredAt());
    }

    @Test
    void manualActionRequeriesVerifiedInstanceAndWritesRunState() {
        DataWorkflow wf = workflow(10L, 1L, 9L, 900L, 3001L);
        DolphinConfig legacyTarget = target(9L, 900L);
        DataWorkflowMapper workflowMapper = mock(DataWorkflowMapper.class);
        when(workflowMapper.selectById(10L)).thenReturn(wf);
        when(dolphinSchedulerService.target(wf)).thenReturn(legacyTarget);

        LocalDateTime t1 = LocalDateTime.of(2026, 12, 17, 5, 0, 0);
        service.recordObservation(wf, legacyTarget,
                summary(800L, 3001L, "FAILURE", "2026-12-17 04:50:00", "2026-12-17 04:55:00"), t1);

        when(dolphinSchedulerService.fetchVerifiedInstanceAtTarget(legacyTarget, 3001L, 800L))
                .thenReturn(summary(800L, 3001L, "RUNNING_EXECUTION", "2026-12-17 04:50:00", null));

        WorkflowExecutionMonitorService monitor = new WorkflowExecutionMonitorService(
                workflowMapper, null, null, null, dolphinSchedulerService, null, service);
        monitor.executeInstance(10L, 800L, WorkflowInstanceAction.START_FAILURE_TASK_PROCESS, null);

        verify(dolphinSchedulerService).executeInstanceAtTarget(
                legacyTarget, 3001L, 800L, WorkflowInstanceAction.START_FAILURE_TASK_PROCESS, null);
        verify(dolphinSchedulerService).fetchVerifiedInstanceAtTarget(legacyTarget, 3001L, 800L);
        WorkflowRun updated = runMapper.selectByIdentity(9L, 900L, 10L, 3001L, 800L);
        assertEquals("running", updated.getState());
        assertEquals(t1, updated.getFirstFailedAt());
        assertNull(updated.getRecoveredAt());
    }

    @Test
    void concurrentInterleavedFailureObservationsEmitExactlyOneEvent() throws Exception {
        DataWorkflow wf = workflow(10L, 1L, 1L, 100L, 3001L);
        DolphinConfig cfg = target(1L, 100L);
        LocalDateTime t0 = LocalDateTime.of(2026, 12, 17, 6, 0, 0);
        LocalDateTime t1 = LocalDateTime.of(2026, 12, 17, 6, 1, 0);
        LocalDateTime t2 = LocalDateTime.of(2026, 12, 17, 6, 2, 0);

        // 先写入 running 态
        service.recordObservation(wf, cfg, summary(900L, 3001L, "RUNNING_EXECUTION", "2026-12-17 05:55:00", null), t0);
        assertTrue(publishedEvents.isEmpty());

        CountDownLatch bothReadRunning = new CountDownLatch(2);
        CountDownLatch earlierCommitted = new CountDownLatch(1);
        AtomicInteger concurrentReads = new AtomicInteger(0);

        when(runMapper.selectByIdentity(1L, 100L, 10L, 3001L, 900L)).thenAnswer(inv -> {
            WorkflowRun snapshot;
            synchronized (store) {
                WorkflowRun found = store.get(WorkflowRunService.identityKey(1L, 100L, 10L, 3001L, 900L));
                snapshot = found == null ? null : copyOf(found);
            }
            if (concurrentReads.incrementAndGet() <= 2) {
                bothReadRunning.countDown();
                assertTrue(bothReadRunning.await(5, TimeUnit.SECONDS));
            }
            return snapshot;
        });

        when(runMapper.updateObservationIfFresher(any(WorkflowRun.class), any(), any())).thenAnswer(inv -> {
            WorkflowRun incoming = inv.getArgument(0);
            LocalDateTime expectedObservedAt = inv.getArgument(1);
            String expectedState = inv.getArgument(2);
            if (t2.equals(incoming.getObservedAt()) && t0.equals(expectedObservedAt)) {
                assertTrue(earlierCommitted.await(5, TimeUnit.SECONDS));
            }
            int updated;
            synchronized (store) {
                WorkflowRun target = store.values().stream()
                        .filter(r -> r.getId().equals(incoming.getId()))
                        .findFirst().orElse(null);
                if (target == null
                        || !Objects.equals(target.getObservedAt(), expectedObservedAt)
                        || !Objects.equals(target.getState(), expectedState)
                        || target.getObservedAt().isAfter(incoming.getObservedAt())) {
                    updated = 0;
                } else {
                    target.setState(incoming.getState());
                    target.setStartTime(incoming.getStartTime());
                    target.setEndTime(incoming.getEndTime());
                    target.setScheduleTime(incoming.getScheduleTime());
                    target.setDurationMs(incoming.getDurationMs());
                    target.setTriggerType(incoming.getTriggerType());
                    target.setObservedAt(incoming.getObservedAt());
                    target.setFirstFailedAt(incoming.getFirstFailedAt());
                    target.setRecoveredAt(incoming.getRecoveredAt());
                    updated = 1;
                }
            }
            if (t1.equals(incoming.getObservedAt()) && updated == 1) {
                earlierCommitted.countDown();
            }
            return updated;
        });

        WorkflowInstanceSummary failure = summary(900L, 3001L, "FAILURE", "2026-12-17 05:55:00", "2026-12-17 06:00:30");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = pool.submit(() -> service.recordObservation(wf, cfg, failure, t1));
            Future<?> second = pool.submit(() -> service.recordObservation(wf, cfg, failure, t2));
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, publishedEvents.size());
        assertEquals(t1, publishedEvents.get(0).firstFailedAt());
        WorkflowRun finalRow = runMapper.selectByIdentity(1L, 100L, 10L, 3001L, 900L);
        assertEquals("failed", finalRow.getState());
        assertEquals(t2, finalRow.getObservedAt());
        assertEquals(t1, finalRow.getFirstFailedAt());
        assertNull(finalRow.getRecoveredAt());
    }

    @Test
    void toRunComputesDurationFromStartAndEndWhenReportedDurationMissingOrZero() {
        DataWorkflow wf = workflow(10L, 1L, 1L, 100L, 3001L);
        DolphinConfig cfg = target(1L, 100L);
        LocalDateTime now = LocalDateTime.of(2026, 12, 17, 7, 0, 0);

        WorkflowInstanceSummary zeroReported = WorkflowInstanceSummary.builder()
                .instanceId(910L)
                .workflowCode(3001L)
                .state("SUCCESS")
                .commandType("SCHEDULER")
                .startTime("2026-12-17 06:50:00")
                .endTime("2026-12-17 06:55:00")
                .durationMs(0L)
                .build();
        WorkflowRun fromZero = service.recordObservation(wf, cfg, zeroReported, now).orElseThrow();
        assertEquals(300_000L, fromZero.getDurationMs());

        WorkflowInstanceSummary nullReported = WorkflowInstanceSummary.builder()
                .instanceId(911L)
                .workflowCode(3001L)
                .state("SUCCESS")
                .commandType("SCHEDULER")
                .startTime("2026-12-17 06:50:00")
                .endTime("2026-12-17 06:51:30")
                .durationMs(null)
                .build();
        WorkflowRun fromNull = service.recordObservation(wf, cfg, nullReported, now).orElseThrow();
        assertEquals(90_000L, fromNull.getDurationMs());

        WorkflowInstanceSummary runningNoEnd = WorkflowInstanceSummary.builder()
                .instanceId(912L)
                .workflowCode(3001L)
                .state("RUNNING_EXECUTION")
                .commandType("MANUAL")
                .startTime("2026-12-17 06:55:00")
                .endTime(null)
                .durationMs(0L)
                .build();
        WorkflowRun running = service.recordObservation(wf, cfg, runningNoEnd, now).orElseThrow();
        assertNull(running.getDurationMs());
    }
}
