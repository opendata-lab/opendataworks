package com.onedata.portal.service;

import com.onedata.portal.service.quality.WorkflowQualityChecks;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.DolphinDatasourceOption;
import com.onedata.portal.dto.PageResult;
import com.onedata.portal.dto.SqlTableAnalyzeResponse;
import com.onedata.portal.dto.dolphin.DolphinSchedule;
import com.onedata.portal.dto.workflow.WorkflowDefinitionRequest;
import com.onedata.portal.dto.workflow.WorkflowExportJsonResponse;
import com.onedata.portal.dto.workflow.WorkflowImportCommitRequest;
import com.onedata.portal.dto.workflow.WorkflowImportCommitResponse;
import com.onedata.portal.dto.workflow.WorkflowImportPreviewRequest;
import com.onedata.portal.dto.workflow.WorkflowImportPreviewResponse;
import com.onedata.portal.dto.workflow.WorkflowImportRuntimeBinding;
import com.onedata.portal.dto.workflow.WorkflowTaskBinding;
import com.onedata.portal.dto.workflow.runtime.DolphinRuntimeWorkflowOption;
import com.onedata.portal.dto.workflow.runtime.RuntimeRelationChange;
import com.onedata.portal.dto.workflow.runtime.RuntimeRelationCompareDetail;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskDefinition;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskEdge;
import com.onedata.portal.dto.workflow.runtime.RuntimeWorkflowDefinition;
import com.onedata.portal.dto.workflow.runtime.RuntimeWorkflowSchedule;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.entity.WorkflowVersion;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.DolphinConfigMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.mapper.WorkflowVersionMapper;
import com.onedata.portal.service.lineage.TaskLineageConsistencyChecker;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;



