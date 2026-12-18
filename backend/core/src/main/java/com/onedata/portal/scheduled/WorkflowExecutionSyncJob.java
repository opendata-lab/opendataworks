package com.onedata.portal.scheduled;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.portal.dto.workflow.WorkflowInstanceSummary;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.WorkflowInstanceCache;
import com.onedata.portal.entity.WorkflowRun;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.service.DolphinExecutionMapper;
import com.onedata.portal.service.DolphinSchedulerService;
import com.onedata.portal.service.WorkflowInstanceCacheService;
import com.onedata.portal.service.WorkflowRunService;
import com.onedata.portal.service.freshness.WorkflowFreshnessTrigger;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;



/**
 * 周期同步 Dolphin 工作流实例的定时任务。同步中识别「新变为成功」的实例，
 * 触发该工作流写出表的新鲜度检查，并将已核实运行状态写入 workflow_run。
 */
@Slf4j
@Component
public class WorkflowExecutionSyncJob {

    private static final String STATE_SUCCESS = "SUCCESS";
    private static final int UNRESOLVED_RECHECK_LIMIT = 200;

    private final DataWorkflowMapper dataWorkflowMapper;
    private final WorkflowInstanceCacheService cacheService;
    private final DolphinSchedulerService dolphinSchedulerService;
    private final WorkflowFreshnessTrigger workflowFreshnessTrigger;
    private final WorkflowRunService workflowRunService;

    public WorkflowExecutionSyncJob(DataWorkflowMapper dataWorkflowMapper, WorkflowInstanceCacheService cacheService,
                                    DolphinSchedulerService dolphinSchedulerService, WorkflowFreshnessTrigger workflowFreshnessTrigger) {
        this(dataWorkflowMapper, cacheService, dolphinSchedulerService, workflowFreshnessTrigger, null);
    }

    @Autowired
    public WorkflowExecutionSyncJob(DataWorkflowMapper dataWorkflowMapper, WorkflowInstanceCacheService cacheService,
                                    DolphinSchedulerService dolphinSchedulerService, WorkflowFreshnessTrigger workflowFreshnessTrigger,
                                    WorkflowRunService workflowRunService) {
        this.dataWorkflowMapper = dataWorkflowMapper;
        this.cacheService = cacheService;
        this.dolphinSchedulerService = dolphinSchedulerService;
        this.workflowFreshnessTrigger = workflowFreshnessTrigger;
        this.workflowRunService = workflowRunService;
    }

    @Scheduled(cron = "0 */5 * * * ?")
    public void syncRecentInstances() {
        List<DataWorkflow> workflows = dataWorkflowMapper.selectList(
            Wrappers.<DataWorkflow>lambdaQuery()
                .eq(DataWorkflow::getStatus, "online")
                .isNotNull(DataWorkflow::getWorkflowCode)
        );
        Set<String> syncedRunKeys = new HashSet<>();
        Map<Long, DataWorkflow> workflowsById = new HashMap<>();
        for (DataWorkflow workflow : workflows) {
            if (workflow.getId() != null) workflowsById.put(workflow.getId(), workflow);
            try {
                // 同步前记录已成功的实例，用于识别本轮新变为成功的实例
                Set<Long> priorSuccess = successInstanceIds(cacheService.listRecent(workflow, 10));
                DolphinConfig target = dolphinSchedulerService.target(workflow);
                LocalDateTime observedAt = workflowRunService != null ? workflowRunService.now() : LocalDateTime.now();
                List<WorkflowInstanceSummary> instances =
                    dolphinSchedulerService.listWorkflowInstancesAtTarget(target, workflow.getWorkflowCode(), 10);
                if (workflowRunService != null) cacheService.replaceCache(workflow, target, instances, observedAt);
                else cacheService.replaceCache(workflow, instances);
                recordSyncedKeys(syncedRunKeys, workflow, target, instances);
                latestNewlySucceeded(instances, priorSuccess).ifPresent(instance ->
                    workflowFreshnessTrigger.onWorkflowSucceeded(workflow.getId(), instance.getInstanceId()));
            } catch (Exception ex) {
                log.warn("Failed to sync workflow {}: {}", workflow.getWorkflowName(), ex.getMessage());
            }
        }
        recheckUnresolvedRuns(syncedRunKeys, workflowsById);
    }

