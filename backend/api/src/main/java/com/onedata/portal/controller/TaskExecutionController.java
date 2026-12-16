package com.onedata.portal.controller;

import com.onedata.portal.service.SpaceAccessService;
import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.execution.TaskInstanceLogChunk;
import com.onedata.portal.dto.execution.WorkflowExecutionPage;
import com.onedata.portal.dto.execution.WorkflowInstanceAction;
import com.onedata.portal.dto.execution.WorkflowTaskInstanceExecution;
import com.onedata.portal.service.WorkflowExecutionMonitorService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.web.bind.annotation.*;

import java.util.List;

/** 任务执行监控控制器 */
@Slf4j
@RestController
@RequestMapping("/v1/executions")
@RequiredArgsConstructor
public class TaskExecutionController {

    private final SpaceAccessService spaces;

    private final WorkflowExecutionMonitorService workflowExecutionMonitorService;

    /**
     * Unified workflow-instance monitor for both platform and Dolphin scheduled executions.
     * Statistics and records are calculated from the same snapshot.
     *
     * <p>Without {@code workflowId} this returns the most recent instances across every workflow;
     * with it, the instances of that one workflow. There is no time-range filter — the monitor is a
     * recent-executions view.
     */
    @GetMapping("/workflow-instances")
    public Result<WorkflowExecutionPage> getWorkflowInstances(
            @RequestParam(required = false) Long spaceId,
            @RequestParam(required = false) Long workflowId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "false") boolean refresh,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "10") Integer pageSize) {
        if (workflowId != null) SpaceAccessService.match(spaces.workflow(workflowId, false), spaceId);
        return Result.success(
                workflowExecutionMonitorService.listWorkflowInstances(
                        spaces.readable(spaceId), workflowId, status, refresh, pageNum, pageSize));
    }

    @PostMapping("/workflows/{workflowId}/instances/{instanceId}/execute")
    public Result<Void> executeInstance(
            @PathVariable long workflowId,
            @PathVariable long instanceId,
            @RequestParam WorkflowInstanceAction action,
            @RequestParam(required = false) Long taskCode) {
        spaces.workflow(workflowId, true);
        workflowExecutionMonitorService.executeInstance(workflowId, instanceId, action, taskCode);
        return Result.success();
    }

    /** Load task instances only when a workflow-instance row is expanded. */
    @GetMapping("/workflows/{workflowId}/instances/{instanceId}/tasks")
    public Result<List<WorkflowTaskInstanceExecution>> getWorkflowTaskInstances(
            @PathVariable Long workflowId, @PathVariable Long instanceId) {
        spaces.workflow(workflowId, false);
        return Result.success(
                workflowExecutionMonitorService.listTaskInstances(workflowId, instanceId));
    }

    @GetMapping("/workflows/{workflowId}/task-instances/{taskInstanceId}/log")
    public Result<TaskInstanceLogChunk> getTaskInstanceLog(
            @PathVariable long workflowId,
            @PathVariable long taskInstanceId,
            @RequestParam long instanceId,
            @RequestParam(defaultValue = "0") int skipLineNum,
            @RequestParam(required = false) Integer limit) {
        spaces.workflow(workflowId, false);
        return Result.success(workflowExecutionMonitorService.getTaskInstanceLog(
                workflowId, instanceId, taskInstanceId, skipLineNum, limit));
    }
}
