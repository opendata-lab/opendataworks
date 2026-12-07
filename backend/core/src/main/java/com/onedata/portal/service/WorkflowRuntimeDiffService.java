package com.onedata.portal.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.workflow.runtime.RuntimeDiffFieldChange;
import com.onedata.portal.dto.workflow.runtime.RuntimeDiffSummary;
import com.onedata.portal.dto.workflow.runtime.RuntimeRelationChange;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskChange;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskDefinition;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskEdge;
import com.onedata.portal.dto.workflow.runtime.RuntimeWorkflowDefinition;
import com.onedata.portal.dto.workflow.runtime.RuntimeWorkflowSchedule;
import com.onedata.portal.util.JsonCanonicalizer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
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
import org.springframework.util.StringUtils;



/**
 * 运行态快照与差异计算服务
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowRuntimeDiffService {

    private static final Map<String, String> REDACTED_HASH_FIELD_NAMES;
    private static final Set<String> SEATUNNEL_COMPARE_FIELDS = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    "environmentCode",
                    "useCustom",
                    "startupScript",
                    "deployMode",
                    "rawScriptHash",
                    "othersHash",
                    "localParamsHash",
                    "resourceListHash")));

    static {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("rawScriptHash", "rawScript");
        map.put("othersHash", "others");
        map.put("localParamsHash", "localParams");
        map.put("resourceListHash", "resourceList");
        REDACTED_HASH_FIELD_NAMES = Collections.unmodifiableMap(map);
    }

    private static final List<String> ALIGNMENT_WORKFLOW_FIELDS =
            Collections.unmodifiableList(Arrays.asList("workflowName", "description", "globalParams"));
    private static final List<String> ALIGNMENT_COMMON_TASK_FIELDS =
            Collections.unmodifiableList(Arrays.asList(
                    "nodeType",
                    "taskName",
                    "description",
                    "flag",
                    "timeoutSeconds",
                    "retryTimes",
                    "retryInterval",
                    "taskPriority",
                    "taskGroupName"));
    private static final List<String> ALIGNMENT_SQL_TASK_FIELDS =
            Collections.unmodifiableList(Arrays.asList(
                    "sql", "datasourceName", "datasourceType", "inputTableIds", "outputTableIds"));

    private final ObjectMapper objectMapper;

    /**
     * 比较单个 SEATUNNEL 批同步节点的执行参数（真实内容比对），仅返回脱敏后的安全字段差异摘要。
     */
    public List<RuntimeDiffFieldChange> compareSeatunnelTaskParams(
            RuntimeTaskDefinition baselineTask, RuntimeTaskDefinition runtimeTask) {
        JsonNode beforeNode = baselineTask == null ? null : objectMapper.valueToTree(buildSingleTaskSnapshot(baselineTask));
        JsonNode afterNode = runtimeTask == null ? null : objectMapper.valueToTree(buildSingleTaskSnapshot(runtimeTask));
        return collectChangedTaskFields(beforeNode, afterNode, SEATUNNEL_COMPARE_FIELDS);
    }

    /**
     * 判断 Dolphin 运行态定义与已发布基线是否语义一致。
     * 直接复用 {@link #buildWorkflowSnapshot}、{@link #buildSingleTaskSnapshot} 与 {@link #buildEdgeSnapshot}
     * 的同一套字段规范化规则，避免差异快照与基线对齐判断各自维护平行规范化逻辑。
     */
    public boolean isRuntimeAlignedWithPublishedBaseline(
            RuntimeWorkflowDefinition baselineDef,
            Collection<RuntimeTaskEdge> baselineEdges,
            RuntimeWorkflowDefinition runtimeDef,
            Collection<RuntimeTaskEdge> runtimeEdges) {
        if (baselineDef == null || runtimeDef == null) {
            return false;
        }
        Map<String, Object> baselineWf = buildWorkflowSnapshot(baselineDef);
        Map<String, Object> runtimeWf = buildWorkflowSnapshot(runtimeDef);
        for (String field : ALIGNMENT_WORKFLOW_FIELDS) {
            if (!Objects.equals(baselineWf.get(field), runtimeWf.get(field))) {
                return false;
            }
        }

        List<RuntimeTaskDefinition> baselineTasks =
                baselineDef.getTasks() != null ? baselineDef.getTasks() : Collections.emptyList();
        List<RuntimeTaskDefinition> runtimeTasks =
                runtimeDef.getTasks() != null ? runtimeDef.getTasks() : Collections.emptyList();

        Map<Long, Map<String, Object>> baselineTaskMap = new LinkedHashMap<>();
        for (RuntimeTaskDefinition task : baselineTasks) {
            if (task == null || task.getTaskCode() == null) {
                return false;
            }
            baselineTaskMap.put(task.getTaskCode(), buildSingleTaskSnapshot(task));
        }

        Map<Long, Map<String, Object>> runtimeTaskMap = new LinkedHashMap<>();
        for (RuntimeTaskDefinition task : runtimeTasks) {
            if (task == null || task.getTaskCode() == null) {
                return false;
            }
            runtimeTaskMap.put(task.getTaskCode(), buildSingleTaskSnapshot(task));
        }

        if (!runtimeTaskMap.keySet().equals(baselineTaskMap.keySet())) {
            return false;
        }

        for (Map.Entry<Long, Map<String, Object>> entry : runtimeTaskMap.entrySet()) {
            Map<String, Object> baseSnap = baselineTaskMap.get(entry.getKey());
            Map<String, Object> rtSnap = entry.getValue();
            if (baseSnap == null || rtSnap == null) {
                return false;
            }
            for (String field : ALIGNMENT_COMMON_TASK_FIELDS) {
                if (!Objects.equals(baseSnap.get(field), rtSnap.get(field))) {
                    return false;
                }
            }
            boolean isSeatunnel =
                    BatchSyncConfigService.NODE_TYPE_SEATUNNEL.equalsIgnoreCase(
                            (String) rtSnap.get("nodeType"));
            if (isSeatunnel) {
                for (String field : SEATUNNEL_COMPARE_FIELDS) {
                    if (!Objects.equals(baseSnap.get(field), rtSnap.get(field))) {
                        return false;
                    }
                }
            } else {
                for (String field : ALIGNMENT_SQL_TASK_FIELDS) {
                    if (!Objects.equals(baseSnap.get(field), rtSnap.get(field))) {
                        return false;
                    }
                }
            }
        }

        return Objects.equals(buildEdgeSnapshot(baselineEdges), buildEdgeSnapshot(runtimeEdges));
    }

    public RuntimeSnapshot buildSnapshot(RuntimeWorkflowDefinition definition, Collection<RuntimeTaskEdge> edges) {
        return buildSnapshot(definition, edges, Collections.emptySet());
    }

    public RuntimeSnapshot buildSnapshot(
            RuntimeWorkflowDefinition definition,
            Collection<RuntimeTaskEdge> edges,
            Set<Long> protectedSeatunnelTaskCodes) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("workflow", buildWorkflowSnapshot(definition));
        root.put(
                "tasks",
                buildTaskSnapshot(
                        definition != null ? definition.getTasks() : Collections.emptyList(),
                        protectedSeatunnelTaskCodes));
        root.put("edges", buildEdgeSnapshot(edges));
        root.put("schedule", buildScheduleSnapshot(definition != null ? definition.getSchedule() : null));

        String snapshotJson = toJson(root);
        RuntimeSnapshot snapshot = new RuntimeSnapshot();
        snapshot.setSnapshotJson(snapshotJson);
        snapshot.setSnapshotHash(hash(snapshotJson));
        snapshot.setSnapshotNode(readTree(snapshotJson));
        return snapshot;
    }

    public RuntimeDiffSummary buildDiff(String baselineSnapshotJson, RuntimeSnapshot currentSnapshot) {
        JsonNode baseline = readTree(baselineSnapshotJson);
        JsonNode current = currentSnapshot != null ? currentSnapshot.getSnapshotNode() : null;

        RuntimeDiffSummary summary = new RuntimeDiffSummary();
        summary.setBaselineHash(hash(baselineSnapshotJson));
        summary.setCurrentHash(currentSnapshot != null ? currentSnapshot.getSnapshotHash() : null);

        compareWorkflowFields(baseline, current, summary);
        compareTasks(baseline, current, summary);
        compareEdges(baseline, current, summary);
        compareScheduleFields(baseline, current, summary);
        summary.setChanged(hasChanges(summary));
        return summary;
    }

    private Map<String, Object> buildWorkflowSnapshot(RuntimeWorkflowDefinition definition) {
        Map<String, Object> workflow = new LinkedHashMap<>();
        if (definition == null) {
            return workflow;
        }
        workflow.put("projectCode", definition.getProjectCode());
        workflow.put("workflowCode", definition.getWorkflowCode());
        workflow.put("workflowName", normalizeBlankToNull(definition.getWorkflowName()));
        workflow.put("description", normalizeBlankToNull(definition.getDescription()));
        workflow.put("releaseState", normalizeUpperOrNull(definition.getReleaseState()));
        workflow.put("globalParams", normalizeGlobalParams(definition.getGlobalParams()));
        return workflow;
    }

    private List<Map<String, Object>> buildTaskSnapshot(
            List<RuntimeTaskDefinition> tasks, Set<Long> protectedSeatunnelTaskCodes) {
        if (tasks == null || tasks.isEmpty()) {
            return Collections.emptyList();
        }
        return tasks.stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(RuntimeTaskDefinition::getTaskCode, Comparator.nullsLast(Long::compareTo))
                        .thenComparing(RuntimeTaskDefinition::getTaskName, Comparator.nullsLast(String::compareTo)))
                .map(task -> buildSingleTaskSnapshot(task, protectedSeatunnelTaskCodes))
                .collect(Collectors.toList());
    }

    private Map<String, Object> buildSingleTaskSnapshot(RuntimeTaskDefinition task) {
        return buildSingleTaskSnapshot(task, Collections.emptySet());
    }

    private Map<String, Object> buildSingleTaskSnapshot(
            RuntimeTaskDefinition task, Set<Long> protectedSeatunnelTaskCodes) {
        Map<String, Object> item = new LinkedHashMap<>();
        String normalizedNodeType = normalizeUpperOrNull(task.getNodeType());
        boolean isSeatunnel = BatchSyncConfigService.NODE_TYPE_SEATUNNEL.equalsIgnoreCase(normalizedNodeType);
        boolean protectScript = isSeatunnel
                || (task.getTaskCode() != null
                        && protectedSeatunnelTaskCodes != null
                        && protectedSeatunnelTaskCodes.contains(task.getTaskCode()));
        item.put("taskCode", task.getTaskCode());
        item.put("taskVersion", task.getTaskVersion());
        item.put("taskName", normalizeBlankToNull(task.getTaskName()));
        item.put("description", normalizeBlankToNull(task.getDescription()));
        item.put("nodeType", normalizedNodeType);
        item.put("datasourceId", normalizePositiveLong(task.getDatasourceId()));
        item.put("datasourceName", normalizeBlankToNull(task.getDatasourceName()));
        item.put("datasourceType", normalizeUpperOrNull(task.getDatasourceType()));
        item.put("taskGroupName", normalizeBlankToNull(task.getTaskGroupName()));
        item.put("taskGroupId", normalizePositiveInt(task.getTaskGroupId()));
        item.put("flag", normalizeDolphinFlag(task.getFlag()));
        item.put("taskPriority", normalizeTaskPriority(task.getTaskPriority()));
        item.put("retryTimes", task.getRetryTimes());
        item.put("retryInterval", task.getRetryInterval());
        item.put("timeoutSeconds", task.getTimeoutSeconds());
        item.put("sql", protectScript ? null : normalizeSql(task.getSql()));
        if (isSeatunnel) {
            item.put("environmentCode", normalizeEnvironmentCode(task.getEnvironmentCode()));
            Map<String, Object> params = task.getTaskParams();
            item.put("useCustom", readBooleanParam(params, "useCustom"));
            item.put("startupScript", readTrimmedStringParam(params, "startupScript"));
            item.put("deployMode", readTrimmedStringParam(params, "deployMode"));
            // 比较 rawScript / others / localParams / resourceList 的真实内容，但在快照中只保留 SHA-256 摘要，
            // 防止手工编辑写入的明文凭据进入快照 JSON、差异响应或日志。
            item.put("rawScriptHash", hashNormalizedText(readRawStringParam(params, "rawScript")));
            item.put("othersHash", hashNormalizedText(readRawStringParam(params, "others")));
            item.put("localParamsHash", hashStructuredParam(params, "localParams"));
            item.put("resourceListHash", hashStructuredParam(params, "resourceList"));
        } else if (protectScript) {
            // 基线为 SEATUNNEL 但运行态被换型（如 SHELL/SQL）：永不落明文脚本，仅保留摘要供差异比对。
            Map<String, Object> params = task.getTaskParams();
            String runtimeScript = readRawStringParam(params, "rawScript");
            if (!StringUtils.hasText(runtimeScript)) {
                runtimeScript = task.getSql();
            }
            item.put("rawScriptHash", hashNormalizedText(runtimeScript));
            item.put("othersHash", hashNormalizedText(readRawStringParam(params, "others")));
            item.put("localParamsHash", hashStructuredParam(params, "localParams"));
            item.put("resourceListHash", hashStructuredParam(params, "resourceList"));
            if (task.getEnvironmentCode() != null && task.getEnvironmentCode() > 0) {
                item.put("environmentCode", task.getEnvironmentCode());
            }
        } else if (task.getEnvironmentCode() != null && task.getEnvironmentCode() > 0) {
            item.put("environmentCode", task.getEnvironmentCode());
        }
        item.put("inputTableIds", sortDistinct(task.getInputTableIds()));
        item.put("outputTableIds", sortDistinct(task.getOutputTableIds()));
        return item;
    }

    private List<Map<String, Object>> buildEdgeSnapshot(Collection<RuntimeTaskEdge> edges) {
        if (edges == null || edges.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, RuntimeTaskEdge> dedup = new LinkedHashMap<>();
        for (RuntimeTaskEdge edge : edges) {
            if (edge == null || edge.getUpstreamTaskCode() == null || edge.getDownstreamTaskCode() == null) {
                continue;
            }
            String key = edge.getUpstreamTaskCode() + "->" + edge.getDownstreamTaskCode();
            dedup.putIfAbsent(key, edge);
        }
        return dedup.values().stream()
                .sorted(Comparator.comparing(RuntimeTaskEdge::getUpstreamTaskCode)
                        .thenComparing(RuntimeTaskEdge::getDownstreamTaskCode))
                .map(edge -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("upstreamTaskCode", edge.getUpstreamTaskCode());
                    item.put("downstreamTaskCode", edge.getDownstreamTaskCode());
                    return item;
                })
                .collect(Collectors.toList());
    }

    private Map<String, Object> buildScheduleSnapshot(RuntimeWorkflowSchedule schedule) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (schedule == null) {
            return map;
        }
        map.put("scheduleId", schedule.getScheduleId());
        map.put("releaseState", schedule.getReleaseState());
        map.put("crontab", schedule.getCrontab());
        map.put("timezoneId", schedule.getTimezoneId());
        map.put("startTime", schedule.getStartTime());
        map.put("endTime", schedule.getEndTime());
        map.put("failureStrategy", schedule.getFailureStrategy());
        map.put("warningType", schedule.getWarningType());
        map.put("warningGroupId", schedule.getWarningGroupId());
        map.put("processInstancePriority", schedule.getProcessInstancePriority());
        map.put("workerGroup", schedule.getWorkerGroup());
        map.put("tenantCode", schedule.getTenantCode());
        map.put("environmentCode", schedule.getEnvironmentCode());
        return map;
    }

    private void compareWorkflowFields(JsonNode baseline, JsonNode current, RuntimeDiffSummary summary) {
        JsonNode before = baseline != null ? baseline.path("workflow") : null;
        JsonNode after = current != null ? current.path("workflow") : null;
        compareFlatFields(before, after, summary.getWorkflowFieldChanges(), "workflow");
    }

    private void compareScheduleFields(JsonNode baseline, JsonNode current, RuntimeDiffSummary summary) {
        JsonNode before = baseline != null ? baseline.path("schedule") : null;
        JsonNode after = current != null ? current.path("schedule") : null;
        compareFlatFields(before, after, summary.getScheduleChanges(), "schedule");
    }

    private void compareTasks(JsonNode baseline, JsonNode current, RuntimeDiffSummary summary) {
        Map<String, JsonNode> beforeMap = toTaskMap(baseline != null ? baseline.path("tasks") : null);
        Map<String, JsonNode> afterMap = toTaskMap(current != null ? current.path("tasks") : null);

        LinkedHashSet<String> beforeCodes = new LinkedHashSet<>(beforeMap.keySet());
        LinkedHashSet<String> afterCodes = new LinkedHashSet<>(afterMap.keySet());

        afterCodes.stream()
                .filter(code -> !beforeCodes.contains(code))
                .forEach(code -> summary.getTaskAdded().add(toTaskChange(afterMap.get(code), code, Collections.emptyList())));

        beforeCodes.stream()
                .filter(code -> !afterCodes.contains(code))
                .forEach(code -> summary.getTaskRemoved().add(toTaskChange(beforeMap.get(code), code, Collections.emptyList())));

        beforeCodes.stream()
                .filter(afterCodes::contains)
                .forEach(code -> {
                    JsonNode beforeNode = beforeMap.get(code);
                    JsonNode afterNode = afterMap.get(code);
                    List<RuntimeDiffFieldChange> fieldChanges = collectChangedTaskFields(beforeNode, afterNode);
                    if (!fieldChanges.isEmpty()) {
                        summary.getTaskModified().add(toTaskChange(afterNode != null ? afterNode : beforeNode, code, fieldChanges));
                    }
                });
    }

    private void compareEdges(JsonNode baseline, JsonNode current, RuntimeDiffSummary summary) {
        Map<String, JsonNode> beforeTasks = toTaskMap(baseline != null ? baseline.path("tasks") : null);
        Map<String, JsonNode> afterTasks = toTaskMap(current != null ? current.path("tasks") : null);
        Map<String, JsonNode> taskLookup = new LinkedHashMap<>();
        taskLookup.putAll(beforeTasks);
        taskLookup.putAll(afterTasks);

        Set<String> beforeEdges = toEdgeSet(baseline != null ? baseline.path("edges") : null);
        Set<String> afterEdges = toEdgeSet(current != null ? current.path("edges") : null);

        afterEdges.stream()
                .filter(edge -> !beforeEdges.contains(edge))
                .forEach(edge -> summary.getEdgeAdded().add(toRelationChange(edge, taskLookup)));

        beforeEdges.stream()
                .filter(edge -> !afterEdges.contains(edge))
                .forEach(edge -> summary.getEdgeRemoved().add(toRelationChange(edge, taskLookup)));
    }

    private void compareFlatFields(JsonNode before,
            JsonNode after,
            List<RuntimeDiffFieldChange> collector,
            String prefix) {
        Set<String> keys = new LinkedHashSet<>();
        keys.addAll(fieldNames(before));
        keys.addAll(fieldNames(after));

        keys.stream()
                .sorted()
                .forEach(key -> {
                    JsonNode beforeValue = before != null ? before.get(key) : null;
                    JsonNode afterValue = after != null ? after.get(key) : null;
                    if (!isSemanticallyEqual(beforeValue, afterValue)) {
                        RuntimeDiffFieldChange change = new RuntimeDiffFieldChange();
                        change.setField(prefix + "." + key);
                        change.setBefore(toText(beforeValue));
                        change.setAfter(toText(afterValue));
                        collector.add(change);
                    }
                });
    }

    private Set<String> fieldNames(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            return Collections.emptySet();
        }
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    private Map<String, JsonNode> toTaskMap(JsonNode tasksNode) {
        if (tasksNode == null || tasksNode.isNull() || !tasksNode.isArray()) {
            return Collections.emptyMap();
        }
        Map<String, JsonNode> map = new LinkedHashMap<>();
        for (JsonNode node : tasksNode) {
            if (node == null || node.isNull()) {
                continue;
            }
            String taskCode = node.path("taskCode").asText(null);
            if (!StringUtils.hasText(taskCode)) {
                continue;
            }
            map.put(taskCode, node);
        }
        return map;
    }

    private Set<String> toEdgeSet(JsonNode edgesNode) {
        if (edgesNode == null || edgesNode.isNull() || !edgesNode.isArray()) {
            return Collections.emptySet();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (JsonNode edge : edgesNode) {
            if (edge == null || edge.isNull()) {
                continue;
            }
            String upstream = edge.path("upstreamTaskCode").asText(null);
            String downstream = edge.path("downstreamTaskCode").asText(null);
            if (!StringUtils.hasText(upstream) || !StringUtils.hasText(downstream)) {
                continue;
            }
            result.add(upstream + "->" + downstream);
        }
        return result;
    }

    private RuntimeTaskChange toTaskChange(JsonNode taskNode,
            String taskCodeText,
            List<RuntimeDiffFieldChange> fieldChanges) {
        RuntimeTaskChange change = new RuntimeTaskChange();
        change.setTaskCode(parseLong(taskCodeText));
        change.setTaskName(resolveTaskName(taskNode));
        if (fieldChanges != null && !fieldChanges.isEmpty()) {
            change.setFieldChanges(fieldChanges);
        }
        return change;
    }

    private String resolveTaskName(JsonNode taskNode) {
        if (taskNode == null || taskNode.isNull()) {
            return null;
        }
        String taskName = taskNode.path("taskName").asText(null);
        return StringUtils.hasText(taskName) ? taskName : null;
    }

    private List<RuntimeDiffFieldChange> collectChangedTaskFields(JsonNode beforeTask, JsonNode afterTask) {
        return collectChangedTaskFields(beforeTask, afterTask, null);
    }

    private List<RuntimeDiffFieldChange> collectChangedTaskFields(
            JsonNode beforeTask, JsonNode afterTask, Set<String> allowedFields) {
        Set<String> keys = new LinkedHashSet<>();
        keys.addAll(fieldNames(beforeTask));
        keys.addAll(fieldNames(afterTask));
        if (allowedFields != null) {
            keys.retainAll(allowedFields);
        }
        if (keys.isEmpty()) {
            return Collections.emptyList();
        }
        List<RuntimeDiffFieldChange> changed = new ArrayList<>();
        List<String> ordered = new ArrayList<>(keys);
        Collections.sort(ordered);
        boolean involvesSeatunnel =
                (beforeTask != null && BatchSyncConfigService.NODE_TYPE_SEATUNNEL.equalsIgnoreCase(beforeTask.path("nodeType").asText(null)))
                        || (afterTask != null && BatchSyncConfigService.NODE_TYPE_SEATUNNEL.equalsIgnoreCase(afterTask.path("nodeType").asText(null)));
        for (String field : ordered) {
            JsonNode beforeValue = beforeTask != null ? beforeTask.get(field) : null;
            JsonNode afterValue = afterTask != null ? afterTask.get(field) : null;
            if (isSemanticallyEqual(beforeValue, afterValue)) {
                continue;
            }
            RuntimeDiffFieldChange change = new RuntimeDiffFieldChange();
            String displayField = REDACTED_HASH_FIELD_NAMES.getOrDefault(field, field);
            change.setField("task." + displayField);
            if (REDACTED_HASH_FIELD_NAMES.containsKey(field)) {
                change.setBefore(formatRedactedHash(beforeValue));
                change.setAfter(formatRedactedHash(afterValue));
            } else if (involvesSeatunnel && "sql".equals(field)) {
                // 兜底保护：一旦任一侧为 SEATUNNEL，绝不直接回传 sql/rawScript 明文
                change.setField("task.rawScript");
                change.setBefore(formatRedactedText(beforeValue));
                change.setAfter(formatRedactedText(afterValue));
            } else if ("startupScript".equals(field) || "deployMode".equals(field)) {
                change.setBefore(formatSafeShortParam(beforeValue));
                change.setAfter(formatSafeShortParam(afterValue));
            } else {
                change.setBefore(toText(beforeValue));
                change.setAfter(toText(afterValue));
            }
            changed.add(change);
        }
        return changed;
    }

    private boolean isSemanticallyEqual(JsonNode left, JsonNode right) {
        boolean leftMissing = left == null || left.isNull() || left.isMissingNode();
        boolean rightMissing = right == null || right.isNull() || right.isMissingNode();
        if (leftMissing && rightMissing) {
            return true;
        }
        if (leftMissing || rightMissing) {
            return false;
        }
        return Objects.equals(left, right);
    }

    private String formatRedactedHash(JsonNode hashNode) {
        String digest = toText(hashNode);
        if (!StringUtils.hasText(digest)) {
            return null;
        }
        String trimmed = digest.trim();
        String shortDigest = trimmed.length() > 8 ? trimmed.substring(0, 8) : trimmed;
        return "已配置(sha256:" + shortDigest + ")";
    }

    private String formatRedactedText(JsonNode textNode) {
        String text = toText(textNode);
        if (!StringUtils.hasText(text)) {
            return null;
        }
        String digest = hashNormalizedText(text);
        if (!StringUtils.hasText(digest)) {
            return null;
        }
        String shortDigest = digest.length() > 8 ? digest.substring(0, 8) : digest;
        return "已配置(sha256:" + shortDigest + ")";
    }

    private String formatSafeShortParam(JsonNode valueNode) {
        String text = toText(valueNode);
        if (!StringUtils.hasText(text)) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.length() > 64
                || trimmed.contains("=")
                || trimmed.contains("\n")
                || trimmed.contains("\r")
                || trimmed.contains(" ")) {
            String digest = hash(trimmed);
            String shortDigest = digest != null && digest.length() > 8 ? digest.substring(0, 8) : "redacted";
            return "已配置(已脱敏:sha256:" + shortDigest + ")";
        }
        return trimmed;
    }

    private Long normalizeEnvironmentCode(Long environmentCode) {
        if (environmentCode == null || environmentCode <= 0) {
            return -1L;
        }
        return environmentCode;
    }

    private Boolean readBooleanParam(Map<String, Object> params, String key) {
        if (params == null || !params.containsKey(key)) {
            return null;
        }
        Object value = params.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        String text = String.valueOf(value).trim();
        if ("true".equalsIgnoreCase(text)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(text)) {
            return Boolean.FALSE;
        }
        return null;
    }

    private String readRawStringParam(Map<String, Object> params, String key) {
        if (params == null || !params.containsKey(key)) {
            return null;
        }
        Object value = params.get(key);
        if (value == null) {
            return null;
        }
        return value instanceof String ? (String) value : toJson(value);
    }

    private String readTrimmedStringParam(Map<String, Object> params, String key) {
        String raw = readRawStringParam(params, key);
        return StringUtils.hasText(raw) ? raw.trim() : null;
    }

    private String hashNormalizedText(String raw) {
        String normalized = normalizeSql(raw);
        if (!StringUtils.hasText(normalized)) {
            return null;
        }
        return hash(normalized);
    }

    private String hashStructuredParam(Map<String, Object> params, String key) {
        if (params == null || !params.containsKey(key)) {
            return null;
        }
        Object raw = params.get(key);
        if (raw == null) {
            return null;
        }
        JsonNode node;
        if (raw instanceof String) {
            String text = ((String) raw).trim();
            if (!StringUtils.hasText(text)) {
                return null;
            }
            try {
                node = objectMapper.readTree(text);
            } catch (Exception ex) {
                return hash(text);
            }
        } else {
            node = objectMapper.valueToTree(raw);
        }
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if ((node.isArray() || node.isObject()) && node.isEmpty()) {
            return null;
        }
        if (node.isTextual() && !StringUtils.hasText(node.asText())) {
            return null;
        }
        return hash(JsonCanonicalizer.canonicalize(node));
    }

    private RuntimeRelationChange toRelationChange(String edgeKey, Map<String, JsonNode> taskLookup) {
        RuntimeRelationChange change = new RuntimeRelationChange();
        if (!StringUtils.hasText(edgeKey)) {
            return change;
        }
        String[] parts = edgeKey.split("->", 2);
        if (parts.length != 2) {
            return change;
        }
        Long preCode = parseLong(parts[0].trim());
        Long postCode = parseLong(parts[1].trim());
        change.setPreTaskCode(preCode);
        change.setPostTaskCode(postCode);
        change.setEntryEdge(preCode != null && preCode == 0L);
        change.setPreTaskName(resolveRelationTaskName(preCode, taskLookup));
        change.setPostTaskName(resolveRelationTaskName(postCode, taskLookup));
        return change;
    }

    private String resolveRelationTaskName(Long taskCode, Map<String, JsonNode> taskLookup) {
        if (taskCode == null) {
            return null;
        }
        if (taskCode == 0L) {
            return "入口";
        }
        if (taskLookup == null) {
            return null;
        }
        JsonNode node = taskLookup.get(String.valueOf(taskCode));
        return resolveTaskName(node);
    }

    private Long parseLong(String text) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        try {
            return Long.parseLong(text.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private boolean hasChanges(RuntimeDiffSummary summary) {
        return !summary.getWorkflowFieldChanges().isEmpty()
                || !summary.getTaskAdded().isEmpty()
                || !summary.getTaskRemoved().isEmpty()
                || !summary.getTaskModified().isEmpty()
                || !summary.getEdgeAdded().isEmpty()
                || !summary.getEdgeRemoved().isEmpty()
                || !summary.getScheduleChanges().isEmpty();
    }

    private List<Long> sortDistinct(List<Long> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptyList();
        }
        return source.stream()
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .collect(Collectors.toList());
    }

    private String normalizeSql(String sql) {
        if (!StringUtils.hasText(sql)) {
            return null;
        }
        return sql.replace("\r\n", "\n").trim();
    }

    private String normalizeBlankToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private String normalizeUpperOrNull(String value) {
        return StringUtils.hasText(value) ? value.trim().toUpperCase(Locale.ROOT) : null;
    }

    private Integer normalizePositiveInt(Integer value) {
        return value != null && value > 0 ? value : null;
    }

    private Long normalizePositiveLong(Long value) {
        return value != null && value > 0 ? value : null;
    }

    private String normalizeDolphinFlag(String value) {
        if (!StringUtils.hasText(value)) {
            return "YES";
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return "NO".equals(normalized) ? "NO" : "YES";
    }

    /**
     * 将平台数字优先级（1-10，与 {@code WorkflowDeployService#mapPriority} 一致）与 Dolphin 枚举优先级统一为标准大写字符串。
     */
    private String normalizeTaskPriority(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String normalized = value.trim();
        String uppercase = normalized.toUpperCase(Locale.ROOT);
        switch (uppercase) {
            case "HIGHEST":
            case "HIGH":
            case "MEDIUM":
            case "LOW":
            case "LOWEST":
                return uppercase;
            default:
                break;
        }
        try {
            int priority = Integer.parseInt(normalized);
            if (priority >= 9) {
                return "HIGHEST";
            }
            if (priority >= 7) {
                return "HIGH";
            }
            if (priority >= 5) {
                return "MEDIUM";
            }
            if (priority >= 3) {
                return "LOW";
            }
            return "LOWEST";
        } catch (NumberFormatException ex) {
            return uppercase;
        }
    }

    /**
     * 规范化 workflow.globalParams：空白、null 与空数组 "[]" 统一为 "[]"，非空 JSON 按键排序紧凑序列化。
     */
    private String normalizeGlobalParams(String value) {
        if (!StringUtils.hasText(value)) {
            return "[]";
        }
        String trimmed = value.trim();
        try {
            JsonNode node = objectMapper.readTree(trimmed);
            if (node == null || node.isNull() || node.isMissingNode()) {
                return "[]";
            }
            if (node.isArray() && node.isEmpty()) {
                return "[]";
            }
            return JsonCanonicalizer.canonicalize(node);
        } catch (Exception e) {
            // 非法 JSON 时回退为原始文本
            log.trace("规范化 globalParams 失败，回退原始文本", e);
            return trimmed;
        }
    }

    private JsonNode readTree(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private String toText(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isValueNode()) {
            return node.asText();
        }
        return toJson(node);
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

    private String hash(String text) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                builder.append(String.format("%02x", b));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("无法初始化 SHA-256", e);
        }
    }

    @Data
    public static class RuntimeSnapshot {
        private String snapshotHash;
        private String snapshotJson;
        private JsonNode snapshotNode;
    }
}
