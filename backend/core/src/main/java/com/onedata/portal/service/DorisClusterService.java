package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.MetadataSyncConfigRequest;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.datasource.model.ConnectionConfig;
import com.onedata.portal.service.datasource.model.DatasourceDescriptor;
import com.onedata.portal.util.JdbcUrlParts;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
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
    private final DataFieldMapper dataFieldMapper;
    private final DatasourceAdapterRegistry adapterRegistry;
    private final ApplicationEventPublisher events;

    /**
     * 查询所有集群
     */
    public List<DorisCluster> listAll() {
        return describe(dorisClusterMapper.selectList(
                new LambdaQueryWrapper<DorisCluster>()
                        .orderByDesc(DorisCluster::getIsDefault)
                        .orderByAsc(DorisCluster::getClusterName)));
    }

    /**
     * 根据ID获取集群
     */
    public DorisCluster getById(Long id) {
        return describe(dorisClusterMapper.selectById(id));
    }

    /**
     * 根据名称获取集群
     */
    public DorisCluster getByName(String name) {
        return dorisClusterMapper.selectOne(
                new LambdaQueryWrapper<DorisCluster>()
                        .eq(DorisCluster::getClusterName, name)
                        .last("LIMIT 1"));
    }

    /**
     * 按精确名称解析唯一数据源；不存在或匹配多个同名数据源时抛出明确错误。
     */
    public DorisCluster resolveUniqueByName(String name) {
        if (!StringUtils.hasText(name)) {
            throw new IllegalArgumentException("数据源名称不能为空");
        }
        String trimmed = name.trim();
        List<DorisCluster> matches = dorisClusterMapper.selectList(
                new LambdaQueryWrapper<DorisCluster>()
                        .eq(DorisCluster::getClusterName, trimmed));
        if (matches == null || matches.isEmpty()) {
            throw new IllegalArgumentException("数据源不存在: " + trimmed);
        }
        if (matches.size() > 1) {
            throw new IllegalArgumentException("数据源名称存在歧义，匹配到多个数据源: " + trimmed);
        }
        return describe(matches.get(0));
    }

    /**
     * 创建集群
     */
    @Transactional
    public DorisCluster create(DorisCluster cluster) {
        validate(cluster);
        ensureUniqueActiveEndpoint(cluster, null);
        handleDefaultFlag(cluster, null);
        if (cluster.getAutoSync() != null && cluster.getAutoSync() == 1) {
            cluster.setLastSyncTime(LocalDateTime.now());
        }
        try {
            dorisClusterMapper.insert(cluster);
        } catch (DuplicateKeyException e) {
            throw translateDuplicateEndpoint(cluster, null, e);
        }
        if (Integer.valueOf(1).equals(cluster.getAutoSync()) && "active".equals(cluster.getStatus())) {
            events.publishEvent(new MetadataRefresh(cluster.getId(), null, null, false));
        }
        log.info("Created Doris cluster: {}", cluster.getClusterName());
        return describe(cluster);
    }

    /**
     * 更新集群
     */
    @Transactional
    public DorisCluster update(Long id, DorisCluster cluster) {
        DorisCluster exists = dorisClusterMapper.selectById(id);
        if (exists == null) {
            throw new RuntimeException("Doris 集群不存在");
        }
        if (!StringUtils.hasText(cluster.getPassword())) {
            cluster.setPassword(exists.getPassword());
        }
        if (!StringUtils.hasText(cluster.getSourceType())) {
            cluster.setSourceType(exists.getSourceType());
        }
        if (cluster.getDatabaseName() == null) {
            cluster.setDatabaseName(exists.getDatabaseName());
        }
        Map<String, Object> options = cluster.getConnectionOptions() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(cluster.getConnectionOptions());
        if (exists.getConnectionOptions() != null
                && DatasourceAdapterRegistry.normalize(exists.getSourceType()).equals(
                        DatasourceAdapterRegistry.normalize(cluster.getSourceType()))) {
            for (DatasourceDescriptor.ConnectionField field
                    : adapterRegistry.require(cluster.getSourceType()).descriptor().getConnectionFields()) {
                if ("password".equals(field.getControl())
                        && (!options.containsKey(field.getKey()) || "".equals(options.get(field.getKey())))) {
                    if (exists.getConnectionOptions().containsKey(field.getKey())) {
                        options.put(field.getKey(), exists.getConnectionOptions().get(field.getKey()));
                    }
                }
            }
        }
        if (cluster.getConnectionOptions() == null && exists.getConnectionOptions() != null) {
            options.putAll(exists.getConnectionOptions());
        }
        cluster.setConnectionOptions(options);
        // 连接编辑不能覆盖采集页独立保存的配置。
        cluster.setAutoSync(exists.getAutoSync());
        cluster.setSyncCron(exists.getSyncCron());
        cluster.setLastSyncTime(exists.getLastSyncTime());
        validate(cluster);
        if (dorisClusterMapper.countSpaceBindings(id) > 0 && !sameEndpoint(exists, cluster))
            throw new BusinessException("已有空间引用该端点，不能修改地址");
        ensureUniqueActiveEndpoint(cluster, id);
        cluster.setId(id);
        handleDefaultFlag(cluster, id);
        // MyBatis-Plus 默认忽略 null 字段，连接更新不写采集配置，避免并发覆盖。
        cluster.setAutoSync(null);
        cluster.setSyncCron(null);
        cluster.setLastSyncTime(null);
        try {
            dorisClusterMapper.updateById(cluster);
        } catch (DuplicateKeyException e) {
            throw translateDuplicateEndpoint(cluster, id, e);
        }
        log.info("Updated Doris cluster: {}", cluster.getClusterName());
        return describe(dorisClusterMapper.selectById(id));
    }

    @Transactional
    public DorisCluster updateMetadataSyncConfig(Long id, MetadataSyncConfigRequest request) {
        DorisCluster existing = dorisClusterMapper.selectById(id);
        if (existing == null) throw new IllegalArgumentException("数据源不存在");
        Integer enabled = request.getAutoSync();
        if (enabled == null || (enabled != 0 && enabled != 1)) {
            throw new IllegalArgumentException("自动采集开关必须为 0 或 1");
        }
        String cron = request.getSyncCron() == null ? "" : request.getSyncCron().trim();
        if (enabled == 1 && !StringUtils.hasText(cron)) {
            throw new IllegalArgumentException("开启自动采集时必须配置 Cron");
        }
        if (StringUtils.hasText(cron)) {
            CronExpression.parse(cron);
        }
        LambdaUpdateWrapper<DorisCluster> update = new LambdaUpdateWrapper<DorisCluster>()
                .eq(DorisCluster::getId, id)
                .set(DorisCluster::getAutoSync, enabled)
                .set(DorisCluster::getSyncCron, cron);
        if (enabled == 1 && !Integer.valueOf(1).equals(existing.getAutoSync())) {
            update.set(DorisCluster::getLastSyncTime, LocalDateTime.now());
        }
        dorisClusterMapper.update(null, update);
        return describe(dorisClusterMapper.selectById(id));
    }

    /**
     * 删除集群：存在任务/工作流/批同步引用时拒绝删除；无引用时同事务逻辑删除字段与表元数据，保留权限中心历史且不清理远端托管登录。
     */
    @Transactional
    public void delete(Long id) {
        DorisCluster cluster = dorisClusterMapper.selectById(id);
        if (dorisClusterMapper.countSpaceBindings(id) > 0)
            throw new BusinessException("已有空间引用该端点，不能删除");
        ensureNoTaskReferences(null, id, cluster == null ? null : cluster.getClusterName());
        int deletedFields = dataFieldMapper.softDeleteByClusterId(id);
        int deletedTables = dataTableMapper.softDeleteByClusterId(id);
        dorisClusterMapper.deleteById(id);
        log.info("Deleted Doris cluster: {}, soft-deleted tables={}, fields={}", id, deletedTables, deletedFields);
    }

    void ensureNoTaskReferences(Long spaceId, Long clusterId, String clusterName) {
        if (clusterName != null) clusterName = clusterName.trim();
        Map<Long, String> refs = new LinkedHashMap<>();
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

    /**
     * 设置默认集群
     */
    @Transactional
    public void setDefault(Long id) {
        DorisCluster exists = dorisClusterMapper.selectById(id);
        if (exists == null) {
            throw new RuntimeException("Doris 集群不存在");
        }

        resetDefaultFlag(id);

        exists.setIsDefault(1);
        dorisClusterMapper.updateById(exists);
        log.info("Set default Doris cluster: {}", id);
    }

    private void validate(DorisCluster cluster) {
        if (cluster == null) {
            throw new IllegalArgumentException("Doris 集群不能为空");
        }
        if (!StringUtils.hasText(cluster.getClusterName())) {
            throw new RuntimeException("集群名称不能为空");
        }
        if (!StringUtils.hasText(cluster.getSourceType())) {
            cluster.setSourceType("DORIS");
        } else {
            cluster.setSourceType(cluster.getSourceType().trim().toUpperCase(Locale.ROOT));
        }
        if (StringUtils.hasText(cluster.getDatabaseName())) {
            cluster.setDatabaseName(cluster.getDatabaseName().trim());
        }
        adapterRegistry.validate(cluster.getSourceType(), ConnectionConfig.from(cluster));
        cluster.setFeHost(JdbcUrlParts.requireHost(cluster.getFeHost()));
        if (cluster.getPassword() == null) {
            cluster.setPassword("");
        }
        if (cluster.getIsDefault() == null) {
            cluster.setIsDefault(0);
        }
        if (!StringUtils.hasText(cluster.getStatus())) {
            cluster.setStatus("active");
        }
        if (cluster.getAutoSync() == null) {
            cluster.setAutoSync(1);
        }
        if (cluster.getAutoSync() == 1) {
            if (!StringUtils.hasText(cluster.getSyncCron())) {
                cluster.setSyncCron("0 0 2 * * ?");
            }
            try {
                CronExpression.parse(cluster.getSyncCron().trim());
            } catch (Exception e) {
                throw new RuntimeException("同步 Cron 表达式不合法: " + e.getMessage());
            }
            cluster.setSyncCron(cluster.getSyncCron().trim());
        } else if (StringUtils.hasText(cluster.getSyncCron())) {
            cluster.setSyncCron(cluster.getSyncCron().trim());
        }
    }

    private DorisCluster describe(DorisCluster cluster) {
        if (cluster != null) cluster.setTypeDefinition(adapterRegistry.definition(cluster.getSourceType()));
        return cluster;
    }
    private List<DorisCluster> describe(List<DorisCluster> clusters) {
        clusters.forEach(this::describe);
        return clusters;
    }

    private void handleDefaultFlag(DorisCluster cluster, Long currentId) {
        if (cluster.getIsDefault() != null && cluster.getIsDefault() == 1) {
            resetDefaultFlag(currentId);
        }
    }

    private void resetDefaultFlag(Long excludeId) {
        LambdaUpdateWrapper<DorisCluster> updateWrapper = new LambdaUpdateWrapper<DorisCluster>()
                .set(DorisCluster::getIsDefault, 0);
        if (excludeId != null) {
            updateWrapper.ne(DorisCluster::getId, excludeId);
        }
        dorisClusterMapper.update(null, updateWrapper);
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

    private void ensureUniqueActiveEndpoint(DorisCluster cluster, Long excludeId) {
        DorisCluster conflict = findActiveEndpointConflict(cluster, excludeId);
        if (conflict != null) {
            throw duplicateEndpointException(conflict, null);
        }
    }

    private RuntimeException translateDuplicateEndpoint(
            DorisCluster cluster, Long excludeId, DuplicateKeyException e) {
        DorisCluster conflict = findActiveEndpointConflict(cluster, excludeId);
        if (conflict != null) {
            return duplicateEndpointException(conflict, e);
        }
        if (isEndpointUniqueKeyViolation(e)) {
            return new BusinessException("已存在相同地址的数据源", e);
        }
        return e;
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

    private static BusinessException duplicateEndpointException(
            DorisCluster conflict, Throwable cause) {
        String name = conflict == null ? null : conflict.getClusterName();
        String message =
                StringUtils.hasText(name)
                        ? "已存在相同地址的数据源：" + name.trim()
                        : "已存在相同地址的数据源";
        return cause == null ? new BusinessException(message) : new BusinessException(message, cause);
    }

    private static boolean isEndpointUniqueKeyViolation(Throwable error) {
        Throwable cursor = error;
        while (cursor != null) {
            String message = cursor.getMessage();
            if (message != null
                    && (message.contains("uk_doris_cluster_active_endpoint")
                            || message.contains("uk_cluster_host_port"))) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }
}
