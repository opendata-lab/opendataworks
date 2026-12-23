package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.portal.dto.workflow.WorkflowBackfillRequest;
import com.onedata.portal.dto.workflow.WorkflowSchedulerEngineRequest;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.TaskExecutionLog;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.TaskExecutionLogMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;



/**
 * 工作流运行触发服务
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowExecutionService {

    private final SpaceAccessService spaces;

    private final DataWorkflowMapper dataWorkflowMapper;
    private final WorkflowTaskRelationMapper workflowTaskRelationMapper;
    private final TaskExecutionLogMapper taskExecutionLogMapper;
    private final DolphinSchedulerService dolphinSchedulerService;
    private final RuntimeBindingLock runtimeBindingLock;

    /** 表恢复期间的读写保护（恢复结束前拒绝新的执行）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.onedata.portal.service.backup.RestoreProtectionService restoreProtection;

    private void requireNotRestoring(Long workflowId) {
        if (restoreProtection != null) restoreProtection.requireNotProtected(workflowId);
    }

    public String executeWorkflow(Long workflowId) {
        requireNotRestoring(workflowId);
        DataWorkflow workflow = dataWorkflowMapper.selectById(workflowId);
        if (workflow == null) {
            throw new IllegalArgumentException("Workflow not found: " + workflowId);
        }
        spaces.require(workflow.getSpaceId(), true);
        Long workflowCode = workflow.getWorkflowCode();
        if (workflowCode == null || workflowCode <= 0) {
            throw new IllegalStateException("工作流尚未部署或缺少 Dolphin 编码");
        }
        if (!"online".equalsIgnoreCase(workflow.getStatus())) {
            throw new IllegalStateException("工作流未上线，请先上线后再执行");
        }
        TaskExecutionLog executionLog = createWorkflowExecutionLog(workflow, "manual");
        try {
            String executionId = dolphinSchedulerService.startProcessInstanceAtTarget(
                    dolphinSchedulerService.target(workflow),
                    workflowCode,
                    null,
                    workflow.getWorkflowName());
            if (executionLog != null) {
                executionLog.setExecutionId(executionId);
                executionLog.setStatus("running");
                taskExecutionLogMapper.updateById(executionLog);
            }
            return executionId;
        } catch (RuntimeException ex) {
            markExecutionFailed(executionLog, ex);
            throw ex;
        }
    }

    public String backfillWorkflow(Long workflowId, WorkflowBackfillRequest request) {
        requireNotRestoring(workflowId);
        DataWorkflow workflow = dataWorkflowMapper.selectById(workflowId);
        if (workflow == null) {
            throw new IllegalArgumentException("Workflow not found: " + workflowId);
        }
        spaces.require(workflow.getSpaceId(), true);
        if (request != null) SpaceAccessService.match(workflow.getSpaceId(), request.getSpaceId());
        Long workflowCode = workflow.getWorkflowCode();
        if (workflowCode == null || workflowCode <= 0) {
            throw new IllegalStateException("工作流尚未部署或缺少 Dolphin 编码");
        }
        if (!"online".equalsIgnoreCase(workflow.getStatus())) {
            throw new IllegalStateException("工作流未上线，请先上线后再补数");
        }
        // 先校验再落日志，避免被拒的请求在 task_execution_log 留下垃圾行。
        WorkflowBackfillValidator.validate(request);

        TaskExecutionLog executionLog = createWorkflowExecutionLog(workflow, "backfill");
        try {
            String triggerId = dolphinSchedulerService.backfillProcessInstanceAtTarget(
                    dolphinSchedulerService.target(workflow), workflowCode, request);
            if (executionLog != null) {
                executionLog.setExecutionId(triggerId);
                executionLog.setStatus("running");
                taskExecutionLogMapper.updateById(executionLog);
            }
            return triggerId;
        } catch (RuntimeException ex) {
            markExecutionFailed(executionLog, ex);
            throw ex;
        }
    }

    public DataWorkflow switchSchedulerEngine(Long workflowId, WorkflowSchedulerEngineRequest request) {
        if (workflowId == null) {
            throw new IllegalArgumentException("workflowId 不能为空");
        }
        if (request == null || request.getDolphinConfigId() == null || request.getDolphinConfigId() <= 0) {
            throw new IllegalArgumentException("dolphinConfigId 不能为空");
        }
        // 兼容同一环境的重复提交，禁止通过此入口改绑。
        runtimeBindingLock.acquire();
        DataWorkflow workflow = dataWorkflowMapper.selectById(workflowId);
        if (workflow == null) {
            throw new IllegalArgumentException("Workflow not found: " + workflowId);
        }
        spaces.require(workflow.getSpaceId(), true);
        if (request != null) SpaceAccessService.match(workflow.getSpaceId(), request.getSpaceId());
        SpaceAccessService.match(workflow.getDolphinConfigId(), request.getDolphinConfigId());
        return workflow;
    }

    private TaskExecutionLog createWorkflowExecutionLog(DataWorkflow workflow, String triggerType) {
        Long workflowId = workflow.getId();
        Long taskId = resolveMonitorTaskId(workflowId);
        if (taskId == null) {
            log.warn("No task relation found for workflow {}, skip execution log creation", workflowId);
            return null;
        }
        spaces.checkTasks(workflow.getSpaceId(), java.util.List.of(taskId));
        TaskExecutionLog logRecord = new TaskExecutionLog();
        logRecord.setSpaceId(workflow.getSpaceId());
        logRecord.setTaskId(taskId);
        logRecord.setStatus("pending");
        logRecord.setStartTime(LocalDateTime.now());
        logRecord.setTriggerType(StringUtils.hasText(triggerType) ? triggerType : "manual");
        taskExecutionLogMapper.insert(logRecord);
        return logRecord;
    }

    private void markExecutionFailed(TaskExecutionLog executionLog, RuntimeException ex) {
        if (executionLog == null) {
            return;
        }
        executionLog.setStatus("failed");
        executionLog.setEndTime(LocalDateTime.now());
        executionLog.setErrorMessage(ex.getMessage());
        taskExecutionLogMapper.updateById(executionLog);
    }

    private Long resolveMonitorTaskId(Long workflowId) {
        if (workflowId == null) {
            return null;
        }
        WorkflowTaskRelation relation = workflowTaskRelationMapper.selectOne(
                Wrappers.<WorkflowTaskRelation>lambdaQuery()
                        .eq(WorkflowTaskRelation::getWorkflowId, workflowId)
                        .orderByDesc(WorkflowTaskRelation::getIsEntry)
                        .orderByAsc(WorkflowTaskRelation::getId)
                        .last("LIMIT 1"));
        return relation != null ? relation.getTaskId() : null;
    }
}