/**
 * 工作流 JSON 导入/导出生命周期服务
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowDefinitionLifecycleService {

    private final SpaceAccessService spaces;

    private static final String SOURCE_TYPE_JSON = "json";
    private static final String SOURCE_TYPE_DOLPHIN = "dolphin";
    private static final String RELATION_DECISION_DECLARED = "DECLARED";
    private static final String RELATION_DECISION_INFERRED = "INFERRED";
    private static final String RUNTIME_BINDING_ADOPT = "ADOPT";
    private static final String RUNTIME_BINDING_RESET = "RESET";
    private static final DateTimeFormatter[] DATETIME_FORMATS = new DateTimeFormatter[] {
            DateTimeFormatter.ISO_LOCAL_DATE_TIME,
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    };

    private final DolphinRuntimeDefinitionService runtimeDefinitionService;
    private final SqlTableMatcherService sqlTableMatcherService;
    private final DolphinSchedulerService dolphinSchedulerService;
    private final DataTaskService dataTaskService;
    private final WorkflowService workflowService;
    private final WorkflowDefinitionAssembler workflowDefinitionAssembler;
    private final TaskLineageConsistencyChecker lineageConsistencyChecker;
    private final DataWorkflowMapper dataWorkflowMapper;
    private final DolphinConfigMapper dolphinConfigMapper;
    private final RuntimeBindingLock runtimeBindingLock;
    private final DataTaskMapper dataTaskMapper;
    private final WorkflowVersionMapper workflowVersionMapper;
    private final WorkflowVersionService workflowVersionService;
    private final ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SpaceDatasourceMapper spaceDatasourceMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DataTableMapper dataTableMapper;

    public PageResult<DolphinRuntimeWorkflowOption> listDolphinWorkflows(Long spaceId, Long dolphinConfigId,
            Long projectCode,
            Integer pageNum,
            Integer pageSize,
            String keyword) {
        DolphinConfig target = dolphinSchedulerService.spaceTarget(spaceId, dolphinConfigId, projectCode);
        DolphinRuntimeDefinitionService.DolphinRuntimeWorkflowPage page = runtimeDefinitionService
                .listRuntimeWorkflowsAtTarget(target, projectCode, pageNum, pageSize, keyword);
        fillLocalBindings(target.getId(), page.getRecords());
        return PageResult.of(page.getTotal(), page.getRecords());
    }

    /**
     * 按编码精确探测一条运行态工作流，供导入表单预选关联项使用。
     */
    public DolphinRuntimeWorkflowOption findDolphinWorkflow(Long spaceId, Long dolphinConfigId, Long workflowCode) {
        DolphinConfig target = dolphinSchedulerService.spaceTarget(spaceId, dolphinConfigId, null);
        Long projectCode = dolphinSchedulerService.getProjectCodeAtTarget(target);
        if (projectCode == null || projectCode <= 0) {
            return null;
        }
        DolphinRuntimeWorkflowOption option = runtimeDefinitionService
                .findRuntimeWorkflowAtTarget(target, target.getId(), projectCode, workflowCode);
        fillLocalBinding(target.getId(), option);
        return option;
    }

    /**
     * 标注这些运行态是否已被平台工作流关联，让前端可以就地提示冲突。整页一次查询，避免逐条查库。
     */
    private void fillLocalBindings(Long dolphinConfigId, List<DolphinRuntimeWorkflowOption> options) {
        List<DolphinRuntimeWorkflowOption> targets = options == null
                ? Collections.emptyList()
                : options.stream()
                        .filter(item -> item != null && item.getProjectCode() != null && item.getWorkflowCode() != null)
                        .collect(Collectors.toList());
        if (targets.isEmpty()) {
            return;
        }
        Set<Long> workflowCodes = targets.stream()
                .map(DolphinRuntimeWorkflowOption::getWorkflowCode)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, DataWorkflow> boundByWorkflowCode = dataWorkflowMapper.selectList(
                Wrappers.<DataWorkflow>lambdaQuery()
                        .eq(DataWorkflow::getProjectCode, targets.get(0).getProjectCode())
                        .in(DataWorkflow::getWorkflowCode, workflowCodes))
                .stream()
                .filter(item -> bindsSameRuntime(item, dolphinConfigId, item.getProjectCode()))
                .collect(Collectors.toMap(
                        DataWorkflow::getWorkflowCode,
                        item -> item,
                        (first, second) -> first));

        for (DolphinRuntimeWorkflowOption option : targets) {
            DataWorkflow bound = boundByWorkflowCode.get(option.getWorkflowCode());
            if (bound != null && !Objects.equals(bound.getProjectCode(), option.getProjectCode())) {
                bound = null;
            }
            option.setSynced(bound != null);
            if (bound != null) {
                spaces.require(bound.getSpaceId(), false);
                option.setLocalWorkflowId(bound.getId());
                option.setLocalWorkflowName(bound.getWorkflowName());
            }
        }
    }

    private void fillLocalBinding(Long dolphinConfigId, DolphinRuntimeWorkflowOption option) {
        fillLocalBindings(dolphinConfigId,
                option == null ? Collections.emptyList() : Collections.singletonList(option));
    }

    /**
     * 运行态编码只在单个 Dolphin 环境内唯一，跨环境可能重号，所以占用判定必须带上环境。
     * {@code dolphin_config_id} 为空的存量行按"属于默认环境"从宽处理：宁可多报一次冲突，
     * 也不能漏判后在发布时把别人的运行态覆盖掉。
     */
    private boolean bindsSameRuntime(DataWorkflow workflow, Long dolphinConfigId, Long projectCode) {
        if (workflow == null || workflow.getProjectCode() == null || workflow.getWorkflowCode() == null) {
            return false;
        }
        if (!Objects.equals(workflow.getProjectCode(), projectCode)) {
            return false;
        }
        return workflow.getDolphinConfigId() == null
                || Objects.equals(workflow.getDolphinConfigId(), dolphinConfigId);
    }

    private DataWorkflow findWorkflowByRuntime(Long dolphinConfigId, Long projectCode, Long workflowCode) {
        return findWorkflowByRuntime(dolphinConfigId, projectCode, workflowCode, false);
    }

    /**
     * 把初始版本快照对齐到导入完成后的最终状态。
     *
     * <p>{@code createWorkflow} 在拿到工作流 id 的同时就生成了初始版本，而运行态归属
     * （workflowCode / publishStatus / status / 调度标识）是之后才写进去的，快照因此会停留在
     * "未绑定"状态。不修正的话，回滚到这一版会把发布状态和调度恢复错，甚至让下一次发布被误判
     * 为首次部署，从而在目标 Dolphin 里新建一条重复定义。
     */
    private void alignInitialVersionSnapshot(DataWorkflow workflow, DataWorkflow normalized) {
        if (workflow == null || workflow.getCurrentVersionId() == null || normalized == null) {
            return;
        }
        workflowVersionService.replaceSnapshot(workflow.getCurrentVersionId(), normalized.getDefinitionJson());
    }

    /**
     * 持锁后复核目标 Dolphin 环境：预检到提交之间它可能已被删除或停用。
     */
    private void ensureDolphinConfigStillUsable(Long dolphinConfigId) {
        DolphinConfig config = dolphinConfigId == null
                ? null
                : dolphinConfigMapper.selectById(dolphinConfigId);
        if (config == null) {
            throw new IllegalStateException("目标 Dolphin 环境已被删除，请重新选择后再导入");
        }
        if (Boolean.FALSE.equals(config.getIsActive())) {
            throw new IllegalStateException("目标 Dolphin 环境已停用，请重新选择后再导入");
        }
    }

    /**
     * @param lockForUpdate 提交阶段用 {@code SELECT ... FOR UPDATE}：既读到最新已提交数据
     *                      （避免可重复读快照看不到并发写入），又对 (project_code, workflow_code)
     *                      区间加锁，把并发绑定同一运行态的两个导入串行化。
     */
    private DataWorkflow findWorkflowByRuntime(Long dolphinConfigId,
            Long projectCode,
            Long workflowCode,
            boolean lockForUpdate) {
        if (projectCode == null || projectCode <= 0 || workflowCode == null || workflowCode <= 0) {
            return null;
        }
        return dataWorkflowMapper.selectList(
                Wrappers.<DataWorkflow>lambdaQuery()
                        .eq(DataWorkflow::getProjectCode, projectCode)
                        .eq(DataWorkflow::getWorkflowCode, workflowCode)
                        .last(lockForUpdate ? "FOR UPDATE" : ""))
                .stream()
                .filter(item -> bindsSameRuntime(item, dolphinConfigId, projectCode))
                .findFirst()
                .orElse(null);
    }

    public WorkflowImportPreviewResponse preview(WorkflowImportPreviewRequest request) {
        Long spaceId = spaces.target(request.getSpaceId(), true);
        ImportContext context = analyze(buildImportSource(request), spaceId);
        return toPreviewResponse(context);
    }

    @Transactional
    public WorkflowImportCommitResponse commit(WorkflowImportCommitRequest request) {
        String operator = normalizeOperator(request != null ? request.getOperator() : null);
        ImportSource source = buildImportSource(request);

        // 要关联既有运行态时，锁必须在 analyze 之前取：analyze 的第一次读会确立本事务的
        // REPEATABLE READ 快照，取锁取晚了，后面无论怎么复核（目标环境是否还在、运行态是否已被
        // 占用）读到的都可能是取锁前的旧快照。先取锁再 analyze，整段判定就都基于当前数据，
        // 且期间没有第二个导入或 Dolphin 环境改动能插进来 —— 环境身份若在预检后被改过，
        // analyze 会按新配置重新解析项目与运行态，对不上就直接报错，不需要额外的身份指纹。
        boolean bindsExistingRuntime = source.getLinkedWorkflowCode() != null
                && source.getLinkedWorkflowCode() > 0;
        if (bindsExistingRuntime) {
            runtimeBindingLock.acquire();
        }

        Long spaceId = spaces.target(request.getSpaceId(), true);
        ImportContext context = analyze(source, spaceId);
        if (!context.getErrors().isEmpty()) {
            throw new IllegalArgumentException("导入预检失败: " + context.getErrors().get(0));
        }
        if (context.getDefinition() == null) {
            throw new IllegalArgumentException("导入预检失败: 无法解析工作流定义");
        }

        String relationDecision = resolveRelationDecision(context,
                request != null ? request.getRelationDecision() : null, true);
        List<RuntimeTaskEdge> selectedEdges = RELATION_DECISION_DECLARED.equals(relationDecision)
                ? context.getDeclaredEdges()
                : context.getInferredEdges();

        WorkflowImportRuntimeBinding runtimeBinding = context.getRuntimeBinding();
        String normalizedJson = buildNormalizedJson(context.getDefinition(), selectedEdges);
        if (RUNTIME_BINDING_RESET.equals(runtimeBinding.getDecision())) {
            // 不关联既有运行态时，把来源平台的 Dolphin 编码从定义里清干净，并按目标 Dolphin
            // 目录重新解析 datasource / taskGroup 编码，否则发布会拿着别人的编码去更新定义。
            normalizedJson = workflowDefinitionAssembler.refreshRuntimeBindings(normalizedJson,
                    context.getTarget(), runtimeBinding.getProjectCode());
        } else {
            ensureWorkflowConflictAbsent(runtimeBinding);
        }

        TaskCreateResult taskCreateResult = createTasks(context.getDefinition().getTasks(), operator, spaceId);
        WorkflowDefinitionRequest workflowRequest = new WorkflowDefinitionRequest();
        workflowRequest.setSpaceId(spaceId);
        workflowRequest.setWorkflowName(resolveWorkflowName(context.getDefinition(), context.getRequestedWorkflowName()));
        workflowRequest.setDescription(context.getDefinition().getDescription());
        workflowRequest.setGlobalParams(context.getDefinition().getGlobalParams());
        workflowRequest.setTaskGroupName(resolveWorkflowTaskGroupName(context.getDefinition().getTasks()));
        workflowRequest.setTasks(taskCreateResult.getTaskBindings());
        workflowRequest.setOperator(operator);
        workflowRequest.setTriggerSource(resolveTriggerSource(context.getSourceType()));
        workflowRequest.setProjectCode(runtimeBinding.getProjectCode());
        // 必须在建流程之前给出目标环境：createWorkflow 会用工作流自身的 dolphinConfigId
        // 去归一化定义（解析 datasource / taskGroup 编码），不传就会按默认环境的目录解析。
        workflowRequest.setDolphinConfigId(runtimeBinding.getDolphinConfigId());
        workflowRequest.setDefinitionJson(normalizedJson);

        DataWorkflow workflow = workflowService.createWorkflow(workflowRequest);
        applyImportedWorkflowFields(workflow,
                context.getDefinition(),
                normalizedJson,
                operator,
                runtimeBinding);
        dataWorkflowMapper.updateById(workflow);
        DataWorkflow normalized = workflowService.normalizeAndPersistMetadata(workflow.getId(), operator, false);
        alignInitialVersionSnapshot(workflow, normalized);

        WorkflowImportCommitResponse response = new WorkflowImportCommitResponse();
        response.setWorkflowId(workflow.getId());
        response.setVersionId(workflow.getCurrentVersionId());
        response.setVersionNo(resolveVersionNo(workflow.getCurrentVersionId()));
        response.setWorkflowName(workflow.getWorkflowName());
        response.setCreatedTaskCount(taskCreateResult.getCreatedTaskCount());
        response.setAppliedRelationDecision(relationDecision);
        response.setAppliedRuntimeBinding(runtimeBinding.getDecision());
        return response;
    }

    public WorkflowExportJsonResponse exportJson(Long workflowId) {
        if (workflowId == null) {
            throw new IllegalArgumentException("workflowId 不能为空");
        }
        DataWorkflow workflow = dataWorkflowMapper.selectById(workflowId);
        if (workflow == null) {
            throw new IllegalArgumentException("Workflow not found: " + workflowId);
        }
        spaces.require(workflow.getSpaceId(), false);
        String content = WorkflowDefinitionAssembler.redactBatchSyncSnapshotForApi(
                workflowService.buildDefinitionJsonForExport(workflowId));

        WorkflowExportJsonResponse response = new WorkflowExportJsonResponse();
        response.setFileName(buildExportFileName(workflow));
        response.setContent(content);
        // 附带一致性问题但不阻断：buildDefinitionJsonForExport 已经保证有定义就原样导出、
        // 不会在导出阶段重写，这里只负责让用户知道导出的定义可能有问题。
        response.setConsistencyIssues(lineageConsistencyChecker.checkWorkflow(
                dataWorkflowMapper.selectById(workflowId), true));
        return response;
    }

    private WorkflowImportPreviewResponse toPreviewResponse(ImportContext context) {
        WorkflowImportPreviewResponse response = new WorkflowImportPreviewResponse();
        RuntimeWorkflowDefinition definition = context.getDefinition();
        response.setCanImport(context.getErrors().isEmpty());
        response.setWorkflowName(definition != null
                ? resolveWorkflowName(definition, context.getRequestedWorkflowName())
                : null);
        response.setTaskCount(definition != null && definition.getTasks() != null ? definition.getTasks().size() : 0);
        response.setRelationDecisionRequired(context.getRelationDecisionRequired());
        response.setSuggestedRelationDecision(context.getSuggestedRelationDecision());
        response.setRelationCompareDetail(context.getRelationCompareDetail());
        response.setErrors(new ArrayList<>(context.getErrors()));
        response.setWarnings(new ArrayList<>(context.getWarnings()));
        response.setNormalizedJson(context.getNormalizedJson());
        response.setRuntimeBinding(context.getRuntimeBinding());
        return response;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private WorkflowQualityChecks qualityChecks;

    private ImportContext analyze(ImportSource source, Long spaceId) {
        ImportContext context = new ImportContext();
        context.setSourceType(source.getSourceType());
        context.setRequestedWorkflowName(source.getWorkflowName());
        DolphinConfig target = dolphinSchedulerService.spaceTarget(spaceId, source.getDolphinConfigId(), source.getProjectCode());
        context.setTarget(target);
        context.setDolphinConfigId(target.getId());
        context.setLinkedWorkflowCode(source.getLinkedWorkflowCode());

        RuntimeWorkflowDefinition definition = resolveRuntimeDefinition(source, context);
        if (definition == null) {
            return context;
        }
        if (qualityChecks != null) qualityChecks.stripNodes(definition);
        context.setDefinition(definition);

        validateWorkflowHeader(context);
        validateWorkflowNameConflict(context, spaceId);
        resolveRuntimeBinding(context);
        if (!context.getErrors().isEmpty()) {
            return context;
        }
        normalizeAndValidateTasks(context);
        buildRelationCompare(context);

        context.setNormalizedJson(buildNormalizedJson(definition, context.getInferredEdges()));
        return context;
    }

    /**
     * 解析本次导入的 Dolphin 运行态归属。
     *
     * <p>归属由用户在导入表单上显式选择的 {@code linkedWorkflowCode} 决定，而不是文件里携带的来源编码：
     * 选了就关联目标 Dolphin 的既有运行态，没选就按全新工作流导入。这里对选择做一次复核，
     * 复核不通过直接报错，不静默改判。
     */
    private void resolveRuntimeBinding(ImportContext context) {
        if (!context.getErrors().isEmpty()) {
            return;
        }
        Long dolphinConfigId = context.getDolphinConfigId();
        if (dolphinConfigId == null || dolphinConfigId <= 0) {
            context.getErrors().add("请选择目标 Dolphin 环境");
            return;
        }

        Long projectCode;
        try {
            projectCode = dolphinSchedulerService.getProjectCodeAtTarget(context.getTarget());
        } catch (Exception ex) {
            // 环境被删除或停用时会在这里抛出，转成预检错误而不是 500
            context.getErrors().add("目标 Dolphin 环境不可用: " + ex.getMessage());
            return;
        }
        if (projectCode == null || projectCode <= 0) {
            context.getErrors().add("无法解析目标 Dolphin 项目，请检查该环境的连接配置");
            return;
        }

        WorkflowImportRuntimeBinding binding = new WorkflowImportRuntimeBinding();
        binding.setDolphinConfigId(dolphinConfigId);
        binding.setProjectCode(projectCode);

        Long linkedWorkflowCode = context.getLinkedWorkflowCode();
        if (linkedWorkflowCode == null || linkedWorkflowCode <= 0) {
            binding.setDecision(RUNTIME_BINDING_RESET);
            binding.setMessage("将作为全新工作流导入，发布时在目标 Dolphin 创建新的工作流定义");
            context.setRuntimeBinding(binding);
            return;
        }

        DolphinRuntimeWorkflowOption runtime = runtimeDefinitionService
                .findRuntimeWorkflowAtTarget(context.getTarget(), dolphinConfigId, projectCode, linkedWorkflowCode);
        if (runtime == null) {
            context.getErrors().add("所选运行态工作流在目标 Dolphin 中不存在，请重新选择或改为不关联导入");
            return;
        }

        DataWorkflow occupied = findWorkflowByRuntime(dolphinConfigId, projectCode, linkedWorkflowCode);
        if (occupied != null) {
            spaces.require(occupied.getSpaceId(), false);
            binding.setConflictWorkflowId(occupied.getId());
            binding.setConflictWorkflowName(occupied.getWorkflowName());
            context.getErrors().add(String.format(
                    "该 Dolphin 运行态已被平台工作流「%s」(id=%s) 关联，请直接编辑该工作流，或改为不关联导入",
                    occupied.getWorkflowName(), occupied.getId()));
            context.setRuntimeBinding(binding);
            return;
        }

        binding.setDecision(RUNTIME_BINDING_ADOPT);
        binding.setWorkflowCode(linkedWorkflowCode);
        binding.setRuntimeWorkflowName(runtime.getWorkflowName());
        binding.setReleaseState(runtime.getReleaseState());
        applyTargetSchedule(binding, context.getTarget(), linkedWorkflowCode);
        binding.setMessage(String.format("将关联目标 Dolphin 已有工作流「%s」(code=%s)，发布时更新该定义",
                runtime.getWorkflowName(), linkedWorkflowCode));
        context.setRuntimeBinding(binding);
    }

    /**
     * 调度 id 必须来自被关联的目标运行态。导入文件里的是来源环境的 id，
     * 沿用会让后续上下线、更新调度打到目标环境里另一条无关的 schedule 上。
     * 解析不到就留空，宁可不绑也不能绑错。
     */
    private void applyTargetSchedule(WorkflowImportRuntimeBinding binding,
            DolphinConfig target,
            Long workflowCode) {
        try {
            DolphinSchedule schedule = dolphinSchedulerService.getWorkflowScheduleAtTarget(target, workflowCode);
            if (schedule != null) {
                binding.setScheduleId(schedule.getId());
                binding.setScheduleReleaseState(schedule.getReleaseState());
            }
        } catch (Exception ex) {
            log.warn("解析目标 Dolphin 调度失败，将不绑定调度 id: workflowCode={}, {}", workflowCode, ex.getMessage());
        }
    }

    private RuntimeWorkflowDefinition resolveRuntimeDefinition(ImportSource source, ImportContext context) {
        if (SOURCE_TYPE_DOLPHIN.equals(source.getSourceType())) {
            if (source.getWorkflowCode() == null || source.getWorkflowCode() <= 0) {
                context.getErrors().add("workflowCode 不能为空");
                return null;
            }
            try {
                RuntimeWorkflowDefinition definition = runtimeDefinitionService
                        .loadRuntimeDefinitionFromExportAtTarget(context.getTarget(),
                                source.getProjectCode(),
                                source.getWorkflowCode());
                if (StringUtils.hasText(source.getWorkflowName())) {
                    definition.setWorkflowName(source.getWorkflowName().trim());
                }
                return definition;
            } catch (Exception ex) {
                context.getErrors().add("读取 Dolphin 导出定义失败: " + ex.getMessage());
                return null;
            }
        }

        if (!StringUtils.hasText(source.getDefinitionJson())) {
            context.getErrors().add("definitionJson 不能为空");
            return null;
        }
        try {
            RuntimeWorkflowDefinition definition = runtimeDefinitionService
                    .parseRuntimeDefinitionFromJsonAtTarget(context.getTarget(), source.getDefinitionJson());
            if (StringUtils.hasText(source.getWorkflowName())) {
                definition.setWorkflowName(source.getWorkflowName().trim());
            }
            return definition;
        } catch (Exception ex) {
            context.getErrors().add(ex.getMessage());
            return null;
        }
    }

    private void validateWorkflowHeader(ImportContext context) {
        RuntimeWorkflowDefinition definition = context.getDefinition();
        if (definition == null) {
            context.getErrors().add("导入定义解析失败");
            return;
        }
        if (!StringUtils.hasText(resolveWorkflowName(definition))) {
            context.getErrors().add("工作流名称不能为空");
        }
        if (CollectionUtils.isEmpty(definition.getTasks())) {
            context.getErrors().add("工作流任务列表为空");
        }
    }

    private void validateWorkflowNameConflict(ImportContext context, Long spaceId) {
        if (context == null) {
            return;
        }
        RuntimeWorkflowDefinition definition = context.getDefinition();
        String workflowName = resolveWorkflowName(definition, context.getRequestedWorkflowName());
        if (!StringUtils.hasText(workflowName)) {
            return;
        }
        DataWorkflow existing = dataWorkflowMapper.selectOne(
                Wrappers.<DataWorkflow>lambdaQuery()
                        .eq(DataWorkflow::getSpaceId, spaceId)
                        .eq(DataWorkflow::getWorkflowName, workflowName.trim())
                        .last("LIMIT 1"));
        if (existing != null) {
            context.getErrors().add("工作流名称已存在，请修改后重试: " + workflowName.trim());
        }
    }

    private void normalizeAndValidateTasks(ImportContext context) {
        RuntimeWorkflowDefinition definition = context.getDefinition();
        if (definition == null || CollectionUtils.isEmpty(definition.getTasks())) {
            return;
        }

        List<RuntimeTaskDefinition> orderedTasks = definition.getTasks().stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(RuntimeTaskDefinition::getTaskCode, Comparator.nullsLast(Long::compareTo)))
                .collect(Collectors.toList());
        definition.setTasks(orderedTasks);

        Map<Long, DolphinDatasourceOption> datasourceById = resolveDatasourceById(context.getTarget(), orderedTasks);
        Set<Long> seenTaskCodes = new LinkedHashSet<>();
        for (RuntimeTaskDefinition task : orderedTasks) {
            if (task == null) {
                continue;
            }
            Long taskCode = task.getTaskCode();
            if (taskCode == null || taskCode <= 0) {
                context.getErrors().add("任务缺少合法 taskCode");
                continue;
            }
            if (!seenTaskCodes.add(taskCode)) {
                context.getErrors().add("任务 taskCode 重复: " + taskCode);
            }

            if (!"SQL".equalsIgnoreCase(task.getNodeType())) {
                if (BatchSyncConfigService.NODE_TYPE_SEATUNNEL.equalsIgnoreCase(task.getNodeType())) {
                    String taskLabel = StringUtils.hasText(task.getTaskName())
                            ? String.format("%s(taskCode=%s)", task.getTaskName().trim(), taskCode)
                            : "taskCode=" + taskCode;
                    context.getErrors().add(String.format(
                            "不支持导入 SeaTunnel 节点[%s] (nodeType=SEATUNNEL)：工作流导入仅支持 SQL 节点，不反解析 HOCON，请在平台内创建 SeaTunnel 节点",
                            taskLabel));
                } else {
                    context.getErrors().add(String.format("仅支持 SQL 节点导入: taskCode=%s, nodeType=%s",
                            taskCode, task.getNodeType()));
                }
                continue;
            }
            if (!StringUtils.hasText(task.getSql())) {
                context.getErrors().add(String.format("SQL 任务缺少 SQL 文本: taskCode=%s", taskCode));
                continue;
            }

            SqlTableAnalyzeResponse analyze = sqlTableMatcherService.analyze(task.getSql(), "SQL");
            if (analyze == null) {
                context.getErrors().add(String.format("SQL 解析失败: taskCode=%s", taskCode));
                continue;
            }
            if (!CollectionUtils.isEmpty(analyze.getAmbiguous())) {
                context.getErrors().add(String.format("SQL 表匹配存在歧义: taskCode=%s, tables=%s",
                        taskCode, String.join(", ", analyze.getAmbiguous())));
            }
            if (!CollectionUtils.isEmpty(analyze.getUnmatched())) {
                context.getErrors().add(String.format("SQL 表未匹配平台元数据: taskCode=%s, tables=%s",
                        taskCode, String.join(", ", analyze.getUnmatched())));
            }

            List<Long> inputTableIds = collectMatchedTableIds(analyze.getInputRefs());
            List<Long> outputTableIds = collectMatchedTableIds(analyze.getOutputRefs());
            task.setInputTableIds(inputTableIds);
            task.setOutputTableIds(outputTableIds);
            if (outputTableIds.isEmpty()) {
                context.getErrors().add(String.format("任务必须至少有一个输出表: taskCode=%s", taskCode));
            }

            if (!StringUtils.hasText(task.getDatasourceName()) && task.getDatasourceId() != null) {
                DolphinDatasourceOption option = datasourceById.get(task.getDatasourceId());
                if (option != null) {
                    task.setDatasourceName(option.getName());
                    if (!StringUtils.hasText(task.getDatasourceType())) {
                        task.setDatasourceType(option.getType());
                    }
                }
            }
            if (!StringUtils.hasText(task.getDatasourceName())) {
                context.getErrors().add(String.format("SQL 任务缺少数据源名称: taskCode=%s", taskCode));
            }

            if (!StringUtils.hasText(task.getTaskName())) {
                task.setTaskName("task_" + taskCode);
            }
        }
    }

    private Map<Long, DolphinDatasourceOption> resolveDatasourceById(DolphinConfig target, List<RuntimeTaskDefinition> tasks) {
        boolean needsResolve = tasks.stream()
                .filter(Objects::nonNull)
                .anyMatch(task -> !StringUtils.hasText(task.getDatasourceName()) && task.getDatasourceId() != null);
        if (!needsResolve) {
            return Collections.emptyMap();
        }

        try {
            List<DolphinDatasourceOption> options = dolphinSchedulerService.listDatasourcesAtTarget(target, null, null);
            if (CollectionUtils.isEmpty(options)) {
                return Collections.emptyMap();
            }
            return options.stream()
                    .filter(option -> option != null && option.getId() != null)
                    .collect(Collectors.toMap(DolphinDatasourceOption::getId, option -> option, (left, right) -> left));
        } catch (Exception ex) {
            log.warn("Resolve datasource options failed: {}", ex.getMessage());
            return Collections.emptyMap();
        }
    }

    private List<Long> collectMatchedTableIds(List<SqlTableAnalyzeResponse.TableRefMatch> refs) {
        if (CollectionUtils.isEmpty(refs)) {
            return Collections.emptyList();
        }
        LinkedHashSet<Long> tableIds = new LinkedHashSet<>();
        for (SqlTableAnalyzeResponse.TableRefMatch ref : refs) {
            if (ref == null || !"matched".equalsIgnoreCase(ref.getMatchStatus())) {
                continue;
            }
            SqlTableAnalyzeResponse.TableCandidate chosen = ref.getChosenTable();
            if (chosen != null && chosen.getTableId() != null) {
                tableIds.add(chosen.getTableId());
            }
        }
        return new ArrayList<>(tableIds);
    }

    private void buildRelationCompare(ImportContext context) {
        RuntimeWorkflowDefinition definition = context.getDefinition();
        if (definition == null) {
            return;
        }

        List<RuntimeTaskEdge> declaredEdges = normalizeEdges(definition.getExplicitEdges());
        List<RuntimeTaskEdge> inferredEdges = inferEdgesFromLineage(definition.getTasks());
        context.setDeclaredEdges(declaredEdges);
        context.setInferredEdges(inferredEdges);

        Set<String> declaredSet = toEdgeSet(declaredEdges);
        Set<String> inferredSet = toEdgeSet(inferredEdges);
        Map<Long, String> taskNameByCode = definition.getTasks().stream()
                .filter(Objects::nonNull)
                .filter(task -> task.getTaskCode() != null)
                .collect(Collectors.toMap(RuntimeTaskDefinition::getTaskCode,
                        RuntimeTaskDefinition::getTaskName,
                        (left, right) -> left,
                        LinkedHashMap::new));

        RuntimeRelationCompareDetail detail = new RuntimeRelationCompareDetail();
        detail.setDeclaredRelations(toRelationChanges(declaredSet, taskNameByCode));
        detail.setInferredRelations(toRelationChanges(inferredSet, taskNameByCode));
        detail.setOnlyInDeclared(toRelationChanges(diffSet(declaredSet, inferredSet), taskNameByCode));
        detail.setOnlyInInferred(toRelationChanges(diffSet(inferredSet, declaredSet), taskNameByCode));
        context.setRelationCompareDetail(detail);

        boolean mismatch = !Objects.equals(declaredSet, inferredSet);
        context.setRelationDecisionRequired(mismatch);
        if (mismatch) {
            context.getWarnings().add(String.format("声明关系与 SQL 推断关系不一致（declared=%d, inferred=%d）",
                    declaredSet.size(), inferredSet.size()));
        }
        context.setSuggestedRelationDecision(RELATION_DECISION_INFERRED);
    }

    private List<RuntimeTaskEdge> normalizeEdges(List<RuntimeTaskEdge> edges) {
        if (CollectionUtils.isEmpty(edges)) {
            return Collections.emptyList();
        }
        Map<String, RuntimeTaskEdge> dedup = new LinkedHashMap<>();
        for (RuntimeTaskEdge edge : edges) {
            if (edge == null || edge.getDownstreamTaskCode() == null) {
                continue;
            }
            Long pre = edge.getUpstreamTaskCode() == null ? 0L : edge.getUpstreamTaskCode();
            Long post = edge.getDownstreamTaskCode();
            if (pre < 0 || post <= 0) {
                continue;
            }
            String key = pre + "->" + post;
            dedup.putIfAbsent(key, new RuntimeTaskEdge(pre, post));
        }
        return dedup.values().stream()
                .sorted(Comparator.comparing(RuntimeTaskEdge::getUpstreamTaskCode)
                        .thenComparing(RuntimeTaskEdge::getDownstreamTaskCode))
                .collect(Collectors.toList());
    }

    private List<RuntimeTaskEdge> inferEdgesFromLineage(List<RuntimeTaskDefinition> tasks) {
        if (CollectionUtils.isEmpty(tasks)) {
            return Collections.emptyList();
        }
        List<RuntimeTaskDefinition> sortedTasks = tasks.stream()
                .filter(Objects::nonNull)
                .filter(task -> task.getTaskCode() != null && task.getTaskCode() > 0)
                .sorted(Comparator.comparing(RuntimeTaskDefinition::getTaskCode))
                .collect(Collectors.toList());
        if (sortedTasks.isEmpty()) {
            return Collections.emptyList();
        }

        Map<Long, Set<Long>> outputTableIdsByTaskCode = new LinkedHashMap<>();
        Map<Long, Set<Long>> inputTableIdsByTaskCode = new LinkedHashMap<>();
        for (RuntimeTaskDefinition task : sortedTasks) {
            outputTableIdsByTaskCode.put(task.getTaskCode(), new LinkedHashSet<>(task.getOutputTableIds()));
            inputTableIdsByTaskCode.put(task.getTaskCode(), new LinkedHashSet<>(task.getInputTableIds()));
        }

        Map<String, RuntimeTaskEdge> dedup = new LinkedHashMap<>();
        Set<Long> hasUpstream = new LinkedHashSet<>();
        for (RuntimeTaskDefinition downstream : sortedTasks) {
            Set<Long> inputs = inputTableIdsByTaskCode.getOrDefault(downstream.getTaskCode(), Collections.emptySet());
            if (CollectionUtils.isEmpty(inputs)) {
                continue;
            }
            for (RuntimeTaskDefinition upstream : sortedTasks) {
                if (Objects.equals(upstream.getTaskCode(), downstream.getTaskCode())) {
                    continue;
                }
                Set<Long> outputs = outputTableIdsByTaskCode.getOrDefault(upstream.getTaskCode(), Collections.emptySet());
                if (CollectionUtils.isEmpty(outputs)) {
                    continue;
                }
                Set<Long> intersection = new LinkedHashSet<>(outputs);
                intersection.retainAll(inputs);
                if (intersection.isEmpty()) {
                    continue;
                }
                String key = upstream.getTaskCode() + "->" + downstream.getTaskCode();
                dedup.putIfAbsent(key, new RuntimeTaskEdge(upstream.getTaskCode(), downstream.getTaskCode()));
                hasUpstream.add(downstream.getTaskCode());
            }
        }

        for (RuntimeTaskDefinition task : sortedTasks) {
            if (!hasUpstream.contains(task.getTaskCode())) {
                String key = "0->" + task.getTaskCode();
                dedup.putIfAbsent(key, new RuntimeTaskEdge(0L, task.getTaskCode()));
            }
        }

        return dedup.values().stream()
                .sorted(Comparator.comparing(RuntimeTaskEdge::getUpstreamTaskCode)
                        .thenComparing(RuntimeTaskEdge::getDownstreamTaskCode))
                .collect(Collectors.toList());
    }

    private Set<String> toEdgeSet(List<RuntimeTaskEdge> edges) {
        if (CollectionUtils.isEmpty(edges)) {
            return Collections.emptySet();
        }
        Set<String> result = new LinkedHashSet<>();
        for (RuntimeTaskEdge edge : edges) {
            if (edge == null) {
                continue;
            }
            Long pre = edge.getUpstreamTaskCode() == null ? 0L : edge.getUpstreamTaskCode();
            Long post = edge.getDownstreamTaskCode();
            if (post == null || post <= 0 || pre < 0) {
                continue;
            }
            result.add(pre + "->" + post);
        }
        return result;
    }

    private Set<String> diffSet(Set<String> left, Set<String> right) {
        if (CollectionUtils.isEmpty(left)) {
            return Collections.emptySet();
        }
        Set<String> result = new LinkedHashSet<>(left);
        if (!CollectionUtils.isEmpty(right)) {
            result.removeAll(right);
        }
        return result;
    }

    private List<RuntimeRelationChange> toRelationChanges(Set<String> edges, Map<Long, String> taskNameByCode) {
        if (CollectionUtils.isEmpty(edges)) {
            return Collections.emptyList();
        }
        List<RuntimeRelationChange> result = new ArrayList<>();
        for (String edge : edges) {
            RuntimeRelationChange change = toRelationChange(edge, taskNameByCode);
            if (change != null) {
                result.add(change);
            }
        }
        result.sort(Comparator.comparing(RuntimeRelationChange::getPreTaskCode, Comparator.nullsLast(Long::compareTo))
                .thenComparing(RuntimeRelationChange::getPostTaskCode, Comparator.nullsLast(Long::compareTo)));
        return result;
    }

    private RuntimeRelationChange toRelationChange(String edge, Map<Long, String> taskNameByCode) {
        if (!StringUtils.hasText(edge)) {
            return null;
        }
        String[] parts = edge.split("->", 2);
        if (parts.length != 2) {
            return null;
        }
        Long pre = parseLong(parts[0]);
        Long post = parseLong(parts[1]);
        if (pre == null || post == null || post <= 0) {
            return null;
        }
        RuntimeRelationChange change = new RuntimeRelationChange();
        change.setPreTaskCode(pre);
        change.setPostTaskCode(post);
        change.setEntryEdge(pre == 0L);
        change.setPreTaskName(pre == 0L ? "入口" : taskNameByCode.get(pre));
        change.setPostTaskName(taskNameByCode.get(post));
        return change;
    }

    private Long parseLong(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            // 非数字文本，返回 null
            log.trace("解析 Long 失败，返回 null: {}", value, e);
            return null;
        }
    }

    private String buildNormalizedJson(RuntimeWorkflowDefinition definition, List<RuntimeTaskEdge> selectedEdges) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schemaVersion", 1);
        root.put("processDefinition", buildProcessDefinitionNode(definition));
        root.put("taskDefinitionList", buildTaskDefinitionNodes(definition.getTasks()));
        root.put("processTaskRelationList", buildRelationNodes(selectedEdges));
        root.put("schedule", buildScheduleNode(definition.getSchedule()));
        return toJson(root);
    }

    private Map<String, Object> buildProcessDefinitionNode(RuntimeWorkflowDefinition definition) {
        Map<String, Object> node = new LinkedHashMap<>();
        if (definition == null) {
            return node;
        }
        node.put("code", definition.getWorkflowCode());
        node.put("workflowCode", definition.getWorkflowCode());
        node.put("projectCode", definition.getProjectCode());
        node.put("name", resolveWorkflowName(definition));
        node.put("description", definition.getDescription());
        node.put("globalParams", definition.getGlobalParams());
        node.put("releaseState", definition.getReleaseState());
        node.put("taskGroupName", resolveWorkflowTaskGroupName(definition.getTasks()));
        return node;
    }

    private List<Map<String, Object>> buildTaskDefinitionNodes(List<RuntimeTaskDefinition> tasks) {
        if (CollectionUtils.isEmpty(tasks)) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (RuntimeTaskDefinition task : tasks) {
            if (task == null) {
                continue;
            }
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("code", task.getTaskCode());
            node.put("taskCode", task.getTaskCode());
            node.put("version", task.getTaskVersion() != null ? task.getTaskVersion() : 1);
            node.put("name", task.getTaskName());
            node.put("taskName", task.getTaskName());
            node.put("description", task.getDescription());
            node.put("taskType", task.getNodeType());
            node.put("nodeType", task.getNodeType());
            node.put("timeout", task.getTimeoutSeconds());
            node.put("failRetryTimes", task.getRetryTimes());
            node.put("failRetryInterval", task.getRetryInterval());
            node.put("taskPriority", task.getTaskPriority());
            node.put("taskGroupId", task.getTaskGroupId());
            node.put("taskGroupName", task.getTaskGroupName());
            node.put("flag", normalizeDolphinFlag(task.getFlag()));

            Map<String, Object> taskParams = new LinkedHashMap<>();
            taskParams.put("sql", task.getSql());
            taskParams.put("rawScript", task.getSql());
            taskParams.put("datasource", task.getDatasourceId());
            taskParams.put("datasourceId", task.getDatasourceId());
            taskParams.put("datasourceName", task.getDatasourceName());
            taskParams.put("type", task.getDatasourceType());
            taskParams.put("datasourceType", task.getDatasourceType());
            node.put("taskParams", taskParams);
            node.put("inputTableIds", task.getInputTableIds());
            node.put("outputTableIds", task.getOutputTableIds());
            nodes.add(node);
        }
        return nodes;
    }

    private List<Map<String, Object>> buildRelationNodes(List<RuntimeTaskEdge> edges) {
        if (CollectionUtils.isEmpty(edges)) {
            return Collections.emptyList();
        }
        Set<String> edgeSet = new LinkedHashSet<>();
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (RuntimeTaskEdge edge : edges) {
            if (edge == null || edge.getDownstreamTaskCode() == null || edge.getDownstreamTaskCode() <= 0) {
                continue;
            }
            Long pre = edge.getUpstreamTaskCode() == null ? 0L : edge.getUpstreamTaskCode();
            Long post = edge.getDownstreamTaskCode();
            if (pre < 0) {
                continue;
            }
            String key = pre + "->" + post;
            if (!edgeSet.add(key)) {
                continue;
            }
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("preTaskCode", pre);
            node.put("postTaskCode", post);
            nodes.add(node);
        }
        nodes.sort(Comparator
                .comparing((Map<String, Object> item) -> parseLong(String.valueOf(item.get("preTaskCode"))),
                        Comparator.nullsLast(Long::compareTo))
                .thenComparing(item -> parseLong(String.valueOf(item.get("postTaskCode"))),
                        Comparator.nullsLast(Long::compareTo)));
        return nodes;
    }

    private Map<String, Object> buildScheduleNode(RuntimeWorkflowSchedule schedule) {
        if (schedule == null) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", schedule.getScheduleId());
        node.put("releaseState", schedule.getReleaseState());
        node.put("crontab", schedule.getCrontab());
        node.put("timezoneId", schedule.getTimezoneId());
        node.put("startTime", schedule.getStartTime());
        node.put("endTime", schedule.getEndTime());
        node.put("failureStrategy", schedule.getFailureStrategy());
        node.put("warningType", schedule.getWarningType());
        node.put("warningGroupId", schedule.getWarningGroupId());
        node.put("processInstancePriority", schedule.getProcessInstancePriority());
        node.put("workerGroup", schedule.getWorkerGroup());
        node.put("tenantCode", schedule.getTenantCode());
        node.put("environmentCode", schedule.getEnvironmentCode());
        return node;
    }

    /**
     * 事务内兜底：预检到提交之间可能有并发导入抢先占用同一个运行态。
     *
     * <p>锁已在 {@code commit} 进入 {@code analyze} 之前取得（理由见 {@link RuntimeBindingLock}
     * 与 {@code commit} 内的说明），这里只做锁内复核：目标 Dolphin 环境仍然存在且启用，
     * 且该运行态尚未被别的平台工作流占用。
     */
    private void ensureWorkflowConflictAbsent(WorkflowImportRuntimeBinding binding) {
        ensureDolphinConfigStillUsable(binding.getDolphinConfigId());
        DataWorkflow existing = findWorkflowByRuntime(binding.getDolphinConfigId(),
                binding.getProjectCode(), binding.getWorkflowCode(), true);
        if (existing != null) {
            spaces.require(existing.getSpaceId(), false);
            throw new IllegalStateException(String.format(
                    "该 Dolphin 运行态已被平台工作流「%s」(id=%s) 关联，请直接编辑该工作流，或改为不关联导入",
                    existing.getWorkflowName(), existing.getId()));
        }
    }

    private TaskCreateResult createTasks(List<RuntimeTaskDefinition> tasks, String operator, Long spaceId) {
        TaskCreateResult result = new TaskCreateResult();
        if (CollectionUtils.isEmpty(tasks)) {
            return result;
        }
        Set<String> reservedTaskNames = dataTaskMapper.selectList(
                Wrappers.<DataTask>lambdaQuery().eq(DataTask::getSpaceId, spaceId).select(DataTask::getTaskName)).stream()
                .map(DataTask::getTaskName)
                .filter(StringUtils::hasText)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        Set<String> reservedTaskCodes = dataTaskMapper.selectList(
                Wrappers.<DataTask>lambdaQuery().select(DataTask::getTaskCode)).stream()
                .map(DataTask::getTaskCode)
                .filter(StringUtils::hasText)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        List<RuntimeTaskDefinition> orderedTasks = tasks.stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(RuntimeTaskDefinition::getTaskCode, Comparator.nullsLast(Long::compareTo)))
                .collect(Collectors.toList());

        for (RuntimeTaskDefinition runtimeTask : orderedTasks) {
            String resolvedTaskName = resolveUniqueTaskName(runtimeTask.getTaskName(), runtimeTask.getTaskCode(),
                    reservedTaskNames);
            runtimeTask.setTaskName(resolvedTaskName);

            DataTask task = new DataTask();
            task.setSpaceId(spaceId);
            task.setTaskName(resolvedTaskName);
            task.setTaskCode(resolveUniqueTaskCode(resolvedTaskName, runtimeTask.getTaskCode(), reservedTaskCodes));
            task.setTaskType("batch");
            task.setEngine("dolphin");
            task.setDolphinNodeType(StringUtils.hasText(runtimeTask.getNodeType())
                    ? runtimeTask.getNodeType().trim()
                    : null);
            if ("SQL".equalsIgnoreCase(task.getDolphinNodeType())) {
                task.setSpaceDatasourceId(resolveImportedSpaceDatasourceId(spaceId, runtimeTask));
            }
            task.setDatasourceName(runtimeTask.getDatasourceName());
            task.setDatasourceType(runtimeTask.getDatasourceType());
            task.setTaskGroupName(runtimeTask.getTaskGroupName());
            task.setTaskSql(runtimeTask.getSql());
            task.setTaskDesc(runtimeTask.getDescription());
            task.setPriority(priorityToNumber(runtimeTask.getTaskPriority()));
            task.setTimeoutSeconds(runtimeTask.getTimeoutSeconds());
            task.setRetryTimes(runtimeTask.getRetryTimes());
            task.setRetryInterval(runtimeTask.getRetryInterval());
            task.setDolphinFlag(normalizeDolphinFlag(runtimeTask.getFlag()));
            task.setOwner(operator);
            task.setDolphinTaskCode(runtimeTask.getTaskCode());
            task.setDolphinTaskVersion(runtimeTask.getTaskVersion());

            DataTask persisted = dataTaskService.create(task, runtimeTask.getInputTableIds(), runtimeTask.getOutputTableIds());
            WorkflowTaskBinding binding = new WorkflowTaskBinding();
            binding.setTaskId(persisted.getId());
            result.getTaskBindings().add(binding);
            result.setCreatedTaskCount(result.getCreatedTaskCount() + 1);
        }
        return result;
    }

    private Long resolveImportedSpaceDatasourceId(Long spaceId, RuntimeTaskDefinition runtimeTask) {
        if (spaceId == null || runtimeTask == null || spaceDatasourceMapper == null) {
            return null;
        }
        List<SpaceDatasource> spaceSources = spaceDatasourceMapper.selectList(
                Wrappers.<SpaceDatasource>lambdaQuery().eq(SpaceDatasource::getSpaceId, spaceId));
        if (CollectionUtils.isEmpty(spaceSources)) {
            return null;
        }
        if (runtimeTask.getDatasourceId() != null && runtimeTask.getDatasourceId() > 0) {
            List<SpaceDatasource> byDolphinId = spaceSources.stream()
                    .filter(sd -> Objects.equals(sd.getDolphinDatasourceId(), runtimeTask.getDatasourceId()))
                    .toList();
            if (byDolphinId.size() == 1) {
                return byDolphinId.get(0).getId();
            }
        }
        String dsName = StringUtils.hasText(runtimeTask.getDatasourceName())
                ? runtimeTask.getDatasourceName().trim()
                : null;
        if (dsName != null) {
            for (SpaceDatasource sd : spaceSources) {
                if (dsName.equals(DolphinDatasourceSyncService.dolphinDatasourceName(spaceId, sd.getId()))
                        || dsName.equals(sd.getName())) {
                    return sd.getId();
                }
            }
        }
        if (dataTableMapper != null) {
            Set<Long> tableIds = new LinkedHashSet<>();
            if (runtimeTask.getInputTableIds() != null) {
                tableIds.addAll(runtimeTask.getInputTableIds());
            }
            if (runtimeTask.getOutputTableIds() != null) {
                tableIds.addAll(runtimeTask.getOutputTableIds());
            }
            tableIds.remove(null);
            if (!tableIds.isEmpty()) {
                Set<Long> clusterIds = dataTableMapper.selectBatchIds(tableIds).stream()
                        .filter(Objects::nonNull)
                        .map(DataTable::getClusterId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toSet());
                List<SpaceDatasource> byCluster = spaceSources.stream()
                        .filter(sd -> clusterIds.contains(sd.getClusterId()))
                        .toList();
                if (byCluster.size() == 1) {
                    return byCluster.get(0).getId();
                }
            }
        }
        return null;
    }

    private String resolveUniqueTaskName(String originalName, Long taskCode, Set<String> reservedNames) {
        String base = StringUtils.hasText(originalName) ? originalName.trim() : "task_" + (taskCode == null ? "x" : taskCode);
        if (!reservedNames.contains(base)) {
            reservedNames.add(base);
            return base;
        }
        String suffix = taskCode == null ? "x" : String.valueOf(taskCode);
        String candidate = base + "_import_" + suffix;
        int seq = 2;
        while (reservedNames.contains(candidate)) {
            candidate = base + "_import_" + suffix + "_" + seq;
            seq++;
        }
        reservedNames.add(candidate);
        return candidate;
    }

    private String resolveUniqueTaskCode(String taskName, Long taskCode, Set<String> reservedCodes) {
        String normalizedName = taskName == null
                ? "task"
                : taskName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_").replaceAll("_+", "_");
        if (!StringUtils.hasText(normalizedName)) {
            normalizedName = "task";
        }
        String suffix = taskCode == null ? String.valueOf(System.currentTimeMillis()) : String.valueOf(taskCode);
        String base = "wf_imp_" + normalizedName;
        if (base.length() > 48) {
            base = base.substring(0, 48);
        }
        String candidate = base + "_" + suffix;
        int seq = 2;
        while (reservedCodes.contains(candidate) || existsTaskCodeIncludingDeleted(candidate)) {
            candidate = base + "_" + suffix + "_" + seq;
            seq++;
        }
        reservedCodes.add(candidate);
        return candidate;
    }

    private boolean existsTaskCodeIncludingDeleted(String taskCode) {
        Long count = dataTaskMapper.countByTaskCodeIncludingDeleted(taskCode);
        return count != null && count > 0;
    }

    private Integer priorityToNumber(String taskPriority) {
        if (!StringUtils.hasText(taskPriority)) {
            return null;
        }
        String normalized = taskPriority.trim().toUpperCase(Locale.ROOT);
        switch (normalized) {
            case "HIGHEST":
                return 10;
            case "HIGH":
                return 8;
            case "LOW":
                return 3;
            case "LOWEST":
                return 1;
            case "MEDIUM":
            default:
                return 5;
        }
    }

    private String normalizeDolphinFlag(String value) {
        if (!StringUtils.hasText(value)) {
            return "YES";
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return "NO".equals(normalized) ? "NO" : "YES";
    }

    private String resolveRelationDecision(ImportContext context, String requestedDecision, boolean strict) {
        if (context == null || !Boolean.TRUE.equals(context.getRelationDecisionRequired())) {
            return RELATION_DECISION_INFERRED;
        }
        String normalized = requestedDecision == null ? null : requestedDecision.trim().toUpperCase(Locale.ROOT);
        boolean valid = RELATION_DECISION_DECLARED.equals(normalized) || RELATION_DECISION_INFERRED.equals(normalized);
        if (valid) {
            return normalized;
        }
        if (strict) {
            throw new IllegalArgumentException("关系存在差异，请选择 relationDecision=DECLARED 或 INFERRED");
        }
        return context.getSuggestedRelationDecision();
    }

    private void applyImportedWorkflowFields(DataWorkflow workflow,
            RuntimeWorkflowDefinition definition,
            String definitionJson,
            String operator,
            WorkflowImportRuntimeBinding binding) {
        if (workflow == null || definition == null) {
            return;
        }
        workflow.setDefinitionJson(definitionJson);
        workflow.setSyncSource("import");
        workflow.setUpdatedBy(operator);
        workflow.setUpdatedAt(LocalDateTime.now());

        boolean adopt = RUNTIME_BINDING_ADOPT.equals(binding.getDecision());
        workflow.setDolphinConfigId(binding.getDolphinConfigId());
        workflow.setProjectCode(binding.getProjectCode());
        if (adopt) {
            workflow.setWorkflowCode(binding.getWorkflowCode());
            workflow.setStatus(mapWorkflowStatus(binding.getReleaseState()));
            workflow.setPublishStatus("published");
            workflow.setLastPublishedVersionId(workflow.getCurrentVersionId());
            // 调度标识取自目标运行态，不是导入文件
            workflow.setDolphinScheduleId(binding.getScheduleId());
            workflow.setScheduleState(binding.getScheduleReleaseState());
        } else {
            // 全新导入：清空运行态标识，让首次发布走创建分支而不是去更新别的定义
            workflow.setWorkflowCode(null);
            workflow.setDolphinScheduleId(null);
            workflow.setScheduleState(null);
            workflow.setStatus("draft");
            workflow.setPublishStatus("never");
            workflow.setLastPublishedVersionId(null);
        }

        // 调度表达式等属于定义内容，两种归属都保留；运行态标识已在上面按归属处理
        RuntimeWorkflowSchedule schedule = definition.getSchedule();
        if (schedule != null) {
            workflow.setScheduleCron(schedule.getCrontab());
            workflow.setScheduleTimezone(schedule.getTimezoneId());
            workflow.setScheduleStartTime(parseFlexibleDateTime(schedule.getStartTime()));
            workflow.setScheduleEndTime(parseFlexibleDateTime(schedule.getEndTime()));
            workflow.setScheduleFailureStrategy(schedule.getFailureStrategy());
            workflow.setScheduleWarningType(schedule.getWarningType());
            workflow.setScheduleWarningGroupId(schedule.getWarningGroupId());
            workflow.setScheduleProcessInstancePriority(schedule.getProcessInstancePriority());
            workflow.setScheduleWorkerGroup(schedule.getWorkerGroup());
            workflow.setScheduleTenantCode(schedule.getTenantCode());
            workflow.setScheduleEnvironmentCode(schedule.getEnvironmentCode());
        }
    }

    private String mapWorkflowStatus(String releaseState) {
        if (!StringUtils.hasText(releaseState)) {
            return "draft";
        }
        String normalized = releaseState.trim().toUpperCase(Locale.ROOT);
        if ("ONLINE".equals(normalized)) {
            return "online";
        }
        if ("OFFLINE".equals(normalized)) {
            return "offline";
        }
        return "draft";
    }

    private LocalDateTime parseFlexibleDateTime(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String candidate = raw.trim().replace("Z", "");
        for (DateTimeFormatter formatter : DATETIME_FORMATS) {
            try {
                return LocalDateTime.parse(candidate, formatter);
            } catch (DateTimeParseException e) {
                // 当前格式不匹配，尝试下一个格式
                log.trace("按格式 {} 解析时间失败，尝试下一个", formatter, e);
            }
        }
        return null;
    }

    private String resolveWorkflowName(RuntimeWorkflowDefinition definition) {
        return resolveWorkflowName(definition, null);
    }

    private String resolveWorkflowName(RuntimeWorkflowDefinition definition, String overrideName) {
        if (StringUtils.hasText(overrideName)) {
            return overrideName.trim();
        }
        if (definition == null) {
            return null;
        }
        if (StringUtils.hasText(definition.getWorkflowName())) {
            return definition.getWorkflowName().trim();
        }
        Long workflowCode = definition.getWorkflowCode();
        return workflowCode == null ? null : "workflow_" + workflowCode;
    }

    private String resolveWorkflowTaskGroupName(List<RuntimeTaskDefinition> tasks) {
        if (CollectionUtils.isEmpty(tasks)) {
            return null;
        }
        for (RuntimeTaskDefinition task : tasks) {
            if (task != null && StringUtils.hasText(task.getTaskGroupName())) {
                return task.getTaskGroupName().trim();
            }
        }
        return null;
    }

    private Integer resolveVersionNo(Long versionId) {
        if (versionId == null) {
            return null;
        }
        WorkflowVersion version = workflowVersionMapper.selectById(versionId);
        return version != null ? version.getVersionNo() : null;
    }

    private String buildExportFileName(DataWorkflow workflow) {
        String baseName = workflow != null && StringUtils.hasText(workflow.getWorkflowName())
                ? workflow.getWorkflowName().trim()
                : "workflow";
        String safe = baseName.replaceAll("[^a-zA-Z0-9._-]+", "_");
        if (!StringUtils.hasText(safe)) {
            safe = "workflow";
        }
        return safe + ".json";
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 序列化失败", e);
        }
    }

    private ImportSource buildImportSource(WorkflowImportPreviewRequest request) {
        ImportSource source = new ImportSource();
        source.setSourceType(resolveSourceType(request != null ? request.getSourceType() : null));
        source.setDefinitionJson(request != null ? request.getDefinitionJson() : null);
        source.setProjectCode(request != null ? request.getProjectCode() : null);
        source.setWorkflowCode(request != null ? request.getWorkflowCode() : null);
        source.setWorkflowName(request != null ? request.getWorkflowName() : null);
        source.setDolphinConfigId(request != null ? request.getDolphinConfigId() : null);
        source.setLinkedWorkflowCode(request != null ? request.getLinkedWorkflowCode() : null);
        return source;
    }

    private ImportSource buildImportSource(WorkflowImportCommitRequest request) {
        ImportSource source = new ImportSource();
        source.setSourceType(resolveSourceType(request != null ? request.getSourceType() : null));
        source.setDefinitionJson(request != null ? request.getDefinitionJson() : null);
        source.setProjectCode(request != null ? request.getProjectCode() : null);
        source.setWorkflowCode(request != null ? request.getWorkflowCode() : null);
        source.setWorkflowName(request != null ? request.getWorkflowName() : null);
        source.setDolphinConfigId(request != null ? request.getDolphinConfigId() : null);
        source.setLinkedWorkflowCode(request != null ? request.getLinkedWorkflowCode() : null);
        return source;
    }

    private String resolveSourceType(String sourceType) {
        if (!StringUtils.hasText(sourceType)) {
            return SOURCE_TYPE_JSON;
        }
        String normalized = sourceType.trim().toLowerCase(Locale.ROOT);
        if (SOURCE_TYPE_DOLPHIN.equals(normalized)) {
            return SOURCE_TYPE_DOLPHIN;
        }
        return SOURCE_TYPE_JSON;
    }

    private String resolveTriggerSource(String sourceType) {
        if (SOURCE_TYPE_DOLPHIN.equals(sourceType)) {
            return "import_dolphin";
        }
        return "import_file";
    }

    private String normalizeOperator(String operator) {
        return StringUtils.hasText(operator) ? operator.trim() : "workflow-import";
    }

    @Data
    private static class ImportSource {
        private String sourceType = SOURCE_TYPE_JSON;
        private String definitionJson;
        private Long projectCode;
        private Long workflowCode;
        private String workflowName;
        private Long dolphinConfigId;
        private Long linkedWorkflowCode;
    }

    @Data
    private static class ImportContext {
        private DolphinConfig target;
        private String sourceType = SOURCE_TYPE_JSON;
        private String requestedWorkflowName;
        private Long dolphinConfigId;
        private Long linkedWorkflowCode;
        private WorkflowImportRuntimeBinding runtimeBinding;
        private RuntimeWorkflowDefinition definition;
        private Boolean relationDecisionRequired = false;
        private String suggestedRelationDecision = RELATION_DECISION_INFERRED;
        private RuntimeRelationCompareDetail relationCompareDetail = new RuntimeRelationCompareDetail();
        private List<RuntimeTaskEdge> declaredEdges = new ArrayList<>();
        private List<RuntimeTaskEdge> inferredEdges = new ArrayList<>();
        private List<String> errors = new ArrayList<>();
        private List<String> warnings = new ArrayList<>();
        private String normalizedJson;
    }

    @Data
    private static class TaskCreateResult {
        private Integer createdTaskCount = 0;
        private List<WorkflowTaskBinding> taskBindings = new ArrayList<>();
    }
}
