package com.onedata.portal.service.backup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.onedata.portal.dto.workflow.WorkflowInstanceSummary;
import com.onedata.portal.entity.BackupPause;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.BackupPauseMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.RestoreWorkflowMapper;
import com.onedata.portal.service.DolphinSchedulerService;
import java.util.*;
import org.junit.jupiter.api.Test;

class RestoreProtectionServiceTest {
    private final RestoreWorkflowMapper rows = mock(RestoreWorkflowMapper.class);
    private final DataWorkflowMapper workflows = mock(DataWorkflowMapper.class);
    private final BackupPauseMapper pauses = mock(BackupPauseMapper.class);
    private final DolphinSchedulerService scheduler = mock(DolphinSchedulerService.class);
    private final RestoreProtectionService service = new RestoreProtectionService(rows, workflows, pauses, scheduler);
    private final DolphinConfig target = new DolphinConfig();
    private final List<BackupPause> stored = new ArrayList<>();

    private DataWorkflow wf(long id, String name, String scheduleState) {
        var w = new DataWorkflow();
        w.setId(id); w.setWorkflowName(name); w.setWorkflowCode(id * 10); w.setDolphinScheduleId(id * 100); w.setScheduleState(scheduleState);
        when(workflows.selectById(id)).thenReturn(w);
        when(scheduler.target(w)).thenReturn(target);
        return w;
    }

    private RestoreWorkflowMapper.Row row(long workflowId, String type, String task) {
        var r = new RestoreWorkflowMapper.Row();
        r.setWorkflowId(workflowId); r.setRelationType(type); r.setTaskName(task); r.setSpaceId(11L);
        return r;
    }

    @Test
    void pausesOnlyOnlineSchedulesAndResumesOnlyThoseAndBlocksNewRuns() {
        var online = wf(1, "wf_load", "ONLINE");
        var offline = wf(2, "wf_report", "OFFLINE");
        when(rows.directWorkflows(2L, "sales", "orders")).thenReturn(List.of(row(1, "write", "load_orders"), row(2, "read", "report")));
        when(pauses.insert(any())).thenAnswer(inv -> { stored.add(inv.getArgument(0)); return 1; });
        when(pauses.listByRun(100L)).thenAnswer(inv -> stored);

        var affected = service.affected(2L, "sales", "orders");
        assertEquals(List.of("load_orders"), affected.get(0).writers());
        assertEquals(List.of("report"), affected.get(1).readers());
        service.pause(100L, affected);
        verify(scheduler).offlineWorkflowScheduleAtTarget(target, 100L);
        verify(scheduler, never()).offlineWorkflowScheduleAtTarget(target, 200L);
        assertEquals("OFFLINE", online.getScheduleState());

        // 保护中拒绝新的执行
        when(pauses.countByWorkflow(1L)).thenReturn(1L);
        assertThrows(BusinessException.class, () -> service.requireNotProtected(1L));

        stored.forEach(p -> p.setPauseState(BackupPause.DONE));
        assertEquals(List.of(), service.resume(100L));
        verify(scheduler).onlineWorkflowScheduleAtTarget(target, 100L);
        verify(scheduler, never()).onlineWorkflowScheduleAtTarget(target, 200L);
        assertEquals("ONLINE", online.getScheduleState());
        assertEquals("OFFLINE", offline.getScheduleState(), "原本停用的保持停用");
        verify(pauses).delete(100L, 1L);
        verify(pauses).delete(100L, 2L);
    }

    @Test
    void runningOrUnknownInstancesBlockAndAFailedPauseIsUndone() {
        wf(1, "wf_load", "ONLINE");
        var affected = List.of(new RestoreProtectionService.Affected(1L, "wf_load", 11L, List.of(), List.of(), true));
        when(scheduler.listWorkflowInstancesAtTarget(eq(target), eq(10L), anyInt()))
                .thenReturn(List.of(WorkflowInstanceSummary.builder().state("RUNNING_EXECUTION").build()))
                .thenThrow(new IllegalStateException("Dolphin 超时"));
        assertTrue(service.blockers(affected, 11L).get(0).contains("运行中"));
        assertTrue(service.blockers(affected, 11L).get(0).contains("查询工作流「wf_load」的运行状态失败"));

        // 暂停时 Dolphin 报错：撤销已做的暂停，抛出且不继续
        when(pauses.insert(any())).thenAnswer(inv -> { stored.add(inv.getArgument(0)); return 1; });
        when(pauses.listByRun(100L)).thenAnswer(inv -> List.copyOf(stored));
        when(pauses.delete(eq(100L), anyLong())).thenAnswer(inv -> { stored.removeIf(p -> p.getWorkflowId().equals(inv.getArgument(1))); return 1; });
        doThrow(new IllegalStateException("下线调度失败")).when(scheduler).offlineWorkflowScheduleAtTarget(target, 100L);
        assertThrows(BusinessException.class, () -> service.pause(100L, affected));
        verify(pauses).delete(100L, 1L);
        verify(scheduler, never()).onlineWorkflowScheduleAtTarget(any(), anyLong());
    }
}
