package com.onedata.portal.service.backup;

import com.onedata.portal.entity.BackupPause;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.BackupPauseMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.RestoreWorkflowMapper;
import com.onedata.portal.service.DolphinExecutionMapper;
import com.onedata.portal.service.DolphinSchedulerService;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 恢复期间的读写保护：恢复中写入会被后续回放覆盖，读者可能读到半张表。
 * 直接读写这张表的工作流在开始前必须没有运行中的实例；只暂停原本在线的定时调度，结束后恢复这些、不动原本停用的；
 * backup_pause 里有行就表示这个工作流在保护中，期间拒绝手动运行、补数、重跑和重新上线。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RestoreProtectionService {
    private static final Set<String> TERMINAL = Set.of("success", "failed", "killed");

    private final RestoreWorkflowMapper workflowMapper;
    private final DataWorkflowMapper workflows;
    private final BackupPauseMapper pauses;
    private final DolphinSchedulerService scheduler;

    public record Affected(Long workflowId, String workflowName, Long spaceId, List<String> writers, List<String> readers,
                           boolean scheduleOnline) {}

    public List<Affected> affected(Long clusterId, String dbName, String tableName) {
        Map<Long, List<RestoreWorkflowMapper.Row>> byWorkflow = new LinkedHashMap<>();
        for (var row : workflowMapper.directWorkflows(clusterId, dbName, tableName)) {
            byWorkflow.computeIfAbsent(row.getWorkflowId(), k -> new ArrayList<>()).add(row);
        }
        List<Affected> out = new ArrayList<>();
        for (var entry : byWorkflow.entrySet()) {
            DataWorkflow wf = workflows.selectById(entry.getKey());
            if (wf == null) continue;
            List<RestoreWorkflowMapper.Row> rows = entry.getValue();
            out.add(new Affected(wf.getId(), wf.getWorkflowName(), wf.getSpaceId(),
                    rows.stream().filter(r -> "write".equalsIgnoreCase(r.getRelationType())).map(RestoreWorkflowMapper.Row::getTaskName).distinct().toList(),
                    rows.stream().filter(r -> "read".equalsIgnoreCase(r.getRelationType())).map(RestoreWorkflowMapper.Row::getTaskName).distinct().toList(),
                    isOnline(wf)));
        }
        return out;
    }

    /**
     * 有运行中的实例或查不清，都返回原因（拦在改名前）；空表示可以开始。
     * 原因给 viewerSpaceId 这个空间的人看：别的空间的工作流不写名字，也不带调度报错原文。
     */
    public List<String> blockers(List<Affected> affected, Long viewerSpaceId) {
        List<String> reasons = new ArrayList<>();
        for (Affected a : affected) {
            DataWorkflow wf = workflows.selectById(a.workflowId());
            if (wf == null || wf.getWorkflowCode() == null || wf.getWorkflowCode() <= 0) continue;
            try {
                var instances = scheduler.listWorkflowInstancesAtTarget(scheduler.target(wf), wf.getWorkflowCode(), 50);
                if (instances.stream().anyMatch(i -> !TERMINAL.contains(DolphinExecutionMapper.mapStatus(i.getState())))) {
                    reasons.add(label(a, viewerSpaceId) + "有运行中的实例，请等它结束或停止后再恢复");
                }
            } catch (RuntimeException e) {
                boolean own = Objects.equals(a.spaceId(), viewerSpaceId);
                reasons.add("查询" + label(a, viewerSpaceId) + "的运行状态失败，暂不能恢复" + (own ? "：" + e.getMessage() : ""));
            }
        }
        return reasons;
    }

    /** 先落保护清单，再逐个暂停原本在线的调度。任何一个失败就撤销已做的暂停并抛错（表还没动）。 */
    public void pause(Long runId, List<Affected> affected) {
        List<BackupPause> done = new ArrayList<>();
        // 重启后再进这一步：本次恢复已有的保护行沿用，不当成「被别的恢复占用」
        Map<Long, BackupPause> existing = new HashMap<>();
        pauses.listByRun(runId).forEach(p -> existing.put(p.getWorkflowId(), p));
        try {
            for (Affected a : affected) {
                DataWorkflow wf = workflows.selectById(a.workflowId());
                if (wf == null) continue;
                BackupPause mine = existing.get(wf.getId());
                if (mine != null) {
                    if (BackupPause.PENDING.equals(mine.getPauseState()) && "ONLINE".equals(mine.getOriginalState())) {
                        // 上次可能已在 Dolphin 下线但没来得及记下：再下线一次（已下线时 Dolphin 视为无变化）
                        scheduler.offlineWorkflowScheduleAtTarget(scheduler.target(wf), mine.getScheduleId());
                        wf.setScheduleState("OFFLINE");
                        workflows.updateById(wf);
                        pauses.updatePauseState(runId, wf.getId(), BackupPause.DONE);
                    }
                    continue;
                }
                BackupPause p = new BackupPause();
                p.setRunId(runId);
                p.setWorkflowId(wf.getId());
                p.setDolphinConfigId(wf.getDolphinConfigId());
                p.setProjectCode(wf.getProjectCode());
                p.setWorkflowCode(wf.getWorkflowCode());
                p.setScheduleId(wf.getDolphinScheduleId());
                p.setOriginalState(isOnline(wf) ? "ONLINE" : "OFFLINE");
                p.setPauseState(BackupPause.PENDING);
                try {
                    pauses.insert(p);
                } catch (org.springframework.dao.DuplicateKeyException dup) {
                    // workflow_id 唯一：同一工作流不能同时被两个恢复保护，避免一个先结束时提前恢复调度
                    throw new BusinessException("工作流「" + wf.getWorkflowName() + "」正被另一个恢复保护，请稍后再试");
                }
                if (isOnline(wf)) {
                    try {
                        scheduler.offlineWorkflowScheduleAtTarget(scheduler.target(wf), wf.getDolphinScheduleId());
                    } catch (RuntimeException offlineFailed) {
                        // 下线没成功，调度仍在线：去掉这行，撤销时不要去「重新上线」它
                        pauses.delete(runId, wf.getId());
                        throw offlineFailed;
                    }
                    wf.setScheduleState("OFFLINE");
                    workflows.updateById(wf);
                }
                pauses.updatePauseState(runId, wf.getId(), BackupPause.DONE);
                done.add(p);
            }
        } catch (RuntimeException e) {
            log.warn("Pausing schedules for restore {} failed, undoing: {}", runId, e.getMessage());
            resume(runId);
            throw e instanceof BusinessException ? e : new BusinessException("暂停相关工作流的调度失败，未改动表：" + e.getMessage());
        }
    }

    /** 恢复本次暂停的调度（只恢复原本在线的），成功的删掉保护行；返回仍未恢复的工作流名。 */
    public List<String> resume(Long runId) {
        List<String> failed = new ArrayList<>();
        for (BackupPause p : pauses.listByRun(runId)) {
            DataWorkflow wf = workflows.selectById(p.getWorkflowId());
            try {
                // 原本在线的都要重新上线：DONE 是确定下线过；PENDING 是下线结果没记下（可能已下线）
                if (wf != null && "ONLINE".equals(p.getOriginalState()) && p.getScheduleId() != null) {
                    scheduler.onlineWorkflowScheduleAtTarget(scheduler.target(wf), p.getScheduleId());
                    wf.setScheduleState("ONLINE");
                    workflows.updateById(wf);
                }
                pauses.delete(runId, p.getWorkflowId());
            } catch (RuntimeException e) {
                log.warn("Resuming schedule of workflow {} after restore {} failed: {}", p.getWorkflowId(), runId, e.getMessage());
                pauses.updateResumeState(runId, p.getWorkflowId(), BackupPause.FAILED);
                failed.add(wf == null ? String.valueOf(p.getWorkflowId()) : wf.getWorkflowName());
            }
        }
        return failed;
    }

    private static String label(Affected a, Long viewerSpaceId) {
        return Objects.equals(a.spaceId(), viewerSpaceId) ? "工作流「" + a.workflowName() + "」" : "其他空间的一个工作流";
    }

    /** 手动运行、补数、重跑、重新上线前调用。 */
    public void requireNotProtected(Long workflowId) {
        if (workflowId != null && pauses.countByWorkflow(workflowId) > 0) {
            throw new BusinessException("该工作流读写的表正在恢复，恢复结束前不能运行、补数、重跑或重新上线");
        }
    }

    private static boolean isOnline(DataWorkflow wf) {
        return "ONLINE".equalsIgnoreCase(wf.getScheduleState()) && wf.getDolphinScheduleId() != null && wf.getDolphinScheduleId() > 0;
    }
}
