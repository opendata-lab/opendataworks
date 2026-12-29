package com.onedata.portal.controller;

import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.dto.task.BatchSyncWizard.*;
import com.onedata.portal.service.BatchSyncWizardService;
import com.onedata.portal.service.OperationAuditService;
import com.onedata.portal.service.SpaceAccessService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.onedata.auth.annotation.RequireAuth;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.dto.PageResult;
import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.TaskDefinitionRequest;
import com.onedata.portal.dto.task.TaskLineageResponse;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.service.DataTaskService;
import com.onedata.portal.service.DolphinSchedulerService;

import lombok.Data;
import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/** 任务管理 Controller */
@RestController
@RequestMapping("/v1/tasks")
@RequiredArgsConstructor
public class DataTaskController {

    private final SpaceAccessService spaces;

    @ModelAttribute
    void checkRequestedSpace(@PathVariable(required = false) Long id) {
        if (id != null) spaces.task(id);
    }

    private final DataTaskService dataTaskService;
    private final DolphinSchedulerService dolphinSchedulerService;
    private final com.onedata.portal.service.DataTableService tables;

    private final BatchSyncWizardService wizard;

    @RequireAuth
    @GetMapping("/batch-sync/candidates")
    public Result<List<Candidate>> candidates(@RequestParam Long spaceId, @RequestParam Long sourceId,
                                              @RequestParam String db) {
        return Result.success(wizard.candidates(spaceId, sourceId, db));
    }

    @RequireAuth
    @PostMapping("/batch-sync/preview")
    public Result<Preview> preview(@RequestParam Long spaceId, @RequestBody Request request) {
        return Result.success(wizard.preview(spaceId, request));
    }

    @RequireAuth
    @AuditOperation(category = OperationAuditService.CAT_WORKFLOW, action = "BATCH_SYNC_GENERATE", objectType = "WORKFLOW")
    @PostMapping("/batch-sync/generate")
    public Result<Generated> generate(@RequestParam Long spaceId, @RequestBody Request request) {
        var audit = OperationAuditContext.active();
        if (audit != null) {
            long count = request.rows() == null ? 0 : request.rows().stream()
                    .filter(row -> row != null && Boolean.TRUE.equals(row.selected())).count();
            audit.space(spaceId, spaces.spaceNames().get(spaceId)).putSummary("selectedCount", count);
        }
        var result = wizard.generate(spaceId, request);
        if (audit != null) {
            audit.putSummary("taskIds", result.created().stream().map(Outcome::taskId).toList())
                    .putSummary("workflowId", result.workflowId());
            if (result.workflowId() != null)
                audit.object("WORKFLOW", result.workflowId().toString(), request.newWorkflowName() != null
                        ? request.newWorkflowName() : spaces.verifiedWorkflowName(result.workflowId(), spaceId));
        }
        return Result.success(result);
    }

    /** 分页查询任务列表 */
    @RequireAuth
    @GetMapping
    public Result<PageResult<DataTask>> list(
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String taskType,
            @RequestParam(required = false) String dolphinNodeType,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String taskName,
            @RequestParam(required = false) Long workflowId,
            @RequestParam(required = false) Long upstreamTaskId,
            @RequestParam(required = false) Long downstreamTaskId,
            @RequestParam(required = false) Long spaceId) {
        Page<DataTask> page =
                dataTaskService.list(
                        pageNum,
                        pageSize,
                        taskType,
                        dolphinNodeType,
                        status,
                        taskName,
                        workflowId,
                        upstreamTaskId,
                        downstreamTaskId, spaceId);
        return Result.success(PageResult.of(page.getTotal(), page.getRecords()));
    }

    /** 检查任务名称是否存在 */
    @GetMapping("/check-task-name")
    public Result<Boolean> checkTaskName(
            @RequestParam String taskName, @RequestParam(required = false) Long excludeId,
            @RequestParam(required = false) Long spaceId) {
        boolean exists = dataTaskService.isTaskNameExists(taskName, excludeId, spaceId);
        return Result.success(exists);
    }

    /** 根据ID获取任务详情 */
    @GetMapping("/{id}")
    public Result<DataTask> getById(@PathVariable Long id) {
        return Result.success(dataTaskService.getById(id));
    }

    /** 创建任务 */
    @RequireAuth
    @PostMapping
    public Result<DataTask> create(@RequestBody TaskCreateRequest request) {
        // 设置创建者为当前用户
        String userId = PrincipalContextHolder.getCurrentUserId();
        request.getTask().setOwner(userId);
        if (request.getSpaceId() != null) {
            SpaceAccessService.match(request.getSpaceId(), request.getTask().getSpaceId());
            request.getTask().setSpaceId(request.getSpaceId());
        }
        requireVisibleLineage(request.getInputTableIds(), request.getOutputTableIds());
        DataTask task =
                dataTaskService.create(
                        request.getTask(), request.getInputTableIds(), request.getOutputTableIds());
        return Result.success(task);
    }

    /** 更新任务 */
    @RequireAuth
    @PutMapping("/{id}")
    public Result<DataTask> update(@PathVariable Long id, @RequestBody TaskUpdateRequest request) {
        requireVisibleLineage(request.getInputTableIds(), request.getOutputTableIds());
        DataTask updatedTask = dataTaskService.updateFromRequest(id, request);
        return Result.success(updatedTask);
    }

    /** 门户保存只能引用当前用户看得到的表（界面只列可见表，这里拦住手工构造的请求）。 */
    private void requireVisibleLineage(List<Long> inputTableIds, List<Long> outputTableIds) {
        java.util.stream.Stream.of(inputTableIds, outputTableIds)
                .filter(java.util.Objects::nonNull).flatMap(List::stream)
                .filter(java.util.Objects::nonNull).distinct()
                .forEach(tableId -> tables.requireVisible(tableId, null));
    }

    /** 执行整个工作流（包含所有依赖关系） */

    /** 删除任务 */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        dataTaskService.delete(id);
        return Result.success();
    }

    /** 获取任务最近一次执行状态 */

    /** 获取 DolphinScheduler Web UI 配置 */
    @GetMapping("/config/dolphin-webui")
    public Result<Map<String, String>> getDolphinWebuiConfig(
            @RequestParam(required = false) Long dolphinConfigId,
            @RequestParam(required = false) Long workflowId,
            @RequestParam(required = false) Long spaceId) {
        var target = spaces.optionTarget(dolphinSchedulerService, spaceId, workflowId, dolphinConfigId);
        String webuiUrl = dolphinSchedulerService.getWebuiBaseUrlAtTarget(target);
        return Result.success(Collections.singletonMap("webuiUrl", webuiUrl));
    }

    /** 获取任务的血缘关系（输入表和输出表） */
    @GetMapping("/{id}/lineage")
    public Result<TaskLineageResponse> getTaskLineage(@PathVariable Long id) {
        spaces.current();
        TaskLineageResponse lineage = dataTaskService.getTaskLineage(id);
        // Do not silently truncate the full lists an editor would write back.
        java.util.stream.Stream.concat(lineage.getInputTableIds().stream(), lineage.getOutputTableIds().stream())
                .distinct().forEach(tableId -> tables.requireVisible(tableId, null));
        return Result.success(lineage);
    }

    /** 任务创建请求 */
    @Data
    public static class TaskCreateRequest {
        private Long spaceId;
        private DataTask task;
        private List<Long> inputTableIds;
        private List<Long> outputTableIds;
    }

    /** 任务更新请求（复用 TaskDefinitionRequest，通过 task 映射键区分 workflowId 省略与显式 null） */
    public static class TaskUpdateRequest extends TaskDefinitionRequest {}
}
