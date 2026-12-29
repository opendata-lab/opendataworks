package com.onedata.portal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.workflow.runtime.RuntimeDiffFieldChange;
import com.onedata.portal.dto.workflow.runtime.RuntimeDiffSummary;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskChange;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.WorkflowVersion;
import com.onedata.portal.util.JsonCanonicalizer;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

/**
 * 判断工作流发布或版本回滚是否涉及 SeaTunnel 同步节点的变更（新增、删除或定义修改）。
 */
final class SyncNodeChangeDetector {

    private static final ObjectMapper FALLBACK_MAPPER = new ObjectMapper();

    private SyncNodeChangeDetector() {}

    static boolean isSyncNodeType(String nodeType) {
        return BatchSyncConfigService.NODE_TYPE_SEATUNNEL.equalsIgnoreCase(normalizeText(nodeType));
    }

    static boolean isSyncTask(DataTask task) {
        return task != null && isSyncNodeType(task.getDolphinNodeType());
    }

    static boolean hasAnySyncTask(Collection<DataTask> tasks) {
        if (CollectionUtils.isEmpty(tasks)) {
            return false;
        }
        for (DataTask task : tasks) {
            if (isSyncTask(task)) {
                return true;
            }
        }
        return false;
    }

    static Set<Long> syncTaskIds(Collection<DataTask> tasks) {
        if (CollectionUtils.isEmpty(tasks)) {
            return Collections.emptySet();
        }
        Set<Long> ids = new LinkedHashSet<>();
        for (DataTask task : tasks) {
            if (isSyncTask(task) && task.getId() != null) {
                ids.add(task.getId());
            }
        }
        return ids;
    }

    static boolean touchesSyncNodesOnPublish(
            DataWorkflow workflow,
            Collection<DataTask> currentTasks,
            WorkflowVersion lastPublishedVersion,
            ObjectMapper mapper) {
        boolean currentHasSync = hasAnySyncTask(currentTasks);
        if (isFirstPublish(workflow)) {
            return currentHasSync;
        }
        if (lastPublishedVersion == null || !StringUtils.hasText(lastPublishedVersion.getStructureSnapshot())) {
            return currentHasSync;
        }
        return syncNodesDiffer(
                currentTasks,
                workflow != null ? workflow.getTaskGroupName() : null,
                lastPublishedVersion.getStructureSnapshot(),
                mapper);
    }

    static boolean syncNodesDiffer(
            Collection<DataTask> currentTasks,
            String currentWorkflowTaskGroup,
            String snapshotJson,
            ObjectMapper mapper) {
        ObjectMapper effectiveMapper = mapper != null ? mapper : FALLBACK_MAPPER;
        boolean currentHasSync = hasAnySyncTask(currentTasks);
        if (!StringUtils.hasText(snapshotJson)) {
            return currentHasSync;
        }
        JsonNode root;
        try {
            root = effectiveMapper.readTree(snapshotJson);
        } catch (Exception ex) {
            return currentHasSync || snapshotJson.toUpperCase(Locale.ROOT).contains(BatchSyncConfigService.NODE_TYPE_SEATUNNEL);
        }
        if (root == null || root.isNull()) {
            return currentHasSync;
        }

        String snapshotWorkflowTaskGroup = readSnapshotWorkflowTaskGroup(root);
        JsonNode taskList = firstPresent(root, "taskDefinitionList", "tasks", "taskDefinitionJson");
        Map<String, String> snapshotById = new LinkedHashMap<>();
        Map<String, String> snapshotByCode = new LinkedHashMap<>();
        boolean allSnapshotHaveTaskId = true;
        if (taskList != null && taskList.isArray()) {
            for (JsonNode taskNode : taskList) {
                if (taskNode == null || !taskNode.isObject()) {
                    continue;
                }
                if (!isSyncNodeType(readText(taskNode, "nodeType", "taskType"))) {
                    continue;
                }
                JsonNode meta = firstPresent(taskNode, "xPlatformTaskMeta", "platformTaskMeta");
                Long taskId = readLong(meta, "taskId", "id");
                Long taskCode = readLong(taskNode, "taskCode", "code");
                if (taskCode == null || taskCode <= 0) {
                    taskCode = readLong(meta, "dolphinTaskCode", "taskCode", "code");
                }
                String fp = fingerprintSnapshotTask(taskNode, snapshotWorkflowTaskGroup, effectiveMapper);
                if (taskId != null) {
                    snapshotById.put("id:" + taskId, fp);
                } else {
                    allSnapshotHaveTaskId = false;
                }
                if (taskCode != null && taskCode > 0) {
                    snapshotByCode.put("code:" + taskCode, fp);
                } else if (taskId != null) {
                    snapshotByCode.put("id:" + taskId, fp);
                }
            }
        }

        if (snapshotById.isEmpty() && snapshotByCode.isEmpty()) {
            return currentHasSync;
        }
        if (!currentHasSync) {
            return true;
        }

        boolean keyById = allSnapshotHaveTaskId && !snapshotById.isEmpty();
        Map<String, String> expected = keyById ? snapshotById : snapshotByCode;
        Map<String, String> current = new LinkedHashMap<>();
        for (DataTask task : currentTasks) {
            if (!isSyncTask(task)) {
                continue;
            }
            String key;
            if (keyById) {
                key = task.getId() != null ? "id:" + task.getId() : "code:" + task.getDolphinTaskCode();
            } else if (task.getDolphinTaskCode() != null && task.getDolphinTaskCode() > 0) {
                key = "code:" + task.getDolphinTaskCode();
            } else {
                key = "id:" + task.getId();
            }
            current.put(key, fingerprintLiveTask(task, currentWorkflowTaskGroup, effectiveMapper));
        }
        return !current.equals(expected);
    }

