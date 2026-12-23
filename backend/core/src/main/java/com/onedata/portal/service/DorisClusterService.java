package com.onedata.portal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;



/**
 * Doris 集群配置服务
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DorisClusterService {

    private static final int MAX_REFERENCING_ITEMS = 10;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final DorisClusterMapper dorisClusterMapper;
    private final DataTableMapper dataTableMapper;
    private final DatasourceAdapterRegistry adapterRegistry;
    private final DatasourceSubjectAccessService access;

    DorisCluster endpoint(Long id) {
        return dorisClusterMapper.selectById(id);
    }

    public List<DorisCluster> listAll() {
        return access.active().values().stream().map(this::describe).toList();
    }

    public DorisCluster getById(Long id) {
        return describe(access.source(id));
    }

    public <T> T previewCollection(Long id, java.util.function.Function<String, T> preview) {
        return access.previewCollection(id, preview);
    }

    public DorisCluster getByName(String name) {
        return access.active().values().stream().filter(s -> s.getName().equals(name))
                .findFirst().map(this::describe).orElse(null);
    }

    public DorisCluster resolveUniqueByName(String name) {
        DorisCluster match = name == null ? null : getByName(name.trim());
        if (match == null) throw new IllegalArgumentException("当前空间数据源不存在: " + name);
        return match;
    }

    private DorisCluster describe(com.onedata.portal.entity.SpaceDatasource source) {
        var physical = endpoint(source.getClusterId());
        if (physical == null) throw new IllegalArgumentException("数据源不存在");
        var cluster = new DorisCluster();
        cluster.setId(physical.getId());
        cluster.setSourceType(physical.getSourceType());
        cluster.setFeHost(physical.getFeHost());
        cluster.setFePort(physical.getFePort());
        cluster.setDatabaseName(physical.getDatabaseName());
        cluster.setClusterName(source.getName());
        cluster.setIsDefault(source.getIsDefault());
        cluster.setStatus(source.getStatus());
        // HTTP 端口只在计算源上配置；空间数据源继承它。其他选项（如同步用户名）只用空间数据源自己的。
        Map<String, Object> options = new LinkedHashMap<>();
        if (source.getConnectionOptions() != null) options.putAll(source.getConnectionOptions());
        // 旧数据里空间数据源可能自带 HTTP 端口；以计算源为准，计算源没填就用默认值。
        options.remove(com.onedata.portal.service.datasource.adapters.doris.DorisAdapter.OPTION_FE_HTTP_PORT);
        Object httpPort = physical.getConnectionOptions() == null ? null
                : physical.getConnectionOptions().get(com.onedata.portal.service.datasource.adapters.doris.DorisAdapter.OPTION_FE_HTTP_PORT);
        if (httpPort != null) options.put(com.onedata.portal.service.datasource.adapters.doris.DorisAdapter.OPTION_FE_HTTP_PORT, httpPort);
        cluster.setConnectionOptions(options);
        cluster.setAutoSync(source.getAutoSync());
        cluster.setSyncCron(source.getSyncCron());
        cluster.setLastSyncTime(source.getLastSyncTime());
        cluster.setTypeDefinition(adapterRegistry.definition(cluster.getSourceType()));
        return cluster;
    }

    void ensureNoTaskReferences(Long spaceId, Long clusterId, String clusterName) {
        ensureNoTaskReferences(spaceId, clusterId, clusterName, null);
    }

    void ensureNoTaskReferences(Long spaceId, Long clusterId, String clusterName, Long spaceDatasourceId) {
        if (clusterName != null) clusterName = clusterName.trim();
        Map<Long, String> refs = new LinkedHashMap<>();
        if (spaceDatasourceId != null) {
            var directRefs = dorisClusterMapper.selectReferencingTasksBySpaceDatasource(spaceDatasourceId, spaceId);
            if (directRefs != null) {
                for (var ref : directRefs) {
                    if (ref != null && ref.taskId() != null) {
                        refs.putIfAbsent(ref.taskId(), formatTaskRef(ref.taskId(), ref.taskName(), ref.workflowName()));
                    }
                }
            }
        }
        var tableRefs = dorisClusterMapper.selectReferencingTasksByTableRelation(clusterId, spaceId);
        if (tableRefs != null) {
            for (var ref : tableRefs) {
                if (ref != null && ref.taskId() != null) {
                    refs.putIfAbsent(ref.taskId(), formatTaskRef(ref.taskId(), ref.taskName(), ref.workflowName()));
                }
            }
        }
        var batchSyncTasks = dorisClusterMapper.selectActiveBatchSyncTasks(spaceId);
        if (batchSyncTasks != null && !batchSyncTasks.isEmpty()) {
            List<Long> rawTableIds = dataTableMapper.selectAllIdsByClusterId(clusterId);
            Set<Long> clusterTableIds = rawTableIds == null ? Set.of() : new HashSet<>(rawTableIds);
            for (var task : batchSyncTasks) {
                if (task != null && task.taskId() != null && !refs.containsKey(task.taskId())
                        && batchSyncReferencesCluster(task.syncConfigJson(), clusterId, clusterName, clusterTableIds)) {
                    refs.put(task.taskId(), formatTaskRef(task.taskId(), task.taskName(), task.workflowName()));
                }
            }
        }
        if (refs.isEmpty()) return;
        List<String> all = new ArrayList<>(refs.values());
        List<String> shown = all.subList(0, Math.min(all.size(), MAX_REFERENCING_ITEMS));
        String dsLabel = StringUtils.hasText(clusterName) ? "「" + clusterName.trim() + "」" : "";
        String suffix = all.size() > MAX_REFERENCING_ITEMS ? " 等共 " + all.size() + " 个" : "";
        throw new BusinessException("无法删除数据源" + dsLabel + "：仍有任务/工作流引用该数据源或其下的表（"
                + String.join("、", shown) + suffix + "），请先解除引用后再删除");
    }

    private boolean batchSyncReferencesCluster(
            String syncConfigJson, Long clusterId, String clusterName, Set<Long> clusterTableIds) {
        if (!StringUtils.hasText(syncConfigJson)) return false;
        try {
            JsonNode root = JSON.readTree(syncConfigJson);
            return sideReferencesCluster(root.path("source"), clusterId, clusterName, clusterTableIds)
                    || sideReferencesCluster(root.path("target"), clusterId, clusterName, clusterTableIds);
        } catch (Exception e) {
            log.warn("Failed to parse sync_config_json for datasource {} check: {}", clusterId, e.getMessage());
            return false;
        }
    }

    private boolean sideReferencesCluster(
            JsonNode side, Long clusterId, String clusterName, Set<Long> clusterTableIds) {
        if (side == null || !side.isObject()) return false;
        JsonNode tid = side.get("tableId");
        if (tid != null && tid.canConvertToLong() && clusterTableIds.contains(tid.asLong())) return true;
        JsonNode cid = side.get("clusterId");
        if (cid != null && cid.canConvertToLong() && clusterId != null && clusterId.equals(cid.asLong())) return true;
        JsonNode ds = side.get("datasource");
        return clusterName != null && ds != null && ds.isTextual() && clusterName.equals(ds.asText().trim());
    }

    private static String formatTaskRef(Long taskId, String taskName, String workflowName) {
        String taskLabel = StringUtils.hasText(taskName) ? taskName.trim() : "#" + taskId;
        return StringUtils.hasText(workflowName)
                ? "工作流「" + workflowName.trim() + "」/任务「" + taskLabel + "」"
                : "任务「" + taskLabel + "」";
    }

    boolean sameEndpoint(DorisCluster stored, DorisCluster requested) {
        return stored.getSourceType().trim().equalsIgnoreCase(requested.getSourceType())
                && stored.getFeHost().trim().equalsIgnoreCase(requested.getFeHost())
                && stored.getFePort().equals(requested.getFePort())
                && effectiveEndpointDatabaseName(stored).equals(effectiveEndpointDatabaseName(requested));
    }

    Long reuseOrInsertEndpoint(DorisCluster endpoint) {
        DorisCluster match = findActiveEndpointConflict(endpoint, null);
        if (match != null) {
            // MySQL collation can equate different PostgreSQL database names.
            if (!sameEndpoint(dorisClusterMapper.selectById(match.getId()), endpoint))
                throw new BusinessException("连接地址与已有端点不一致，请核对连接库名");
            return match.getId();
        }
        endpoint.setClusterName("endpoint_" + java.util.UUID.randomUUID());
        endpoint.setUsername("");
        endpoint.setPassword("");
        endpoint.setStatus("inactive");
        endpoint.setAutoSync(0);
        endpoint.setIsDefault(0);
        dorisClusterMapper.insert(endpoint);
        return endpoint.getId();
    }

    private DorisCluster findActiveEndpointConflict(DorisCluster cluster, Long excludeId) {
        return dorisClusterMapper.findActiveEndpointConflict(
                cluster.getSourceType(),
                cluster.getFeHost(),
                cluster.getFePort(),
                effectiveEndpointDatabaseName(cluster),
                excludeId);
    }

    private String effectiveEndpointDatabaseName(DorisCluster cluster) {
        if (!requiresConnectionDatabase(cluster.getSourceType())) {
            return "";
        }
        return StringUtils.hasText(cluster.getDatabaseName())
                ? cluster.getDatabaseName().trim()
                : "";
    }

    private boolean requiresConnectionDatabase(String sourceType) {
        return adapterRegistry.require(sourceType).descriptor().getConnectionFields().stream()
                .anyMatch(field -> "databaseName".equals(field.getKey()) && field.isRequired());
    }

}