    void recheckUnresolvedRuns(Set<String> syncedRunKeys, Map<Long, DataWorkflow> workflowsById) {
        if (workflowRunService == null) return;
        for (WorkflowRun run : workflowRunService.listUnresolvedRuns(UNRESOLVED_RECHECK_LIMIT)) {
            String key = WorkflowRunService.identityKey(
                    run.getDolphinConfigId(), run.getProjectCode(), run.getWorkflowId(), run.getWorkflowCode(), run.getInstanceId());
            if (syncedRunKeys.contains(key)) continue;
            DataWorkflow workflow = workflowsById.computeIfAbsent(run.getWorkflowId(), dataWorkflowMapper::selectById);
            if (workflow == null) continue;
            try {
                DolphinConfig target = dolphinSchedulerService.target(workflow);
                Long projectCode = workflowRunService.resolveProjectCode(workflow, target);
                if (!Objects.equals(target.getId(), run.getDolphinConfigId())
                        || !Objects.equals(projectCode, run.getProjectCode())
                        || !Objects.equals(workflow.getWorkflowCode(), run.getWorkflowCode())) {
                    log.warn("Unresolved run {} not updated because workflow {} target binding changed", run.getId(), workflow.getId());
                    continue;
                }
                LocalDateTime observedAt = workflowRunService.now();
                WorkflowInstanceSummary verified = dolphinSchedulerService.fetchVerifiedInstanceAtTarget(
                        target, run.getWorkflowCode(), run.getInstanceId());
                workflowRunService.recordObservation(workflow, target, verified, observedAt);
            } catch (Exception ex) {
                log.warn("Unresolved run {} (workflow={}, instance={}) not updated: {}",
                        run.getId(), run.getWorkflowId(), run.getInstanceId(), ex.getMessage());
            }
        }
    }

    private void recordSyncedKeys(Set<String> keys, DataWorkflow wf, DolphinConfig target, List<WorkflowInstanceSummary> instances) {
        if (workflowRunService == null || target == null || target.getId() == null || instances == null) return;
        Long projectCode = workflowRunService.resolveProjectCode(wf, target);
        if (projectCode == null || wf.getId() == null || wf.getWorkflowCode() == null) return;
        for (WorkflowInstanceSummary instance : instances) {
            if (instance != null && instance.getInstanceId() != null) {
                keys.add(WorkflowRunService.identityKey(
                        target.getId(), projectCode, wf.getId(), wf.getWorkflowCode(), instance.getInstanceId()));
            }
        }
    }

    private Set<Long> successInstanceIds(List<WorkflowInstanceCache> caches) {
        Set<Long> ids = new HashSet<>();
        if (caches == null) {
            return ids;
        }
        for (WorkflowInstanceCache cache : caches) {
            if (isSuccess(cache.getState()) && cache.getInstanceId() != null) {
                ids.add(cache.getInstanceId());
            }
        }
        return ids;
    }

    /**
     * 挑出触发新鲜度检查的实例：新变为成功、非补数中，取实例ID 最大者（即最近一次运行）。
     * 检查反映的是「最新数据多旧」，因此归属到最近那次成功运行，并把其实例ID 落库以便反查执行。
     *
     * <p>排除补数（{@code COMPLEMENT_DATA}）：补数写的是过去的调度日期，不改变「最新数据多旧」，
     * 对当前新鲜度无意义；且在 metadata 模式下其物理写入会推进 {@code UPDATE_TIME} 造成假 pass。
     * 手动、定时（调度）成功实例照常触发。
     */
    Optional<WorkflowInstanceSummary> latestNewlySucceeded(List<WorkflowInstanceSummary> instances,
                                                           Set<Long> priorSuccess) {
        if (instances == null) {
            return Optional.empty();
        }
        WorkflowInstanceSummary latest = null;
        for (WorkflowInstanceSummary instance : instances) {
            if (isSuccess(instance.getState()) && instance.getInstanceId() != null
                && !priorSuccess.contains(instance.getInstanceId())
                && !isBackfill(instance.getCommandType())) {
                if (latest == null || instance.getInstanceId() > latest.getInstanceId()) {
                    latest = instance;
                }
            }
        }
        return Optional.ofNullable(latest);
    }

    private boolean isSuccess(String state) {
        return state != null && STATE_SUCCESS.equalsIgnoreCase(state.trim());
    }

    private boolean isBackfill(String commandType) {
        return "backfill".equals(DolphinExecutionMapper.mapTriggerType(commandType));
    }
}
