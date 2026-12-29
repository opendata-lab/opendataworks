package com.onedata.portal.service;

import com.onedata.portal.service.quality.WorkflowQualityChecks;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.onedata.portal.dto.workflow.WorkflowDetailResponse;
import com.onedata.portal.dto.workflow.WorkflowInstanceSummary;
import com.onedata.portal.dto.workflow.WorkflowQueryRequest;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.WorkflowInstanceCache;
import com.onedata.portal.entity.WorkflowPublishRecord;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.entity.WorkflowVersion;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.WorkflowPublishRecordMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import com.onedata.portal.mapper.WorkflowVersionMapper;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;



/**
 * 工作流读取服务。
 */
@Slf4j
@Service
public class WorkflowQueryService {

    private final SpaceAccessService spaces;

    private static final DateTimeFormatter[] DATETIME_FORMATS = new DateTimeFormatter[] {
            DateTimeFormatter.ISO_LOCAL_DATE_TIME,
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    };

    @org.springframework.beans.factory.annotation.Autowired
    private WorkflowQualityChecks qualityChecks;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.onedata.portal.mapper.DataTaskMapper dataTaskMapper;

    void setDataTaskMapper(com.onedata.portal.mapper.DataTaskMapper dataTaskMapper) {
        this.dataTaskMapper = dataTaskMapper;
    }

    private final DataWorkflowMapper dataWorkflowMapper;
    private final WorkflowTaskRelationMapper workflowTaskRelationMapper;
    private final WorkflowPublishRecordMapper workflowPublishRecordMapper;
    private final WorkflowVersionService workflowVersionService;
    private final WorkflowVersionMapper workflowVersionMapper;
    private final WorkflowInstanceCacheService workflowInstanceCacheService;
    private final DolphinSchedulerService dolphinSchedulerService;
    private final WorkflowRunService workflowRunService;

    public WorkflowQueryService(SpaceAccessService spaces,
                                DataWorkflowMapper dataWorkflowMapper,
                                WorkflowTaskRelationMapper workflowTaskRelationMapper,
                                WorkflowPublishRecordMapper workflowPublishRecordMapper,
                                WorkflowVersionService workflowVersionService,
                                WorkflowVersionMapper workflowVersionMapper,
                                WorkflowInstanceCacheService workflowInstanceCacheService,
                                DolphinSchedulerService dolphinSchedulerService,
                                WorkflowRunService workflowRunService) {
        this.spaces = spaces;
        this.dataWorkflowMapper = dataWorkflowMapper;
        this.workflowTaskRelationMapper = workflowTaskRelationMapper;
        this.workflowPublishRecordMapper = workflowPublishRecordMapper;
        this.workflowVersionService = workflowVersionService;
        this.workflowVersionMapper = workflowVersionMapper;
        this.workflowInstanceCacheService = workflowInstanceCacheService;
        this.dolphinSchedulerService = dolphinSchedulerService;
        this.workflowRunService = workflowRunService;
    }

    public Page<DataWorkflow> list(WorkflowQueryRequest request) {
        Set<Long> allowed = spaces.readable(request.getSpaceId());
        if (allowed.isEmpty()) return new Page<>(request.getPageNum(), request.getPageSize());
        LambdaQueryWrapper<DataWorkflow> wrapper = Wrappers.<DataWorkflow>lambdaQuery()
                .in(DataWorkflow::getSpaceId, allowed);
        if (StringUtils.hasText(request.getKeyword())) {
            wrapper.like(DataWorkflow::getWorkflowName, request.getKeyword());
        }
        if (StringUtils.hasText(request.getStatus())) {
            wrapper.eq(DataWorkflow::getStatus, request.getStatus());
        }
        if ("ONLINE".equalsIgnoreCase(request.getScheduleState())) {
            wrapper.eq(DataWorkflow::getScheduleState, "ONLINE");
        } else if ("OFFLINE".equalsIgnoreCase(request.getScheduleState())) {
            wrapper.and(w -> w.isNull(DataWorkflow::getScheduleState).or().ne(DataWorkflow::getScheduleState, "ONLINE"));
        }
        wrapper.orderByDesc(DataWorkflow::getUpdatedAt);
        Page<DataWorkflow> page = new Page<>(request.getPageNum(), request.getPageSize());
        Page<DataWorkflow> result = dataWorkflowMapper.selectPage(page, wrapper);
        attachLatestInstanceInfo(result.getRecords());
        attachCurrentVersionInfo(result.getRecords());
        attachOwnerDisplayNames(result.getRecords());
        attachSyncNodeChangeFlags(result.getRecords());
        if (qualityChecks != null) {
            var pending = qualityChecks.needsRepublish(result.getRecords().stream().map(DataWorkflow::getId).toList());
            result.getRecords().forEach(workflow -> workflow.setQualityNeedsRepublish(pending.contains(workflow.getId())));
        }
        return result;
    }

