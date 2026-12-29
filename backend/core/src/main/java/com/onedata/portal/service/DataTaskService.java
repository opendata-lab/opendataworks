package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.DolphinDatasourceOption;
import com.onedata.portal.dto.DolphinTaskGroupOption;
import com.onedata.portal.dto.TaskDefinitionRequest;
import com.onedata.portal.dto.TaskExecutionStatus;
import com.onedata.portal.dto.dolphin.DolphinTaskInstance;
import com.onedata.portal.dto.task.TaskLineageResponse;
import com.onedata.portal.dto.workflow.WorkflowInstanceSummary;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.entity.DataLineage;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.entity.TableTaskRelation;
import com.onedata.portal.entity.TaskExecutionLog;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.DataLineageMapper;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.mapper.TaskExecutionLogMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import com.onedata.portal.service.lineage.LineageValidationMode;
import com.onedata.portal.service.lineage.TaskLineageConsistencyChecker;
import com.onedata.portal.service.lineage.TaskLineageWriteService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** 任务服务 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DataTaskService {

    private final SpaceAccessService spaces;

    private static final int DEFAULT_TASK_PRIORITY = 5;
    private static final int DEFAULT_TASK_VERSION = 1;
    private static final int DEFAULT_TASK_RETRY_TIMES = 1;
    private static final int DEFAULT_TASK_RETRY_INTERVAL = 1;
    private static final int DEFAULT_TASK_TIMEOUT_SECONDS = 60;
    private static final String DEFAULT_DOLPHIN_FLAG = "YES";
    private static final String DEFAULT_OPERATOR = "system";
    static final String SYNC_NODE_ADMIN_MESSAGE = "同步节点仅空间管理员可创建、编辑或删除，请联系空间管理员";

    private enum UpdateSource { SAVE, RUNTIME_SYNC, VERSION_ROLLBACK }

    private final DataTaskMapper dataTaskMapper;
    private final DataTaskIdentityArchiver dataTaskIdentityArchiver;
    private final DataLineageMapper dataLineageMapper;
    private final TaskExecutionLogMapper executionLogMapper;
    private final TableTaskRelationMapper tableTaskRelationMapper;
    private final WorkflowTaskRelationMapper workflowTaskRelationMapper;
    private final DataWorkflowMapper dataWorkflowMapper;
    private final DolphinSchedulerService dolphinSchedulerService;
    private final DataQueryService dataQueryService;
    private final DorisClusterService dorisClusterService;
    private final WorkflowService workflowService;
    private final TaskLineageWriteService taskLineageWriteService;
    private final TaskLineageConsistencyChecker taskLineageConsistencyChecker;
    private final BatchSyncConfigService batchSyncConfigService;
    private final DataTableService dataTableService;
    private final WorkflowTableWriterGuard tableWriterGuard;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SpaceDatasourceMapper spaceDatasourceMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DorisClusterMapper dorisClusterMapper;

    void setSpaceDatasourceDependencies(SpaceDatasourceMapper spaceDatasourceMapper, DorisClusterMapper dorisClusterMapper) {
        this.spaceDatasourceMapper = spaceDatasourceMapper;
        this.dorisClusterMapper = dorisClusterMapper;
    }

    /** 分页查询任务列表 */
    public Page<DataTask> list(
            int pageNum,
            int pageSize,
            String taskType,
            String dolphinNodeType,
            String status,
            String taskName,
            Long workflowId,
            Long upstreamTaskId,
            Long downstreamTaskId) {
        return list(pageNum, pageSize, taskType, dolphinNodeType, status, taskName, workflowId,
                upstreamTaskId, downstreamTaskId, null);
    }

    public Page<DataTask> list(
            int pageNum,
            int pageSize,
            String taskType,
            String dolphinNodeType,
            String status,
            String taskName,
            Long workflowId,
            Long upstreamTaskId,
            Long downstreamTaskId, Long spaceId) {
        return listFiltered(pageNum, pageSize, taskType, dolphinNodeType, status, taskName, workflowId,
                upstreamTaskId, downstreamTaskId, spaceId, null);
    }

    public Page<DataTask> listByOwner(String owner, int pageNum, int pageSize, String taskType,
            String status, Long workflowId, Long upstreamTaskId, Long downstreamTaskId) {
        return listFiltered(pageNum, pageSize, taskType, null, status, null, workflowId,
                upstreamTaskId, downstreamTaskId, null, owner);
    }

    private Page<DataTask> listFiltered(int pageNum, int pageSize, String taskType, String dolphinNodeType,
            String status, String taskName, Long workflowId, Long upstreamTaskId, Long downstreamTaskId,
            Long spaceId, String owner) {
        Set<Long> allowed = spaces.readable(spaceId);
        Page<DataTask> page = new Page<>(pageNum, pageSize);
        LambdaQueryWrapper<DataTask> wrapper = new LambdaQueryWrapper<>();

        if (allowed.isEmpty()) wrapper.apply("1 = 0");
        else wrapper.in(DataTask::getSpaceId, allowed);
        if (owner != null) wrapper.eq(DataTask::getOwner, owner);
        if (StringUtils.hasText(taskName)) {
            wrapper.like(DataTask::getTaskName, taskName);
        }

        if (taskType != null && !taskType.isEmpty()) {
            wrapper.eq(DataTask::getTaskType, taskType);
        }
        if (StringUtils.hasText(dolphinNodeType)) {
            wrapper.eq(DataTask::getDolphinNodeType, dolphinNodeType);
        }
        if (status != null && !status.isEmpty()) {
            wrapper.eq(DataTask::getStatus, status);
        }

        if (workflowId != null) {
            Long parentSpace = spaces.workflow(workflowId, false);
            SpaceAccessService.match(parentSpace, spaceId);
            wrapper.eq(DataTask::getSpaceId, parentSpace);
            List<Long> workflowTaskIds = findTaskIdsByWorkflow(workflowId);
            applyIdFilter(wrapper, workflowTaskIds);
        }

        if (upstreamTaskId != null) {
            Long parentSpace = spaces.task(upstreamTaskId);
            SpaceAccessService.match(parentSpace, spaceId);
            wrapper.eq(DataTask::getSpaceId, parentSpace);
            List<Long> downstreamTaskIds = findDownstreamTaskIds(upstreamTaskId);
            applyIdFilter(wrapper, downstreamTaskIds);
        }

        if (downstreamTaskId != null) {
            Long parentSpace = spaces.task(downstreamTaskId);
            SpaceAccessService.match(parentSpace, spaceId);
            wrapper.eq(DataTask::getSpaceId, parentSpace);
            List<Long> upstreamTaskIdsForDownstream = findUpstreamTaskIds(downstreamTaskId);
            applyIdFilter(wrapper, upstreamTaskIdsForDownstream);
        }

        wrapper.orderByDesc(DataTask::getCreatedAt);
        Page<DataTask> result = dataTaskMapper.selectPage(page, wrapper);
        enrichWorkflowMetadata(result.getRecords());
        attachExecutionStatus(result.getRecords());
        hydrateSyncConfigs(result.getRecords());
        return result;
    }

    /** 根据ID获取任务 */
    public DataTask getById(Long id) {
        DataTask task = dataTaskMapper.selectById(id);
        if (task == null) {
            return null;
        }
        spaces.require(task.getSpaceId(), false);
        enrichWorkflowMetadata(Collections.singletonList(task));
        hydrateSyncConfigs(Collections.singletonList(task));
        return task;
    }

    /** 创建任务 */
    @Transactional
    public DataTask create(DataTask task, List<Long> inputTableIds, List<Long> outputTableIds) {
        return create(task, inputTableIds, outputTableIds, LineageValidationMode.LENIENT);
    }

    /** 创建任务时按传入值处理血缘。 */
    @Transactional
    public DataTask create(
            DataTask task,
            List<Long> inputTableIds,
            List<Long> outputTableIds,
            LineageValidationMode validationMode) {
        if (task == null) {
            throw new IllegalArgumentException("任务不能为空");
        }
        validateTaskKind(task);
        BatchSyncConfigService.ResolvedBatchSyncConfig resolvedBatchSync = null;
        task.setId(null);
        task.setSpaceId(spaces.target(task.getSpaceId(), true));
        spaces.bind(task.getSpaceId());
        if (task.getWorkflowId() != null)
            SpaceAccessService.match(spaces.workflow(task.getWorkflowId(), true), task.getSpaceId());
        List<Long> effectiveInputTableIds = inputTableIds;
        List<Long> effectiveOutputTableIds = outputTableIds;

        if (isBatchSyncNodeType(task.getDolphinNodeType())) {
            spaces.requireAdmin(task.getSpaceId(), SYNC_NODE_ADMIN_MESSAGE);
            task.setDolphinNodeType(BatchSyncConfigService.NODE_TYPE_SEATUNNEL);
            resolvedBatchSync = batchSyncConfigService.resolveAndValidate(task.getSyncConfig());
            validateWorkflowGlobalParamsForBatchSync(task.getWorkflowId());
            effectiveInputTableIds = Collections.singletonList(resolvedBatchSync.getSourceTableId());
            effectiveOutputTableIds = Collections.singletonList(resolvedBatchSync.getTargetTableId());
            validateCallerLineageAgainstDerived(
                    inputTableIds, outputTableIds, effectiveInputTableIds, effectiveOutputTableIds);
            task.setSyncConfigJson(resolvedBatchSync.getCanonicalJson());
            task.setSpaceDatasourceId(null);
            task.setDatasourceName(null);
            task.setDatasourceType(null);
        } else {
            task.setSyncConfigJson(null);
            resolveAndApplySqlSpaceDatasource(task, null, task.getSpaceId());
        }

        validateLineageVisibility(validationMode, effectiveInputTableIds, effectiveOutputTableIds);
        validateTask(task, effectiveInputTableIds, effectiveOutputTableIds, validationMode);
        tableWriterGuard.lock(task.getWorkflowId());
        List<String> warnings =
                tableWriterGuard.checkSave(task.getWorkflowId(), null, effectiveOutputTableIds);
        task.setLineageManual(Integer.valueOf(1).equals(task.getLineageManual()) ? 1 : 0);

        // 检查任务名称是否已存在
        if (nameExists(task.getTaskName(), null, task.getSpaceId())) {
            throw new BusinessException("任务名称已存在: " + task.getTaskName());
        }

        if (!StringUtils.hasText(task.getTaskCode())) {
            task.setTaskCode(generateUniqueTaskCode(task.getTaskName()));
        }
        DataTask exists =
                dataTaskMapper.selectOne(
                        new LambdaQueryWrapper<DataTask>()
                                .eq(DataTask::getTaskCode, task.getTaskCode()));
        if (exists != null) {
            throw new BusinessException("任务编码已存在: " + task.getTaskCode());
        }
        dataTaskIdentityArchiver.releaseDeletedTaskCode(task.getSpaceId(), task.getTaskCode());

        task.setStatus("draft");

        dataTaskMapper.insert(task);
        log.info("Created task: {}", task.getTaskName());

        // 血缘与表任务关系走统一写入口，保证与工作流定义同源
        taskLineageWriteService.replaceTaskLineage(
                task.getId(), effectiveInputTableIds, effectiveOutputTableIds);

        // 如果提供了 wokflowId，建立工作流关联
        if (task.getWorkflowId() != null) {
            WorkflowTaskRelation existingRelation =
                    workflowTaskRelationMapper.selectOne(
                            Wrappers.<WorkflowTaskRelation>lambdaQuery()
                                    .eq(WorkflowTaskRelation::getWorkflowId, task.getWorkflowId())
                                    .eq(WorkflowTaskRelation::getTaskId, task.getId()));

            if (existingRelation == null) {
                WorkflowTaskRelation relation = new WorkflowTaskRelation();
                relation.setWorkflowId(task.getWorkflowId());
                relation.setTaskId(task.getId());
                relation.setUpstreamTaskCount(
                        tableTaskRelationMapper.countUpstreamTasks(task.getId()));
                relation.setDownstreamTaskCount(
                        tableTaskRelationMapper.countDownstreamTasks(task.getId()));
                workflowTaskRelationMapper.insert(relation);
            }

            // 重新计算该工作流中所有任务的上下游关系
            workflowService.refreshTaskRelations(task.getWorkflowId());
        }

        normalizeTaskMetadataOnPersist(task.getId(), task.getWorkflowId(), null, task.getOwner());
        DataTask persisted = dataTaskMapper.selectById(task.getId());
        DataTask result = persisted != null ? persisted : task;
        result.setWarnings(warnings);
        attachResolvedSyncConfig(result, resolvedBatchSync);
        return result;
    }

    /** 更新任务（宽松校验） */
    @Transactional
    public DataTask update(DataTask task, List<Long> inputTableIds, List<Long> outputTableIds) {
        return update(task, inputTableIds, outputTableIds, LineageValidationMode.LENIENT);
    }

    /**
     * 更新任务。
     *
     * <p>血缘按侧独立合并，语义固定为：
     *
     * <ul>
     *   <li>{@code null}（字段省略）：保留原值
     *   <li>{@code []}：清空该侧
     *   <li>非空数组：全量替换该侧
     * </ul>
     *
     * <p>执行顺序是"读取已有血缘 → 按侧合并 → 校验最终列表 → 写入"。校验失败前不删除任何记录， 避免出现"校验抛错但血缘已被清空"的中间态。
     */
    @Transactional
    public DataTask update(
            DataTask task,
            List<Long> inputTableIds,
            List<Long> outputTableIds,
            LineageValidationMode validationMode) {
        return update(task, inputTableIds, outputTableIds, validationMode, true);
    }

    @Transactional
    public DataTask update(
            DataTask task,
            List<Long> inputTableIds,
            List<Long> outputTableIds,
            LineageValidationMode validationMode,
            boolean createWorkflowDraftVersion) {
        return update(
                task,
                inputTableIds,
                outputTableIds,
                validationMode,
                createWorkflowDraftVersion,
                true);
    }

    @Transactional
    public DataTask update(
            DataTask task,
            List<Long> inputTableIds,
            List<Long> outputTableIds,
            LineageValidationMode validationMode,
            boolean createWorkflowDraftVersion,
            boolean workflowIdProvided) {
        return update(task, inputTableIds, outputTableIds, validationMode,
                createWorkflowDraftVersion, workflowIdProvided, UpdateSource.SAVE);
    }

    DataTask updateFromRuntimeSync(DataTask task, List<Long> inputTableIds, List<Long> outputTableIds) {
        return update(task, inputTableIds, outputTableIds, LineageValidationMode.LENIENT,
                true, true, UpdateSource.RUNTIME_SYNC);
    }

    // The enclosing rollback checks the complete target workflow against its original writer set.
    DataTask restoreVersionTask(DataTask task, List<Long> inputTableIds, List<Long> outputTableIds) {
        return update(task, inputTableIds, outputTableIds, LineageValidationMode.LENIENT,
                false, true, UpdateSource.VERSION_ROLLBACK);
    }

    private DataTask update(
            DataTask task, List<Long> inputTableIds, List<Long> outputTableIds,
            LineageValidationMode validationMode, boolean createWorkflowDraftVersion,
            boolean workflowIdProvided, UpdateSource source) {
        if (task == null) {
            throw new IllegalArgumentException("任务不能为空");
        }
        if (source == UpdateSource.SAVE) validateTaskKind(task);
        // 加排他行锁读取最新已提交的任务行，避免并发更新读取旧 syncConfigJson 写出互相矛盾的定义与血缘。
        DataTask exists =
                task.getId() == null
                        ? null
                        : dataTaskMapper.selectOne(
                                Wrappers.<DataTask>lambdaQuery()
                                        .eq(DataTask::getId, task.getId())
                                        .last("FOR UPDATE"));
        if (exists == null) {
            throw new BusinessException("任务不存在");
        }

        WorkflowTaskRelation workflowRelation =
                workflowTaskRelationMapper.selectOne(
                        Wrappers.<WorkflowTaskRelation>lambdaQuery()
                                .eq(WorkflowTaskRelation::getTaskId, task.getId())
                                .last("FOR UPDATE"));
        Long previousWorkflowId =
                workflowRelation != null ? workflowRelation.getWorkflowId() : null;
        Long effectiveWorkflowId = workflowIdProvided ? task.getWorkflowId() : previousWorkflowId;
        spaces.require(exists.getSpaceId(), true);
        spaces.bind(exists.getSpaceId());
        SpaceAccessService.match(exists.getSpaceId(), task.getSpaceId());
        task.setSpaceId(exists.getSpaceId());
        String effectiveNodeType =
                normalizeText(
                        task.getDolphinNodeType() != null
                                ? task.getDolphinNodeType()
                                : exists.getDolphinNodeType());
        if (isBatchSyncNodeType(exists.getDolphinNodeType()) || isBatchSyncNodeType(effectiveNodeType)) {
            spaces.requireAdmin(exists.getSpaceId(), SYNC_NODE_ADMIN_MESSAGE);
        }
        if (previousWorkflowId != null)
            SpaceAccessService.match(spaces.workflow(previousWorkflowId, true), exists.getSpaceId());
        if (effectiveWorkflowId != null && !effectiveWorkflowId.equals(previousWorkflowId))
            SpaceAccessService.match(spaces.workflow(effectiveWorkflowId, true), exists.getSpaceId());
        tableWriterGuard.lock(previousWorkflowId, effectiveWorkflowId);
        if (Integer.valueOf(1).equals(exists.getLineageManual()) || task.getLineageManual() != null) {
            task.setLineageManual(Integer.valueOf(1).equals(exists.getLineageManual())
                    || Integer.valueOf(1).equals(task.getLineageManual()) ? 1 : 0);
        }
        if (source == UpdateSource.RUNTIME_SYNC && Integer.valueOf(1).equals(exists.getLineageManual())) {
            inputTableIds = null;
            outputTableIds = null;
        }

        boolean lineageProvided = inputTableIds != null || outputTableIds != null;
        TaskLineageResponse currentLineage = getTaskLineage(task.getId());
        List<Long> finalInputTableIds;
        List<Long> finalOutputTableIds;
        boolean shouldWriteLineage;
        BatchSyncConfigService.ResolvedBatchSyncConfig resolvedBatchSync = null;
        boolean clearStoredSyncConfig = false;
        boolean clearStoredSpaceDatasource = false;

        if (isBatchSyncNodeType(effectiveNodeType)) {
            if (task.getDolphinNodeType() != null) {
                task.setDolphinNodeType(BatchSyncConfigService.NODE_TYPE_SEATUNNEL);
            }
            boolean syncConfigProvided = task.getSyncConfig() != null;
            if (syncConfigProvided) {
                resolvedBatchSync = batchSyncConfigService.resolveAndValidate(task.getSyncConfig());
                task.setSyncConfigJson(resolvedBatchSync.getCanonicalJson());
            } else {
                resolvedBatchSync =
                        batchSyncConfigService.resolveAndValidateStored(exists.getSyncConfigJson());
                task.setSyncConfigJson(null);
            }
            validateWorkflowGlobalParamsForBatchSync(effectiveWorkflowId);
            finalInputTableIds = Collections.singletonList(resolvedBatchSync.getSourceTableId());
            finalOutputTableIds = Collections.singletonList(resolvedBatchSync.getTargetTableId());
            validateCallerLineageAgainstDerived(
                    inputTableIds, outputTableIds, finalInputTableIds, finalOutputTableIds);
            shouldWriteLineage =
                    syncConfigProvided
                            || lineageProvided
                            || !sameTableIdSet(
                                    currentLineage.getInputTableIds(), finalInputTableIds)
                            || !sameTableIdSet(
                                    currentLineage.getOutputTableIds(), finalOutputTableIds);
            task.setSpaceDatasourceId(null);
            task.setDatasourceName(null);
            task.setDatasourceType(null);
            clearStoredSpaceDatasource = exists.getSpaceDatasourceId() != null
                    || StringUtils.hasText(exists.getDatasourceName())
                    || StringUtils.hasText(exists.getDatasourceType());
        } else {
            // 先按侧合并出最终血缘，再用最终结果校验。
            // 只传一侧时，另一侧必须沿用库里的既有值，否则"只替换输入"会被误判成"输出为空"。
            finalInputTableIds =
                    inputTableIds != null ? inputTableIds : currentLineage.getInputTableIds();
            finalOutputTableIds =
                    outputTableIds != null ? outputTableIds : currentLineage.getOutputTableIds();
            shouldWriteLineage = lineageProvided;
            if (currentLineage.isDeletedReference()
                    && (lineageProvided || !Integer.valueOf(1).equals(task.getLineageManual()))) {
                var resolved = taskLineageConsistencyChecker.resolveRecreated(
                        buildEffectiveTaskForValidation(task, exists), finalInputTableIds, finalOutputTableIds);
                if (resolved != null) {
                    finalInputTableIds = resolved.getInputTableIds();
                    finalOutputTableIds = resolved.getOutputTableIds();
                    shouldWriteLineage = true;
                }
            }
            task.setSyncConfigJson(null);
            clearStoredSyncConfig = StringUtils.hasText(exists.getSyncConfigJson());
            resolveAndApplySqlSpaceDatasource(task, exists, exists.getSpaceId());
            clearStoredSpaceDatasource = !"SQL".equalsIgnoreCase(effectiveNodeType)
                    && (exists.getSpaceDatasourceId() != null
                            || StringUtils.hasText(exists.getDatasourceName())
                            || StringUtils.hasText(exists.getDatasourceType()));
        }

        if (shouldWriteLineage) {
            validateLineageVisibility(validationMode, inputTableIds, outputTableIds,
                    finalInputTableIds, finalOutputTableIds);
        }
        validateTask(task, finalInputTableIds, finalOutputTableIds, validationMode, exists);
        List<String> warnings = source == UpdateSource.VERSION_ROLLBACK
                ? List.of()
                : tableWriterGuard.checkSave(effectiveWorkflowId, task.getId(), finalOutputTableIds);

        // 检查任务名称是否已被其他任务使用
        if (!StringUtils.hasText(task.getTaskName())) {
            // taskName 为空时不检查
        } else if (!task.getTaskName().equals(exists.getTaskName())
                && nameExists(task.getTaskName(), task.getId(), exists.getSpaceId())) {
            throw new BusinessException("任务名称已存在: " + task.getTaskName());
        }

        // 更新任务基本信息
        dataTaskMapper.updateById(task);
        if (clearStoredSyncConfig) {
            dataTaskMapper.update(
                    null,
                    Wrappers.<DataTask>lambdaUpdate()
                            .eq(DataTask::getId, task.getId())
                            .set(DataTask::getSyncConfigJson, null));
        }
        if (clearStoredSpaceDatasource) {
            dataTaskMapper.update(
                    null,
                    Wrappers.<DataTask>lambdaUpdate()
                            .eq(DataTask::getId, task.getId())
                            .set(DataTask::getSpaceDatasourceId, null)
                            .set(DataTask::getDatasourceName, null)
                            .set(DataTask::getDatasourceType, null));
        }
        log.info("Updated task: {}", task.getTaskName());

        // 两侧都省略且定义未变更时完全跳过血缘写入，避免无谓的删除重建。
        if (shouldWriteLineage) {
            taskLineageWriteService.replaceTaskLineage(
                    task.getId(), finalInputTableIds, finalOutputTableIds);
        }

        syncWorkflowRelation(
                task.getId(), effectiveWorkflowId, workflowRelation, previousWorkflowId);

        normalizeTaskMetadataOnPersist(
                task.getId(),
                effectiveWorkflowId,
                previousWorkflowId,
                task.getOwner(),
                createWorkflowDraftVersion);
        DataTask persisted = dataTaskMapper.selectById(task.getId());
        DataTask result = persisted != null ? persisted : task;
        result.setWorkflowId(effectiveWorkflowId);
        result.setWarnings(warnings);
        attachResolvedSyncConfig(result, resolvedBatchSync);
        return result;
    }

    /** 发布任务到 DolphinScheduler。该操作会同步所有 Dolphin 引擎的任务定义， 根据血缘信息自动建立上下游依赖。 */
    @Transactional
    public void publish(Long taskId) {
        log.info("开始发布任务: taskId={}", taskId);

        DataTask target = dataTaskMapper.selectById(taskId);
        if (target == null) {
            log.error("任务不存在: taskId={}", taskId);
            throw new RuntimeException("任务不存在: ID=" + taskId);
        }
        spaces.require(target.getSpaceId(), true);
        if (!"dolphin".equalsIgnoreCase(target.getEngine())) {
            log.error("不支持的引擎类型: taskId={}, engine={}", taskId, target.getEngine());
            throw new RuntimeException("仅支持 Dolphin 引擎任务发布，当前引擎: " + target.getEngine());
        }

        log.info(
                "任务信息: taskCode={}, taskName={}, engine={}",
                target.getTaskCode(),
                target.getTaskName(),
                target.getEngine());

        // 旧同步入口只收集本空间的 Dolphin 任务。
        List<DataTask> dolphinTasks =
                dataTaskMapper.selectList(
                        new LambdaQueryWrapper<DataTask>()
                                .eq(DataTask::getSpaceId, target.getSpaceId())
                                .eq(DataTask::getEngine, "dolphin")
                                .orderByAsc(DataTask::getId));
        if (dolphinTasks.isEmpty()) {
            log.error("未找到任何 Dolphin 引擎任务");
            throw new RuntimeException("未找到任何 Dolphin 引擎任务");
        }
        // The default space may contain legacy workflows from several environments.
        var owners = workflowTaskRelationMapper.selectList(Wrappers.<WorkflowTaskRelation>lambdaQuery()
                        .in(WorkflowTaskRelation::getTaskId, dolphinTasks.stream().map(DataTask::getId).toList()))
                .stream().collect(Collectors.toMap(WorkflowTaskRelation::getTaskId, WorkflowTaskRelation::getWorkflowId));
        Long parentId = owners.get(taskId);
        DataWorkflow parent = parentId == null ? null : dataWorkflowMapper.selectById(parentId);
        if (parentId != null && (parent == null || !Objects.equals(parent.getSpaceId(), target.getSpaceId())))
            throw new com.onedata.auth.exception.ForbiddenException("工作流不属于当前空间");
        dolphinTasks = dolphinTasks.stream().filter(task -> Objects.equals(owners.get(task.getId()), parentId)).toList();
        log.info("找到 {} 个 Dolphin 引擎任务", dolphinTasks.size());
        validatePublishMetadata(dolphinTasks);
        var lineage = getTaskLineage(taskId);
        if (lineage.isDeletedReference()) {
            var resolved = taskLineageConsistencyChecker.resolveRecreated(
                    target, lineage.getInputTableIds(), lineage.getOutputTableIds());
            if (resolved != null) {
                taskLineageWriteService.replaceTaskLineageAndRefresh(taskId,
                        resolved.getInputTableIds(), resolved.getOutputTableIds(), DEFAULT_OPERATOR);
            }
        }
        target =
                dolphinTasks.stream()
                        .filter(task -> Objects.equals(task.getId(), taskId))
                        .findFirst()
                        .orElse(target);

        // 强制刷新 project code 缓存,确保使用最新的项目信息
        // 这对于 DolphinScheduler 重置后获取正确的 projectCode 很重要
        dolphinSchedulerService.clearProjectCodeCache();
        log.info("已清除 project code 缓存");

        // 获取已存在的 workflow code (如果有的话)
        // 如果数据库中有记录,尝试复用;如果没有或者 syncWorkflow 失败,会创建新的
        Long existingWorkflowCode =
                dolphinTasks.stream()
                        .map(DataTask::getDolphinProcessCode)
                        .filter(Objects::nonNull)
                        .findFirst()
                        .orElse(null);

        if (parent != null) existingWorkflowCode = parent.getWorkflowCode();
        long workflowCode = existingWorkflowCode != null ? existingWorkflowCode : 0L;
        log.info(
                "使用 workflow code: {} ({})", workflowCode, workflowCode > 0 ? "更新现有工作流" : "创建新工作流");

        Map<Long, DataTask> taskMap =
                dolphinTasks.stream()
                        .collect(java.util.stream.Collectors.toMap(DataTask::getId, t -> t));

        List<Map<String, Object>> definitions = new ArrayList<>();
        List<DolphinSchedulerService.TaskRelationPayload> relations = new ArrayList<>();
        List<DolphinSchedulerService.TaskLocationPayload> locations = new ArrayList<>();

        var project = parent == null ? dolphinSchedulerService.spaceTarget(target.getSpaceId(), null, null)
                : dolphinSchedulerService.target(parent);
        List<DolphinTaskGroupOption> allTaskGroups = dolphinSchedulerService.listTaskGroupsAtTarget(project, null);
        Map<String, DolphinTaskGroupOption> taskGroupMap =
                allTaskGroups.stream()
                        .collect(
                                Collectors.toMap(
                                        DolphinTaskGroupOption::getName,
                                        opt -> opt,
                                        (v1, v2) -> v1));
        Map<String, DolphinDatasourceOption> datasourceByName =
                dolphinTasks.stream()
                                .anyMatch(task -> task.getSpaceDatasourceId() == null
                                        && StringUtils.hasText(task.getDatasourceName()))
                        ? loadDatasourceCatalogByName(project)
                        : Collections.emptyMap();

        int index = 0;
        for (DataTask dataTask : dolphinTasks) {
            String priority = mapPriority(dataTask.getPriority(), dataTask);
            int version = dataTask.getDolphinTaskVersion();
            String nodeType = dataTask.getDolphinNodeType().trim();
            Long datasourceId = null;
            String resolvedDatasourceType = dataTask.getDatasourceType();
            if ("SQL".equalsIgnoreCase(nodeType) && dataTask.getSpaceDatasourceId() != null) {
                SpaceDatasource sd = spaceDatasourceMapper == null
                        ? null
                        : spaceDatasourceMapper.selectById(dataTask.getSpaceDatasourceId());
                if (sd == null || !Objects.equals(sd.getSpaceId(), dataTask.getSpaceId())) {
                    throw new ForbiddenException("数据源不属于当前空间");
                }
                if (!DolphinDatasourceSyncService.STATUS_SYNCED.equals(sd.getDolphinSyncStatus())
                        || sd.getDolphinDatasourceId() == null
                        || sd.getDolphinDatasourceId() <= 0) {
                    throw new BusinessException("数据源未同步到 Dolphin，请在数据源页重新保存");
                }
                datasourceId = sd.getDolphinDatasourceId();
                DorisCluster endpoint = dorisClusterMapper == null ? null : dorisClusterMapper.selectById(sd.getClusterId());
                if (endpoint != null && StringUtils.hasText(endpoint.getSourceType())) {
                    resolvedDatasourceType = DolphinDatasourceSyncService.dolphinDatasourceType(endpoint.getSourceType());
                }
            } else if (StringUtils.hasText(dataTask.getDatasourceName())) {
                // Legacy unmigrated SQL task: resolve by name from Dolphin catalog
                DolphinDatasourceOption datasourceOption =
                        resolveDatasourceOptionByName(
                                datasourceByName, dataTask.getDatasourceName());
                datasourceId = datasourceOption != null ? datasourceOption.getId() : null;
                syncTaskDatasourceTypeFromCatalog(dataTask, datasourceOption);
                resolvedDatasourceType = resolveDatasourceType(datasourceOption, dataTask.getDatasourceType());
            }
            if ("SQL".equalsIgnoreCase(nodeType) && datasourceId == null) {
                throw new IllegalStateException(
                        String.format(
                                "Datasource '%s' not found for task '%s'",
                                dataTask.getDatasourceName(), taskLabel(dataTask)));
            }

            Integer taskGroupId = null;
            if (StringUtils.hasText(dataTask.getTaskGroupName())) {
                String groupName = dataTask.getTaskGroupName();
                DolphinTaskGroupOption group = taskGroupMap.get(groupName);
                if (group == null) {
                    List<DolphinTaskGroupOption> refreshed =
                            dolphinSchedulerService.listTaskGroupsAtTarget(project, groupName);
                    group =
                            refreshed.stream()
                                    .filter(g -> Objects.equals(g.getName(), groupName))
                                    .findFirst()
                                    .orElse(null);
                }
                if (group == null) {
                    throw new IllegalStateException(
                            String.format(
                                    "Task group '%s' not found for task '%s'. Please check if the"
                                        + " task group exists in DolphinScheduler.",
                                    groupName, dataTask.getTaskName()));
                }
                taskGroupId = group.getId();
            }

            Map<String, Object> definition =
                    dolphinSchedulerService.buildTaskDefinitionAtTarget(project,
                            dataTask.getDolphinTaskCode(),
                            version,
                            dataTask.getTaskName(),
                            dataTask.getTaskDesc(),
                            dataTask.getTaskSql(),
                            priority,
                            dataTask.getRetryTimes(),
                            dataTask.getRetryInterval(),
                            dataTask.getTimeoutSeconds(),
                            nodeType,
                            datasourceId,
                            resolvedDatasourceType,
                            dataTask.getDolphinFlag(),
                            taskGroupId,
                            null);
            definitions.add(definition);

            List<DataTask> upstreamTasks = resolveUpstreamTasks(dataTask.getId(), taskMap);
            if (upstreamTasks.isEmpty()) {
                relations.add(
                        dolphinSchedulerService.buildRelation(
                                0L, 0, dataTask.getDolphinTaskCode(), version));
            } else {
                for (DataTask upstream : upstreamTasks) {
                    relations.add(
                            dolphinSchedulerService.buildRelation(
                                    upstream.getDolphinTaskCode(),
                                    upstream.getDolphinTaskVersion(),
                                    dataTask.getDolphinTaskCode(),
                                    version));
                }
            }

            int lane = computeLaneByLayer(dataTask);
            locations.add(
                    dolphinSchedulerService.buildLocation(
                            dataTask.getDolphinTaskCode(), index++, lane));
        }

        // syncWorkflow 返回实际的 workflow code (如果是新建则返回新的 code)
        log.info(
                "开始同步工作流到 DolphinScheduler: workflowCode={}, taskCount={}",
                workflowCode,
                definitions.size());
        try {
            if (workflowCode > 0) {
                log.info("将现有工作流置为 OFFLINE 后再同步: workflowCode={}", workflowCode);
                dolphinSchedulerService.setWorkflowReleaseStateAtTarget(project, workflowCode, "OFFLINE");
            }

            String workflowName = resolveWorkflowDisplayName(target);

            long actualWorkflowCode =
                    dolphinSchedulerService.syncWorkflowAtTarget(project,
                            workflowCode,
                            workflowName,
                            null,
                            definitions,
                            relations,
                            locations,
                            null);
            log.info("工作流同步成功: actualWorkflowCode={}", actualWorkflowCode);

            // 更新所有 dolphin 任务的 dolphinProcessCode
            log.info("更新任务的 workflow code...");
            for (DataTask dataTask : dolphinTasks) {
                if (!Objects.equals(dataTask.getDolphinProcessCode(), actualWorkflowCode)) {
                    dataTask.setDolphinProcessCode(actualWorkflowCode);
                    dataTaskMapper.updateById(dataTask);
                }
            }

            // Auto-release workflow to ONLINE state
            log.info("设置工作流状态为 ONLINE: workflowCode={}", actualWorkflowCode);
            dolphinSchedulerService.setWorkflowReleaseStateAtTarget(project, actualWorkflowCode, "ONLINE");

            target.setStatus("published");
            target.setDolphinProcessCode(actualWorkflowCode);
            dataTaskMapper.updateById(target);
            log.info(
                    "任务发布成功: taskId={}, taskName={}, workflowCode={}, status=ONLINE",
                    taskId,
                    target.getTaskName(),
                    actualWorkflowCode);
        } catch (Exception e) {
            log.error(
                    "发布任务失败: taskId={}, taskName={}, error={}",
                    taskId,
                    target.getTaskName(),
                    e.getMessage(),
                    e);
            throw new RuntimeException("发布任务到 DolphinScheduler 失败: " + e.getMessage(), e);
        }
    }

    private Map<String, DolphinDatasourceOption> loadDatasourceCatalogByName(com.onedata.portal.entity.DolphinConfig project) {
        List<DolphinDatasourceOption> options = dolphinSchedulerService.listDatasourcesAtTarget(project, null, null);
        if (CollectionUtils.isEmpty(options)) {
            return Collections.emptyMap();
        }
        Map<String, DolphinDatasourceOption> datasourceByName = new LinkedHashMap<>();
        for (DolphinDatasourceOption option : options) {
            if (option == null || option.getId() == null || option.getId() <= 0) {
                continue;
            }
            String name = normalizeText(option.getName());
            if (StringUtils.hasText(name)) {
                datasourceByName.putIfAbsent(name, option);
            }
        }
        return datasourceByName;
    }

    private DolphinDatasourceOption resolveDatasourceOptionByName(
            Map<String, DolphinDatasourceOption> datasourceByName, String datasourceName) {
        if (CollectionUtils.isEmpty(datasourceByName) || !StringUtils.hasText(datasourceName)) {
            return null;
        }
        return datasourceByName.get(datasourceName.trim());
    }

    private String resolveDatasourceType(
            DolphinDatasourceOption datasourceOption, String fallbackType) {
        String catalogType =
                datasourceOption == null ? null : normalizeText(datasourceOption.getType());
        return StringUtils.hasText(catalogType) ? catalogType : normalizeText(fallbackType);
    }

    private void syncTaskDatasourceTypeFromCatalog(
            DataTask task, DolphinDatasourceOption datasourceOption) {
        if (task == null) {
            return;
        }
        String resolvedType = resolveDatasourceType(datasourceOption, task.getDatasourceType());
        if (!Objects.equals(task.getDatasourceType(), resolvedType)) {
            task.setDatasourceType(resolvedType);
            dataTaskMapper.updateById(task);
        }
    }

    private List<DataTask> resolveUpstreamTasks(Long taskId, Map<Long, DataTask> taskMap) {
        List<DataLineage> inputLineage =
                dataLineageMapper.selectList(
                        new LambdaQueryWrapper<DataLineage>()
                                .eq(DataLineage::getTaskId, taskId)
                                .eq(DataLineage::getLineageType, "input"));

        Set<Long> upstreamTableIds =
                inputLineage.stream()
                        .map(DataLineage::getUpstreamTableId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toSet());
        if (upstreamTableIds.isEmpty()) {
            return Collections.emptyList();
        }

        List<DataLineage> outputLineage =
                dataLineageMapper.selectList(
                        new LambdaQueryWrapper<DataLineage>()
                                .in(DataLineage::getDownstreamTableId, upstreamTableIds)
                                .eq(DataLineage::getLineageType, "output"));

        return outputLineage.stream()
                .map(DataLineage::getTaskId)
                .filter(Objects::nonNull)
                .map(taskMap::get)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
    }

    private void validatePublishMetadata(List<DataTask> tasks) {
        if (CollectionUtils.isEmpty(tasks)) {
            throw new IllegalStateException("未找到可发布任务");
        }
        List<String> invalidTasks = new ArrayList<>();
        for (DataTask task : tasks) {
            if (task == null) {
                continue;
            }
            List<String> missingFields = new ArrayList<>();
            if (task.getDolphinTaskCode() == null || task.getDolphinTaskCode() <= 0) {
                missingFields.add("dolphinTaskCode");
            }
            if (task.getDolphinTaskVersion() == null || task.getDolphinTaskVersion() <= 0) {
                missingFields.add("dolphinTaskVersion");
            }
            String nodeType = normalizeText(task.getDolphinNodeType());
            if (!StringUtils.hasText(nodeType)) {
                missingFields.add("dolphinNodeType");
            }
            if (task.getPriority() == null) {
                missingFields.add("priority");
            }
            if (task.getRetryTimes() == null) {
                missingFields.add("retryTimes");
            }
            if (task.getRetryInterval() == null) {
                missingFields.add("retryInterval");
            }
            if (task.getTimeoutSeconds() == null || task.getTimeoutSeconds() <= 0) {
                missingFields.add("timeoutSeconds");
            }
            if ("SQL".equalsIgnoreCase(nodeType)
                    && task.getSpaceDatasourceId() == null
                    && !StringUtils.hasText(task.getDatasourceName())) {
                missingFields.add("datasourceName");
            }
            if (!missingFields.isEmpty()) {
                invalidTasks.add(taskLabel(task) + " missing=" + String.join(",", missingFields));
            }
        }
        if (!invalidTasks.isEmpty()) {
            throw new IllegalStateException(
                    "检测到任务元数据缺失，请先保存修复后再发布: " + String.join("; ", invalidTasks));
        }
    }

    private String mapPriority(Integer value, DataTask task) {
        if (value == null) {
            throw new IllegalStateException(
                    String.format("Task '%s' 缺少 priority 元数据，请先保存后再发布", taskLabel(task)));
        }
        int priority = value;
        if (priority >= 9) {
            return "HIGHEST";
        } else if (priority >= 7) {
            return "HIGH";
        } else if (priority >= 5) {
            return "MEDIUM";
        } else if (priority >= 3) {
            return "LOW";
        }
        return "LOWEST";
    }

    static final java.util.Set<String> TASK_TYPES = java.util.Set.of("batch", "stream");
    static final java.util.Set<String> ENGINES = java.util.Set.of("dolphin");
    static final java.util.Set<String> NODE_TYPES = java.util.Set.of("SQL", "SHELL", "PYTHON", BatchSyncConfigService.NODE_TYPE_SEATUNNEL);

    /** 字段级校验，避免非法值落到数据库枚举列后只返回截断错误。 */
    static void validateTaskKind(DataTask task) {
        if (task.getTaskType() != null && !TASK_TYPES.contains(task.getTaskType().trim().toLowerCase(java.util.Locale.ROOT)))
            throw new IllegalArgumentException("taskType 只能是 batch 或 stream；SQL/SHELL/PYTHON/SEATUNNEL 请填在 dolphinNodeType");
        if (task.getEngine() != null && !ENGINES.contains(task.getEngine().trim().toLowerCase(java.util.Locale.ROOT)))
            throw new IllegalArgumentException("engine 只能是 dolphin");
        if (task.getDolphinNodeType() != null && !NODE_TYPES.contains(task.getDolphinNodeType().trim().toUpperCase(java.util.Locale.ROOT)))
            throw new IllegalArgumentException("dolphinNodeType 只能是 SQL、SHELL、PYTHON 或 SEATUNNEL");
    }

    private int computeLaneByLayer(DataTask task) {
        String type = task.getTaskType() == null ? "batch" : task.getTaskType().toLowerCase();
        if ("stream".equals(type)) {
            return 1;
        }
        if ("dim".equals(type) || "dimension".equals(type)) {
            return 2;
        }
        return 0;
    }

    private void normalizeTaskMetadataOnPersist(
            Long taskId, Long workflowId, Long previousWorkflowId, String operator) {
        normalizeTaskMetadataOnPersist(taskId, workflowId, previousWorkflowId, operator, true);
    }

    private void normalizeTaskMetadataOnPersist(
            Long taskId,
            Long workflowId,
            Long previousWorkflowId,
            String operator,
            boolean createWorkflowDraftVersion) {
        if (taskId == null) {
            return;
        }
        DataTask task = dataTaskMapper.selectById(taskId);
        if (task == null) {
            return;
        }
        boolean changed = false;

        String datasourceName = normalizeText(task.getDatasourceName());
        if (!Objects.equals(task.getDatasourceName(), datasourceName)) {
            task.setDatasourceName(datasourceName);
            changed = true;
        }
        String datasourceType = normalizeText(task.getDatasourceType());
        if (!Objects.equals(task.getDatasourceType(), datasourceType)) {
            task.setDatasourceType(datasourceType);
            changed = true;
        }
        String taskGroupName = normalizeText(task.getTaskGroupName());
        if (!Objects.equals(task.getTaskGroupName(), taskGroupName)) {
            task.setTaskGroupName(taskGroupName);
            changed = true;
        }
        String dolphinFlag = normalizeDolphinFlag(task.getDolphinFlag());
        if (!Objects.equals(task.getDolphinFlag(), dolphinFlag)) {
            task.setDolphinFlag(dolphinFlag);
            changed = true;
        }

        if ("dolphin".equalsIgnoreCase(task.getEngine())) {
            if (task.getDolphinTaskCode() == null || task.getDolphinTaskCode() <= 0) {
                task.setDolphinTaskCode(dolphinSchedulerService.nextTaskCode());
                changed = true;
            }
            if (task.getDolphinTaskVersion() == null || task.getDolphinTaskVersion() <= 0) {
                task.setDolphinTaskVersion(DEFAULT_TASK_VERSION);
                changed = true;
            }
            if (task.getPriority() == null) {
                task.setPriority(DEFAULT_TASK_PRIORITY);
                changed = true;
            }
            if (task.getRetryTimes() == null) {
                task.setRetryTimes(DEFAULT_TASK_RETRY_TIMES);
                changed = true;
            }
            if (task.getRetryInterval() == null) {
                task.setRetryInterval(DEFAULT_TASK_RETRY_INTERVAL);
                changed = true;
            }
            if (task.getTimeoutSeconds() == null || task.getTimeoutSeconds() <= 0) {
                task.setTimeoutSeconds(DEFAULT_TASK_TIMEOUT_SECONDS);
                changed = true;
            }
        }

        if (!StringUtils.hasText(task.getTaskGroupName()) && workflowId != null) {
            DataWorkflow workflow = dataWorkflowMapper.selectById(workflowId);
            if (workflow != null && StringUtils.hasText(workflow.getTaskGroupName())) {
                task.setTaskGroupName(workflow.getTaskGroupName().trim());
                changed = true;
            }
        }

        if (changed) {
            dataTaskMapper.updateById(task);
        }

        String normalizedOperator = resolveOperator(operator);
        if (workflowId != null) {
            if (createWorkflowDraftVersion) {
                workflowService.normalizeAndPersistMetadata(workflowId, normalizedOperator);
            } else {
                workflowService.normalizeAndPersistMetadata(workflowId, normalizedOperator, false);
            }
        }
        if (previousWorkflowId != null && !Objects.equals(previousWorkflowId, workflowId)) {
            if (createWorkflowDraftVersion) {
                workflowService.normalizeAndPersistMetadata(previousWorkflowId, normalizedOperator);
            } else {
                workflowService.normalizeAndPersistMetadata(previousWorkflowId, normalizedOperator, false);
            }
        }
    }

    private String resolveOperator(String operator) {
        if (StringUtils.hasText(operator)) {
            return operator.trim();
        }
        return DEFAULT_OPERATOR;
    }

    private String taskLabel(DataTask task) {
        if (task == null) {
            return "unknown-task";
        }
        if (StringUtils.hasText(task.getTaskName())) {
            return task.getTaskName().trim();
        }
        return task.getId() != null ? "task#" + task.getId() : "unknown-task";
    }

    private String normalizeText(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private String normalizeDolphinFlag(String value) {
        if (!StringUtils.hasText(value)) {
            return DEFAULT_DOLPHIN_FLAG;
        }
        String normalized = value.trim().toUpperCase();
        if ("YES".equals(normalized) || "NO".equals(normalized)) {
            return normalized;
        }
        throw new IllegalArgumentException("dolphinFlag 仅支持 YES 或 NO");
    }

    /**
     * @deprecated 使用 testExecute 代替
     */

    /** 执行整个工作流（原有逻辑） */

    /**
     * @deprecated 使用 executeTask 或 executeWorkflow 代替
     */

    /** 删除任务 */
    @Transactional
    public void delete(Long id) {
        WorkflowTaskRelation workflowRelation =
                workflowTaskRelationMapper.selectOne(
                        Wrappers.<WorkflowTaskRelation>lambdaQuery()
                                .eq(WorkflowTaskRelation::getTaskId, id));
        Long workflowId = workflowRelation != null ? workflowRelation.getWorkflowId() : null;

        DataTask task = dataTaskMapper.selectById(id);
        if (task == null) {
            log.warn("Attempted to delete non-existent task: {}", id);
            return;
        }

        spaces.require(task.getSpaceId(), true);
        if (isBatchSyncNodeType(task.getDolphinNodeType())) {
            spaces.requireAdmin(task.getSpaceId(), SYNC_NODE_ADMIN_MESSAGE);
        }
        if (workflowId != null) SpaceAccessService.match(spaces.workflow(workflowId, true), task.getSpaceId());
        if (!dataTaskIdentityArchiver.archive(task)) {
            log.info("Task was already deleted while archiving identity: taskId={}", id);
            return;
        }

        // 删除血缘关系
        taskLineageWriteService.clearTaskLineage(id);

        // 删除工作流任务关联关系
        workflowTaskRelationMapper.hardDeleteByTaskId(id);

        dataTaskMapper.deleteById(id);
        log.info("Deleted task: {}", id);

        // 如果任务属于工作流，重新计算工作流中所有任务的上下游关系
        if (workflowId != null) {
            workflowService.refreshTaskRelations(workflowId);
            workflowService.normalizeAndPersistMetadata(workflowId, DEFAULT_OPERATOR);
        }
    }

    private void syncWorkflowRelation(
            Long taskId,
            Long workflowId,
            WorkflowTaskRelation workflowRelation,
            Long previousWorkflowId) {
        if (taskId == null) {
            return;
        }

        // Remove workflow binding.
        if (workflowId == null) {
            if (workflowRelation != null) {
                workflowTaskRelationMapper.hardDeleteByTaskId(taskId);
            }
            if (previousWorkflowId != null) {
                workflowService.refreshTaskRelations(previousWorkflowId);
            }
            return;
        }

        // Create or update workflow binding.
        if (workflowRelation == null) {
            WorkflowTaskRelation relation = new WorkflowTaskRelation();
            relation.setWorkflowId(workflowId);
            relation.setTaskId(taskId);
            relation.setUpstreamTaskCount(tableTaskRelationMapper.countUpstreamTasks(taskId));
            relation.setDownstreamTaskCount(tableTaskRelationMapper.countDownstreamTasks(taskId));
            workflowTaskRelationMapper.insert(relation);
        } else {
            boolean workflowChanged = !Objects.equals(previousWorkflowId, workflowId);
            workflowRelation.setWorkflowId(workflowId);
            workflowRelation.setUpstreamTaskCount(
                    tableTaskRelationMapper.countUpstreamTasks(taskId));
            workflowRelation.setDownstreamTaskCount(
                    tableTaskRelationMapper.countDownstreamTasks(taskId));
            if (workflowChanged) {
                workflowRelation.setNodeAttrs(null);
                workflowRelation.setIsEntry(null);
                workflowRelation.setIsExit(null);
                workflowRelation.setVersionId(null);
            }
            workflowTaskRelationMapper.updateById(workflowRelation);
        }

        // Recompute topology/entry/exit & counts.
        workflowService.refreshTaskRelations(workflowId);
        if (previousWorkflowId != null && !previousWorkflowId.equals(workflowId)) {
            workflowService.refreshTaskRelations(previousWorkflowId);
        }
    }

    private String resolveWorkflowDisplayName(DataTask task) {
        if (task == null) {
            return "legacy-workflow";
        }
        if (StringUtils.hasText(task.getWorkflowName())) {
            return task.getWorkflowName();
        }
        if (StringUtils.hasText(task.getTaskName())) {
            return "task-" + task.getTaskName();
        }
        if (task.getId() != null) {
            return "task-workflow-" + task.getId();
        }
        return "legacy-workflow";
    }

    /** 获取任务的最近一次执行状态 */

    public boolean isTaskNameExists(String taskName, Long excludeId, Long spaceId) {
        Long target = spaces.target(spaceId, false);
        if (excludeId != null) SpaceAccessService.match(spaces.task(excludeId), target);
        return nameExists(taskName, excludeId, target);
    }

    private boolean nameExists(String name, Long excludeId, Long spaceId) {
        return StringUtils.hasText(name) && dataTaskMapper.selectCount(Wrappers.<DataTask>lambdaQuery()
                .eq(DataTask::getSpaceId, spaceId).eq(DataTask::getTaskName, name)
                .ne(excludeId != null, DataTask::getId, excludeId)) > 0;
    }

    /** 生成唯一的任务编码 规则: task_ + 时间戳 + 随机数 */
    private String generateUniqueTaskCode(String taskName) {
        long timestamp = System.currentTimeMillis();
        int random = (int) (Math.random() * 1000);
        return String.format("task_%d_%03d", timestamp, random);
    }

    /** 获取任务的血缘关系（输入表和输出表ID列表） */
    public TaskLineageResponse getTaskLineage(Long taskId) {
        spaces.task(taskId);
        // 获取输入表
        List<DataLineage> inputLineages =
                dataLineageMapper.selectList(
                        new LambdaQueryWrapper<DataLineage>()
                                .eq(DataLineage::getTaskId, taskId)
                                .eq(DataLineage::getLineageType, "input"));
        List<Long> inputTableIds =
                inputLineages.stream()
                        .map(DataLineage::getUpstreamTableId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toList());

        // 获取输出表
        List<DataLineage> outputLineages =
                dataLineageMapper.selectList(
                        new LambdaQueryWrapper<DataLineage>()
                                .eq(DataLineage::getTaskId, taskId)
                                .eq(DataLineage::getLineageType, "output"));
        List<Long> outputTableIds =
                outputLineages.stream()
                        .map(DataLineage::getDownstreamTableId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toList());

        return new TaskLineageResponse(inputTableIds, outputTableIds,
                !tableTaskRelationMapper.selectDeletedReferences(taskId).isEmpty());
    }

    private void attachExecutionStatus(List<DataTask> tasks) {
        if (CollectionUtils.isEmpty(tasks)) {
            return;
        }
        List<Long> taskIds =
                tasks.stream()
                        .map(DataTask::getId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toList());
        if (taskIds.isEmpty()) {
            return;
        }

        List<TaskExecutionLog> logs =
                executionLogMapper.selectList(
                        Wrappers.<TaskExecutionLog>lambdaQuery()
                                .in(TaskExecutionLog::getSpaceId, tasks.stream().map(DataTask::getSpaceId).distinct().toList())
                                .in(TaskExecutionLog::getTaskId, taskIds)
                                .orderByDesc(TaskExecutionLog::getStartTime));

        Map<Long, TaskExecutionLog> latestLogByTask = new LinkedHashMap<>();
        for (TaskExecutionLog executionLog : logs) {
            if (executionLog.getTaskId() == null) {
                continue;
            }
            // 第一条即最新（按开始时间倒序）
            latestLogByTask.putIfAbsent(executionLog.getTaskId(), executionLog);
        }

        Set<Long> workflowIds =
                tasks.stream()
                        .map(DataTask::getWorkflowId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, DataWorkflow> workflowById =
                workflowIds.isEmpty()
                        ? Collections.emptyMap()
                        : dataWorkflowMapper.selectBatchIds(workflowIds).stream()
                                .collect(
                                        Collectors.toMap(
                                                DataWorkflow::getId, workflow -> workflow));

        Map<Long, List<DataTask>> deployedTasksByWorkflow = new LinkedHashMap<>();
        for (DataTask task : tasks) {
            DataWorkflow workflow = workflowById.get(task.getWorkflowId());
            if (isDeployedTask(task, workflow)) {
                deployedTasksByWorkflow
                        .computeIfAbsent(workflow.getId(), ignored -> new ArrayList<>())
                        .add(task);
            } else {
                task.setExecutionStatus(
                        buildLocalExecutionStatus(
                                latestLogByTask.get(task.getId()), task, workflow));
            }
        }

        for (Map.Entry<Long, List<DataTask>> entry : deployedTasksByWorkflow.entrySet()) {
            DataWorkflow workflow = workflowById.get(entry.getKey());
            List<DataTask> workflowTasks = entry.getValue();
            try {
                List<WorkflowInstanceSummary> workflowInstances =
                        dolphinSchedulerService.listWorkflowInstancesAtTarget(dolphinSchedulerService.target(workflow), workflow.getWorkflowCode(), 1);
                if (workflowInstances.isEmpty()) {
                    workflowTasks.forEach(task -> task.setExecutionStatus(null));
                    continue;
                }

                WorkflowInstanceSummary latestWorkflowInstance = workflowInstances.get(0);
                List<DolphinTaskInstance> taskInstances =
                        dolphinSchedulerService.listTaskInstancesAtTarget(dolphinSchedulerService.target(workflow),
                                latestWorkflowInstance.getInstanceId());
                Map<Long, DolphinTaskInstance> instanceByTaskCode =
                        taskInstances.stream()
                                .filter(
                                        instance ->
                                                instance != null && instance.getTaskCode() != null)
                                .collect(
                                        Collectors.toMap(
                                                DolphinTaskInstance::getTaskCode,
                                                instance -> instance,
                                                this::newerTaskInstance,
                                                LinkedHashMap::new));

                for (DataTask task : workflowTasks) {
                    DolphinTaskInstance taskInstance =
                            instanceByTaskCode.get(task.getDolphinTaskCode());
                    task.setExecutionStatus(
                            taskInstance == null
                                    ? buildMissingTaskExecutionStatus(
                                            task, workflow, latestWorkflowInstance)
                                    : buildDolphinTaskExecutionStatus(
                                            task, workflow, latestWorkflowInstance, taskInstance));
                }
            } catch (Exception ex) {
                log.warn(
                        "Failed to resolve task instances for workflow {}: {}",
                        workflow.getId(),
                        ex.getMessage());
                workflowTasks.forEach(
                        task ->
                                task.setExecutionStatus(
                                        buildUnavailableExecutionStatus(task, workflow)));
            }
        }
    }

    private boolean isDeployedTask(DataTask task, DataWorkflow workflow) {
        return task != null
                && workflow != null
                && workflow.getWorkflowCode() != null
                && workflow.getWorkflowCode() > 0
                && task.getDolphinTaskCode() != null
                && task.getDolphinTaskCode() > 0;
    }

    private DolphinTaskInstance newerTaskInstance(
            DolphinTaskInstance left, DolphinTaskInstance right) {
        if (left.getId() == null) {
            return right;
        }
        if (right.getId() == null) {
            return left;
        }
        return right.getId() > left.getId() ? right : left;
    }

    private TaskExecutionStatus buildDolphinTaskExecutionStatus(
            DataTask task,
            DataWorkflow workflow,
            WorkflowInstanceSummary workflowInstance,
            DolphinTaskInstance taskInstance) {
        TaskExecutionStatus status = buildDolphinStatusBase(task, workflow);
        LocalDateTime startTime = DolphinExecutionMapper.parseDateTime(taskInstance.getStartTime());
        LocalDateTime endTime = DolphinExecutionMapper.parseDateTime(taskInstance.getEndTime());
        status.setExecutionId(
                taskInstance.getId() == null ? null : String.valueOf(taskInstance.getId()));
        status.setStatus(DolphinExecutionMapper.mapStatus(taskInstance.getState()));
        status.setStartTime(startTime);
        status.setEndTime(endTime);
        status.setDurationSeconds(
                DolphinExecutionMapper.durationSeconds(
                        startTime, endTime, taskInstance.getDuration()));
        status.setLogUrl(taskInstance.getLogPath());
        status.setTriggerType(
                DolphinExecutionMapper.mapTriggerType(workflowInstance.getCommandType()));
        return status;
    }

    private TaskExecutionStatus buildMissingTaskExecutionStatus(
            DataTask task, DataWorkflow workflow, WorkflowInstanceSummary workflowInstance) {
        TaskExecutionStatus status = buildDolphinStatusBase(task, workflow);
        status.setExecutionId(
                workflowInstance.getInstanceId() == null
                        ? null
                        : String.valueOf(workflowInstance.getInstanceId()));
        status.setStatus(
                DolphinExecutionMapper.isWorkflowActive(workflowInstance.getState())
                        ? "waiting"
                        : "not_run");
        status.setStartTime(DolphinExecutionMapper.parseDateTime(workflowInstance.getStartTime()));
        status.setEndTime(DolphinExecutionMapper.parseDateTime(workflowInstance.getEndTime()));
        status.setTriggerType(
                DolphinExecutionMapper.mapTriggerType(workflowInstance.getCommandType()));
        return status;
    }

    private TaskExecutionStatus buildUnavailableExecutionStatus(
            DataTask task, DataWorkflow workflow) {
        TaskExecutionStatus status = buildDolphinStatusBase(task, workflow);
        status.setStatus("unavailable");
        return status;
    }

    private TaskExecutionStatus buildDolphinStatusBase(DataTask task, DataWorkflow workflow) {
        TaskExecutionStatus status = new TaskExecutionStatus();
        status.setTaskId(task.getId());
        status.setDolphinWorkflowCode(workflow.getWorkflowCode());
        status.setDolphinTaskCode(task.getDolphinTaskCode());
        status.setDolphinProjectName(workflow.getWorkflowName());
        try {
            status.setDolphinWorkflowUrl(
                    dolphinSchedulerService.getWorkflowDefinitionUrlAtTarget(dolphinSchedulerService.target(workflow), workflow.getWorkflowCode()));
            status.setDolphinTaskUrl(
                    dolphinSchedulerService.getTaskDefinitionUrlAtTarget(dolphinSchedulerService.target(workflow), task.getDolphinTaskCode()));
        } catch (Exception ex) {
            log.debug(
                    "Failed to build Dolphin links for task {}: {}", task.getId(), ex.getMessage());
        }
        return status;
    }

    private TaskExecutionStatus buildLocalExecutionStatus(
            TaskExecutionLog executionLog, DataTask task, DataWorkflow workflow) {
        if (executionLog == null || task == null) {
            return null;
        }
        TaskExecutionStatus status = new TaskExecutionStatus();
        status.setTaskId(task.getId());
        status.setExecutionId(executionLog.getExecutionId());
        status.setStatus(executionLog.getStatus());
        status.setStartTime(executionLog.getStartTime());
        status.setEndTime(executionLog.getEndTime());
        status.setDurationSeconds(executionLog.getDurationSeconds());
        status.setErrorMessage(executionLog.getErrorMessage());
        status.setLogUrl(executionLog.getLogUrl());
        status.setTriggerType(executionLog.getTriggerType());
        status.setDolphinWorkflowCode(
                workflow == null ? task.getDolphinProcessCode() : workflow.getWorkflowCode());
        status.setDolphinTaskCode(task.getDolphinTaskCode());
        status.setDolphinProjectName(resolveWorkflowDisplayName(task));
        return status;
    }

    @SafeVarargs
    private final void validateLineageVisibility(LineageValidationMode mode, List<Long>... selections) {
        if (mode != LineageValidationMode.STRICT || !TableVisibility.restrictTaskResolution()) return;
        Set<Long> ids = new LinkedHashSet<>();
        for (List<Long> selection : selections) {
            if (selection != null) ids.addAll(selection);
        }
        ids.remove(null); // The lineage writer ignores null entries.
        if (!dataTableService.visibleTableIds(ids).containsAll(ids)) {
            throw new ForbiddenException("任务血缘包含不存在或不可见的表");
        }
    }

    private void validateTask(
            DataTask task,
            List<Long> finalInputTableIds,
            List<Long> finalOutputTableIds,
            LineageValidationMode validationMode) {
        validateTask(task, finalInputTableIds, finalOutputTableIds, validationMode, null);
    }

    /**
     * 校验合并后的最终血缘。
     *
     * <p>血缘入参必须是合并结果而非原始请求：只替换一侧时，另一侧为 {@code null} 并不代表被清空。
     *
     * <p>任务字段同理。更新请求只携带调用方显式提交的字段， 而 {@code updateById} 只写非空字段，因此保存后生效的是"请求覆盖在旧值之上"的结果。
     * 校验必须针对这个有效任务，否则只提交 {@code taskName} 的部分更新会因为 {@code dolphinNodeType} 为空而被当成非 SQL 任务，直接绕过 SQL
     * 一致性校验。
     *
     * @param exists 库中旧值；创建时为 {@code null}
     */
    private void validateTask(
            DataTask task,
            List<Long> finalInputTableIds,
            List<Long> finalOutputTableIds,
            LineageValidationMode validationMode,
            DataTask exists) {
        if (task == null) {
            throw new IllegalArgumentException("任务不能为空");
        }
        // dolphinFlag 归一化会写回请求对象本身，必须作用在真实入参上，不能挪到副本里。
        task.setDolphinFlag(normalizeDolphinFlag(task.getDolphinFlag()));

        DataTask effectiveTask = buildEffectiveTaskForValidation(task, exists);
        String effectiveNodeType = normalizeText(effectiveTask.getDolphinNodeType());
        if ("DATAX".equalsIgnoreCase(effectiveNodeType)) {
            throw new IllegalArgumentException("DATAX 节点已下线，请改用 SEATUNNEL 节点");
        }
        if (isBatchSyncNodeType(effectiveNodeType)) {
            if (task.getSyncConfig() == null && !StringUtils.hasText(effectiveTask.getSyncConfigJson())) {
                throw new IllegalArgumentException("SeaTunnel 任务必须配置 syncConfig");
            }
        } else if (task.getSyncConfig() != null) {
            throw new IllegalArgumentException("仅 SEATUNNEL 任务支持 syncConfig");
        }
        if ("SQL".equalsIgnoreCase(effectiveNodeType) && isEmptyTableSelection(finalOutputTableIds)) {
            throw new IllegalArgumentException("SQL 任务必须至少配置一个输出表");
        }
        if (validationMode == LineageValidationMode.STRICT) {
            validateHighConfidenceLineage(effectiveTask, finalInputTableIds, finalOutputTableIds);
        }
    }

    /**
     * 构造"请求覆盖旧值"后的有效任务视图，仅用于校验。
     *
     * <p>只填充校验真正读取的字段。返回副本而非修改入参，避免把旧值意外写回请求对象、 进而被 {@code updateById} 当成本次提交的变更持久化。
     */
    private DataTask buildEffectiveTaskForValidation(DataTask task, DataTask exists) {
        if (exists == null) {
            return task;
        }
        // 判定条件必须是 != null，而不是 hasText。
        // MyBatis-Plus 默认字段策略是 NOT_NULL：空字符串会被 updateById 真正写库，
        // 它是一个显式提交的新值，不是"字段省略"。用 hasText 会把"把 SQL 清空成草稿"
        // 误判成未提交，继续拿旧 SQL 校验，导致同时清空血缘的合法操作被拒。
        DataTask effective = new DataTask();
        effective.setId(task.getId() != null ? task.getId() : exists.getId());
        effective.setTaskName(
                task.getTaskName() != null ? task.getTaskName() : exists.getTaskName());
        effective.setDolphinNodeType(
                task.getDolphinNodeType() != null
                        ? task.getDolphinNodeType()
                        : exists.getDolphinNodeType());
        effective.setTaskSql(task.getTaskSql() != null ? task.getTaskSql() : exists.getTaskSql());
        effective.setSyncConfigJson(
                task.getSyncConfigJson() != null
                        ? task.getSyncConfigJson()
                        : exists.getSyncConfigJson());
        effective.setSyncConfig(task.getSyncConfig());
        effective.setDolphinTaskCode(
                task.getDolphinTaskCode() != null
                        ? task.getDolphinTaskCode()
                        : exists.getDolphinTaskCode());
        return effective;
    }

    private boolean isBatchSyncNodeType(String nodeType) {
        return BatchSyncConfigService.NODE_TYPE_SEATUNNEL.equalsIgnoreCase(normalizeText(nodeType));
    }

    private void validateWorkflowGlobalParamsForBatchSync(Long workflowId) {
        if (workflowId == null) {
            return;
        }
        DataWorkflow workflow = dataWorkflowMapper.selectById(workflowId);
        if (workflow != null && StringUtils.hasText(workflow.getGlobalParams())) {
            BatchSyncConfigService.validateNoReservedOdwParams(
                    workflow.getGlobalParams(), objectMapper);
        }
    }

    private void validateCallerLineageAgainstDerived(
            List<Long> callerInputIds,
            List<Long> callerOutputIds,
            List<Long> derivedInputIds,
            List<Long> derivedOutputIds) {
        if (callerInputIds != null && !sameTableIdSet(callerInputIds, derivedInputIds)) {
            throw new IllegalArgumentException(
                    "SeaTunnel 任务的 inputTableIds 与 syncConfig 推导的源表不一致: expected="
                            + derivedInputIds
                            + ", actual="
                            + callerInputIds);
        }
        if (callerOutputIds != null && !sameTableIdSet(callerOutputIds, derivedOutputIds)) {
            throw new IllegalArgumentException(
                    "SeaTunnel 任务的 outputTableIds 与 syncConfig 推导的目标表不一致: expected="
                            + derivedOutputIds
                            + ", actual="
                            + callerOutputIds);
        }
    }

    private boolean sameTableIdSet(List<Long> left, List<Long> right) {
        if (left == null && right == null) {
            return true;
        }
        if (left == null || right == null) {
            return false;
        }
        if (left.stream().anyMatch(Objects::isNull) || right.stream().anyMatch(Objects::isNull)) {
            return false;
        }
        Set<Long> leftSet = new LinkedHashSet<>(left);
        Set<Long> rightSet = new LinkedHashSet<>(right);
        return leftSet.equals(rightSet);
    }

    private void attachResolvedSyncConfig(
            DataTask task, BatchSyncConfigService.ResolvedBatchSyncConfig resolvedBatchSync) {
        if (task == null) {
            return;
        }
        if (resolvedBatchSync != null) {
            task.setSyncConfig(resolvedBatchSync.getExternalConfig());
        } else if (StringUtils.hasText(task.getSyncConfigJson())) {
            hydrateSyncConfigs(Collections.singletonList(task));
        } else {
            task.setSyncConfig(null);
        }
    }

    private void hydrateSyncConfigs(List<DataTask> tasks) {
        if (CollectionUtils.isEmpty(tasks)) {
            return;
        }
        for (DataTask task : tasks) {
            if (task == null || !StringUtils.hasText(task.getSyncConfigJson())) {
                continue;
            }
            task.setSyncConfig(null);
            try {
                task.setSyncConfig(com.onedata.auth.context.PrincipalContextHolder.isAuthenticated()
                        ? spaces.inSpace(task.getSpaceId(), () -> batchSyncConfigService.hydrateForDisplay(task.getSyncConfigJson()))
                        : batchSyncConfigService.hydrateForDisplay(task.getSyncConfigJson()));
            } catch (Exception ex) {
                log.warn(
                        "Failed to hydrate syncConfig for task {}: {}",
                        task.getId(),
                        ex.getMessage());
            }
        }
    }

    /**
     * STRICT 模式下的 SQL 高可信缺失校验。
     *
     * <p>只拒绝 SQL 已明确匹配、但最终血缘里没有的表。多余血缘、未匹配、歧义都不拒绝， 否则引用外部表或方言 SQL 的任务会连保存都做不到。
     */
    private void validateHighConfidenceLineage(
            DataTask effectiveTask, List<Long> finalInputTableIds, List<Long> finalOutputTableIds) {
        TaskLineageConsistencyChecker.HighConfidenceGap gap =
                taskLineageConsistencyChecker.findHighConfidenceGap(
                        effectiveTask, finalInputTableIds, finalOutputTableIds);
        if (gap.isEmpty()) {
            return;
        }
        throw new BusinessException(
                String.format(
                        "任务[%s] 的 SQL 已解析出以下表，但未包含在提交的血缘中：%s。"
                                + "请补全 inputTableIds/outputTableIds 后重试；若只想更新其中一侧，可省略另一侧字段以保留原值。",
                        taskLabel(effectiveTask), gap.describe()));
    }

    private boolean isEmptyTableSelection(List<Long> tableIds) {
        if (tableIds == null || tableIds.isEmpty()) {
            return true;
        }
        return tableIds.stream().noneMatch(Objects::nonNull);
    }

    List<DataTask> listWorkflowTasks(Long workflowId) {
        List<Long> taskIds = findTaskIdsByWorkflow(workflowId);
        return taskIds.isEmpty() ? List.of() : dataTaskMapper.selectBatchIds(taskIds);
    }

    private List<Long> findTaskIdsByWorkflow(Long workflowId) {
        List<WorkflowTaskRelation> relations =
                workflowTaskRelationMapper.selectList(
                        Wrappers.<WorkflowTaskRelation>lambdaQuery()
                                .eq(WorkflowTaskRelation::getWorkflowId, workflowId));
        return relations.stream()
                .map(WorkflowTaskRelation::getTaskId)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
    }

    private List<Long> findDownstreamTaskIds(Long upstreamTaskId) {
        List<TableTaskRelation> writes =
                tableTaskRelationMapper.selectList(
                        Wrappers.<TableTaskRelation>lambdaQuery()
                                .eq(TableTaskRelation::getTaskId, upstreamTaskId)
                                .eq(TableTaskRelation::getRelationType, "write"));
        Set<Long> tableIds =
                writes.stream()
                        .map(TableTaskRelation::getTableId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toSet());
        if (tableIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<TableTaskRelation> reads =
                tableTaskRelationMapper.selectList(
                        Wrappers.<TableTaskRelation>lambdaQuery()
                                .in(TableTaskRelation::getTableId, tableIds)
                                .eq(TableTaskRelation::getRelationType, "read"));
        return reads.stream()
                .map(TableTaskRelation::getTaskId)
                .filter(id -> id != null && !Objects.equals(id, upstreamTaskId))
                .distinct()
                .collect(Collectors.toList());
    }

    private List<Long> findUpstreamTaskIds(Long downstreamTaskId) {
        List<TableTaskRelation> reads =
                tableTaskRelationMapper.selectList(
                        Wrappers.<TableTaskRelation>lambdaQuery()
                                .eq(TableTaskRelation::getTaskId, downstreamTaskId)
                                .eq(TableTaskRelation::getRelationType, "read"));
        Set<Long> tableIds =
                reads.stream()
                        .map(TableTaskRelation::getTableId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toSet());
        if (tableIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<TableTaskRelation> writes =
                tableTaskRelationMapper.selectList(
                        Wrappers.<TableTaskRelation>lambdaQuery()
                                .in(TableTaskRelation::getTableId, tableIds)
                                .eq(TableTaskRelation::getRelationType, "write"));
        return writes.stream()
                .map(TableTaskRelation::getTaskId)
                .filter(id -> id != null && !Objects.equals(id, downstreamTaskId))
                .distinct()
                .collect(Collectors.toList());
    }

    private void applyIdFilter(LambdaQueryWrapper<DataTask> wrapper, List<Long> taskIds) {
        if (CollectionUtils.isEmpty(taskIds)) {
            // 返回空结果
            wrapper.eq(DataTask::getId, -1L);
        } else {
            wrapper.in(DataTask::getId, taskIds);
        }
    }

    private void enrichWorkflowMetadata(List<DataTask> tasks) {
        if (CollectionUtils.isEmpty(tasks)) {
            return;
        }
        List<Long> taskIds =
                tasks.stream()
                        .map(DataTask::getId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toList());
        if (taskIds.isEmpty()) {
            return;
        }
        List<WorkflowTaskRelation> relations =
                workflowTaskRelationMapper.selectList(
                        Wrappers.<WorkflowTaskRelation>lambdaQuery()
                                .in(WorkflowTaskRelation::getTaskId, taskIds));
        if (relations.isEmpty()) {
            return;
        }
        Map<Long, WorkflowTaskRelation> relationMap =
                relations.stream()
                        .collect(Collectors.toMap(WorkflowTaskRelation::getTaskId, r -> r));
        List<Long> workflowIds =
                relations.stream()
                        .map(WorkflowTaskRelation::getWorkflowId)
                        .filter(Objects::nonNull)
                        .distinct()
                        .collect(Collectors.toList());
        Map<Long, DataWorkflow> workflowMap =
                workflowIds.isEmpty()
                        ? Collections.emptyMap()
                        : dataWorkflowMapper.selectBatchIds(workflowIds).stream()
                                .collect(Collectors.toMap(DataWorkflow::getId, w -> w));
        for (DataTask task : tasks) {
            WorkflowTaskRelation relation = relationMap.get(task.getId());
            if (relation == null) {
                continue;
            }
            DataWorkflow workflow = workflowMap.get(relation.getWorkflowId());
            if (workflow == null || !Objects.equals(workflow.getSpaceId(), task.getSpaceId())) continue;
            task.setWorkflowId(relation.getWorkflowId());
            task.setUpstreamTaskCount(relation.getUpstreamTaskCount());
            task.setDownstreamTaskCount(relation.getDownstreamTaskCount());
            task.setWorkflowName(workflow.getWorkflowName());
        }
    }

    private static final int MAX_LIMIT = 200;

    private final ObjectMapper objectMapper;

    @Transactional
    public Object createFromDefinition(TaskDefinitionRequest request, String operator) {
        DataTask task = toTask(request);
        applyAuditDefaults(task, operator, true);
        resolveMcpSpaceDatasourceName(task, null);
        return this.create(
                task,
                request.getInputTableIds(),
                request.getOutputTableIds(),
                LineageValidationMode.STRICT);
    }

    /**
     * 通过部分更新载荷更新任务（REST {@code PUT /v1/tasks/{id}}）。
     *
     * <p>与 MCP {@code odw_update_task} 共用 {@link TaskDefinitionRequest}：
     * {@code task} 省略 {@code workflowId} 键时保留当前工作流绑定，显式传入 {@code null} 时解绑。
     */
    @Transactional
    public DataTask updateFromRequest(Long taskId, TaskDefinitionRequest request) {
        return updateWithDefinition(taskId, request, null, LineageValidationMode.LENIENT, false);
    }

    @Transactional
    public Object updateFromDefinition(
            Long taskId, TaskDefinitionRequest request, String operator) {
        return updateWithDefinition(taskId, request, operator, LineageValidationMode.STRICT, true);
    }

    private DataTask updateWithDefinition(
            Long taskId,
            TaskDefinitionRequest request,
            String operator,
            LineageValidationMode validationMode,
            boolean resolveSpaceDatasourceByName) {
        if (request == null || request.getTask() == null) {
            throw new IllegalArgumentException("任务不能为空");
        }
        DataTask task = toTask(request);
        SpaceAccessService.match(taskId, task.getId());
        task.setId(taskId);
        if (resolveSpaceDatasourceByName && request.getTask().containsKey("datasourceName")) {
            DataTask existing = dataTaskMapper.selectById(taskId);
            if (existing == null) {
                throw new BusinessException("任务不存在");
            }
            spaces.require(existing.getSpaceId(), true);
            resolveMcpSpaceDatasourceName(task, existing);
        }
        // DataTask.workflowId is a relation-management field, not a persisted
        // column: DataTaskService.update() treats a null value as "detach the
        // task from its workflow" when workflowIdProvided is true. Preserve the
        // current binding whenever the payload omits the workflowId key, and
        // honor explicit values (including null to unbind).
        boolean workflowIdProvided = request.getTask().containsKey("workflowId");
        applyAuditDefaults(task, operator, false);
        // 血缘列表原样下传，不做 null -> emptyList 转换：
        // null 表示"本次未提供该侧血缘，保留原值"，一旦转成空列表就等于静默清空。
        return this.update(
                task,
                request.getInputTableIds(),
                request.getOutputTableIds(),
                validationMode,
                true,
                workflowIdProvided);
    }

    private void resolveMcpSpaceDatasourceName(DataTask task, DataTask existing) {
        if (task == null || task.getSpaceDatasourceId() != null) {
            return;
        }
        String effectiveNodeType = normalizeText(
                task.getDolphinNodeType() != null
                        ? task.getDolphinNodeType()
                        : (existing != null ? existing.getDolphinNodeType() : null));
        if (!"SQL".equalsIgnoreCase(effectiveNodeType)) {
            return;
        }
        String requestedName = normalizeText(task.getDatasourceName());
        if (!StringUtils.hasText(requestedName)) {
            return;
        }
        Long spaceId = existing != null
                ? existing.getSpaceId()
                : spaces.target(task.getSpaceId(), true);
        if (spaceDatasourceMapper == null) {
            throw new IllegalStateException("空间数据源服务未初始化");
        }
        SpaceDatasource sd = spaceDatasourceMapper.selectOne(
                Wrappers.<SpaceDatasource>lambdaQuery()
                        .eq(SpaceDatasource::getSpaceId, spaceId)
                        .eq(SpaceDatasource::getName, requestedName));
        if (sd == null) {
            throw new IllegalArgumentException("当前空间数据源不存在: " + requestedName);
        }
        task.setSpaceDatasourceId(sd.getId());
    }

    private void resolveAndApplySqlSpaceDatasource(DataTask task, DataTask exists, Long spaceId) {
        String effectiveNodeType = normalizeText(
                task.getDolphinNodeType() != null
                        ? task.getDolphinNodeType()
                        : (exists != null ? exists.getDolphinNodeType() : null));
        if (!"SQL".equalsIgnoreCase(effectiveNodeType)) {
            task.setSpaceDatasourceId(null);
            task.setDatasourceName(null);
            task.setDatasourceType(null);
            return;
        }
        Long targetSpaceDatasourceId = task.getSpaceDatasourceId() != null
                ? task.getSpaceDatasourceId()
                : (exists != null ? exists.getSpaceDatasourceId() : null);
        if (targetSpaceDatasourceId == null) {
            throw new IllegalArgumentException("SQL 任务必须选择本空间数据源");
        }
        if (spaceDatasourceMapper == null || dorisClusterMapper == null) {
            throw new IllegalStateException("空间数据源服务未初始化");
        }
        SpaceDatasource sd = spaceDatasourceMapper.selectById(targetSpaceDatasourceId);
        if (sd == null || !Objects.equals(sd.getSpaceId(), spaceId)) {
            throw new ForbiddenException("数据源不属于当前空间");
        }
        DorisCluster endpoint = dorisClusterMapper.selectById(sd.getClusterId());
        if (endpoint == null) {
            throw new IllegalArgumentException("数据源连接端点不存在");
        }
        task.setSpaceDatasourceId(sd.getId());
        task.setDatasourceName(DolphinDatasourceSyncService.dolphinDatasourceName(sd.getSpaceId(), sd.getId()));
        task.setDatasourceType(DolphinDatasourceSyncService.dolphinDatasourceType(endpoint.getSourceType()));
    }

    public Object getTaskOrThrow(Long taskId) {
        DataTask task = this.getById(taskId);
        if (task == null) {
            // A missing task would otherwise serialize as a null body (empty
            // response), which the portal MCP client rejects as "not valid JSON".
            // Throw so the global handler returns a proper JSON error instead.
            throw new BusinessException("任务不存在: " + taskId);
        }
        return task;
    }

    public Object listTasks(String keyword, String status, int limit, Long spaceId) {
        int pageSize = limit <= 0 ? 50 : Math.min(limit, MAX_LIMIT);
        return this.list(
                1,
                pageSize,
                null,
                null,
                StringUtils.hasText(status) ? status : null,
                StringUtils.hasText(keyword) ? keyword : null,
                null,
                null,
                null, spaceId);
    }

    private DataTask toTask(TaskDefinitionRequest request) {
        DataTask task = objectMapper.convertValue(request.getTask(), DataTask.class);
        if (request.getSpaceId() != null) {
            SpaceAccessService.match(request.getSpaceId(), task.getSpaceId());
            task.setSpaceId(request.getSpaceId());
        }
        return task;
    }

    private void applyAuditDefaults(DataTask task, String operator, boolean creating) {
        if (creating && !StringUtils.hasText(task.getOwner()) && StringUtils.hasText(operator)) {
            task.setOwner(operator);
        }
        if (creating && !StringUtils.hasText(task.getStatus())) {
            task.setStatus("draft");
        }
    }
}
