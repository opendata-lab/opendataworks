package com.onedata.portal.service;

import com.onedata.portal.service.quality.WorkflowQualityChecks;
import com.onedata.portal.mapper.WorkflowQualityCheckMapper.Node;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.workflow.runtime.RuntimeSyncIssue;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.Space;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.entity.TableTaskRelation;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.mapper.SpaceMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.Builder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;



/**
 * 将平台工作流定义转换并推送到 DolphinScheduler
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowDeployService {

    public static final String CODE_BATCH_SYNC_PRECHECK_FAILED = "PUBLISH_BATCH_SYNC_PRECHECK_FAILED";
    static final String CODE_BATCH_SYNC_PRECHECK_ERROR = "PUBLISH_BATCH_SYNC_PRECHECK_ERROR";
    public static final String CODE_SPACE_DATASOURCE_UNSYNCED = "PUBLISH_SPACE_DATASOURCE_UNSYNCED";
    public static final String CODE_SPACE_DATASOURCE_FORBIDDEN = "PUBLISH_SPACE_DATASOURCE_FORBIDDEN";
    public static final String CODE_SPACE_DATASOURCE_ENV_MISMATCH = "PUBLISH_SPACE_DATASOURCE_ENV_MISMATCH";
    public static final String MSG_DATASOURCE_NOT_SYNCED = "数据源未同步到 Dolphin，请在数据源页重新保存";
    public static final String MSG_DATASOURCE_ENV_MISMATCH = "工作流目标 Dolphin 环境与空间数据源同步环境不一致，无法发布";
    private static final String RESERVED_PARAM_PREFIX = "ODW_";

    private final WorkflowTaskRelationMapper workflowTaskRelationMapper;
    private final DataTaskMapper dataTaskMapper;
    private final TableTaskRelationMapper tableTaskRelationMapper;
    private final DolphinSchedulerService dolphinSchedulerService;
    private final DataWorkflowMapper workflowMapper;
    private final ObjectMapper objectMapper;
    private final BatchSyncConfigService batchSyncConfigService;
    private final SeaTunnelConfigRenderer seaTunnelConfigRenderer;
    private final DorisConnectionService dorisConnectionService;
    private final ThreadLocal<PrecheckCache> scopedPrecheckCache = new ThreadLocal<>();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SpaceDatasourceMapper spaceDatasourceMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DorisClusterMapper dorisClusterMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SpaceMapper spaceMapper;

    @org.springframework.beans.factory.annotation.Autowired
    private WorkflowQualityChecks qualityChecks;

    void setSpaceDatasourceDependencies(
            SpaceDatasourceMapper spaceDatasourceMapper,
            DorisClusterMapper dorisClusterMapper) {
        setSpaceDatasourceDependencies(spaceDatasourceMapper, dorisClusterMapper, null);
    }

    void setSpaceDatasourceDependencies(
            SpaceDatasourceMapper spaceDatasourceMapper,
            DorisClusterMapper dorisClusterMapper,
            SpaceMapper spaceMapper) {
        this.spaceDatasourceMapper = spaceDatasourceMapper;
        this.dorisClusterMapper = dorisClusterMapper;
        this.spaceMapper = spaceMapper;
    }

    /**
     * SQL 节点空间数据源发布预检：核验归属空间、Dolphin 环境一致与同步状态。
     */
    public List<RuntimeSyncIssue> precheckSqlSpaceDatasources(DataWorkflow workflow, List<DataTask> tasks) {
        if (workflow == null || CollectionUtils.isEmpty(tasks)) {
            return Collections.emptyList();
        }
        Map<Long, WorkflowTaskRelation> bindingByTaskId = loadBindingMap(workflow.getId());
        DolphinConfig targetConfig = null;
        try {
            targetConfig = resolveDeployConfig(workflow);
        } catch (RuntimeException ignored) {
            // Unbound Dolphin config is reported via space sync status / deploy check.
        }
        List<RuntimeSyncIssue> issues = new ArrayList<>();
        for (DataTask task : tasks) {
            if (task == null || task.getSpaceDatasourceId() == null) {
                continue;
            }
            NodeAttr attr = parseNodeAttr(bindingByTaskId.get(task.getId()));
            String nodeType = resolveEffectiveNodeType(task, attr);
            if (!"SQL".equalsIgnoreCase(nodeType)) {
                continue;
            }
            SpaceDatasource sd = spaceDatasourceMapper == null
                    ? null
                    : spaceDatasourceMapper.selectById(task.getSpaceDatasourceId());
            if (sd == null
                    || (workflow.getSpaceId() != null && !Objects.equals(sd.getSpaceId(), workflow.getSpaceId()))
                    || (task.getSpaceId() != null && !Objects.equals(sd.getSpaceId(), task.getSpaceId()))) {
                RuntimeSyncIssue issue = RuntimeSyncIssue.error(CODE_SPACE_DATASOURCE_FORBIDDEN, "数据源不属于当前空间");
                issue.setTaskCode(task.getDolphinTaskCode());
                issue.setTaskName(task.getTaskName());
                issues.add(issue);
                continue;
            }
            if (isEnvironmentMismatch(sd, targetConfig)) {
                RuntimeSyncIssue issue = RuntimeSyncIssue.error(CODE_SPACE_DATASOURCE_ENV_MISMATCH, MSG_DATASOURCE_ENV_MISMATCH);
                issue.setTaskCode(task.getDolphinTaskCode());
                issue.setTaskName(task.getTaskName());
                issues.add(issue);
                continue;
            }
            if (!DolphinDatasourceSyncService.STATUS_SYNCED.equals(sd.getDolphinSyncStatus())
                    || sd.getDolphinDatasourceId() == null
                    || sd.getDolphinDatasourceId() <= 0) {
                RuntimeSyncIssue issue = RuntimeSyncIssue.error(CODE_SPACE_DATASOURCE_UNSYNCED, MSG_DATASOURCE_NOT_SYNCED);
                issue.setTaskCode(task.getDolphinTaskCode());
                issue.setTaskName(task.getTaskName());
                issues.add(issue);
            }
        }
        return issues;
    }

    private boolean isEnvironmentMismatch(SpaceDatasource sd, DolphinConfig targetConfig) {
        if (sd == null || targetConfig == null || targetConfig.getId() == null || spaceMapper == null) {
            return false;
        }
        Space space = spaceMapper.selectById(sd.getSpaceId());
        return space != null
                && space.getDolphinConfigId() != null
                && !Objects.equals(space.getDolphinConfigId(), targetConfig.getId());
    }

    /**
     * 在单次 publish(deploy) 或 previewPublish 调用内复用物理表存在性与目标 Doris 时区探测缓存，
     * 避免预检、预览与部署阶段重复建连探测同一数据源。
     */
    public PrecheckCacheScope openPrecheckCacheScope() {
        PrecheckCache previous = scopedPrecheckCache.get();
        scopedPrecheckCache.set(new PrecheckCache());
        return new PrecheckCacheScope(previous);
    }

    /**
     * 批同步发布前预检：复核 Dolphin SeaTunnel Environment、全局/本地参数、表与账号定义、
     * 源/目标物理表存在性以及 HOCON 渲染。预检与部署共用同一校验与渲染链路。
     */
    public List<RuntimeSyncIssue> precheckBatchSync(DataWorkflow workflow, List<DataTask> tasks) {
        if (workflow == null || CollectionUtils.isEmpty(tasks)) {
            return Collections.emptyList();
        }
        Map<Long, WorkflowTaskRelation> bindingByTaskId = loadBindingMap(workflow.getId());
        BatchSyncPrepareResult prepared = prepareBatchSyncTasks(workflow, null, tasks, bindingByTaskId);
        return prepared.issues;
    }

    /**
     * 仅用于发布前预览差异比对：按当前目标 Dolphin 配置与任务定义生成将要下发的批同步载荷（不触达 Dolphin）。
     * 实际发布基线必须来自 {@link #deploy(DataWorkflow)} 返回的 {@link DeploymentResult#getBatchSyncPayloadsByTaskCode()}。
     */
    public Map<Long, DeployedBatchSyncPayload> previewBatchSyncPayloads(
            DataWorkflow workflow, List<DataTask> tasks) {
        if (workflow == null || CollectionUtils.isEmpty(tasks)) {
            return Collections.emptyMap();
        }
        Map<Long, WorkflowTaskRelation> bindingByTaskId = loadBindingMap(workflow.getId());
        List<DataTask> seatunnelTasks = new ArrayList<>();
        for (DataTask task : tasks) {
            if (task == null) {
                continue;
            }
            NodeAttr attr = parseNodeAttr(bindingByTaskId.get(task.getId()));
            String nodeType = resolveEffectiveNodeType(task, attr);
            if (BatchSyncConfigService.NODE_TYPE_SEATUNNEL.equalsIgnoreCase(nodeType)) {
                seatunnelTasks.add(task);
            }
        }
        if (seatunnelTasks.isEmpty()) {
            return Collections.emptyMap();
        }
        Long seatunnelEnvCode = null;
        try {
            DolphinConfig targetConfig = resolveDeployConfig(workflow);
            if (targetConfig.getSeatunnelEnvironmentCode() != null
                    && targetConfig.getSeatunnelEnvironmentCode() > 0) {
                seatunnelEnvCode = targetConfig.getSeatunnelEnvironmentCode();
            }
        } catch (RuntimeException ex) {
            log.debug("Skip resolving SeaTunnel environment during publish preview: {}", ex.getMessage());
        }

        PrecheckCache activeScopeCache = scopedPrecheckCache.get();
        Map<Long, String> dorisTimeZoneCache =
                activeScopeCache != null ? activeScopeCache.dorisTimeZones : new HashMap<>();
        Map<Long, DeployedBatchSyncPayload> result = new LinkedHashMap<>();
        for (DataTask task : seatunnelTasks) {
            Long taskCode =
                    task.getDolphinTaskCode() != null && task.getDolphinTaskCode() > 0
                            ? task.getDolphinTaskCode()
                            : task.getId();
            if (taskCode == null || taskCode <= 0) {
                continue;
            }
            try {
                BatchSyncConfigService.ResolvedBatchSyncConfig resolved =
                        batchSyncConfigService.resolveAndValidateStored(task.getSyncConfigJson());
                String targetDorisTimeZone =
                        resolveTargetDorisTimeZone(resolved.getTargetCluster(), dorisTimeZoneCache);
                String rawScript =
                        seaTunnelConfigRenderer.render(task.getId(), resolved, targetDorisTimeZone);
                Map<String, Object> taskParams = new LinkedHashMap<>();
                taskParams.put("localParams", Collections.emptyList());
                taskParams.put("resourceList", Collections.emptyList());
                taskParams.put("startupScript", "seatunnel.sh");
                taskParams.put("useCustom", true);
                taskParams.put("rawScript", rawScript);
                taskParams.put("deployMode", "local");
                taskParams.put("others", "");
                result.put(
                        taskCode,
                        DeployedBatchSyncPayload.builder()
                                .taskCode(taskCode)
                                .environmentCode(seatunnelEnvCode)
                                .taskParams(Collections.unmodifiableMap(taskParams))
                                .rawScript(rawScript)
                                .canonicalSyncConfigJson(resolved.getCanonicalJson())
                                .build());
            } catch (RuntimeException ex) {
                log.debug(
                        "Skip preview batch sync payload for task {} due to validation/render error: {}",
                        task.getId(),
                        ex.getMessage());
            }
        }
        return result;
    }

    @Transactional
    public DeploymentResult deploy(DataWorkflow workflow) {
        // 外层 WorkflowPublishService 已在发布事务第一次读库前取得运行态绑定锁。锁不能留在这里：
        // deploy 加入外层事务时，自动保存和配置解析早已建立 RR 快照并写过 data_workflow。
        boolean needsPinning = workflow.getDolphinConfigId() == null;

        // 整次部署只认这一个显式环境配置。此前每处都写成"未绑定就用默认"，各自独立解析一次默认配置，
        // 管理员在部署中途切换默认，同一次部署的 Dolphin 调用会被分散到两个环境；任务定义构建也必须复用此配置。
        DolphinConfig deployConfig = resolveDeployConfig(workflow);
        Long dolphinConfigId = deployConfig.getId();

        List<WorkflowTaskRelation> bindings = workflowTaskRelationMapper.selectList(
                Wrappers.<WorkflowTaskRelation>lambdaQuery()
                        .eq(WorkflowTaskRelation::getWorkflowId, workflow.getId()));
        if (CollectionUtils.isEmpty(bindings)) {
            throw new BusinessException("工作流尚未绑定任何任务");
        }
        List<Long> taskIds = bindings.stream()
                .map(WorkflowTaskRelation::getTaskId)
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
        if (taskIds.isEmpty()) {
            throw new IllegalStateException("任务 ID 列表为空");
        }
        List<DataTask> tasks = dataTaskMapper.selectBatchIds(taskIds);
        Map<Long, DataTask> taskMap = tasks.stream()
                .collect(Collectors.toMap(DataTask::getId, t -> t));
        for (Long taskId : taskIds) {
            if (!taskMap.containsKey(taskId)) {
                throw new IllegalStateException("任务不存在: " + taskId);
            }
        }

        validateTaskCodes(tasks);

        List<TableTaskRelation> tableRelations = tableTaskRelationMapper.selectList(
                Wrappers.<TableTaskRelation>lambdaQuery()
                        .in(TableTaskRelation::getTaskId, taskIds));
        Map<Long, Set<Long>> readTables = new HashMap<>();
        Map<Long, Set<Long>> writeTables = new HashMap<>();
        for (TableTaskRelation relation : tableRelations) {
            if ("read".equalsIgnoreCase(relation.getRelationType())) {
                readTables.computeIfAbsent(relation.getTaskId(), k -> new HashSet<>())
                        .add(relation.getTableId());
            } else if ("write".equalsIgnoreCase(relation.getRelationType())) {
                writeTables.computeIfAbsent(relation.getTaskId(), k -> new HashSet<>())
                        .add(relation.getTableId());
            }
        }

        List<Map<String, Object>> definitions = new ArrayList<>();
        List<DolphinSchedulerService.TaskRelationPayload> relationPayloads = new ArrayList<>();
        List<DolphinSchedulerService.TaskLocationPayload> locationPayloads = new ArrayList<>();

        // Use topological sort to determine task order for correct DAG layout
        List<DataTask> allTasks = bindings.stream()
                .map(binding -> taskMap.get(binding.getTaskId()))
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
        // Get both sorted tasks and their topological levels for layout
        TopologicalSortResult sortResult = topologicalSortWithLevels(allTasks, readTables, writeTables);
        List<DataTask> orderedTasks = sortResult.getSortedTasks();
        Map<Long, Integer> taskLevels = sortResult.getTaskLevels();
        Map<Long, TaskDeployMetadata> deployMetadataByTaskCode = loadTaskDeployMetadata(workflow);

        Map<Integer, Integer> levelOffsets = new HashMap<>(); // Track Y offset per level
        Map<Long, WorkflowTaskRelation> bindingByTaskId = bindings.stream()
                .collect(Collectors.toMap(WorkflowTaskRelation::getTaskId, b -> b));

        // 批同步预检与 HOCON 渲染全部在修改远端工作流状态（OFFLINE / syncWorkflow）之前完成
        BatchSyncPrepareResult batchSyncPrepared =
                prepareBatchSyncTasks(workflow, deployConfig, orderedTasks, bindingByTaskId);
        if (!batchSyncPrepared.issues.isEmpty()) {
            String summary = batchSyncPrepared.issues.stream()
                    .map(RuntimeSyncIssue::getMessage)
                    .filter(StringUtils::hasText)
                    .collect(Collectors.joining("；"));
            if (batchSyncPrepared.issues.stream()
                    .anyMatch(issue -> CODE_BATCH_SYNC_PRECHECK_ERROR.equals(issue.getCode()))) {
                throw new IllegalStateException("SeaTunnel 发布前校验未通过: " + summary);
            }
            throw new BusinessException("SeaTunnel 发布前校验未通过: " + summary);
        }

        Map<Long, DeployedBatchSyncPayload> deployedBatchSyncPayloads = new LinkedHashMap<>();
        Set<Integer> allowedGroups = null;

        for (DataTask task : orderedTasks) {
            WorkflowTaskRelation binding = bindingByTaskId.get(task.getId());
            NodeAttr attr = parseNodeAttr(binding);
            String nodeType = resolveEffectiveNodeType(task, attr);
            if (!StringUtils.hasText(nodeType)) {
                throw new BusinessException(String.format(
                        "Task '%s' 缺少 dolphinNodeType 元数据，请先保存或修复元数据后再发布",
                        taskLabel(task)));
            }
            String priority = StringUtils.hasText(attr.getPriority())
                    ? attr.getPriority().trim()
                    : mapPriority(task.getPriority(), task);
            int version = task.getDolphinTaskVersion();
            Integer retryTimes = coalesce(attr.getRetryTimes(), task.getRetryTimes());
            Integer retryInterval = coalesce(attr.getRetryInterval(), task.getRetryInterval());
            Integer timeoutSeconds = coalesce(attr.getTimeoutSeconds(), task.getTimeoutSeconds());
            if (retryTimes == null || retryInterval == null || timeoutSeconds == null) {
                throw new BusinessException(String.format(
                        "Task '%s' 缺少重试/超时元数据(retryTimes=%s,retryInterval=%s,timeoutSeconds=%s)，请先保存或修复元数据后再发布",
                        taskLabel(task), retryTimes, retryInterval, timeoutSeconds));
            }
            TaskDeployMetadata deployMetadata = deployMetadataByTaskCode.get(task.getDolphinTaskCode());
            if (deployMetadata == null) {
                deployMetadata = new TaskDeployMetadata();
            }

            boolean isSeatunnel = BatchSyncConfigService.NODE_TYPE_SEATUNNEL.equalsIgnoreCase(nodeType);
            Long taskEnvironmentCode = null;
            PreparedSeatunnelTask preparedSeatunnel = null;
            if (isSeatunnel) {
                preparedSeatunnel = batchSyncPrepared.renderedByTaskId.get(task.getId());
                if (preparedSeatunnel == null) {
                    throw new IllegalStateException(String.format(
                            "SeaTunnel 任务 '%s' 渲染结果缺失，无法发布", taskLabel(task)));
                }
                taskEnvironmentCode = batchSyncPrepared.seatunnelEnvironmentCode;
            }

            Long datasourceId = deployMetadata.getDatasourceId();
            String realDatasourceType = StringUtils.hasText(deployMetadata.getDatasourceType())
                    ? deployMetadata.getDatasourceType()
                    : task.getDatasourceType();
            if ("SQL".equalsIgnoreCase(nodeType)) {
                if (task.getSpaceDatasourceId() != null) {
                    SpaceDatasource sd = spaceDatasourceMapper == null
                            ? null
                            : spaceDatasourceMapper.selectById(task.getSpaceDatasourceId());
                    if (sd == null
                            || (workflow.getSpaceId() != null && !Objects.equals(sd.getSpaceId(), workflow.getSpaceId()))
                            || (task.getSpaceId() != null && !Objects.equals(sd.getSpaceId(), task.getSpaceId()))) {
                        throw new ForbiddenException("数据源不属于当前空间");
                    }
                    if (isEnvironmentMismatch(sd, deployConfig)) {
                        throw new BusinessException(MSG_DATASOURCE_ENV_MISMATCH);
                    }
                    if (!DolphinDatasourceSyncService.STATUS_SYNCED.equals(sd.getDolphinSyncStatus())
                            || sd.getDolphinDatasourceId() == null
                            || sd.getDolphinDatasourceId() <= 0) {
                        throw new BusinessException(MSG_DATASOURCE_NOT_SYNCED);
                    }
                    datasourceId = sd.getDolphinDatasourceId();
                    DorisCluster endpoint = dorisClusterMapper == null ? null : dorisClusterMapper.selectById(sd.getClusterId());
                    if (endpoint != null && StringUtils.hasText(endpoint.getSourceType())) {
                        realDatasourceType = DolphinDatasourceSyncService.dolphinDatasourceType(endpoint.getSourceType());
                    }
                } else if (datasourceId == null || datasourceId <= 0) {
                    String datasourceName = normalizeText(task.getDatasourceName());
                    if (StringUtils.hasText(datasourceName)) {
                        throw new BusinessException(String.format(
                                "Task '%s' 缺少 datasourceId 元数据(数据源=%s)，请确认目标 Dolphin 环境存在同名数据源或先执行“修复元数据”后再发布",
                                taskLabel(task), datasourceName));
                    }
                    throw new BusinessException(String.format(
                            "Task '%s' 缺少 datasourceId 元数据，请先执行“修复元数据”后再发布",
                            taskLabel(task)));
                }
            }

            String groupName = StringUtils.hasText(task.getTaskGroupName())
                    ? task.getTaskGroupName()
                    : workflow.getTaskGroupName();
            Integer taskGroupId = deployMetadata.getTaskGroupId();
            if (taskGroupId != null && taskGroupId > 0) {
                if (allowedGroups == null) allowedGroups = dolphinSchedulerService.listTaskGroupsAtTarget(deployConfig, null)
                        .stream().map(group -> group.getId()).collect(Collectors.toSet());
                if (!allowedGroups.contains(taskGroupId)) throw new BusinessException("任务组不属于目标项目，请修复元数据");
            }
            if (StringUtils.hasText(groupName) && (taskGroupId == null || taskGroupId <= 0)) {
                throw new BusinessException(String.format(
                        "Task '%s' 缺少 taskGroupId 元数据(任务组=%s)，请先执行“修复元数据”后再发布",
                        taskLabel(task), groupName));
            }

            Map<String, Object> definition;
            if (isSeatunnel) {
                definition = dolphinSchedulerService.buildTaskDefinitionAtTarget(
                        deployConfig,
                        task.getDolphinTaskCode(),
                        version,
                        task.getTaskName(),
                        task.getTaskDesc(),
                        preparedSeatunnel.rawScript,
                        priority,
                        retryTimes,
                        retryInterval,
                        timeoutSeconds,
                        BatchSyncConfigService.NODE_TYPE_SEATUNNEL,
                        null,
                        null,
                        task.getDolphinFlag(),
                        taskGroupId,
                        null,
                        taskEnvironmentCode);
                deployedBatchSyncPayloads.put(
                        task.getDolphinTaskCode(),
                        buildDeployedBatchSyncPayload(
                                task.getDolphinTaskCode(),
                                definition,
                                taskEnvironmentCode,
                                preparedSeatunnel));
            } else {
                definition = dolphinSchedulerService.buildTaskDefinitionAtTarget(
                        deployConfig,
                        task.getDolphinTaskCode(),
                        version,
                        task.getTaskName(),
                        task.getTaskDesc(),
                        task.getTaskSql(),
                        priority,
                        retryTimes,
                        retryInterval,
                        timeoutSeconds,
                        nodeType,
                        datasourceId,
                        realDatasourceType != null ? realDatasourceType : task.getDatasourceType(),
                        task.getDolphinFlag(),
                        taskGroupId,
                        null);
            }
            definitions.add(definition);

            List<DataTask> upstreams = resolveUpstreamTasks(task, orderedTasks, readTables, writeTables);
            if (!CollectionUtils.isEmpty(upstreams) && Boolean.TRUE.equals(binding.getIsEntry())) {
                upstreams = Collections.emptyList();
            }
            if (CollectionUtils.isEmpty(upstreams)) {
                relationPayloads.add(dolphinSchedulerService.buildRelation(0L, 0,
                        task.getDolphinTaskCode(), version));
            } else {
                for (DataTask upstream : upstreams) {
                    relationPayloads.add(dolphinSchedulerService.buildRelation(
                            upstream.getDolphinTaskCode(),
                            upstream.getDolphinTaskVersion(),
                            task.getDolphinTaskCode(),
                            version));
                }
            }

            // Use level-based layout: X grows with level (left-to-right), Y offsets for
            // parallel tasks
            int level = taskLevels.getOrDefault(task.getId(), 0);
            int offsetInLevel = levelOffsets.getOrDefault(level, 0);
            levelOffsets.put(level, offsetInLevel + 1);

            locationPayloads.add(dolphinSchedulerService.buildLocation(
                    task.getDolphinTaskCode(),
                    level,
                    offsetInLevel));
        }

        var checkNodes = qualityChecks == null ? List.<Node>of()
                : qualityChecks.append(workflow, deployConfig, hasGlobalParam(workflow.getGlobalParams(), "biz_date"),
                        taskMap, definitions, relationPayloads, locationPayloads);

        // 所有本地校验（任务元数据、DAG 环检测、批同步预检与渲染）全部通过后，再触达 Dolphin 远端
        Long actualProjectCode = dolphinSchedulerService.getProjectCodeAtTarget(deployConfig, true);
        if (actualProjectCode == null || actualProjectCode <= 0) throw new IllegalStateException("请先绑定 Dolphin 项目");

        long workflowCode = isFirstDeploy(workflow) ? 0L : workflow.getWorkflowCode();
        boolean existingWorkflow = workflowCode > 0;
        if (existingWorkflow) {
            // Check if the workflow definition actually exists in DolphinScheduler
            boolean workflowExists = dolphinSchedulerService.checkWorkflowExistsAtTarget(deployConfig, workflowCode);
            if (!workflowExists) {
                log.warn("Workflow {} no longer exists in DolphinScheduler, creating new definition", workflowCode);
                existingWorkflow = false;
                workflowCode = 0L; // Reset to 0 to force creation
            } else {
                log.info("Workflow {} already exists, switch OFFLINE before redeploy", workflowCode);
                dolphinSchedulerService.setWorkflowReleaseStateAtTarget(deployConfig, workflowCode, "OFFLINE");
            }
        }

        long deployedCode = dolphinSchedulerService.syncWorkflowAtTarget(deployConfig,
                workflowCode,
                workflow.getWorkflowName(),
                workflow.getDescription(),
                definitions,
                relationPayloads,
                locationPayloads,
                workflow.getGlobalParams());

        if (!checkNodes.isEmpty()) qualityChecks.recordPublished(workflow.getId(), checkNodes);
        updateTaskProcessCode(orderedTasks, deployedCode);

        // Update task status to published
        updateTaskStatus(orderedTasks);

        // Update workflow code in database if it changed
        // Handle both null and different values safely
        Long oldWorkflowCode = workflow.getWorkflowCode();
        boolean codeChanged = oldWorkflowCode == null || deployedCode != oldWorkflowCode.longValue();
        // 把实际使用的 Dolphin 环境固化到工作流上。此前只写 workflow_code，绑定了运行态却仍
        // dolphin_config_id 为空的工作流会跟着"当前默认环境"漂移：默认环境一改，它们就静默
        // 指向另一套 Dolphin，而按 dolphin_config_id 匹配的绑定检查也看不到它们。
        boolean configPinned = false;
        if (needsPinning && dolphinConfigId != null) {
            workflow.setDolphinConfigId(dolphinConfigId);
            configPinned = true;
        }
        if (codeChanged || configPinned) {
            workflow.setWorkflowCode(deployedCode);
            workflow.setUpdatedBy("system");
            workflowMapper.updateById(workflow);
            log.info("Updated workflow code from {} to {} (dolphinConfigId={})",
                    oldWorkflowCode, deployedCode, workflow.getDolphinConfigId());
        }

        return DeploymentResult.builder()
                .workflowCode(deployedCode)
                .projectCode(actualProjectCode != null && actualProjectCode > 0
                        ? actualProjectCode
                        : workflow.getProjectCode())
                .taskCount(orderedTasks.size())
                .existingWorkflow(existingWorkflow)
                .batchSyncPayloadsByTaskCode(Collections.unmodifiableMap(deployedBatchSyncPayloads))
                .build();
    }

    private Map<Long, WorkflowTaskRelation> loadBindingMap(Long workflowId) {
        if (workflowId == null) {
            return Collections.emptyMap();
        }
        List<WorkflowTaskRelation> bindings = workflowTaskRelationMapper.selectList(
                Wrappers.<WorkflowTaskRelation>lambdaQuery()
                        .eq(WorkflowTaskRelation::getWorkflowId, workflowId));
        if (CollectionUtils.isEmpty(bindings)) {
            return Collections.emptyMap();
        }
        Map<Long, WorkflowTaskRelation> result = new HashMap<>();
        for (WorkflowTaskRelation binding : bindings) {
            if (binding != null && binding.getTaskId() != null) {
                result.putIfAbsent(binding.getTaskId(), binding);
            }
        }
        return result;
    }

    private BatchSyncPrepareResult prepareBatchSyncTasks(
            DataWorkflow workflow,
            DolphinConfig resolvedDeployConfig,
            List<DataTask> tasks,
            Map<Long, WorkflowTaskRelation> bindingByTaskId) {
        List<DataTask> seatunnelTasks = new ArrayList<>();
        List<RuntimeSyncIssue> issues = new ArrayList<>();
        for (DataTask task : tasks) {
            if (task == null) {
                continue;
            }
            NodeAttr attr = parseNodeAttr(bindingByTaskId.get(task.getId()));
            String nodeType = resolveEffectiveNodeType(task, attr);
            if ("DATAX".equalsIgnoreCase(nodeType)) {
                issues.add(batchSyncError(
                        workflow, task, "任务[" + taskLabel(task) + "] 为已下线的 DATAX 节点，请迁移为 SEATUNNEL 节点"));
            } else if (BatchSyncConfigService.NODE_TYPE_SEATUNNEL.equalsIgnoreCase(nodeType)) {
                seatunnelTasks.add(task);
            }
        }
        if (seatunnelTasks.isEmpty()) {
            return new BatchSyncPrepareResult(null, Collections.emptyMap(), issues);
        }

        // 1) 目标 Dolphin 配置与 SeaTunnel Environment 校验
        Long seatunnelEnvCode = null;
        try {
            DolphinConfig targetConfig =
                    resolvedDeployConfig != null ? resolvedDeployConfig : resolveDeployConfig(workflow);
            Long envCode = targetConfig.getSeatunnelEnvironmentCode();
            if (envCode == null || envCode <= 0) {
                issues.add(batchSyncError(
                        workflow,
                        null,
                        String.format(
                                "Dolphin 环境[%s] 未配置 SeaTunnel Environment，请前往「系统设置 → 调度引擎配置」为该环境设置 SeaTunnel Environment 后再发布",
                                configLabel(targetConfig))));
            } else {
                seatunnelEnvCode = envCode;
            }
        } catch (RuntimeException ex) {
            issues.add(batchSyncFailure(workflow, null, ex.getMessage(), ex));
        }

        // 2) 工作流全局参数保留前缀 ODW_ 校验
        boolean globalParamsValidJson = true;
        try {
            BatchSyncConfigService.validateNoReservedOdwParams(workflow.getGlobalParams(), objectMapper);
        } catch (IllegalArgumentException ex) {
            globalParamsValidJson = false;
            issues.add(batchSyncError(workflow, null, ex.getMessage()));
        }

        // 3) 任务本地参数 (localParams) 保留前缀 ODW_ 校验
        validateNoReservedOdwLocalParams(workflow, tasks, bindingByTaskId, issues);

        boolean hasBizDateGlobalParam =
                globalParamsValidJson && hasGlobalParam(workflow.getGlobalParams(), SeaTunnelConfigRenderer.BIZ_DATE_PARAM);

        // 4) 逐任务复核定义、账号、模式、物理表存在性、目标 Doris 时区与 HOCON 渲染
        Map<Long, PreparedSeatunnelTask> renderedByTaskId = new LinkedHashMap<>();
        PrecheckCache activeScopeCache = scopedPrecheckCache.get();
        Map<String, Boolean> physicalTableExistsCache =
                activeScopeCache != null ? activeScopeCache.physicalTableExists : new HashMap<>();
        Map<Long, String> dorisTimeZoneCache =
                activeScopeCache != null ? activeScopeCache.dorisTimeZones : new HashMap<>();
        for (DataTask task : seatunnelTasks) {
            BatchSyncConfigService.ResolvedBatchSyncConfig resolved;
            try {
                resolved = batchSyncConfigService.resolveAndValidateStored(task.getSyncConfigJson());
            } catch (RuntimeException ex) {
                issues.add(batchSyncFailure(
                        workflow,
                        task,
                        String.format("SeaTunnel 任务[%s] 定义校验失败: %s", taskLabel(task), ex.getMessage()),
                        ex));
                continue;
            }

            String writeMode =
                    resolved.getCanonicalConfig() != null && resolved.getCanonicalConfig().getTarget() != null
                            ? resolved.getCanonicalConfig().getTarget().getWriteMode()
                            : null;
            boolean isOverwrite = BatchSyncConfigService.WRITE_MODE_OVERWRITE.equalsIgnoreCase(writeMode);

            verifyPhysicalTableExists(
                    workflow,
                    task,
                    resolved.getSourceCluster(),
                    resolved.getSourceTable(),
                    "源表",
                    physicalTableExistsCache,
                    issues);
            boolean targetProbeFailed = verifyPhysicalTableExists(
                    workflow,
                    task,
                    resolved.getTargetCluster(),
                    resolved.getTargetTable(),
                    "目标表",
                    physicalTableExistsCache,
                    issues);

            String targetDorisTimeZone = null;
            boolean targetTimeZoneFailed = false;
            if (isDorisTarget(resolved.getTargetCluster())) {
                if (targetProbeFailed) {
                    targetTimeZoneFailed = true;
                } else {
                    try {
                        targetDorisTimeZone = resolveTargetDorisTimeZone(
                                resolved.getTargetCluster(), dorisTimeZoneCache);
                    } catch (RuntimeException ex) {
                        targetTimeZoneFailed = true;
                        issues.add(batchSyncIssue(
                                CODE_BATCH_SYNC_PRECHECK_ERROR,
                                workflow,
                                task,
                                String.format(
                                        "SeaTunnel 任务[%s] 读取目标 Doris 数据源[%s]时区(@@global.time_zone)失败: %s",
                                        taskLabel(task),
                                        resolved.getTargetCluster().getClusterName(),
                                        ex.getMessage())));
                    }
                }
            }

            String rawScript = null;
            if (!targetTimeZoneFailed) {
                try {
                    rawScript = seaTunnelConfigRenderer.render(task.getId(), resolved, targetDorisTimeZone);
                    renderedByTaskId.put(
                            task.getId(),
                            new PreparedSeatunnelTask(rawScript, resolved.getCanonicalJson()));
                } catch (RuntimeException ex) {
                    issues.add(batchSyncFailure(
                            workflow,
                            task,
                            String.format("SeaTunnel 任务[%s] 渲染配置失败: %s", taskLabel(task), ex.getMessage()),
                            ex));
                }
            }

            boolean referencesBizDate =
                    isOverwrite
                            || (rawScript != null
                                    && rawScript.contains(SeaTunnelConfigRenderer.BIZ_DATE_PLACEHOLDER));
            if (referencesBizDate && !hasBizDateGlobalParam) {
                String reason = isOverwrite ? "使用 overwrite 覆盖写模式" : "引用了 ${biz_date} 参数";
                issues.add(batchSyncError(
                        workflow,
                        task,
                        String.format(
                                "SeaTunnel 任务[%s] %s，但工作流全局参数(globalParams)缺少 %s 参数，请在工作流「全局参数」中添加 %s（数组格式 [{prop, direct, type, value}]）后再发布",
                                taskLabel(task),
                                reason,
                                SeaTunnelConfigRenderer.BIZ_DATE_PARAM,
                                SeaTunnelConfigRenderer.BIZ_DATE_PARAM)));
            }
        }
        return new BatchSyncPrepareResult(seatunnelEnvCode, renderedByTaskId, issues);
    }

    private boolean isDorisTarget(DorisCluster targetCluster) {
        return targetCluster != null
                && "DORIS".equals(DatasourceAdapterRegistry.normalize(targetCluster.getSourceType()));
    }

    private String resolveTargetDorisTimeZone(
            DorisCluster targetCluster, Map<Long, String> dorisTimeZoneCache) {
        if (!isDorisTarget(targetCluster)) {
            return null;
        }
        Long clusterId = targetCluster.getId();
        if (clusterId == null || clusterId <= 0) {
            throw new IllegalArgumentException("目标 Doris 数据源缺少有效 ID");
        }
        if (dorisTimeZoneCache.containsKey(clusterId)) {
            return dorisTimeZoneCache.get(clusterId);
        }
        String rawTimeZone = dorisConnectionService.queryDorisTimeZoneAsSystem(clusterId);
        if (!StringUtils.hasText(rawTimeZone)) {
            throw new IllegalStateException(
                    "目标 Doris 数据源[" + targetCluster.getClusterName() + "]全局时区(@@global.time_zone)为空");
        }
        String normalized = rawTimeZone.trim();
        dorisTimeZoneCache.put(clusterId, normalized);
        return normalized;
    }

    /**
     * @return {@code true} 仅当连接或查询目标库抛出异常，调用方可据此跳过同数据源的后续探活查询。
     */
    private boolean verifyPhysicalTableExists(
            DataWorkflow workflow,
            DataTask task,
            DorisCluster cluster,
            DataTable table,
            String sideLabel,
            Map<String, Boolean> existsCache,
            List<RuntimeSyncIssue> issues) {
        SeaTunnelConfigRenderer.PhysicalTableRef ref;
        try {
            ref = SeaTunnelConfigRenderer.extractPhysicalTable(table, sideLabel);
        } catch (IllegalArgumentException ex) {
            issues.add(batchSyncError(
                    workflow,
                    task,
                    String.format("SeaTunnel 任务[%s] %s", taskLabel(task), ex.getMessage())));
            return false;
        }
        String cacheKey = cluster.getId() + "|" + ref.getNamespace() + "|" + ref.getTableName();
        try {
            boolean exists;
            if (existsCache.containsKey(cacheKey)) {
                exists = Boolean.TRUE.equals(existsCache.get(cacheKey));
            } else {
                exists = dorisConnectionService.tableExistsAsSystem(
                        cluster.getId(), ref.getNamespace(), ref.getTableName());
                existsCache.put(cacheKey, exists);
            }
            if (!exists) {
                issues.add(batchSyncError(
                        workflow,
                        task,
                        String.format(
                                "SeaTunnel 任务[%s] 的%s[%s] 在数据源[%s]中不存在或对当前空间账号不可见，请核对表名和数据库权限后再发布",
                                taskLabel(task),
                                sideLabel,
                                ref.qualifiedName(),
                                cluster.getClusterName())));
            }
            return false;
        } catch (RuntimeException ex) {
            issues.add(batchSyncIssue(
                    CODE_BATCH_SYNC_PRECHECK_ERROR,
                    workflow,
                    task,
                    String.format(
                            "SeaTunnel 任务[%s] 校验%s[%s]物理存在性失败（数据源[%s]）: %s",
                            taskLabel(task),
                            sideLabel,
                            ref.qualifiedName(),
                            cluster.getClusterName(),
                            ex.getMessage())));
            return true;
        }
    }

    private void validateNoReservedOdwLocalParams(
            DataWorkflow workflow,
            List<DataTask> tasks,
            Map<Long, WorkflowTaskRelation> bindingByTaskId,
            List<RuntimeSyncIssue> issues) {
        Map<Long, DataTask> taskByCode = new HashMap<>();
        for (DataTask task : tasks) {
            if (task != null && task.getDolphinTaskCode() != null && task.getDolphinTaskCode() > 0) {
                taskByCode.put(task.getDolphinTaskCode(), task);
            }
        }

        // 检查 definitionJson 中各任务的 taskParams.localParams / localParams
        if (StringUtils.hasText(workflow.getDefinitionJson())) {
            try {
                JsonNode root = objectMapper.readTree(workflow.getDefinitionJson());
                JsonNode taskList = root != null ? root.get("taskDefinitionList") : null;
                if (taskList != null && taskList.isArray()) {
                    for (JsonNode taskNode : taskList) {
                        if (taskNode == null || !taskNode.isObject()) {
                            continue;
                        }
                        Long taskCode = readLong(taskNode, "taskCode", "code");
                        if (taskCode == null || taskCode <= 0) {
                            taskCode = readLong(taskNode.get("xPlatformTaskMeta"), "dolphinTaskCode");
                        }
                        DataTask matchedTask = taskCode != null ? taskByCode.get(taskCode) : null;
                        String label = matchedTask != null
                                ? taskLabel(matchedTask)
                                : (readText(taskNode, "taskName", "name") != null
                                        ? readText(taskNode, "taskName", "name")
                                        : (taskCode != null ? "task#" + taskCode : "unknown-task"));
                        JsonNode taskParams = taskNode.get("taskParams");
                        if (taskParams != null && taskParams.has("localParams")) {
                            checkLocalParamsNode(
                                    workflow, matchedTask, label, taskParams.get("localParams"), issues);
                        }
                        if (taskNode.has("localParams")) {
                            checkLocalParamsNode(
                                    workflow, matchedTask, label, taskNode.get("localParams"), issues);
                        }
                    }
                }
            } catch (Exception ex) {
                log.debug("Skip localParams inspection for malformed definitionJson on workflow {}: {}",
                        workflow.getId(), ex.getMessage());
            }
        }

        // 检查 workflow_task_relation.node_attrs 中的 localParams
        for (DataTask task : tasks) {
            if (task == null || task.getId() == null) {
                continue;
            }
            WorkflowTaskRelation binding = bindingByTaskId.get(task.getId());
            if (binding == null || !StringUtils.hasText(binding.getNodeAttrs())) {
                continue;
            }
            try {
                JsonNode attrsNode = objectMapper.readTree(binding.getNodeAttrs());
                if (attrsNode != null && attrsNode.isObject() && attrsNode.has("localParams")) {
                    checkLocalParamsNode(
                            workflow, task, taskLabel(task), attrsNode.get("localParams"), issues);
                }
            } catch (Exception ex) {
                log.debug("Skip node_attrs localParams inspection for task {}: {}", task.getId(), ex.getMessage());
            }
        }
    }

    private void checkLocalParamsNode(
            DataWorkflow workflow,
            DataTask task,
            String taskLabelText,
            JsonNode localParamsNode,
            List<RuntimeSyncIssue> issues) {
        if (localParamsNode == null || localParamsNode.isNull()) {
            return;
        }
        JsonNode effectiveNode = localParamsNode;
        if (localParamsNode.isTextual()) {
            String text = localParamsNode.asText();
            if (!StringUtils.hasText(text)) {
                return;
            }
            try {
                effectiveNode = objectMapper.readTree(text);
            } catch (Exception ex) {
                issues.add(batchSyncError(
                        workflow,
                        task,
                        String.format("任务[%s] 的本地参数(localParams) JSON 格式不合法", taskLabelText)));
                return;
            }
        }
        if (effectiveNode.isArray()) {
            for (JsonNode item : effectiveNode) {
                if (item == null || !item.isObject()) {
                    continue;
                }
                String paramName = readParamName(item);
                if (isReservedOdwParam(paramName)) {
                    issues.add(batchSyncError(
                            workflow,
                            task,
                            String.format(
                                    "任务[%s] 的本地参数(localParams)不能以 %s 开头: %s",
                                    taskLabelText, RESERVED_PARAM_PREFIX, paramName)));
                }
            }
        } else if (effectiveNode.isObject()) {
            Iterator<String> names = effectiveNode.fieldNames();
            while (names.hasNext()) {
                String paramName = names.next();
                if (isReservedOdwParam(paramName)) {
                    issues.add(batchSyncError(
                            workflow,
                            task,
                            String.format(
                                    "任务[%s] 的本地参数(localParams)不能以 %s 开头: %s",
                                    taskLabelText, RESERVED_PARAM_PREFIX, paramName.trim())));
                }
            }
        }
    }

    /**
     * 按 Dolphin 3.2.2 实际解析的 {@code Property} 数组格式检查全局参数是否已定义：
     * {@code [{"prop":"biz_date","direct":"IN","type":"VARCHAR","value":"..."}]}。
     * Map 形态（如 {@code {"biz_date":"..."}}）不会被 Dolphin 解析，因此不视为已定义。
     */
    private boolean hasGlobalParam(String globalParams, String expectedName) {
        if (!StringUtils.hasText(globalParams) || !StringUtils.hasText(expectedName)) {
            return false;
        }
        try {
            JsonNode root = objectMapper.readTree(globalParams);
            if (root == null || !root.isArray()) {
                return false;
            }
            for (JsonNode item : root) {
                if (item == null || !item.isObject()) {
                    continue;
                }
                JsonNode propNode = item.get("prop");
                if (propNode == null || !propNode.isTextual()) {
                    continue;
                }
                if (!expectedName.equals(propNode.asText().trim())) {
                    continue;
                }
                JsonNode directNode = item.get("direct");
                if (directNode != null && !directNode.isNull()) {
                    if (!directNode.isTextual()) {
                        continue;
                    }
                    String direct = directNode.asText().trim();
                    if (StringUtils.hasText(direct) && !"IN".equalsIgnoreCase(direct)) {
                        continue;
                    }
                }
                return true;
            }
            return false;
        } catch (Exception ex) {
            return false;
        }
    }

    private String readParamName(JsonNode item) {
        for (String key : new String[] {"prop", "key", "name"}) {
            JsonNode value = item.get(key);
            if (value != null && value.isTextual() && StringUtils.hasText(value.asText())) {
                return value.asText().trim();
            }
        }
        return null;
    }

    private boolean isReservedOdwParam(String name) {
        return StringUtils.hasText(name)
                && name.trim().toUpperCase(Locale.ROOT).startsWith(RESERVED_PARAM_PREFIX);
    }

    private String resolveEffectiveNodeType(DataTask task, NodeAttr attr) {
        if (attr != null && StringUtils.hasText(attr.getNodeType())) {
            return attr.getNodeType().trim();
        }
        return task != null ? normalizeText(task.getDolphinNodeType()) : null;
    }

    private RuntimeSyncIssue batchSyncError(DataWorkflow workflow, DataTask task, String message) {
        return batchSyncIssue(CODE_BATCH_SYNC_PRECHECK_FAILED, workflow, task, message);
    }

    private RuntimeSyncIssue batchSyncFailure(
            DataWorkflow workflow, DataTask task, String message, RuntimeException cause) {
        String code = cause instanceof IllegalArgumentException || cause instanceof BusinessException
                ? CODE_BATCH_SYNC_PRECHECK_FAILED
                : CODE_BATCH_SYNC_PRECHECK_ERROR;
        return batchSyncIssue(code, workflow, task, message);
    }

    private RuntimeSyncIssue batchSyncIssue(String code, DataWorkflow workflow, DataTask task, String message) {
        RuntimeSyncIssue issue = RuntimeSyncIssue.error(code, message);
        if (workflow != null) {
            issue.setWorkflowCode(workflow.getWorkflowCode());
            issue.setWorkflowName(workflow.getWorkflowName());
        }
        if (task != null) {
            issue.setTaskCode(task.getDolphinTaskCode());
            issue.setTaskName(task.getTaskName());
            issue.setNodeType(task.getDolphinNodeType());
        }
        return issue;
    }

    private String configLabel(DolphinConfig config) {
        if (config == null) {
            return "default";
        }
        if (StringUtils.hasText(config.getConfigName())) {
            return config.getConfigName().trim() + "(id=" + config.getId() + ")";
        }
        return "id=" + config.getId();
    }

    @SuppressWarnings("unchecked")
    private DeployedBatchSyncPayload buildDeployedBatchSyncPayload(
            Long taskCode,
            Map<String, Object> definition,
            Long fallbackEnvironmentCode,
            PreparedSeatunnelTask prepared) {
        Map<String, Object> taskParamsCopy = Collections.emptyMap();
        Object rawParams = definition != null ? definition.get("taskParams") : null;
        if (rawParams instanceof Map<?, ?>) {
            taskParamsCopy = Collections.unmodifiableMap(new LinkedHashMap<>((Map<String, Object>) rawParams));
        }
        Long envCode = fallbackEnvironmentCode;
        Object rawEnv = definition != null ? definition.get("environmentCode") : null;
        if (rawEnv instanceof Number) {
            envCode = ((Number) rawEnv).longValue();
        }
        String rawScript = prepared != null ? prepared.rawScript : null;
        if (rawScript == null && taskParamsCopy.get("rawScript") instanceof String) {
            rawScript = (String) taskParamsCopy.get("rawScript");
        }
        return DeployedBatchSyncPayload.builder()
                .taskCode(taskCode)
                .environmentCode(envCode)
                .taskParams(taskParamsCopy)
                .rawScript(rawScript)
                .canonicalSyncConfigJson(prepared != null ? prepared.canonicalJson : null)
                .build();
    }

    /**
     * 在部署开始前定下本次要用的 Dolphin 环境：已绑定就用绑定值，未绑定则解析空间环境。
     * 解析一次并贯穿整次部署，避免中途默认切换或任务定义回落到默认环境导致配置错配。
     */
    private DolphinConfig resolveDeployConfig(DataWorkflow workflow) {
        DolphinConfig config = dolphinSchedulerService.target(workflow);
        if (config == null || config.getId() == null) {
            throw new BusinessException("未找到可用的 Dolphin 环境，无法发布");
        }
        return config;
    }

    private Map<Long, TaskDeployMetadata> loadTaskDeployMetadata(DataWorkflow workflow) {
        if (workflow == null || !StringUtils.hasText(workflow.getDefinitionJson())) {
            return Collections.emptyMap();
        }
        try {
            JsonNode root = objectMapper.readTree(workflow.getDefinitionJson());
            JsonNode taskNodes = root != null ? root.get("taskDefinitionList") : null;
            if (taskNodes == null || !taskNodes.isArray()) {
                return Collections.emptyMap();
            }
            Map<Long, TaskDeployMetadata> result = new HashMap<>();
            for (JsonNode taskNode : taskNodes) {
                Long taskCode = readLong(taskNode, "taskCode", "code");
                if (taskCode == null || taskCode <= 0) {
                    taskCode = readLong(taskNode != null ? taskNode.get("xPlatformTaskMeta") : null, "dolphinTaskCode");
                }
                if (taskCode == null || taskCode <= 0) {
                    continue;
                }
                JsonNode taskParams = taskNode != null ? taskNode.get("taskParams") : null;
                TaskDeployMetadata metadata = new TaskDeployMetadata();
                metadata.setDatasourceId(readLong(taskParams, "datasourceId", "datasource"));
                metadata.setDatasourceType(readText(taskParams, "datasourceType", "type"));
                metadata.setTaskGroupId(readInt(taskNode, "taskGroupId"));
                result.put(taskCode, metadata);
            }
            return result;
        } catch (Exception ex) {
            log.warn("Failed to parse deploy metadata from workflow definition, workflowId={}: {}",
                    workflow.getId(), ex.getMessage());
            return Collections.emptyMap();
        }
    }

    private Long readLong(JsonNode node, String... fields) {
        if (node == null || node.isNull() || fields == null) {
            return null;
        }
        for (String field : fields) {
            if (!StringUtils.hasText(field)) {
                continue;
            }
            JsonNode value = node.get(field);
            if (value == null || value.isNull()) {
                continue;
            }
            if (value.isNumber()) {
                return value.asLong();
            }
            if (value.isTextual()) {
                String text = value.asText();
                if (!StringUtils.hasText(text)) {
                    continue;
                }
                try {
                    return Long.parseLong(text.trim());
                } catch (NumberFormatException e) {
                    // 跳过非数字文本，继续尝试下一个
                    log.trace("解析 Long 失败，跳过无效文本: {}", text, e);
                }
            }
        }
        return null;
    }

    private Integer readInt(JsonNode node, String... fields) {
        Long value = readLong(node, fields);
        return value == null ? null : value.intValue();
    }

    private String readText(JsonNode node, String... fields) {
        if (node == null || node.isNull() || fields == null) {
            return null;
        }
        for (String field : fields) {
            if (!StringUtils.hasText(field)) {
                continue;
            }
            JsonNode value = node.get(field);
            if (value == null || value.isNull()) {
                continue;
            }
            String text = value.isTextual() ? value.asText() : value.toString();
            if (StringUtils.hasText(text)) {
                return text.trim();
            }
        }
        return null;
    }

    private void validateTaskCodes(List<DataTask> tasks) {
        if (CollectionUtils.isEmpty(tasks)) {
            throw new IllegalStateException("工作流任务为空");
        }
        List<String> invalidTasks = new ArrayList<>();
        for (DataTask task : tasks) {
            if (task == null) {
                continue;
            }
            boolean missingCode = task.getDolphinTaskCode() == null || task.getDolphinTaskCode() <= 0;
            boolean missingVersion = task.getDolphinTaskVersion() == null || task.getDolphinTaskVersion() <= 0;
            if (missingCode || missingVersion) {
                invalidTasks.add(String.format("%s(code=%s,version=%s)",
                        taskLabel(task), task.getDolphinTaskCode(), task.getDolphinTaskVersion()));
            }
        }
        if (!invalidTasks.isEmpty()) {
            throw new BusinessException("检测到任务缺少 Dolphin 元数据，请先保存/修复后再发布: "
                    + String.join(", ", invalidTasks));
        }
    }

    private boolean isFirstDeploy(DataWorkflow workflow) {
        if (workflow == null || workflow.getWorkflowCode() == null || workflow.getWorkflowCode() <= 0) {
            return true;
        }
        return "never".equalsIgnoreCase(normalizeText(workflow.getPublishStatus()));
    }

    private List<DataTask> resolveUpstreamTasks(DataTask task,
            List<DataTask> scopedTasks,
            Map<Long, Set<Long>> readTables,
            Map<Long, Set<Long>> writeTables) {
        Set<Long> reads = readTables.getOrDefault(task.getId(), Collections.emptySet());
        if (reads.isEmpty()) {
            return Collections.emptyList();
        }
        List<DataTask> upstreams = new ArrayList<>();
        for (DataTask candidate : scopedTasks) {
            if (Objects.equals(candidate.getId(), task.getId())) {
                continue;
            }
            Set<Long> writes = writeTables.getOrDefault(candidate.getId(), Collections.emptySet());
            if (writes.isEmpty()) {
                continue;
            }
            Set<Long> intersection = new HashSet<>(writes);
            intersection.retainAll(reads);
            if (!intersection.isEmpty()) {
                upstreams.add(candidate);
            }
        }
        return upstreams;
    }

    /**
     * Result of topological sort containing both sorted tasks and their levels.
     */
    @Data
    private static class TopologicalSortResult {
        private final List<DataTask> sortedTasks;
        private final Map<Long, Integer> taskLevels; // taskId -> topological level (0-based)
    }

    /**
     * Perform topological sort on tasks based on data lineage dependencies.
     * Uses Kahn's algorithm to ensure upstream tasks appear before downstream
     * tasks.
     * Also computes the topological level for each task for proper DAG layout.
     * Level 0 = no upstream dependencies, Level N = max upstream level + 1.
     */
    private TopologicalSortResult topologicalSortWithLevels(List<DataTask> tasks,
            Map<Long, Set<Long>> readTables,
            Map<Long, Set<Long>> writeTables) {
        if (CollectionUtils.isEmpty(tasks)) {
            return new TopologicalSortResult(Collections.emptyList(), Collections.emptyMap());
        }

        Map<Long, DataTask> taskMap = tasks.stream()
                .collect(Collectors.toMap(DataTask::getId, t -> t));

        // Build adjacency graph (upstream -> downstreams)
        Map<Long, List<Long>> adjacency = new HashMap<>();
        Map<Long, Integer> inDegree = new HashMap<>();

        // Initialize graph
        for (DataTask task : tasks) {
            inDegree.put(task.getId(), 0);
            adjacency.put(task.getId(), new ArrayList<>());
        }

        // Populate edges
        for (DataTask task : tasks) {
            List<DataTask> upstreams = resolveUpstreamTasks(task, tasks, readTables, writeTables);
            for (DataTask upstream : upstreams) {
                adjacency.get(upstream.getId()).add(task.getId());
                inDegree.merge(task.getId(), 1, Integer::sum);
            }
        }

        // Compute topological levels while sorting. Keeping this iterative avoids both
        // unbounded recursion on cyclic graphs and stack exhaustion on very deep DAGs.
        Map<Long, Integer> taskLevels = new HashMap<>();
        tasks.forEach(task -> taskLevels.put(task.getId(), 0));
        java.util.Queue<Long> queue = new PriorityQueue<>(
                Comparator.comparingInt((Long id) -> taskLevels.getOrDefault(id, 0))
                        .thenComparingLong(Long::longValue));

        // Add initial zero-degree nodes. The priority queue keeps the output
        // deterministic by topological level and then task ID.
        tasks.stream()
                .filter(t -> inDegree.get(t.getId()) == 0)
                .map(DataTask::getId)
                .forEach(queue::add);

        List<DataTask> result = new ArrayList<>();
        while (!queue.isEmpty()) {
            Long currentId = queue.poll();
            result.add(taskMap.get(currentId));

            if (adjacency.containsKey(currentId)) {
                int downstreamLevel = taskLevels.getOrDefault(currentId, 0) + 1;
                for (Long downstreamId : adjacency.get(currentId)) {
                    taskLevels.merge(downstreamId, downstreamLevel, Math::max);
                    inDegree.put(downstreamId, inDegree.get(downstreamId) - 1);
                    if (inDegree.get(downstreamId) == 0) {
                        queue.add(downstreamId);
                    }
                }
            }
        }

        // A Dolphin workflow must be a DAG. Fail before constructing or submitting an
        // invalid payload, and report a useful error instead of recursing until the JVM
        // throws StackOverflowError.
        if (result.size() < tasks.size()) {
            Set<Long> processed = result.stream().map(DataTask::getId).collect(Collectors.toSet());
            String blockedTasks = tasks.stream()
                    .filter(t -> !processed.contains(t.getId()))
                    .sorted(Comparator.comparing(DataTask::getId))
                    .map(this::taskLabel)
                    .collect(Collectors.joining(", "));
            throw new BusinessException(
                    "检测到任务循环依赖，无法发布。请检查以下任务的读写表关系（可能包含被循环阻塞的下游任务）: "
                            + blockedTasks);
        }

        return new TopologicalSortResult(result, taskLevels);
    }

    private String mapPriority(Integer value, DataTask task) {
        if (value == null) {
            throw new BusinessException(String.format(
                    "Task '%s' 缺少 priority 元数据，请先保存或修复元数据后再发布",
                    taskLabel(task)));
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

    private Integer coalesce(Integer... values) {
        for (Integer value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private String normalizeText(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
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

    private NodeAttr parseNodeAttr(WorkflowTaskRelation relation) {
        if (relation == null || !StringUtils.hasText(relation.getNodeAttrs())) {
            return new NodeAttr();
        }
        try {
            return objectMapper.readValue(relation.getNodeAttrs(), NodeAttr.class);
        } catch (Exception ex) {
            log.warn("Failed to parse node_attrs for task {}: {}", relation.getTaskId(), ex.getMessage());
            return new NodeAttr();
        }
    }

    private void updateTaskProcessCode(List<DataTask> tasks, long workflowCode) {
        for (DataTask task : tasks) {
            if (!Objects.equals(task.getDolphinProcessCode(), workflowCode)) {
                task.setDolphinProcessCode(workflowCode);
                dataTaskMapper.updateById(task);
            }
        }
    }

    private void updateTaskStatus(List<DataTask> tasks) {
        for (DataTask task : tasks) {
            if (!"published".equals(task.getStatus())) {
                task.setStatus("published");
                dataTaskMapper.updateById(task);
                log.debug("Updated task status to published: taskId={}, taskName={}",
                        task.getId(), task.getTaskName());
            }
        }
    }

    @Data
    public static class DeploymentResult {
        private final Long workflowCode;
        private final Long projectCode;
        private final Integer taskCount;
        private final Boolean existingWorkflow;
        private final Map<Long, DeployedBatchSyncPayload> batchSyncPayloadsByTaskCode;

        public DeploymentResult(Long workflowCode, Long projectCode, Integer taskCount, Boolean existingWorkflow) {
            this(workflowCode, projectCode, taskCount, existingWorkflow, Collections.emptyMap());
        }

        @Builder
        public DeploymentResult(
                Long workflowCode,
                Long projectCode,
                Integer taskCount,
                Boolean existingWorkflow,
                Map<Long, DeployedBatchSyncPayload> batchSyncPayloadsByTaskCode) {
            this.workflowCode = workflowCode;
            this.projectCode = projectCode;
            this.taskCount = taskCount;
            this.existingWorkflow = existingWorkflow;
            this.batchSyncPayloadsByTaskCode =
                    batchSyncPayloadsByTaskCode == null
                            ? Collections.emptyMap()
                            : batchSyncPayloadsByTaskCode;
        }
    }

    /**
     * 实际下发到 Dolphin 的批同步载荷（按 taskCode 索引，供任务 5 写入发布快照基线）。
     */
    @Data
    @Builder
    public static class DeployedBatchSyncPayload {
        private final Long taskCode;
        private final Long environmentCode;
        private final Map<String, Object> taskParams;
        private final String rawScript;
        private final String canonicalSyncConfigJson;
    }

    private static final class PrecheckCache {
        private final Map<String, Boolean> physicalTableExists = new HashMap<>();
        private final Map<Long, String> dorisTimeZones = new HashMap<>();
    }

    public final class PrecheckCacheScope implements AutoCloseable {
        private final PrecheckCache previous;

        private PrecheckCacheScope(PrecheckCache previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (previous == null) {
                scopedPrecheckCache.remove();
            } else {
                scopedPrecheckCache.set(previous);
            }
        }
    }

    private static class PreparedSeatunnelTask {
        private final String rawScript;
        private final String canonicalJson;

        private PreparedSeatunnelTask(String rawScript, String canonicalJson) {
            this.rawScript = rawScript;
            this.canonicalJson = canonicalJson;
        }
    }

    private static class BatchSyncPrepareResult {
        private final Long seatunnelEnvironmentCode;
        private final Map<Long, PreparedSeatunnelTask> renderedByTaskId;
        private final List<RuntimeSyncIssue> issues;

        private BatchSyncPrepareResult(
                Long seatunnelEnvironmentCode,
                Map<Long, PreparedSeatunnelTask> renderedByTaskId,
                List<RuntimeSyncIssue> issues) {
            this.seatunnelEnvironmentCode = seatunnelEnvironmentCode;
            this.renderedByTaskId = renderedByTaskId;
            this.issues = issues;
        }
    }

    @Data
    private static class NodeAttr {
        private String nodeType;
        private String priority;
        private Integer retryTimes;
        private Integer retryInterval;
        private Integer timeoutSeconds;
    }

    @Data
    private static class TaskDeployMetadata {
        private Long datasourceId;
        private String datasourceType;
        private Integer taskGroupId;
    }
}