    public WorkflowDetailResponse getDetail(Long workflowId) {
        DataWorkflow workflow = dataWorkflowMapper.selectById(workflowId);
        if (workflow == null) {
            throw new IllegalArgumentException("Workflow not found: " + workflowId);
        }
        spaces.require(workflow.getSpaceId(), false);
        workflow.setOwnerDisplayName(spaces.resolveUserDisplayName(workflow.getOwnerUserId()));
        List<WorkflowTaskRelation> relations = workflowTaskRelationMapper.selectList(
                Wrappers.<WorkflowTaskRelation>lambdaQuery()
                        .eq(WorkflowTaskRelation::getWorkflowId, workflowId)
                        .orderByDesc(WorkflowTaskRelation::getCreatedAt));
        spaces.checkTasks(workflow.getSpaceId(), relations.stream().map(WorkflowTaskRelation::getTaskId).toList());
        List<WorkflowVersion> versions = workflowVersionService.listByWorkflow(workflowId);
        List<WorkflowPublishRecord> publishRecords = workflowPublishRecordMapper.selectList(
                Wrappers.<WorkflowPublishRecord>lambdaQuery()
                        .eq(WorkflowPublishRecord::getSpaceId, workflow.getSpaceId())
                        .eq(WorkflowPublishRecord::getWorkflowId, workflowId)
                        .orderByDesc(WorkflowPublishRecord::getCreatedAt));
        workflow.setCurrentVersionNo(versions.stream()
                .filter(version -> Objects.equals(version.getId(), workflow.getCurrentVersionId()))
                .map(WorkflowVersion::getVersionNo)
                .findFirst()
                .orElse(null));
        attachDetailSyncNodeFlags(workflow, relations, versions);
        List<WorkflowInstanceCache> recentInstances = resolveRecentInstances(workflow, 10);
        List<WorkflowVersion> safeVersions = redactVersionsForApi(versions);
        return WorkflowDetailResponse.builder()
                .qualityChecks(qualityChecks == null ? null : qualityChecks.status(workflowId))
                .workflow(workflow)
                .taskRelations(relations)
                .versions(safeVersions)
                .publishRecords(publishRecords)
                .recentInstances(recentInstances)
                .build();
    }

    private List<WorkflowVersion> redactVersionsForApi(List<WorkflowVersion> versions) {
        if (CollectionUtils.isEmpty(versions)) {
            return versions;
        }
        boolean anyRedacted = false;
        List<WorkflowVersion> result = new java.util.ArrayList<>(versions.size());
        for (WorkflowVersion version : versions) {
            if (version == null || !StringUtils.hasText(version.getStructureSnapshot())) {
                result.add(version);
                continue;
            }
            String original = version.getStructureSnapshot();
            String redacted = WorkflowDefinitionAssembler.redactBatchSyncSnapshotForApi(original);
            if (Objects.equals(original, redacted)) {
                result.add(version);
                continue;
            }
            anyRedacted = true;
            WorkflowVersion copy = new WorkflowVersion();
            copy.setId(version.getId());
            copy.setWorkflowId(version.getWorkflowId());
            copy.setVersionNo(version.getVersionNo());
            copy.setStructureSnapshot(redacted);
            copy.setSnapshotSchemaVersion(version.getSnapshotSchemaVersion());
            copy.setRollbackFromVersionId(version.getRollbackFromVersionId());
            copy.setChangeSummary(version.getChangeSummary());
            copy.setTriggerSource(version.getTriggerSource());
            copy.setCreatedBy(version.getCreatedBy());
            copy.setCreatedAt(version.getCreatedAt());
            copy.setRollbackTouchesSyncNodes(version.getRollbackTouchesSyncNodes());
            result.add(copy);
        }
        return anyRedacted ? result : versions;
    }