    static boolean singleSyncTaskMatchesSnapshot(
            DataTask liveTask,
            String workflowTaskGroup,
            JsonNode normalizedSnapshotTaskNode,
            ObjectMapper mapper) {
        if (!isSyncTask(liveTask) || normalizedSnapshotTaskNode == null || normalizedSnapshotTaskNode.isNull()) {
            return false;
        }
        String snapshotNodeType = readText(normalizedSnapshotTaskNode, "dolphinNodeType", "nodeType", "taskType");
        if (!isSyncNodeType(snapshotNodeType)) {
            return false;
        }
        ObjectMapper effectiveMapper = mapper != null ? mapper : FALLBACK_MAPPER;
        String liveFp = fingerprintLiveTask(liveTask, workflowTaskGroup, effectiveMapper);
        String snapFp = fingerprintSnapshotTask(normalizedSnapshotTaskNode, workflowTaskGroup, effectiveMapper);
        return Objects.equals(liveFp, snapFp);
    }

    static boolean diffTouchesSyncNodes(
            RuntimeDiffSummary diffSummary,
            Set<Long> protectedSeatunnelTaskCodes) {
        if (diffSummary == null) {
            return false;
        }
        if (changesTouchSync(diffSummary.getTaskAdded(), protectedSeatunnelTaskCodes)) {
            return true;
        }
        if (changesTouchSync(diffSummary.getTaskRemoved(), protectedSeatunnelTaskCodes)) {
            return true;
        }
        return changesTouchSync(diffSummary.getTaskModified(), protectedSeatunnelTaskCodes);
    }

