package com.onedata.portal.service;

import com.onedata.portal.dto.workflow.WorkflowInstanceSummary;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.WorkflowRun;
import com.onedata.portal.mapper.WorkflowRunMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

@Slf4j
@Service
public class WorkflowRunService {

    public static final String STATE_SUCCESS = "success";
    public static final String STATE_FAILED = "failed";
    private static final int MAX_UPDATE_ATTEMPTS = 4;

    public record RunFailedEvent(Long runId, Long spaceId, Long workflowId, Long instanceId, LocalDateTime firstFailedAt) {}

    private final WorkflowRunMapper workflowRunMapper;
    private final DolphinSchedulerService dolphinSchedulerService;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    @Autowired
    public WorkflowRunService(WorkflowRunMapper workflowRunMapper, DolphinSchedulerService dolphinSchedulerService,
                              ApplicationEventPublisher events) {
        this(workflowRunMapper, dolphinSchedulerService, events, Clock.systemDefaultZone());
    }

    WorkflowRunService(WorkflowRunMapper workflowRunMapper, DolphinSchedulerService dolphinSchedulerService,
                       ApplicationEventPublisher events, Clock clock) {
        this.workflowRunMapper = workflowRunMapper;
        this.dolphinSchedulerService = dolphinSchedulerService;
        this.events = events;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    public List<WorkflowRun> listUnresolvedRuns(int limit) {
        return workflowRunMapper.selectUnresolvedRuns(Math.max(limit, 1));
    }

    public void recordObservations(DataWorkflow workflow, List<WorkflowInstanceSummary> summaries) {
        recordObservations(workflow, null, summaries, now());
    }

    public void recordObservations(DataWorkflow workflow, DolphinConfig target,
                                   List<WorkflowInstanceSummary> summaries, LocalDateTime observedAt) {
        if (workflow == null || CollectionUtils.isEmpty(summaries)) return;
        DolphinConfig resolvedTarget = resolveTarget(workflow, target);
        Long projectCode = resolvedTarget == null ? null : resolveProjectCode(workflow, resolvedTarget);
        if (projectCode == null || projectCode <= 0) return;
        LocalDateTime effective = normalize(observedAt);
        for (WorkflowInstanceSummary summary : summaries) {
            recordResolved(workflow, resolvedTarget.getId(), projectCode, summary, effective);
        }
    }

    public Optional<WorkflowRun> recordObservation(DataWorkflow workflow, DolphinConfig target,
                                                   WorkflowInstanceSummary summary, LocalDateTime observedAt) {
        if (workflow == null || summary == null) return Optional.empty();
        DolphinConfig resolvedTarget = resolveTarget(workflow, target);
        Long projectCode = resolvedTarget == null ? null : resolveProjectCode(workflow, resolvedTarget);
        if (projectCode == null || projectCode <= 0) return Optional.empty();
        return recordResolved(workflow, resolvedTarget.getId(), projectCode, summary, normalize(observedAt));
    }

    public static String identityKey(Long configId, Long projectCode, Long workflowId, Long workflowCode, Long instanceId) {
        return configId + ":" + projectCode + ":" + workflowId + ":" + workflowCode + ":" + instanceId;
    }

    private Optional<WorkflowRun> recordResolved(DataWorkflow workflow, Long configId, Long projectCode,
                                                 WorkflowInstanceSummary summary, LocalDateTime observedAt) {
        if (summary == null || summary.getInstanceId() == null || summary.getInstanceId() <= 0
                || workflow.getId() == null || workflow.getSpaceId() == null
                || workflow.getWorkflowCode() == null || workflow.getWorkflowCode() <= 0
                || configId == null || configId <= 0) {
            return Optional.empty();
        }
        if (summary.getWorkflowCode() != null && !Objects.equals(summary.getWorkflowCode(), workflow.getWorkflowCode())) {
            log.warn("Skip workflow run observation with mismatched workflowCode: expected={}, actual={}, instanceId={}",
                    workflow.getWorkflowCode(), summary.getWorkflowCode(), summary.getInstanceId());
            return Optional.empty();
        }

        WorkflowRun incoming = toRun(workflow, configId, projectCode, summary, observedAt);
        WorkflowRun existing = workflowRunMapper.selectByIdentity(
                configId, projectCode, workflow.getId(), workflow.getWorkflowCode(), summary.getInstanceId());
        if (existing == null) {
            if (STATE_FAILED.equals(incoming.getState())) incoming.setFirstFailedAt(observedAt);
            try {
                workflowRunMapper.insert(incoming);
                if (STATE_FAILED.equals(incoming.getState())) publishFailureEvent(incoming);
                return Optional.of(incoming);
            } catch (DuplicateKeyException duplicate) {
                existing = workflowRunMapper.selectByIdentity(
                        configId, projectCode, workflow.getId(), workflow.getWorkflowCode(), summary.getInstanceId());
                if (existing == null) throw duplicate;
            }
        }

        for (int attempt = 0; attempt < MAX_UPDATE_ATTEMPTS; attempt++) {
            if (isStale(existing, incoming)) return Optional.of(existing);

            boolean wasUnrecovered = existing.getFirstFailedAt() != null && existing.getRecoveredAt() == null;
            LocalDateTime nextFirstFailedAt = existing.getFirstFailedAt();
            LocalDateTime nextRecoveredAt = existing.getRecoveredAt();
            boolean emitFailure = false;
            if (STATE_FAILED.equals(incoming.getState()) && !wasUnrecovered) {
                nextFirstFailedAt = existing.getFirstFailedAt() != null && !observedAt.isAfter(existing.getFirstFailedAt())
                        ? existing.getFirstFailedAt().plusNanos(1000) : observedAt;
                nextRecoveredAt = null;
                emitFailure = true;
            } else if (STATE_SUCCESS.equals(incoming.getState()) && wasUnrecovered) {
                nextRecoveredAt = observedAt;
            }

            incoming.setId(existing.getId());
            incoming.setFirstFailedAt(nextFirstFailedAt);
            incoming.setRecoveredAt(nextRecoveredAt);
            if (workflowRunMapper.updateObservationIfFresher(incoming, existing.getObservedAt(), existing.getState()) > 0) {
                if (emitFailure) publishFailureEvent(incoming);
                return Optional.of(incoming);
            }
            WorkflowRun refreshed = workflowRunMapper.selectByIdentity(
                    configId, projectCode, workflow.getId(), workflow.getWorkflowCode(), summary.getInstanceId());
            if (refreshed == null) return Optional.of(existing);
            existing = refreshed;
        }
        return Optional.of(existing);
    }

    private WorkflowRun toRun(DataWorkflow wf, Long configId, Long projectCode,
                              WorkflowInstanceSummary s, LocalDateTime observedAt) {
        WorkflowRun run = new WorkflowRun();
        run.setSpaceId(wf.getSpaceId());
        run.setWorkflowId(wf.getId());
        run.setDolphinConfigId(configId);
        run.setProjectCode(projectCode);
        run.setWorkflowCode(wf.getWorkflowCode());
        run.setInstanceId(s.getInstanceId());
        run.setState(DolphinExecutionMapper.mapStatus(s.getState()));
        LocalDateTime startTime = DolphinExecutionMapper.parseDateTime(s.getStartTime());
        LocalDateTime endTime = DolphinExecutionMapper.parseDateTime(s.getEndTime());
        run.setStartTime(startTime);
        run.setEndTime(endTime);
        run.setScheduleTime(DolphinExecutionMapper.parseDateTime(s.getScheduleTime()));
        run.setDurationMs(DolphinExecutionMapper.durationMs(startTime, endTime, s.getDurationMs()));
        run.setTriggerType(DolphinExecutionMapper.mapTriggerType(s.getCommandType()));
        run.setObservedAt(observedAt);
        return run;
    }

    private boolean isStale(WorkflowRun existing, WorkflowRun incoming) {
        if (existing.getObservedAt() != null && incoming.getObservedAt().isBefore(existing.getObservedAt())) return true;
        if (existing.getEndTime() != null && incoming.getEndTime() != null
                && incoming.getEndTime().isBefore(existing.getEndTime())) return true;
        if (existing.getStartTime() != null && incoming.getStartTime() != null
                && incoming.getStartTime().isBefore(existing.getStartTime())) return true;
        return existing.getObservedAt() != null && incoming.getObservedAt().isEqual(existing.getObservedAt())
                && isTerminal(existing.getState()) && !isTerminal(incoming.getState()) && incoming.getEndTime() == null;
    }

    private boolean isTerminal(String state) {
        return STATE_SUCCESS.equals(state) || STATE_FAILED.equals(state) || "killed".equals(state);
    }

    private void publishFailureEvent(WorkflowRun run) {
        if (events == null || run.getId() == null || run.getFirstFailedAt() == null) return;
        try {
            events.publishEvent(new RunFailedEvent(
                    run.getId(), run.getSpaceId(), run.getWorkflowId(), run.getInstanceId(), run.getFirstFailedAt()));
        } catch (Exception ex) {
            log.warn("Failed to publish notification event category=RUN_FAILED runId={}: {}", run.getId(), ex.getMessage());
        }
    }

    private DolphinConfig resolveTarget(DataWorkflow workflow, DolphinConfig target) {
        if (target != null && target.getId() != null && target.getId() > 0) return target;
        if (dolphinSchedulerService == null) return null;
        try {
            DolphinConfig resolved = dolphinSchedulerService.target(workflow);
            return resolved != null && resolved.getId() != null && resolved.getId() > 0 ? resolved : null;
        } catch (Exception ex) {
            log.warn("Cannot resolve Dolphin target for workflow {}: {}", workflow.getId(), ex.getMessage());
            return null;
        }
    }

    public Long resolveProjectCode(DataWorkflow workflow, DolphinConfig target) {
        Long fromTarget = parsePositiveLong(target == null ? null : target.getProjectCode());
        if (fromTarget != null) return fromTarget;
        if (workflow != null && workflow.getProjectCode() != null && workflow.getProjectCode() > 0) {
            return workflow.getProjectCode();
        }
        if (dolphinSchedulerService == null || target == null) return null;
        try {
            Long fromDolphin = dolphinSchedulerService.getProjectCodeAtTarget(target);
            return fromDolphin != null && fromDolphin > 0 ? fromDolphin : null;
        } catch (Exception ex) {
            log.warn("Cannot resolve Dolphin projectCode for workflow {}: {}",
                    workflow == null ? null : workflow.getId(), ex.getMessage());
            return null;
        }
    }

    private Long parsePositiveLong(String raw) {
        if (!StringUtils.hasText(raw)) return null;
        try {
            long value = Long.parseLong(raw.trim());
            return value > 0 ? value : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private LocalDateTime normalize(LocalDateTime value) {
        return (value == null ? now() : value).truncatedTo(ChronoUnit.MICROS);
    }
}