    private List<WorkflowInstanceCache> resolveRecentInstances(DataWorkflow workflow, int limit) {
        if (workflow == null || workflow.getId() == null) {
            return Collections.emptyList();
        }
        if (workflow.getWorkflowCode() == null || workflow.getWorkflowCode() <= 0) {
            return workflowInstanceCacheService.listRecent(workflow, limit);
        }
        try {
            DolphinConfig target = dolphinSchedulerService.target(workflow);
            LocalDateTime observedAt = workflowRunService.now();
            List<WorkflowInstanceSummary> realtimeSummaries = dolphinSchedulerService
                    .listWorkflowInstancesAtTarget(target, workflow.getWorkflowCode(), limit);
            workflowInstanceCacheService.replaceCache(workflow, target, realtimeSummaries, observedAt);
            return mapSummariesToCaches(workflow, realtimeSummaries);
        } catch (Exception ex) {
            log.warn("Failed to fetch realtime instances for workflow {}: {}", workflow.getWorkflowName(), ex.getMessage());
            return workflowInstanceCacheService.listRecent(workflow, limit);
        }
    }

    private void attachCurrentVersionInfo(List<DataWorkflow> workflows) {
        if (CollectionUtils.isEmpty(workflows)) {
            return;
        }
        Set<Long> versionIds = workflows.stream()
                .map(DataWorkflow::getCurrentVersionId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (versionIds.isEmpty()) {
            return;
        }
        Map<Long, Integer> versionNoById = workflowVersionMapper.selectBatchIds(versionIds).stream()
                .collect(Collectors.toMap(WorkflowVersion::getId, WorkflowVersion::getVersionNo, (left, right) -> left));
        workflows.forEach(workflow -> workflow.setCurrentVersionNo(versionNoById.get(workflow.getCurrentVersionId())));
    }

    private void attachOwnerDisplayNames(List<DataWorkflow> workflows) {
        if (CollectionUtils.isEmpty(workflows)) return;
        List<Long> ownerIds = workflows.stream().map(DataWorkflow::getOwnerUserId).filter(Objects::nonNull).distinct().toList();
        if (ownerIds.isEmpty()) return;
        Map<Long, String> names = spaces.resolveUserDisplayNames(ownerIds);
        workflows.forEach(w -> w.setOwnerDisplayName(names.get(w.getOwnerUserId())));
    }

    private void attachSyncNodeChangeFlags(List<DataWorkflow> workflows) {
        if (CollectionUtils.isEmpty(workflows) || workflowTaskRelationMapper == null || dataTaskMapper == null) {
            return;
        }
        List<Long> workflowIds = workflows.stream()
                .map(DataWorkflow::getId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (workflowIds.isEmpty()) {
            return;
        }
        List<WorkflowTaskRelation> relations = workflowTaskRelationMapper.selectList(
                Wrappers.<WorkflowTaskRelation>lambdaQuery()
                        .in(WorkflowTaskRelation::getWorkflowId, workflowIds));
        Map<Long, List<Long>> taskIdsByWorkflow = new java.util.LinkedHashMap<>();
        Set<Long> allTaskIds = new java.util.LinkedHashSet<>();
        if (!CollectionUtils.isEmpty(relations)) {
            for (WorkflowTaskRelation relation : relations) {
                if (relation == null || relation.getWorkflowId() == null || relation.getTaskId() == null) {
                    continue;
                }
                taskIdsByWorkflow.computeIfAbsent(relation.getWorkflowId(), key -> new java.util.ArrayList<>())
                        .add(relation.getTaskId());
                allTaskIds.add(relation.getTaskId());
            }
        }
        Map<Long, com.onedata.portal.entity.DataTask> taskById = allTaskIds.isEmpty()
                ? Collections.emptyMap()
                : dataTaskMapper.selectBatchIds(allTaskIds).stream()
                        .filter(Objects::nonNull)
                        .filter(t -> t.getId() != null)
                        .collect(Collectors.toMap(
                                com.onedata.portal.entity.DataTask::getId, t -> t, (a, b) -> a));

        Set<Long> publishedVersionIds = workflows.stream()
                .map(DataWorkflow::getLastPublishedVersionId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, WorkflowVersion> publishedVersionById =
                publishedVersionIds.isEmpty() || workflowVersionMapper == null
                        ? Collections.emptyMap()
                        : workflowVersionMapper.selectBatchIds(publishedVersionIds).stream()
                                .filter(Objects::nonNull)
                                .filter(v -> v.getId() != null)
                                .collect(Collectors.toMap(WorkflowVersion::getId, v -> v, (a, b) -> a));

        for (DataWorkflow workflow : workflows) {
            if (workflow == null || workflow.getId() == null) {
                continue;
            }
            List<com.onedata.portal.entity.DataTask> boundTasks = taskIdsByWorkflow
                    .getOrDefault(workflow.getId(), Collections.emptyList())
                    .stream()
                    .map(taskById::get)
                    .filter(Objects::nonNull)
                    .toList();
            WorkflowVersion lastPublished = workflow.getLastPublishedVersionId() != null
                    ? publishedVersionById.get(workflow.getLastPublishedVersionId())
                    : null;
            workflow.setTouchesSyncNodes(
                    SyncNodeChangeDetector.touchesSyncNodesOnPublish(workflow, boundTasks, lastPublished, null));
        }
    }

    private void attachDetailSyncNodeFlags(
            DataWorkflow workflow,
            List<WorkflowTaskRelation> relations,
            List<WorkflowVersion> versions) {
        if (workflow == null || dataTaskMapper == null) {
            return;
        }
        List<Long> taskIds = CollectionUtils.isEmpty(relations)
                ? Collections.emptyList()
                : relations.stream()
                        .map(WorkflowTaskRelation::getTaskId)
                        .filter(Objects::nonNull)
                        .distinct()
                        .toList();
        List<com.onedata.portal.entity.DataTask> boundTasks =
                taskIds.isEmpty() ? Collections.emptyList() : dataTaskMapper.selectBatchIds(taskIds);
        WorkflowVersion lastPublished = null;
        if (workflow.getLastPublishedVersionId() != null && !CollectionUtils.isEmpty(versions)) {
            lastPublished = versions.stream()
                    .filter(v -> v != null && Objects.equals(v.getId(), workflow.getLastPublishedVersionId()))
                    .findFirst()
                    .orElse(null);
        }
        if (lastPublished == null && workflow.getLastPublishedVersionId() != null && workflowVersionMapper != null) {
            lastPublished = workflowVersionMapper.selectById(workflow.getLastPublishedVersionId());
        }
        workflow.setTouchesSyncNodes(
                SyncNodeChangeDetector.touchesSyncNodesOnPublish(workflow, boundTasks, lastPublished, null));
        if (!CollectionUtils.isEmpty(versions)) {
            for (WorkflowVersion version : versions) {
                if (version == null) {
                    continue;
                }
                version.setRollbackTouchesSyncNodes(
                        SyncNodeChangeDetector.syncNodesDiffer(
                                boundTasks, workflow.getTaskGroupName(), version.getStructureSnapshot(), null));
            }
        }
    }

    private void attachLatestInstanceInfo(List<DataWorkflow> workflows) {
        if (CollectionUtils.isEmpty(workflows)) {
            return;
        }
        for (DataWorkflow workflow : workflows) {
            if (workflow.getId() == null) {
                continue;
            }
            WorkflowInstanceCache latest = null;
            boolean realtimeLoaded = false;
            if (workflow.getWorkflowCode() != null && workflow.getWorkflowCode() > 0) {
                try {
                    List<WorkflowInstanceSummary> summaries = dolphinSchedulerService
                            .listWorkflowInstancesAtTarget(dolphinSchedulerService.target(workflow), workflow.getWorkflowCode(), 1);
                    realtimeLoaded = true;
                    if (!summaries.isEmpty()) {
                        latest = mapSummaryToCache(workflow, summaries.get(0));
                    }
                } catch (Exception ex) {
                    log.warn("Failed to fetch latest realtime instance for workflow {}: {}",
                            workflow.getWorkflowName(), ex.getMessage());
                }
            }
            if (latest == null && !realtimeLoaded) {
                latest = workflowInstanceCacheService.findLatest(workflow);
            }
            if (latest != null) {
                applyInstance(
                        workflow,
                        latest.getInstanceId(),
                        latest.getState(),
                        latest.getStartTime(),
                        latest.getEndTime());
            }
        }
    }

    private void applyInstance(DataWorkflow workflow,
            Long instanceId,
            String state,
            Object start,
            Object end) {
        workflow.setLatestInstanceId(instanceId);
        workflow.setLatestInstanceState(state);
        workflow.setLatestInstanceStartTime(toLocalDateTime(start));
        workflow.setLatestInstanceEndTime(toLocalDateTime(end));
    }

    private LocalDateTime toLocalDateTime(Object temporal) {
        if (temporal == null) {
            return null;
        }
        if (temporal instanceof LocalDateTime) {
            return (LocalDateTime) temporal;
        }
        if (temporal instanceof Date) {
            return ((Date) temporal).toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime();
        }
        if (temporal instanceof String) {
            String value = (String) temporal;
            if (!StringUtils.hasText(value)) {
                return null;
            }
            try {
                return parseFlexibleDateTime(value);
            } catch (DateTimeParseException ignore) {
                return null;
            }
        }
        return null;
    }

    private List<WorkflowInstanceCache> mapSummariesToCaches(DataWorkflow workflow,
            List<WorkflowInstanceSummary> summaries) {
        if (workflow == null || CollectionUtils.isEmpty(summaries)) {
            return Collections.emptyList();
        }
        return summaries.stream()
                .map(summary -> mapSummaryToCache(workflow, summary))
                .collect(Collectors.toList());
    }

    private WorkflowInstanceCache mapSummaryToCache(DataWorkflow workflow, WorkflowInstanceSummary summary) {
        WorkflowInstanceCache cache = new WorkflowInstanceCache();
        cache.setWorkflowId(workflow.getId());
        cache.setSpaceId(workflow.getSpaceId());
        cache.setInstanceId(summary.getInstanceId());
        cache.setState(summary.getState());
        cache.setTriggerType(summary.getCommandType());
        cache.setDurationMs(summary.getDurationMs());
        cache.setStartTime(parseToDate(summary.getStartTime()));
        cache.setEndTime(parseToDate(summary.getEndTime()));
        cache.setExtra(summary.getRawJson());
        return cache;
    }

    private Date parseToDate(String text) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        try {
            LocalDateTime ldt = parseFlexibleDateTime(text);
            if (ldt == null) {
                return null;
            }
            return Date.from(ldt.atZone(ZoneId.systemDefault()).toInstant());
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    private LocalDateTime parseFlexibleDateTime(String raw) {
        String candidate = raw.replace("Z", "");
        for (DateTimeFormatter formatter : DATETIME_FORMATS) {
            try {
                return LocalDateTime.parse(candidate, formatter);
            } catch (DateTimeParseException ignore) {
                // try next
            }
        }
        return null;
    }
}
