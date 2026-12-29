package com.onedata.portal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.WorkflowVersion;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

/**
 * 判断工作流发布或版本回滚是否涉及 SeaTunnel 同步节点变更。
 */
final class SyncNodeChangeDetector {

    private static final ObjectMapper JSON = new ObjectMapper();

    private SyncNodeChangeDetector() {}

    static boolean isSyncNodeType(String nodeType) {
        return nodeType != null && BatchSyncConfigService.NODE_TYPE_SEATUNNEL.equalsIgnoreCase(nodeType.trim());
    }

    static boolean isSyncTask(DataTask task) {
        return task != null && isSyncNodeType(task.getDolphinNodeType());
    }

    static boolean hasAnySyncTask(Collection<DataTask> tasks) {
        return !CollectionUtils.isEmpty(tasks) && tasks.stream().anyMatch(SyncNodeChangeDetector::isSyncTask);
    }

    static Set<Long> syncTaskIds(Collection<DataTask> tasks) {
        if (CollectionUtils.isEmpty(tasks)) return Set.of();
        Set<Long> ids = new LinkedHashSet<>();
        for (DataTask task : tasks) {
            if (isSyncTask(task) && task.getId() != null) ids.add(task.getId());
        }
        return ids;
    }

    static Map<Long, JsonNode> snapshotSyncTasks(String snapshotJson) {
        if (!StringUtils.hasText(snapshotJson)) return Map.of();
        try {
            JsonNode list = JSON.readTree(snapshotJson).get("taskDefinitionList");
            if (list == null || !list.isArray()) return Map.of();
            Map<Long, JsonNode> result = new LinkedHashMap<>();
            for (JsonNode node : list) {
                if (!isSyncNodeType(node.path("nodeType").asText(""))) continue;
                long taskId = node.path("xPlatformTaskMeta").path("taskId").asLong(-1L);
                if (taskId > 0) result.put(taskId, node);
            }
            return result;
        } catch (Exception ex) {
            return Map.of();
        }
    }

    static boolean touchesSyncNodesOnPublish(
            DataWorkflow workflow, Collection<DataTask> boundTasks, WorkflowVersion lastPublished) {
        Set<Long> currentIds = syncTaskIds(boundTasks);
        boolean firstPublish = workflow == null
                || workflow.getLastPublishedVersionId() == null
                || workflow.getWorkflowCode() == null || workflow.getWorkflowCode() <= 0
                || "never".equalsIgnoreCase(workflow.getPublishStatus());
        if (firstPublish || lastPublished == null) {
            return !currentIds.isEmpty();
        }
        Set<Long> publishedIds = snapshotSyncTasks(lastPublished.getStructureSnapshot()).keySet();
        if (!currentIds.equals(publishedIds)) {
            return true;
        }
        LocalDateTime publishedAt = lastPublished.getCreatedAt();
        if (publishedAt == null || currentIds.isEmpty()) {
            return false;
        }
        return boundTasks.stream()
                .anyMatch(t -> isSyncTask(t) && t.getUpdatedAt() != null && t.getUpdatedAt().isAfter(publishedAt));
    }

    static boolean rollbackTouchesSyncNodes(String baselineSnapshot, String targetSnapshot) {
        return !snapshotSyncTasks(baselineSnapshot).equals(snapshotSyncTasks(targetSnapshot));
    }
}