    private static boolean changesTouchSync(
            Collection<RuntimeTaskChange> changes,
            Set<Long> protectedSeatunnelTaskCodes) {
        if (CollectionUtils.isEmpty(changes)) {
            return false;
        }
        for (RuntimeTaskChange change : changes) {
            if (change == null) {
                continue;
            }
            if (change.getTaskCode() != null
                    && protectedSeatunnelTaskCodes != null
                    && protectedSeatunnelTaskCodes.contains(change.getTaskCode())) {
                return true;
            }
            if (!CollectionUtils.isEmpty(change.getFieldChanges())) {
                for (RuntimeDiffFieldChange fc : change.getFieldChanges()) {
                    if (fc != null
                            && "task.nodeType".equals(fc.getField())
                            && (isSyncNodeType(fc.getBefore()) || isSyncNodeType(fc.getAfter()))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isFirstPublish(DataWorkflow workflow) {
        if (workflow == null || workflow.getLastPublishedVersionId() == null) {
            return true;
        }
        if (workflow.getWorkflowCode() == null || workflow.getWorkflowCode() <= 0) {
            return true;
        }
        return "never".equalsIgnoreCase(normalizeText(workflow.getPublishStatus()));
    }

    private static String fingerprintLiveTask(DataTask task, String workflowTaskGroup, ObjectMapper mapper) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("taskName", normalizeText(task.getTaskName()));
        fields.put("taskDesc", normalizeText(task.getTaskDesc()));
        fields.put("flag", normalizeDolphinFlag(task.getDolphinFlag()));
        fields.put("taskGroupName", firstNonBlank(task.getTaskGroupName(), workflowTaskGroup));
        fields.put("retryTimes", task.getRetryTimes());
        fields.put("retryInterval", task.getRetryInterval());
        fields.put("timeoutSeconds", task.getTimeoutSeconds());
        fields.put("priority", normalizePriority(task.getPriority()));
        String canonicalSync = canonicalizeSyncConfigText(task.getSyncConfigJson(), mapper);
        fields.put("syncConfig", canonicalSync);
        if (canonicalSync == null) {
            fields.put("rawScript", normalizeText(task.getTaskSql()));
        }
        return JsonCanonicalizer.canonicalize(mapper.valueToTree(fields));
    }

    private static String fingerprintSnapshotTask(JsonNode taskNode, String workflowTaskGroup, ObjectMapper mapper) {
        JsonNode meta = firstPresent(taskNode, "xPlatformTaskMeta", "platformTaskMeta");
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("taskName", readText(taskNode, "taskName", "name"));
        fields.put("taskDesc", readText(taskNode, "description", "taskDesc"));
        fields.put("flag", normalizeDolphinFlag(readText(taskNode, "flag", "dolphinFlag")));
        fields.put("taskGroupName", firstNonBlank(readText(taskNode, "taskGroupName"), workflowTaskGroup));
        fields.put("retryTimes", readInt(taskNode, "failRetryTimes", "retryTimes"));
        fields.put("retryInterval", readInt(taskNode, "failRetryInterval", "retryInterval"));
        fields.put("timeoutSeconds", readInt(taskNode, "timeout", "timeoutSeconds"));
        fields.put("priority", normalizePriorityNode(firstPresent(taskNode, "taskPriority", "priority")));
        JsonNode syncNode = meta != null ? meta.get("syncConfig") : null;
        if (syncNode == null || syncNode.isNull() || syncNode.isMissingNode()) {
            syncNode = taskNode.get("syncConfig");
        }
        String canonicalSync = canonicalizeSyncConfigNode(syncNode, mapper);
        fields.put("syncConfig", canonicalSync);
        if (canonicalSync == null) {
            JsonNode taskParams = taskNode.get("taskParams");
            String raw = readText(taskNode, "taskSql", "sql", "rawScript");
            if (raw == null && taskParams != null && taskParams.isObject()) {
                raw = readText(taskParams, "rawScript", "sql");
            }
            fields.put("rawScript", raw);
        }
        return JsonCanonicalizer.canonicalize(mapper.valueToTree(fields));
    }

    private static String canonicalizeSyncConfigText(String rawJson, ObjectMapper mapper) {
        if (!StringUtils.hasText(rawJson)) {
            return null;
        }
        try {
            JsonNode node = mapper.readTree(rawJson);
            return canonicalizeSyncConfigNode(node, mapper);
        } catch (Exception ex) {
            return rawJson.trim();
        }
    }

    private static String canonicalizeSyncConfigNode(JsonNode node, ObjectMapper mapper) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isTextual()) {
            return canonicalizeSyncConfigText(node.asText(), mapper);
        }
        return JsonCanonicalizer.canonicalize(node);
    }

    private static String readSnapshotWorkflowTaskGroup(JsonNode root) {
        JsonNode process = firstPresent(root, "processDefinition", "workflowDefinition", "workflow");
        return readText(process, "taskGroupName");
    }

    private static JsonNode firstPresent(JsonNode node, String... names) {
        if (node == null || !node.isObject()) {
            return null;
        }
        for (String name : names) {
            JsonNode child = node.get(name);
            if (child != null && !child.isNull() && !child.isMissingNode()) {
                return child;
            }
        }
        return null;
    }

    private static String readText(JsonNode node, String... names) {
        JsonNode child = firstPresent(node, names);
        if (child == null) {
            return null;
        }
        String text = child.asText(null);
        return normalizeText(text);
    }

    private static Long readLong(JsonNode node, String... names) {
        JsonNode child = firstPresent(node, names);
        if (child == null) {
            return null;
        }
        if (child.isIntegralNumber()) {
            return child.longValue();
        }
        String text = normalizeText(child.asText(null));
        if (text == null) {
            return null;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Integer readInt(JsonNode node, String... names) {
        Long value = readLong(node, names);
        return value != null ? value.intValue() : null;
    }

    private static Integer normalizePriority(Integer value) {
        return value;
    }

    private static Integer normalizePriorityNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            return node.intValue();
        }
        String text = normalizeText(node.asText(null));
        if (text == null) {
            return null;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ignored) {
            return switch (text.toUpperCase(Locale.ROOT)) {
                case "HIGHEST" -> 9;
                case "HIGH" -> 7;
                case "MEDIUM" -> 5;
                case "LOW" -> 3;
                case "LOWEST" -> 1;
                default -> null;
            };
        }
    }

    private static String normalizeDolphinFlag(String flag) {
        String text = normalizeText(flag);
        return text == null ? "YES" : text.toUpperCase(Locale.ROOT);
    }

    private static String normalizeText(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static String firstNonBlank(String primary, String fallback) {
        String p = normalizeText(primary);
        return p != null ? p : normalizeText(fallback);
    }
}
