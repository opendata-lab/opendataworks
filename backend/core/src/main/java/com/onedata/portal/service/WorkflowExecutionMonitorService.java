package com.onedata.portal.service;

import com.onedata.portal.service.quality.QualityNodeRunService;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.portal.dto.dolphin.DolphinTaskInstance;
import com.onedata.portal.dto.execution.TaskInstanceLogChunk;
import com.onedata.portal.dto.execution.WorkflowExecutionPage;
import com.onedata.portal.dto.execution.WorkflowInstanceAction;
import com.onedata.portal.dto.execution.WorkflowInstanceExecution;
import com.onedata.portal.dto.execution.WorkflowTaskInstanceExecution;
import com.onedata.portal.dto.workflow.WorkflowInstanceSummary;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.TaskExecutionLog;
import com.onedata.portal.entity.WorkflowInstanceCache;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.TaskExecutionLogMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;



/**
 * Aggregates DolphinScheduler workflow instances and local platform trigger
 * records into the workflow-instance execution monitor.
 */
@Slf4j
@Service
public class WorkflowExecutionMonitorService {

    private static final int MAX_INSTANCES_PER_WORKFLOW = 100;
    private static final int DEFAULT_LOG_LIMIT = 1000;
    private static final int MAX_LOG_LIMIT = 5000;

    /**
     * 执行监控展示的是「最近执行」，不需要保证每个工作流都被公平采样。
     * 不指定工作流时按项目级查询取最近这么多条，调用次数与工作流数量无关。
     */
    private static final int RECENT_INSTANCE_WINDOW = 50;

    private final DataWorkflowMapper dataWorkflowMapper;
    private final WorkflowTaskRelationMapper workflowTaskRelationMapper;
    private final DataTaskMapper dataTaskMapper;
    private final TaskExecutionLogMapper executionLogMapper;
    private final DolphinSchedulerService dolphinSchedulerService;
    private final WorkflowInstanceCacheService workflowInstanceCacheService;
    private final WorkflowRunService workflowRunService;

