package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.onedata.portal.dto.workflow.WorkflowDefinitionRequest;
import com.onedata.portal.dto.workflow.WorkflowTaskBinding;
import com.onedata.portal.dto.workflow.WorkflowTopologyResult;
import com.onedata.portal.entity.DataLineage;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.TableTaskRelation;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.entity.WorkflowVersion;
import com.onedata.portal.mapper.DataLineageMapper;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import com.onedata.portal.mapper.WorkflowVersionMapper;
import com.onedata.portal.util.JsonCanonicalizer;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;



/**
 * 工作流写命令服务
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowCommandService {

    private final SpaceAccessService spaces;

    private static final int SNAPSHOT_SCHEMA_VERSION_DEFINITION = 3;
    static final String SYNC_BINDING_ADMIN_MESSAGE = "同步节点的工作流绑定仅空间管理员可变更，请联系空间管理员";

    private final DataWorkflowMapper dataWorkflowMapper;
    private final WorkflowTaskRelationMapper workflowTaskRelationMapper;
    private final DolphinSchedulerService dolphinSchedulerService;
    private final DataTaskMapper dataTaskMapper;
    private final DataTaskIdentityArchiver dataTaskIdentityArchiver;
    private final DataLineageMapper dataLineageMapper;
    private final TableTaskRelationMapper tableTaskRelationMapper;
    private final WorkflowVersionService workflowVersionService;
    private final WorkflowVersionMapper workflowVersionMapper;
    private final ObjectMapper objectMapper;
    private final WorkflowTopologyService workflowTopologyService;
    private final DolphinConfigService dolphinConfigService;
    private final WorkflowTaskRelationService workflowTaskRelationService;
    private final WorkflowDefinitionAssembler workflowDefinitionAssembler;

    public DataWorkflow createWorkflow(WorkflowDefinitionRequest request) {
        DataWorkflow workflow = new DataWorkflow();
        workflow.setSpaceId(spaces.target(request.getSpaceId(), true));
        LocalDateTime now = LocalDateTime.now();
        List<WorkflowTaskBinding> taskBindings = normalizeTaskBindings(request.getTasks());
        request.setTasks(taskBindings);
        List<Long> taskIdsInOrder = workflowTaskRelationService.collectTaskIds(taskBindings);
        spaces.checkTasks(workflow.getSpaceId(), taskIdsInOrder);
        if (containsSyncTask(taskIdsInOrder)) {
            spaces.requireAdmin(workflow.getSpaceId(), SYNC_BINDING_ADMIN_MESSAGE);
        }
        String effectiveGlobalParams =
                request.getGlobalParams() != null
                        ? request.getGlobalParams()
                        : workflow.getGlobalParams();
        validateWorkflowGlobalParamsForBatchSync(effectiveGlobalParams, taskIdsInOrder);
        WorkflowTopologyResult topology = workflowTopologyService.buildTopology(taskIdsInOrder);
        workflow.setWorkflowName(request.getWorkflowName());
        workflow.setDescription(request.getDescription());
        workflow.setDefinitionJson(workflowDefinitionAssembler.defaultJson(request.getDefinitionJson()));
        workflow.setEntryTaskIds(workflowDefinitionAssembler.toJson(
                workflowDefinitionAssembler.orderTaskIds(topology.getEntryTaskIds(), taskIdsInOrder)));
        workflow.setExitTaskIds(workflowDefinitionAssembler.toJson(
                workflowDefinitionAssembler.orderTaskIds(topology.getExitTaskIds(), taskIdsInOrder)));
        workflow.setGlobalParams(request.getGlobalParams());
        workflow.setTaskGroupName(request.getTaskGroupName());
        workflow.setStatus("draft");
        workflow.setPublishStatus("never");
        workflow.setOwnerUserId(spaces.defaultOwnerForCurrentUser(workflow.getSpaceId()));
        dolphinConfigService.bindDraft(workflow, request.getDolphinConfigId(), request.getProjectCode());
        workflowDefinitionAssembler.normalizeWorkflowScheduleDefaults(workflow);
        dataWorkflowMapper.insert(workflow);

        workflowTaskRelationService.persistTaskRelations(workflow.getId(), taskBindings, null, topology);
        workflowDefinitionAssembler.normalizeTaskMetadata(
                taskIdsInOrder, workflow.getTaskGroupName(), workflow.getDolphinConfigId());

        String resolvedDefinitionJson = workflowDefinitionAssembler.resolveDefinitionJson(workflow, request, taskBindings, topology);
        workflow.setDefinitionJson(resolvedDefinitionJson);
        dataWorkflowMapper.updateById(workflow);

        WorkflowVersion version = snapshotWorkflow(workflow, request, resolvedDefinitionJson);
        workflow.setCurrentVersionId(version.getId());
        dataWorkflowMapper.updateById(workflow);

        updateRelationVersion(workflow.getId(), version.getId());
        return workflow;
    }

    public DataWorkflow updateWorkflow(Long workflowId, WorkflowDefinitionRequest request) {
        DataWorkflow workflow = dataWorkflowMapper.selectById(workflowId);
        if (workflow == null) {
            throw new IllegalArgumentException("Workflow not found: " + workflowId);
        }
        spaces.require(workflow.getSpaceId(), true);
        SpaceAccessService.match(workflow.getSpaceId(), request.getSpaceId());
        SpaceAccessService.match(workflowId, request.getWorkflowId());
        List<WorkflowTaskBinding> taskBindings = normalizeTaskBindings(request.getTasks());
        request.setTasks(taskBindings);
        List<Long> taskIdsInOrder = workflowTaskRelationService.collectTaskIds(taskBindings);
        spaces.checkTasks(workflow.getSpaceId(), taskIdsInOrder);
        if (syncTaskBindingsChanged(workflowId, taskIdsInOrder)) {
            spaces.requireAdmin(workflow.getSpaceId(), SYNC_BINDING_ADMIN_MESSAGE);
        }
        String effectiveGlobalParams =
                request.getGlobalParams() != null
                        ? request.getGlobalParams()
                        : workflow.getGlobalParams();
        validateWorkflowGlobalParamsForBatchSync(effectiveGlobalParams, taskIdsInOrder);
        WorkflowTopologyResult topology = workflowTopologyService.buildTopology(taskIdsInOrder);
        workflow.setWorkflowName(request.getWorkflowName());
        workflow.setDescription(request.getDescription());
        workflow.setEntryTaskIds(workflowDefinitionAssembler.toJson(
                workflowDefinitionAssembler.orderTaskIds(topology.getEntryTaskIds(), taskIdsInOrder)));
        workflow.setExitTaskIds(workflowDefinitionAssembler.toJson(
                workflowDefinitionAssembler.orderTaskIds(topology.getExitTaskIds(), taskIdsInOrder)));
        workflow.setGlobalParams(request.getGlobalParams());
        workflow.setTaskGroupName(request.getTaskGroupName());
        workflow.setUpdatedBy(request.getOperator());
        workflow.setUpdatedAt(LocalDateTime.now());
        dolphinConfigService.bindDraft(workflow, request.getDolphinConfigId(), request.getProjectCode());
        workflowDefinitionAssembler.normalizeWorkflowScheduleDefaults(workflow);

        workflowTaskRelationService.persistTaskRelations(workflowId, taskBindings, workflow.getCurrentVersionId(), topology);
        workflowDefinitionAssembler.normalizeTaskMetadata(
                taskIdsInOrder, workflow.getTaskGroupName(), workflow.getDolphinConfigId());

        String resolvedDefinitionJson = workflowDefinitionAssembler.resolveDefinitionJson(workflow, request, taskBindings, topology);
        workflow.setDefinitionJson(resolvedDefinitionJson);
        dataWorkflowMapper.updateById(workflow);

        if (shouldCreateNewVersion(workflow, resolvedDefinitionJson)) {
            WorkflowVersion version = snapshotWorkflow(workflow, request, resolvedDefinitionJson);
            workflow.setCurrentVersionId(version.getId());
            dataWorkflowMapper.updateById(workflow);
            updateRelationVersion(workflowId, version.getId());
        }
        return workflow;
    }

    public DataWorkflow updateOwner(Long workflowId, Long ownerUserId, Long requestedSpaceId) {
        Long spaceId = spaces.workflow(workflowId, true);
        SpaceAccessService.match(spaceId, requestedSpaceId);
        spaces.requireValidOwner(spaceId, ownerUserId);
        int updated = dataWorkflowMapper.updateOwnerUserId(workflowId, spaceId, ownerUserId);
        if (updated == 0) {
            throw new IllegalArgumentException("Workflow not found: " + workflowId);
        }
        DataWorkflow refreshed = dataWorkflowMapper.selectById(workflowId);
        if (refreshed != null) {
            refreshed.setOwnerDisplayName(spaces.resolveUserDisplayName(refreshed.getOwnerUserId()));
        }
        return refreshed;
    }

    public void deleteWorkflow(Long workflowId, boolean cascadeDeleteTasks) {
        deleteWorkflowInternal(workflowId, cascadeDeleteTasks, true);
    }

    /** 空间到期清理（系统任务）调用：跳过已删除空间的成员鉴权，级联软删除关联任务。 */
    public void deleteWorkflowForSpacePurge(Long workflowId) {
        deleteWorkflowInternal(workflowId, true, false);
    }

    private void deleteWorkflowInternal(Long workflowId, boolean cascadeDeleteTasks, boolean checkAccess) {
        com.onedata.portal.audit.OperationAuditContext.Handle audit =
                checkAccess ? com.onedata.portal.audit.OperationAuditContext.active() : null;
        if (audit != null && workflowId != null && workflowId > 0) {
            audit.object("WORKFLOW", String.valueOf(workflowId), audit.objectName());
        }
        if (workflowId == null) {
            throw new IllegalArgumentException("工作流ID不能为空");
        }

        DataWorkflow workflow = dataWorkflowMapper.selectById(workflowId);
        if (workflow == null) {
            if (audit != null) audit.putSummary("noChange", true);
            log.warn("工作流不存在: {}", workflowId);
            return;
        }

        if (audit != null && workflow.getSpaceId() != null) {
            Long boundSpace = com.onedata.auth.context.PrincipalContextHolder.spaceId();
            if ((boundSpace == null || boundSpace.equals(workflow.getSpaceId()))
                    && spaces != null && spaces.isMember(workflow.getSpaceId())) {
                audit.space(workflow.getSpaceId(), spaces.verifiedSpaceName(workflow.getSpaceId()));
                audit.object("WORKFLOW", String.valueOf(workflowId), workflow.getWorkflowName());
            }
        }
        if (checkAccess) {
            spaces.require(workflow.getSpaceId(), true);
        }
        if (audit != null) {
            audit.space(workflow.getSpaceId(), spaces == null ? null : spaces.verifiedSpaceName(workflow.getSpaceId()));
            audit.object("WORKFLOW", String.valueOf(workflowId), workflow.getWorkflowName());
            audit.putSummary("cascadeDeleteTasks", cascadeDeleteTasks);
        }
        List<Long> taskIds = workflowTaskRelationMapper.selectList(
                Wrappers.<WorkflowTaskRelation>lambdaQuery()
                        .eq(WorkflowTaskRelation::getWorkflowId, workflowId))
                .stream()
                .map(WorkflowTaskRelation::getTaskId)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        if (audit != null) {
            audit.putSummary("taskCount", taskIds.size());
        }

        if (checkAccess) {
            spaces.checkTasks(workflow.getSpaceId(), taskIds);
            if (containsSyncTask(taskIds)) {
                spaces.requireAdmin(workflow.getSpaceId(), SYNC_BINDING_ADMIN_MESSAGE);
            }
        }
        log.info("开始删除工作流: workflowId={}, workflowCode={}, cascadeDeleteTasks={}, taskCount={}",
                workflowId, workflow.getWorkflowCode(), cascadeDeleteTasks, taskIds.size());

        try {
            if (workflow.getWorkflowCode() != null && workflow.getWorkflowCode() > 0) {
                boolean dolphinWorkflowExists = false;
                try {
                    DolphinConfig target = dolphinSchedulerService.target(workflow);
                    dolphinWorkflowExists = dolphinSchedulerService.checkWorkflowExistsAtTarget(
                            target, workflow.getWorkflowCode());
                    if (!dolphinWorkflowExists) {
                        log.info("DolphinScheduler中不存在工作流，跳过同步删除: {}", workflow.getWorkflowCode());
                    } else {
                        if (workflow.getDolphinScheduleId() != null && workflow.getDolphinScheduleId() > 0) {
                            try {
                                dolphinSchedulerService.offlineWorkflowScheduleAtTarget(
                                        target, workflow.getDolphinScheduleId());
                            } catch (Exception ex) {
                                log.warn("Failed to offline schedule {} before workflow delete: {}",
                                        workflow.getDolphinScheduleId(), ex.getMessage());
                            }
                        }
                        dolphinSchedulerService.setWorkflowReleaseStateAtTarget(
                                target, workflow.getWorkflowCode(), "OFFLINE");
                        dolphinSchedulerService.deleteWorkflowAtTarget(target, workflow.getWorkflowCode());
                        log.info("已删除DolphinScheduler中的工作流定义: {}", workflow.getWorkflowCode());
                    }
                } catch (Exception e) {
                    if (!checkAccess && (dolphinWorkflowExists || !isMissingDolphinProject(e))) {
                        throw e;
                    }
                    log.warn("删除DolphinScheduler工作流定义失败: {}", e.getMessage());
                }
            }

            if (cascadeDeleteTasks && !taskIds.isEmpty()) {
                dataLineageMapper.delete(
                        Wrappers.<DataLineage>lambdaQuery()
                                .in(DataLineage::getTaskId, taskIds));
                tableTaskRelationMapper.delete(
                        Wrappers.<TableTaskRelation>lambdaQuery()
                                .in(TableTaskRelation::getTaskId, taskIds));
                // 与单任务删除一致：软删除前归档唯一键，否则同名任务再次级联删除会触发 duplicate key
                dataTaskIdentityArchiver.archiveByIds(taskIds);
                dataTaskMapper.deleteBatchIds(taskIds);
                log.info("已级联软删除任务: workflowId={}, taskCount={}", workflowId, taskIds.size());
            }

            workflowTaskRelationMapper.hardDeleteByWorkflowId(workflowId);
            log.info("已删除工作流任务关联关系: workflowId={}", workflowId);

            dataWorkflowMapper.deleteById(workflowId);
            log.info("已软删除工作流定义: {}", workflowId);

            log.info("工作流删除完成: workflowId={}", workflowId);
        } catch (Exception e) {
            log.error("删除工作流失败: {}", workflowId, e);
            throw new RuntimeException("删除工作流失败: " + e.getMessage(), e);
        }
    }

    private static boolean isMissingDolphinProject(Exception e) {
        String msg = e.getMessage();
        return msg != null && (msg.contains("项目编码与绑定不符") || msg.contains("未找到 Dolphin 项目"));
    }

    private void updateRelationVersion(Long workflowId, Long versionId) {
        WorkflowTaskRelation update = new WorkflowTaskRelation();
        update.setVersionId(versionId);
        workflowTaskRelationMapper.update(update,
                Wrappers.<WorkflowTaskRelation>lambdaUpdate()
                        .eq(WorkflowTaskRelation::getWorkflowId, workflowId));
    }

    /**
     * 当外部路径（如单任务保存刷新工作流定义）改变了已发布工作流的平台定义内容时，
     * 创建新的待发布草稿版本，确保 {@code currentVersionId != lastPublishedVersionId}。
     */
    public WorkflowVersion createVersionIfChanged(
            DataWorkflow workflow,
            String incomingSnapshotJson,
            String changeSummary,
            String triggerSource,
            String operator) {
        if (workflow == null || workflow.getId() == null || !StringUtils.hasText(incomingSnapshotJson)) {
            return null;
        }
        if (!shouldCreateNewVersion(workflow, incomingSnapshotJson)) {
            return null;
        }
        return workflowVersionService.createVersion(
                workflow.getId(),
                incomingSnapshotJson,
                StringUtils.hasText(changeSummary) ? changeSummary : "updated workflow definition",
                StringUtils.hasText(triggerSource) ? triggerSource : "task_save",
                StringUtils.hasText(operator) ? operator : "system",
                SNAPSHOT_SCHEMA_VERSION_DEFINITION,
                null);
    }

    private WorkflowVersion snapshotWorkflow(DataWorkflow workflow,
            WorkflowDefinitionRequest request,
            String snapshotJson) {
        boolean isInitial = workflow.getCurrentVersionId() == null;
        String changeSummary = isInitial ? "initial workflow definition" : "updated workflow definition";
        return workflowVersionService.createVersion(
                workflow.getId(),
                snapshotJson,
                StringUtils.hasText(request.getDescription()) ? request.getDescription() : changeSummary,
                request.getTriggerSource(),
                request.getOperator(),
                SNAPSHOT_SCHEMA_VERSION_DEFINITION,
                null);
    }

    private boolean shouldCreateNewVersion(DataWorkflow workflow, String incomingSnapshotJson) {
        if (workflow == null) {
            return true;
        }
        if (workflow.getCurrentVersionId() == null) {
            return true;
        }
        WorkflowVersion currentVersion = workflowVersionMapper.selectById(workflow.getCurrentVersionId());
        if (currentVersion == null || !StringUtils.hasText(currentVersion.getStructureSnapshot())) {
            return true;
        }
        if (!Objects.equals(currentVersion.getSnapshotSchemaVersion(), SNAPSHOT_SCHEMA_VERSION_DEFINITION)) {
            return true;
        }
        String currentHash = snapshotContentHash(currentVersion.getStructureSnapshot());
        String incomingHash = snapshotContentHash(incomingSnapshotJson);
        if (!StringUtils.hasText(currentHash) || !StringUtils.hasText(incomingHash)) {
            return true;
        }
        return !Objects.equals(currentHash, incomingHash);
    }

    private String snapshotContentHash(String snapshotJson) {
        return snapshotContentHash(objectMapper, snapshotJson);
    }

    public static String snapshotContentHash(ObjectMapper mapper, String snapshotJson) {
        if (!StringUtils.hasText(snapshotJson)) {
            return null;
        }
        try {
            ObjectMapper effectiveMapper = mapper != null ? mapper : new ObjectMapper();
            JsonNode node = effectiveMapper.readTree(snapshotJson);
            if (node != null && node.isObject()) {
                ObjectNode root = (ObjectNode) node;
                root.remove("meta");
                stripVolatileWorkflowStatusFields(root);
                stripDeployedBatchSyncPayloadFields(effectiveMapper, root);
            }
            String normalized = node != null ? JsonCanonicalizer.canonicalize(node) : snapshotJson.trim();
            return JsonCanonicalizer.sha256(normalized);
        } catch (Exception e) {
            // 非法 JSON 时退化为对原始文本取哈希
            log.trace("规范化快照 JSON 失败，回退原始文本哈希", e);
            return JsonCanonicalizer.sha256(snapshotJson.trim());
        }
    }

    private static void stripVolatileWorkflowStatusFields(ObjectNode root) {
        for (String key : new String[] {"processDefinition", "workflowDefinition", "workflow", "xPlatformWorkflowMeta"}) {
            JsonNode section = root.get(key);
            if (section instanceof ObjectNode) {
                ObjectNode sectionObj = (ObjectNode) section;
                sectionObj.remove("publishStatus");
                sectionObj.remove("status");
                sectionObj.remove("releaseState");
            }
        }
    }

    /**
     * 平台版本去重比较只看平台定义本身（{@code xPlatformTaskMeta.syncConfig} 等），忽略发布后写入
     * SEATUNNEL 节点的运行态下发载荷（{@code environmentCode} 与渲染后的 {@code taskParams}），
     * 避免已发布工作流在无定义改动时执行 {@code syncCurrentVersion} 误生成新草稿版本。
     */
    private static void stripDeployedBatchSyncPayloadFields(ObjectMapper mapper, ObjectNode root) {
        JsonNode taskList = root.get("taskDefinitionList");
        if (!(taskList instanceof ArrayNode)) {
            return;
        }
        for (JsonNode taskNode : (ArrayNode) taskList) {
            if (!(taskNode instanceof ObjectNode)) {
                continue;
            }
            ObjectNode taskObject = (ObjectNode) taskNode;
            String nodeType = null;
            if (taskObject.hasNonNull("nodeType")) {
                nodeType = taskObject.get("nodeType").asText(null);
            } else if (taskObject.hasNonNull("taskType")) {
                nodeType = taskObject.get("taskType").asText(null);
            }
            if (!BatchSyncConfigService.NODE_TYPE_SEATUNNEL.equalsIgnoreCase(nodeType)) {
                continue;
            }
            taskObject.remove("environmentCode");
            taskObject.set("taskParams", mapper.createObjectNode());
        }
    }

    private List<WorkflowTaskBinding> normalizeTaskBindings(List<WorkflowTaskBinding> tasks) {
        if (CollectionUtils.isEmpty(tasks)) {
            return Collections.emptyList();
        }
        return tasks;
    }

    private boolean containsSyncTask(List<Long> taskIds) {
        return !CollectionUtils.isEmpty(taskIds) && dataTaskMapper != null
                && SyncNodeChangeDetector.hasAnySyncTask(dataTaskMapper.selectBatchIds(taskIds));
    }

    private boolean syncTaskBindingsChanged(Long workflowId, List<Long> nextTaskIds) {
        if (dataTaskMapper == null || workflowTaskRelationMapper == null) return false;
        java.util.Set<Long> before = workflowTaskRelationMapper.selectList(
                Wrappers.<WorkflowTaskRelation>lambdaQuery().eq(WorkflowTaskRelation::getWorkflowId, workflowId))
                .stream().map(WorkflowTaskRelation::getTaskId).filter(Objects::nonNull).collect(Collectors.toSet());
        java.util.Set<Long> after = CollectionUtils.isEmpty(nextTaskIds) ? java.util.Set.of()
                : nextTaskIds.stream().filter(Objects::nonNull).collect(Collectors.toSet());
        java.util.Set<Long> diff = new java.util.LinkedHashSet<>(before);
        diff.addAll(after);
        java.util.Set<Long> both = new java.util.HashSet<>(before);
        both.retainAll(after);
        diff.removeAll(both);
        return !diff.isEmpty() && SyncNodeChangeDetector.hasAnySyncTask(dataTaskMapper.selectBatchIds(diff));
    }

    private void validateWorkflowGlobalParamsForBatchSync(String globalParams, List<Long> taskIds) {
        if (!StringUtils.hasText(globalParams) || CollectionUtils.isEmpty(taskIds)) {
            return;
        }
        List<DataTask> tasks = dataTaskMapper.selectBatchIds(taskIds);
        if (CollectionUtils.isEmpty(tasks)) {
            return;
        }
        boolean hasBatchSyncTask = tasks.stream()
                .filter(Objects::nonNull)
                .anyMatch(task -> BatchSyncConfigService.NODE_TYPE_SEATUNNEL
                        .equalsIgnoreCase(task.getDolphinNodeType()));
        if (hasBatchSyncTask) {
            BatchSyncConfigService.validateNoReservedOdwParams(globalParams, objectMapper);
        }
    }
}
