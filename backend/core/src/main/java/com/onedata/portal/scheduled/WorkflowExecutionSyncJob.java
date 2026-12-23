package com.onedata.portal.scheduled;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.portal.dto.workflow.WorkflowInstanceSummary;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.WorkflowRun;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.service.DolphinExecutionMapper;
import com.onedata.portal.service.DolphinSchedulerService;
import com.onedata.portal.service.WorkflowInstanceCacheService;
import com.onedata.portal.service.WorkflowRunService;
import com.onedata.portal.service.quality.QualityAfterRunTrigger;
import com.onedata.portal.service.quality.QualityNodeRunService;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;



/**
 * 周期同步 Dolphin 工作流实例的定时任务。同步中识别「新变为成功」的实例，
 * 触发该工作流写出表的弱质量规则，并将已核实运行状态写入 workflow_run。
 */
@Slf4j
@Component
public class WorkflowExecutionSyncJob {

    private static final String STATE_SUCCESS = "SUCCESS";
    private static final int UNRESOLVED_RECHECK_LIMIT = 200;

    private final DataWorkflowMapper dataWorkflowMapper;
    private final WorkflowInstanceCacheService cacheService;
    private final DolphinSchedulerService dolphinSchedulerService;
    private final QualityAfterRunTrigger qualityAfterRunTrigger;
    private final WorkflowRunService workflowRunService;

    @Autowired
    private QualityNodeRunService qualityNodeRuns;

    public WorkflowExecutionSyncJob(DataWorkflowMapper dataWorkflowMapper, WorkflowInstanceCacheService cacheService,
                                    DolphinSchedulerService dolphinSchedulerService, QualityAfterRunTrigger qualityAfterRunTrigger) {
        this(dataWorkflowMapper, cacheService, dolphinSchedulerService, qualityAfterRunTrigger, null);
    }

    @Autowired
    public WorkflowExecutionSyncJob(DataWorkflowMapper dataWorkflowMapper, WorkflowInstanceCacheService cacheService,
                                    DolphinSchedulerService dolphinSchedulerService, QualityAfterRunTrigger qualityAfterRunTrigger,
                                    WorkflowRunService workflowRunService) {
        this.dataWorkflowMapper = dataWorkflowMapper;
        this.cacheService = cacheService;
        this.dolphinSchedulerService = dolphinSchedulerService;
        this.qualityAfterRunTrigger = qualityAfterRunTrigger;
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
                DolphinConfig target = dolphinSchedulerService.target(workflow);
                LocalDateTime observedAt = workflowRunService != null ? workflowRunService.now() : LocalDateTime.now();
                List<WorkflowInstanceSummary> instances =
                    dolphinSchedulerService.listWorkflowInstancesAtTarget(target, workflow.getWorkflowCode(), 10);
                if (workflowRunService != null) cacheService.replaceCache(workflow, target, instances, observedAt);
                else cacheService.replaceCache(workflow, instances);
                recordSyncedKeys(syncedRunKeys, workflow, target, instances);
                if (qualityNodeRuns != null) qualityNodeRuns.sync(workflow, target, instances, observedAt);
                for (WorkflowInstanceSummary instance : recentSuccesses(instances, observedAt)) {
                    qualityAfterRunTrigger.onWorkflowSucceeded(workflow, target, instance.getInstanceId(),
                        isBackfill(instance.getCommandType()));
                }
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

    /**
     * 近 24 小时内结束的成功实例，按实例号从小到大。是否已检查由质量结果表按实例去重，
     * 不再和运行记录缓存比较：打开工作流详情也会刷新那份缓存，会让刚成功的实例被当成「已处理」。
     * 只看 24 小时内结束的，避免升级后把更早的历史实例补查一遍。
     */
    List<WorkflowInstanceSummary> recentSuccesses(List<WorkflowInstanceSummary> instances, LocalDateTime now) {
        if (instances == null) return List.of();
        LocalDateTime since = now.minusHours(24);
        return instances.stream()
            .filter(i -> i != null && i.getInstanceId() != null && isSuccess(i.getState()))
            .filter(i -> {
                LocalDateTime end = DolphinExecutionMapper.parseDateTime(i.getEndTime());
                return end != null && !end.isBefore(since);
            })
            .sorted(java.util.Comparator.comparing(WorkflowInstanceSummary::getInstanceId))
            .toList();
    }

    private boolean isSuccess(String state) {
        return state != null && STATE_SUCCESS.equalsIgnoreCase(state.trim());
    }

    private boolean isBackfill(String commandType) {
        return "backfill".equals(DolphinExecutionMapper.mapTriggerType(commandType));
    }
}