    /** 表恢复期间的读写保护（恢复结束前拒绝新的执行）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.onedata.portal.service.backup.RestoreProtectionService restoreProtection;

    private void requireNotRestoring(Long workflowId) {
        if (restoreProtection != null) restoreProtection.requireNotProtected(workflowId);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private QualityNodeRunService qualityNodeRuns;

    public WorkflowExecutionMonitorService(DataWorkflowMapper dataWorkflowMapper, WorkflowTaskRelationMapper workflowTaskRelationMapper,
                                           DataTaskMapper dataTaskMapper, TaskExecutionLogMapper executionLogMapper,
                                           DolphinSchedulerService dolphinSchedulerService, WorkflowInstanceCacheService workflowInstanceCacheService) {
        this(dataWorkflowMapper, workflowTaskRelationMapper, dataTaskMapper, executionLogMapper,
                dolphinSchedulerService, workflowInstanceCacheService, null);
    }

    @Autowired
    public WorkflowExecutionMonitorService(DataWorkflowMapper dataWorkflowMapper, WorkflowTaskRelationMapper workflowTaskRelationMapper,
                                           DataTaskMapper dataTaskMapper, TaskExecutionLogMapper executionLogMapper,
                                           DolphinSchedulerService dolphinSchedulerService, WorkflowInstanceCacheService workflowInstanceCacheService,
                                           WorkflowRunService workflowRunService) {
        this.dataWorkflowMapper = dataWorkflowMapper;
        this.workflowTaskRelationMapper = workflowTaskRelationMapper;
        this.dataTaskMapper = dataTaskMapper;
        this.executionLogMapper = executionLogMapper;
        this.dolphinSchedulerService = dolphinSchedulerService;
        this.workflowInstanceCacheService = workflowInstanceCacheService;
        this.workflowRunService = workflowRunService;
    }

    public WorkflowExecutionPage listWorkflowInstances(Set<Long> readable, Long workflowId,
            String status,
            boolean refresh,
            int pageNum,
            int pageSize) {
        int resolvedPageNum = Math.max(pageNum, 1);
        int resolvedPageSize = Math.min(Math.max(pageSize, 1), 100);

        if (readable.isEmpty()) return emptyPage(resolvedPageNum, resolvedPageSize);
        List<DataWorkflow> workflows = dataWorkflowMapper.selectList(
                Wrappers.<DataWorkflow>lambdaQuery()
                        .in(DataWorkflow::getSpaceId, readable)
                        .eq(workflowId != null, DataWorkflow::getId, workflowId));
        if (CollectionUtils.isEmpty(workflows)) {
            return emptyPage(resolvedPageNum, resolvedPageSize);
        }

        // Web UI base URL 按 dolphinConfigId 记忆，避免逐工作流重复读配置。
        Map<Long, String> webuiBaseUrlCache = new HashMap<>();
        List<WorkflowInstanceExecution> snapshot;
        if (workflowId != null) {
            // 指定工作流：按 processDefinitionCode 服务端过滤，精确且只打一次 Dolphin。
            DataWorkflow workflow = workflows.get(0);
            Map<Long, List<TaskExecutionLog>> localLogsByWorkflow =
                    loadLocalLogsByWorkflow(workflows, MAX_INSTANCES_PER_WORKFLOW);
            snapshot = resolveWorkflowExecutions(
                    workflow,
                    localLogsByWorkflow.getOrDefault(workflow.getId(), Collections.emptyList()),
                    refresh,
                    webuiBaseUrlCache);
        } else {
            snapshot = resolveRecentExecutions(workflows, webuiBaseUrlCache);
        }

        List<WorkflowInstanceExecution> filtered = snapshot.stream()
                .filter(item -> !StringUtils.hasText(status) || status.equalsIgnoreCase(item.getStatus()))
                .sorted(Comparator.comparing(
                        WorkflowInstanceExecution::getStartTime,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .collect(Collectors.toList());

        Map<String, Object> statistics = calculateStatistics(filtered);
        int from = Math.min((resolvedPageNum - 1) * resolvedPageSize, filtered.size());
        int to = Math.min(from + resolvedPageSize, filtered.size());
        return WorkflowExecutionPage.builder()
                .total(filtered.size())
                .pageNum(resolvedPageNum)
                .pageSize(resolvedPageSize)
                .records(new ArrayList<>(filtered.subList(from, to)))
                .statistics(statistics)
                .build();
    }

    public List<WorkflowTaskInstanceExecution> listTaskInstances(Long workflowId, Long instanceId) {
        if (workflowId == null || instanceId == null) {
            throw new IllegalArgumentException("workflowId and instanceId are required");
        }
        DataWorkflow workflow = requireDeployedWorkflow(workflowId);
        List<DolphinTaskInstance> instances = dolphinSchedulerService.verifiedTasks(
                dolphinSchedulerService.target(workflow), workflow.getWorkflowCode(), instanceId);
        Map<Long, DataTask> taskByCode = loadWorkflowTasksByCode(workflow);
        var rows = instances.stream()
                .filter(Objects::nonNull)
                .map(instance -> mapTaskInstance(instance, taskByCode.get(instance.getTaskCode())))
                .sorted(Comparator
                        .comparing(WorkflowTaskInstanceExecution::getStartTime,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(WorkflowTaskInstanceExecution::getTaskInstanceId,
                                Comparator.nullsLast(Comparator.naturalOrder())))
                .collect(Collectors.toList());
        if (qualityNodeRuns != null) qualityNodeRuns.decorate(workflowId, instanceId, rows, taskByCode);
        return rows;
    }

    public void executeInstance(long workflowId, long instanceId, WorkflowInstanceAction action, Long taskCode) {
        if (instanceId <= 0 || (taskCode != null && taskCode <= 0) || action.isTaskAction() != (taskCode != null)) {
            throw new IllegalArgumentException("实例 ID 或任务编码与操作不匹配");
        }
        // 停止实例不受恢复保护限制；重跑、从失败处重跑、单跑节点都要等恢复结束
        if (action != WorkflowInstanceAction.STOP) requireNotRestoring(workflowId);
        DataWorkflow workflow = requireDeployedWorkflow(workflowId);
        if (action != WorkflowInstanceAction.STOP && !isOnline(workflow)) {
            throw new IllegalStateException("工作流未上线，请先上线后再执行");
        }
        DolphinConfig target = dolphinSchedulerService.target(workflow);
        dolphinSchedulerService.executeInstanceAtTarget(
                target, workflow.getWorkflowCode(), instanceId, action, taskCode);
        if (workflowRunService != null) {
            try {
                LocalDateTime observedAt = workflowRunService.now();
                WorkflowInstanceSummary verified = dolphinSchedulerService.fetchVerifiedInstanceAtTarget(
                        target, workflow.getWorkflowCode(), instanceId);
                workflowRunService.recordObservation(workflow, target, verified, observedAt);
            } catch (Exception ex) {
                log.warn("Failed to refresh workflow run after action {} for workflow {} instance {}: {}",
                        action, workflowId, instanceId, ex.getMessage());
            }
        }
    }

    public TaskInstanceLogChunk getTaskInstanceLog(
            long workflowId, long instanceId, long taskInstanceId, int skipLineNum, Integer limit) {
        if (skipLineNum < 0) {
            throw new IllegalArgumentException("skipLineNum must be non-negative");
        }
        if (limit != null && limit < 1) {
            throw new IllegalArgumentException("limit must be positive");
        }
        int pageLimit = limit == null ? DEFAULT_LOG_LIMIT : Math.min(limit, MAX_LOG_LIMIT);
        DataWorkflow workflow = requireDeployedWorkflow(workflowId);
        String content = dolphinSchedulerService.getTaskInstanceLogAtTarget(
                dolphinSchedulerService.target(workflow), workflow.getWorkflowCode(), instanceId, taskInstanceId, skipLineNum, pageLimit);

        // A final newline terminates the last line. Keep any actual blank lines in the count.
        int lines = content.isEmpty()
                ? 0
                : content.split("\\r?\\n", -1).length - (content.endsWith("\n") ? 1 : 0);
        if (skipLineNum == 0 && content.startsWith("[LOG-PATH]:")) {
            lines--;
        }
        // Dolphin 3.2.2 stops a chunk at about 64 KB (LogUtils.rollViewLogLines), so a chunk can hold
        // fewer lines than the limit before the end of the log. Only an empty chunk means the end.
        return new TaskInstanceLogChunk(content, skipLineNum + lines, lines > 0);
    }

    private boolean isOnline(DataWorkflow workflow) {
        return "online".equalsIgnoreCase(workflow.getStatus());
    }

    private DataWorkflow requireDeployedWorkflow(Long workflowId) {
        DataWorkflow workflow = dataWorkflowMapper.selectById(workflowId);
        if (workflow == null) {
            throw new IllegalArgumentException("Workflow not found: " + workflowId);
        }
        if (workflow.getWorkflowCode() == null || workflow.getWorkflowCode() <= 0) {
            throw new IllegalStateException("工作流尚未部署，无法读取 Dolphin 任务实例");
        }
        return workflow;
    }

    private List<WorkflowInstanceExecution> resolveWorkflowExecutions(DataWorkflow workflow,
            List<TaskExecutionLog> localLogs,
            boolean refresh,
            Map<Long, String> webuiBaseUrlCache) {
        List<RuntimeWorkflowInstance> runtimeInstances = new ArrayList<>();
        if (workflow.getWorkflowCode() != null && workflow.getWorkflowCode() > 0) {
            try {
                DolphinConfig target = dolphinSchedulerService.target(workflow);
                LocalDateTime observedAt = workflowRunService != null ? workflowRunService.now() : LocalDateTime.now();
                List<WorkflowInstanceSummary> summaries = dolphinSchedulerService.listWorkflowInstancesAtTarget(
                        target,
                        workflow.getWorkflowCode(),
                        MAX_INSTANCES_PER_WORKFLOW);
                workflowInstanceCacheService.replaceCache(workflow, target, summaries, observedAt);
                runtimeInstances = summaries.stream()
                        .map(summary -> RuntimeWorkflowInstance.fromSummary(summary, "dolphin"))
                        .collect(Collectors.toList());
            } catch (Exception ex) {
                log.warn("Failed to refresh workflow executions for workflow {} (refresh={}): {}",
                        workflow.getId(), refresh, ex.getMessage());
                runtimeInstances = workflowInstanceCacheService
                        .listRecent(workflow, MAX_INSTANCES_PER_WORKFLOW)
                        .stream()
                        .map(cache -> RuntimeWorkflowInstance.fromCache(cache, "cache"))
                        .collect(Collectors.toList());
            }
        }
        return mergeWithLocalLogs(workflow, runtimeInstances, localLogs, webuiBaseUrlCache);
    }

    /**
     * 不指定工作流时的取数路径：按环境和项目分组做项目级查询，取最近
     * {@link #RECENT_INSTANCE_WINDOW} 条，Dolphin 调用次数等于项目数量而非工作流数量。
     * 该路径只读不写缓存——缓存是 per-workflow 语义，由 WorkflowExecutionSyncJob 维护。
     */
    private List<WorkflowInstanceExecution> resolveRecentExecutions(List<DataWorkflow> workflows,
            Map<Long, String> webuiBaseUrlCache) {
        record Project(Long configId, Long projectCode) {}
        var groups = workflows.stream().filter(w -> w.getWorkflowCode() != null && w.getWorkflowCode() > 0)
                .collect(Collectors.groupingBy(w -> new Project(w.getDolphinConfigId(), w.getProjectCode())));
        Map<DataWorkflow, List<RuntimeWorkflowInstance>> runtimeByWorkflow = new LinkedHashMap<>();
        for (var group : groups.values()) {
            var byCode = group.stream().collect(Collectors.toMap(DataWorkflow::getWorkflowCode, w -> w));
            try {
                var target = dolphinSchedulerService.target(group.get(0));
                LocalDateTime observedAt = workflowRunService != null ? workflowRunService.now() : null;
                for (var summary : dolphinSchedulerService.listRecentProjectInstancesAtTarget(target, RECENT_INSTANCE_WINDOW)) {
                    DataWorkflow owner = byCode.get(summary.getWorkflowCode());
                    if (owner != null) {
                        if (workflowRunService != null) {
                            workflowRunService.recordObservation(owner, target, summary, observedAt);
                        }
                        runtimeByWorkflow.computeIfAbsent(owner, key -> new ArrayList<>())
                                .add(RuntimeWorkflowInstance.fromSummary(summary, "dolphin"));
                    }
                }
            } catch (Exception ex) {
                log.warn("Failed to list recent project instances: {}", ex.getMessage());
                var byId = group.stream().collect(Collectors.toMap(DataWorkflow::getId, w -> w));
                for (var cache : workflowInstanceCacheService.listRecentAcrossWorkflows(group, RECENT_INSTANCE_WINDOW)) {
                    DataWorkflow owner = byId.get(cache.getWorkflowId());
                    if (owner != null && Objects.equals(owner.getSpaceId(), cache.getSpaceId()))
                        runtimeByWorkflow.computeIfAbsent(owner, key -> new ArrayList<>())
                                .add(RuntimeWorkflowInstance.fromCache(cache, "cache"));
                }
            }
        }

        Map<Long, List<TaskExecutionLog>> localLogsByWorkflow =
                loadLocalLogsByWorkflow(workflows, RECENT_INSTANCE_WINDOW);
        List<WorkflowInstanceExecution> result = new ArrayList<>();
        Set<Long> coveredWorkflowIds = new HashSet<>();
        for (Map.Entry<DataWorkflow, List<RuntimeWorkflowInstance>> entry : runtimeByWorkflow.entrySet()) {
            DataWorkflow owner = entry.getKey();
            coveredWorkflowIds.add(owner.getId());
            result.addAll(mergeWithLocalLogs(
                    owner,
                    entry.getValue(),
                    localLogsByWorkflow.getOrDefault(owner.getId(), Collections.emptyList()),
                    webuiBaseUrlCache));
        }
        // 提交 Dolphin 前失败、Dolphin 侧没有实例的平台记录，仍要在监控里可见。
        for (DataWorkflow workflow : workflows) {
            if (coveredWorkflowIds.contains(workflow.getId())) {
                continue;
            }
            List<TaskExecutionLog> localLogs =
                    localLogsByWorkflow.getOrDefault(workflow.getId(), Collections.emptyList());
            if (localLogs.isEmpty()) {
                continue;
            }
            result.addAll(mergeWithLocalLogs(
                    workflow, Collections.emptyList(), localLogs, webuiBaseUrlCache));
        }

        return result.stream()
                .sorted(Comparator.comparing(
                        WorkflowInstanceExecution::getStartTime,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(RECENT_INSTANCE_WINDOW)
                .collect(Collectors.toList());
    }

    /**
     * 把 Dolphin 运行实例与本地触发日志合并成一份展示快照：能按实例 ID 对上的补齐来源与错误信息；
     * 未对上的本地记录仅保留提交 Dolphin 前失败的记录——Dolphin 3.2.2 的 start-process-instance
     * 只返回异步 triggerCode 而非实例 ID（补数还会展开成多条实例），已提交运行由 Dolphin 实例反映状态，
     * 避免监控里出现一条永不更新的重复「运行中」行。
     */
    private List<WorkflowInstanceExecution> mergeWithLocalLogs(DataWorkflow workflow,
            List<RuntimeWorkflowInstance> runtimeInstances,
            List<TaskExecutionLog> localLogs,
            Map<Long, String> webuiBaseUrlCache) {
        Map<String, TaskExecutionLog> localByExternalId = localLogs.stream()
                .filter(logRecord -> StringUtils.hasText(logRecord.getExecutionId()))
                .collect(Collectors.toMap(
                        TaskExecutionLog::getExecutionId,
                        logRecord -> logRecord,
                        this::newerLocalLog,
                        LinkedHashMap::new));

        List<WorkflowInstanceExecution> result = new ArrayList<>();
        Set<Long> matchedLocalLogIds = new HashSet<>();
        for (RuntimeWorkflowInstance runtime : runtimeInstances) {
            String instanceKey = runtime.instanceId == null ? null : String.valueOf(runtime.instanceId);
            TaskExecutionLog localMatch = instanceKey == null ? null : localByExternalId.get(instanceKey);
            if (localMatch != null && localMatch.getId() != null) {
                matchedLocalLogIds.add(localMatch.getId());
            }
            result.add(mapRuntimeInstance(workflow, runtime, localMatch, webuiBaseUrlCache));
        }

        for (TaskExecutionLog localLog : localLogs) {
            if (localLog.getId() != null && matchedLocalLogIds.contains(localLog.getId())) {
                continue;
            }
            if (!isPreSubmitFailure(localLog)) {
                continue;
            }
            result.add(mapLocalExecution(workflow, localLog, webuiBaseUrlCache));
        }
        return result;
    }

    private boolean isPreSubmitFailure(TaskExecutionLog localLog) {
        return localLog != null
                && !StringUtils.hasText(localLog.getExecutionId())
                && "failed".equalsIgnoreCase(localLog.getStatus());
    }

    private Map<Long, List<TaskExecutionLog>> loadLocalLogsByWorkflow(List<DataWorkflow> workflows, int limit) {
        List<Long> workflowIds = workflows.stream()
                .map(DataWorkflow::getId)
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
        if (workflowIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<WorkflowTaskRelation> relations = workflowTaskRelationMapper.selectList(
                Wrappers.<WorkflowTaskRelation>lambdaQuery()
                        .in(WorkflowTaskRelation::getWorkflowId, workflowIds));
        if (relations.isEmpty()) {
            return Collections.emptyMap();
        }

        Map<Long, Long> workflowIdByTaskId = relations.stream()
                .filter(relation -> relation.getTaskId() != null && relation.getWorkflowId() != null)
                .collect(Collectors.toMap(
                        WorkflowTaskRelation::getTaskId,
                        WorkflowTaskRelation::getWorkflowId,
                        (left, right) -> left));
        if (workflowIdByTaskId.isEmpty()) {
            return Collections.emptyMap();
        }
        List<TaskExecutionLog> logs = executionLogMapper.selectList(
                Wrappers.<TaskExecutionLog>lambdaQuery()
                        .in(TaskExecutionLog::getSpaceId, workflows.stream().map(DataWorkflow::getSpaceId).distinct().toList())
                        .in(TaskExecutionLog::getTaskId, workflowIdByTaskId.keySet())
                        .orderByDesc(TaskExecutionLog::getStartTime)
                        .last("LIMIT " + Math.max(limit, 1)));
        return logs.stream()
                .filter(logRecord -> workflowIdByTaskId.containsKey(logRecord.getTaskId()))
                .collect(Collectors.groupingBy(
                        logRecord -> workflowIdByTaskId.get(logRecord.getTaskId()),
                        LinkedHashMap::new,
                        Collectors.toList()));
    }

    private Map<Long, DataTask> loadWorkflowTasksByCode(DataWorkflow workflow) {
        Long workflowId = workflow.getId();
        List<WorkflowTaskRelation> relations = workflowTaskRelationMapper.selectList(
                Wrappers.<WorkflowTaskRelation>lambdaQuery()
                        .eq(WorkflowTaskRelation::getWorkflowId, workflowId));
        List<Long> taskIds = relations.stream()
                .map(WorkflowTaskRelation::getTaskId)
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
        if (taskIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return dataTaskMapper.selectBatchIds(taskIds).stream()
                .filter(task -> Objects.equals(task.getSpaceId(), workflow.getSpaceId()) && task.getDolphinTaskCode() != null)
                .collect(Collectors.toMap(
                        DataTask::getDolphinTaskCode,
                        task -> task,
                        (left, right) -> left,
                        LinkedHashMap::new));
    }

    private WorkflowInstanceExecution mapRuntimeInstance(DataWorkflow workflow,
            RuntimeWorkflowInstance runtime,
            TaskExecutionLog localMatch,
            Map<Long, String> webuiBaseUrlCache) {
        LocalDateTime startTime = runtime.startTime;
        LocalDateTime endTime = runtime.endTime;
        String triggerType = localMatch != null && StringUtils.hasText(localMatch.getTriggerType())
                ? DolphinExecutionMapper.mapTriggerType(localMatch.getTriggerType())
                : DolphinExecutionMapper.mapTriggerType(runtime.commandType);
        return WorkflowInstanceExecution.builder()
                .workflowId(workflow.getId())
                .workflowName(workflow.getWorkflowName())
                .workflowCode(workflow.getWorkflowCode())
                .workflowOnline(isOnline(workflow))
                .instanceId(runtime.instanceId)
                .localExecutionLogId(localMatch == null ? null : localMatch.getId())
                .status(DolphinExecutionMapper.mapStatus(runtime.state))
                .dolphinState(runtime.state)
                .commandType(runtime.commandType)
                .triggerType(triggerType)
                .source(localMatch == null ? "dolphin" : "platform")
                .executionSource(runtime.executionSource)
                .scheduleTime(runtime.scheduleTime)
                .startTime(startTime)
                .endTime(endTime)
                .durationSeconds(resolveWorkflowDurationSeconds(startTime, endTime, runtime.durationMs))
                .errorMessage(localMatch == null ? null : localMatch.getErrorMessage())
                .expandable(runtime.instanceId != null)
                .dolphinInstanceUrl(resolveInstanceUrl(workflow, runtime.instanceId, webuiBaseUrlCache))
                .build();
    }

    private WorkflowInstanceExecution mapLocalExecution(DataWorkflow workflow,
            TaskExecutionLog localLog,
            Map<Long, String> webuiBaseUrlCache) {
        Long instanceId = parseLong(localLog.getExecutionId());
        return WorkflowInstanceExecution.builder()
                .workflowId(workflow.getId())
                .workflowName(workflow.getWorkflowName())
                .workflowCode(workflow.getWorkflowCode())
                .workflowOnline(isOnline(workflow))
                .instanceId(instanceId)
                .localExecutionLogId(localLog.getId())
                .status(localLog.getStatus())
                .triggerType(DolphinExecutionMapper.mapTriggerType(localLog.getTriggerType()))
                .source("platform")
                .executionSource("local")
                .startTime(localLog.getStartTime())
                .endTime(localLog.getEndTime())
                .durationSeconds(localLog.getDurationSeconds())
                .errorMessage(localLog.getErrorMessage())
                .expandable(instanceId != null
                        && workflow.getWorkflowCode() != null
                        && workflow.getWorkflowCode() > 0)
                .dolphinInstanceUrl(resolveInstanceUrl(workflow, instanceId, webuiBaseUrlCache))
                .build();
    }

    /**
     * 解析实例详情深链。Web UI 地址按 dolphinConfigId 记忆，同一配置下的工作流只读一次配置；
     * 读取失败时记为空串，后续同一配置不再重试。
     */
    String resolveInstanceUrl(DataWorkflow workflow,
            Long instanceId,
            Map<Long, String> webuiBaseUrlCache) {
        if (instanceId == null || workflow.getProjectCode() == null || workflow.getWorkflowCode() == null) {
            return null;
        }
        String baseUrl = webuiBaseUrlCache.computeIfAbsent(workflow.getDolphinConfigId(), configId -> {
            try {
                String resolved = dolphinSchedulerService.getWebuiBaseUrlAtTarget(dolphinSchedulerService.target(workflow));
                return resolved == null ? "" : resolved;
            } catch (Exception ex) {
                log.warn("Failed to resolve Dolphin WebUI base url for config {}: {}",
                        configId, ex.getMessage());
                return "";
            }
        });
        return DolphinExecutionMapper.workflowInstanceUrl(
                baseUrl, workflow.getProjectCode(), workflow.getWorkflowCode(), instanceId);
    }

    private WorkflowTaskInstanceExecution mapTaskInstance(DolphinTaskInstance instance, DataTask task) {
        LocalDateTime startTime = DolphinExecutionMapper.parseDateTime(instance.getStartTime());
        LocalDateTime endTime = DolphinExecutionMapper.parseDateTime(instance.getEndTime());
        return WorkflowTaskInstanceExecution.builder()
                .platformTaskId(task == null ? null : task.getId())
                .dolphinTaskCode(instance.getTaskCode())
                .taskInstanceId(instance.getId())
                .flag(instance.getFlag())
                .taskName(task == null ? instance.getName() : task.getTaskName())
                .taskType(instance.getTaskType())
                .status(DolphinExecutionMapper.mapStatus(instance.getState()))
                .dolphinState(instance.getState())
                .host(instance.getHost())
                .retryTimes(instance.getRetryTimes())
                .executorName(instance.getExecutorName())
                .startTime(startTime)
                .endTime(endTime)
                .durationSeconds(DolphinExecutionMapper.durationSeconds(
                        startTime, endTime, instance.getDuration()))
                .build();
    }

    private Map<String, Object> calculateStatistics(List<WorkflowInstanceExecution> items) {
        Map<String, Long> distribution = items.stream()
                .collect(Collectors.groupingBy(
                        WorkflowInstanceExecution::getStatus,
                        LinkedHashMap::new,
                        Collectors.counting()));
        long total = items.size();
        long success = distribution.getOrDefault("success", 0L);
        long failed = distribution.getOrDefault("failed", 0L);
        long running = distribution.getOrDefault("running", 0L);
        double averageDuration = items.stream()
                .map(WorkflowInstanceExecution::getDurationSeconds)
                .filter(Objects::nonNull)
                .mapToInt(Integer::intValue)
                .average()
                .orElse(0.0);

        Map<String, Object> statistics = new LinkedHashMap<>();
        statistics.put("totalExecutions", total);
        statistics.put("successCount", success);
        statistics.put("failedCount", failed);
        statistics.put("runningCount", running);
        statistics.put("successRate", total == 0 ? 0.0 : roundRate(success, total));
        statistics.put("failureRate", total == 0 ? 0.0 : roundRate(failed, total));
        statistics.put("avgDurationSeconds", Math.round(averageDuration * 100.0) / 100.0);
        statistics.put("statusDistribution", distribution);
        return statistics;
    }

    private WorkflowExecutionPage emptyPage(int pageNum, int pageSize) {
        return WorkflowExecutionPage.builder()
                .total(0)
                .pageNum(pageNum)
                .pageSize(pageSize)
                .records(Collections.emptyList())
                .statistics(calculateStatistics(Collections.emptyList()))
                .build();
    }

    private TaskExecutionLog newerLocalLog(TaskExecutionLog left, TaskExecutionLog right) {
        if (left.getStartTime() == null) {
            return right;
        }
        if (right.getStartTime() == null) {
            return left;
        }
        return right.getStartTime().isAfter(left.getStartTime()) ? right : left;
    }

    Integer resolveWorkflowDurationSeconds(LocalDateTime startTime,
            LocalDateTime endTime,
            Long durationMs) {
        if (startTime != null && endTime != null) {
            long seconds = Math.max(0, Duration.between(startTime, endTime).getSeconds());
            return seconds > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) seconds;
        }
        if (durationMs == null || durationMs < 0) {
            return null;
        }
        long seconds = durationMs / 1000;
        return seconds > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) seconds;
    }

    private double roundRate(long count, long total) {
        return Math.round(((double) count / total * 100.0) * 100.0) / 100.0;
    }

    private Long parseLong(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static LocalDateTime toLocalDateTime(Date value) {
        return value == null
                ? null
                : LocalDateTime.ofInstant(value.toInstant(), ZoneId.systemDefault());
    }

    private static final class RuntimeWorkflowInstance {
        private Long instanceId;
        private String state;
        private String commandType;
        private LocalDateTime scheduleTime;
        private LocalDateTime startTime;
        private LocalDateTime endTime;
        private Long durationMs;
        private String executionSource;

        private static RuntimeWorkflowInstance fromSummary(WorkflowInstanceSummary summary,
                String executionSource) {
            RuntimeWorkflowInstance instance = new RuntimeWorkflowInstance();
            instance.instanceId = summary.getInstanceId();
            instance.state = summary.getState();
            instance.commandType = summary.getCommandType();
            instance.scheduleTime = DolphinExecutionMapper.parseDateTime(summary.getScheduleTime());
            instance.startTime = DolphinExecutionMapper.parseDateTime(summary.getStartTime());
            instance.endTime = DolphinExecutionMapper.parseDateTime(summary.getEndTime());
            instance.durationMs = summary.getDurationMs();
            instance.executionSource = executionSource;
            return instance;
        }

        private static RuntimeWorkflowInstance fromCache(WorkflowInstanceCache cache,
                String executionSource) {
            RuntimeWorkflowInstance instance = new RuntimeWorkflowInstance();
            instance.instanceId = cache.getInstanceId();
            instance.state = cache.getState();
            instance.commandType = cache.getTriggerType();
            instance.scheduleTime = toLocalDateTime(cache.getScheduleTime());
            instance.startTime = toLocalDateTime(cache.getStartTime());
            instance.endTime = toLocalDateTime(cache.getEndTime());
            instance.durationMs = cache.getDurationMs();
            instance.executionSource = executionSource;
            return instance;
        }
    }
}
