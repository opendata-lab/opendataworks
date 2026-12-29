package com.onedata.portal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.WorkflowVersion;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

/**
 * 判断工作流发布或版本回滚是否涉及 SeaTunnel 同步节点的业务定义变更（忽略运行态字段）。
 */
final class SyncNodeChangeDetector {

    private static final ObjectMapper JSON = new ObjectMapper();

    private SyncNodeChangeDetector() {}

    /** SeaTunnel 节点的业务定义字段（与 WorkflowDefinitionAssembler 写入 taskDefinitionList 的字段一一对应）。 */
    private record SyncTaskContent(
            String taskName,
            String description,
            JsonNode syncConfig,
            String taskGroupName,
            String flag,
            Integer retryTimes,
            Integer retryInterval,
            Integer timeoutSeconds,
            Integer priority) {}

    static boolean isSyncNodeType(String nodeType) {
        return nodeType != null && BatchSyncConfigService.NODE_TYPE_SEATUNNEL.equalsIgnoreCase(nodeType.trim());
    }

    static boolean isSyncTask(DataTask task) {
        return task != null && isSyncNodeType(task.getDolphinNodeType());
    }

    static boolean hasAnySyncTask(Collection<DataTask> tasks) {
        return !CollectionUtils.isEmpty(tasks) && tasks.stream().anyMatch(SyncNodeChangeDetector::isSyncTask);
    }

    static boolean touchesSyncNodesOnPublish(
            DataWorkflow workflow, Collection<DataTask> boundTasks, WorkflowVersion lastPublished) {
        String workflowTaskGroup = workflow != null ? trimOrNull(workflow.getTaskGroupName()) : null;
        Map<Long, SyncTaskContent> current = liveSyncTasks(boundTasks, workflowTaskGroup);
        boolean firstPublish = workflow == null
                || workflow.getLastPublishedVersionId() == null
                || workflow.getWorkflowCode() == null || workflow.getWorkflowCode() <= 0
                || "never".equalsIgnoreCase(workflow.getPublishStatus());
        if (firstPublish || lastPublished == null) {
            return !current.isEmpty();
        }
        return !current.equals(snapshotSyncTasks(lastPublished.getStructureSnapshot()));
    }

    /** 回滚会改动同步节点：当前实际绑定的同步节点（含未发布的修改）与目标版本不同。 */
    static boolean rollbackTouchesSyncNodes(
            DataWorkflow workflow, Collection<DataTask> boundTasks, String targetSnapshot) {
        String workflowTaskGroup = workflow != null ? trimOrNull(workflow.getTaskGroupName()) : null;
        return !liveSyncTasks(boundTasks, workflowTaskGroup).equals(snapshotSyncTasks(targetSnapshot));
    }

    private static Map<Long, SyncTaskContent> liveSyncTasks(Collection<DataTask> tasks, String workflowTaskGroup) {
        if (CollectionUtils.isEmpty(tasks)) return Map.of();
        Map<Long, SyncTaskContent> result = new LinkedHashMap<>();
        for (DataTask task : tasks) {
            if (!isSyncTask(task) || task.getId() == null) continue;
            String group = trimOrNull(task.getTaskGroupName());
            result.put(task.getId(), new SyncTaskContent(
                    trimOrNull(task.getTaskName()),
                    trimOrNull(task.getTaskDesc()),
                    parseJson(task.getSyncConfigJson()),
                    group != null ? group : workflowTaskGroup,
                    normalizeFlag(task.getDolphinFlag()),
                    task.getRetryTimes(),
                    task.getRetryInterval(),
                    task.getTimeoutSeconds(),
                    task.getPriority()));
        }
        return result;
    }

    private static Map<Long, SyncTaskContent> snapshotSyncTasks(String snapshotJson) {
        if (!StringUtils.hasText(snapshotJson)) return Map.of();
        try {
            JsonNode list = JSON.readTree(snapshotJson).get("taskDefinitionList");
            if (list == null || !list.isArray()) return Map.of();
            Map<Long, SyncTaskContent> result = new LinkedHashMap<>();
            for (JsonNode node : list) {
                if (!isSyncNodeType(node.path("nodeType").asText(""))) continue;
                JsonNode meta = node.path("xPlatformTaskMeta");
                long taskId = meta.path("taskId").asLong(-1L);
                if (taskId <= 0) continue;
                JsonNode syncConfig = meta.get("syncConfig");
                result.put(taskId, new SyncTaskContent(
                        textOrNull(node.get("taskName")),
                        textOrNull(node.get("description")),
                        syncConfig != null && !syncConfig.isNull() ? syncConfig : null,
                        textOrNull(node.get("taskGroupName")),
                        normalizeFlag(textOrNull(node.get("flag"))),
                        intOrNull(node.get("failRetryTimes")),
                        intOrNull(node.get("failRetryInterval")),
                        intOrNull(node.get("timeout")),
                        intOrNull(node.get("taskPriority"))));
            }
            return result;
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private static JsonNode parseJson(String raw) {
        if (!StringUtils.hasText(raw)) return null;
        try {
            JsonNode node = JSON.readTree(raw);
            return node != null && !node.isNull() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private static String trimOrNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static String textOrNull(JsonNode node) {
        return node == null || node.isNull() ? null : trimOrNull(node.asText(null));
    }

    private static Integer intOrNull(JsonNode node) {
        return node != null && node.isIntegralNumber() ? node.intValue() : null;
    }

    private static String normalizeFlag(String flag) {
        String trimmed = trimOrNull(flag);
        return trimmed == null ? "YES" : trimmed.toUpperCase(Locale.ROOT);
    }
}
