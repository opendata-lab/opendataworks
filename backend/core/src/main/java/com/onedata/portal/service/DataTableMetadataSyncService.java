package com.onedata.portal.service;

import com.onedata.portal.dto.TableLocation;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.MetadataSyncHistory;
import com.onedata.portal.entity.SpaceDatasource;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;



/**
 * 数据表元数据同步 / 稽核编排服务。
 *
 * <p>承接控制器下沉的稽核与同步编排：数据源前置校验、同步历史记录、响应组装与附加字段。
 * 保留原有「同步调用异常被捕获并记录为 FAIL 结果后仍返回」的语义；仅 clusterId / 数据源
 * 前置校验以异常表达，由控制器薄 {@code try/catch} 映射为 {@code Result}。返回响应 Map，
 * 控制器据 {@code status}（或稽核差异）选择端点专属文案。
 */
@Service
@RequiredArgsConstructor
public class DataTableMetadataSyncService {

    private final SpaceAccessService spaces;

    private final DorisMetadataSyncService dorisMetadataSyncService;
    private final MetadataSyncHistoryService metadataSyncHistoryService;
    private final DorisClusterService dorisClusterService;
    private final DataTableService dataTableService;
    private final DatasourceSubjectAccessService access;

    public Long refreshVisible(Long clusterId, String database, String tableName) {
        Map<String, Object> sync = syncTableByName(clusterId, database, tableName);
        if (!Boolean.TRUE.equals(sync.get("success")) || sync.get("tableId") == null) {
            throw new IllegalArgumentException("刷新失败，请联系管理员检查采集记录");
        }
        return (Long) sync.get("tableId");
    }

    /**
     * 稽核/比对 Doris 元数据（只检查差异，不同步）。
     */
    public Map<String, Object> auditAllMetadata(Long clusterId) {
        requireCluster(clusterId);
        DorisMetadataSyncService.AuditResult result = DatasourceSubjectAccessService.collect(access.source(clusterId),
                    () -> dorisMetadataSyncService.auditAllMetadata(clusterId));

        Map<String, Object> response = new HashMap<>();
        response.put("hasDifferences", result.hasDifferences());
        response.put("totalDifferences", result.getTotalDifferences());
        response.put("statisticsSynced", result.getStatisticsSynced());
        response.put("differences", result.getTableDifferences());
        response.put("errors", result.getErrors());
        response.put("auditTime", LocalDateTime.now());
        return response;
    }

    /**
     * 全量同步元数据。
     */
    public Map<String, Object> syncAll(Long clusterId) {
        DorisCluster cluster = requireCluster(clusterId);

        var source = access.source(cluster.getId());
        LocalDateTime startedAt = LocalDateTime.now();
        DorisMetadataSyncService.SyncResult result;
        try {
            result = DatasourceSubjectAccessService.collect(source,
                    () -> dorisMetadataSyncService.syncAllMetadata(clusterId));
        } catch (Exception e) {
            result = new DorisMetadataSyncService.SyncResult();
            result.addError("元数据同步失败: " + e.getMessage());
        }

        MetadataSyncHistory history = recordManual(cluster, source, "all", null, startedAt, result);
        return buildSyncResponse(result, history);
    }

    /**
     * 同步指定数据库的元数据。
     */
    public Map<String, Object> syncDatabase(Long clusterId, String database) {
        DorisCluster cluster = requireCluster(clusterId);
        if (!access.databases(clusterId).contains(database)) throw new ForbiddenException("无权刷新该库");

        var source = access.source(cluster.getId());
        LocalDateTime startedAt = LocalDateTime.now();
        DorisMetadataSyncService.SyncResult result;
        try {
            result = DatasourceSubjectAccessService.collect(source,
                    () -> dorisMetadataSyncService.syncDatabase(clusterId, database, null));
        } catch (Exception e) {
            result = new DorisMetadataSyncService.SyncResult();
            result.addError("数据库元数据同步失败: " + e.getMessage());
        }

        MetadataSyncHistory history = recordManual(cluster, source, "database", database, startedAt,
                result);
        Map<String, Object> response = buildSyncResponse(result, history);
        response.put("database", database);
        return response;
    }

    /**
     * 按库表名同步指定表的元数据，用于平台尚未有 tableId 的 Doris 表。
     */
    public Map<String, Object> syncTableByName(Long clusterId, String database, String tableName) {
        DorisCluster cluster = requireCluster(clusterId);
        if (!access.isVisible(clusterId, database, tableName)) throw new ForbiddenException("无权刷新该表");

        var source = access.source(cluster.getId());
        LocalDateTime startedAt = LocalDateTime.now();
        DorisMetadataSyncService.SyncResult result;
        try {
            result = DatasourceSubjectAccessService.collect(source,
                    () -> dorisMetadataSyncService.syncTable(clusterId, database, tableName));
        } catch (Exception e) {
            result = new DorisMetadataSyncService.SyncResult();
            result.addError("表元数据同步失败: " + e.getMessage());
        }

        String scopeTarget = database + "." + tableName;
        MetadataSyncHistory history = recordManual(cluster, source, "table", scopeTarget, startedAt,
                result);
        Map<String, Object> response = buildSyncResponse(result, history);
        DataTable syncedTable = dataTableService.getByDbAndTableName(clusterId, database, tableName);
        response.put("database", database);
        response.put("tableName", tableName);
        response.put("tableId", syncedTable != null ? syncedTable.getId() : null);
        return response;
    }

    /**
     * 同步指定表（按表 ID）的元数据。
     */
    public Map<String, Object> syncTable(Long id, Long clusterId) {
        DataTable table = dataTableService.requireVisibleSchema(id, clusterId);
        if (table == null) {
            throw new RuntimeException("表不存在");
        }
        Long actualClusterId = clusterId != null ? clusterId : table.getClusterId();
        DorisCluster cluster = requireCluster(actualClusterId);

        TableLocation location = dataTableService.requireTableLocation(table);
        String database = location.getDatabase();
        String actualTableName = location.getTableName();

        var source = access.source(cluster.getId());
        LocalDateTime startedAt = LocalDateTime.now();
        DorisMetadataSyncService.SyncResult result;
        try {
            result = DatasourceSubjectAccessService.collect(source,
                    () -> dorisMetadataSyncService.syncTable(actualClusterId, database, actualTableName));
        } catch (Exception e) {
            result = new DorisMetadataSyncService.SyncResult();
            result.addError("表元数据同步失败: " + e.getMessage());
        }

        String scopeTarget = database + "." + actualTableName;
        MetadataSyncHistory history = recordManual(cluster, source, "table", scopeTarget, startedAt,
                result);
        Map<String, Object> response = buildSyncResponse(result, history);
        response.put("database", database);
        response.put("tableName", actualTableName);
        return response;
    }

    private MetadataSyncHistory recordManual(DorisCluster cluster, SpaceDatasource source,
            String scope, String target, LocalDateTime startedAt, DorisMetadataSyncService.SyncResult result) {
        if (ComputeSourceService.isDoris(cluster.getSourceType()))
            return metadataSyncHistoryService.record(cluster, "manual", scope, target, startedAt, result);
        return metadataSyncHistoryService.record(cluster, source.getId(), "manual", scope, target, startedAt, result);
    }

    /** 平台管理员对 Doris 计算源执行元数据稽核（使用平台账号）。 */
    public Map<String, Object> auditComputeSource(DorisCluster cluster) {
        requireActiveComputeSource(cluster);
        Long clusterId = cluster.getId();
        DorisMetadataSyncService.AuditResult result = DatasourceSubjectAccessService.platform(clusterId,
                () -> dorisMetadataSyncService.auditAllMetadata(clusterId));

        Map<String, Object> response = new HashMap<>();
        response.put("hasDifferences", result.hasDifferences());
        response.put("totalDifferences", result.getTotalDifferences());
        response.put("statisticsSynced", result.getStatisticsSynced());
        response.put("differences", result.getTableDifferences());
        response.put("errors", result.getErrors());
        response.put("auditTime", LocalDateTime.now());
        return response;
    }

    /** 平台管理员对 Doris 计算源执行全量同步（使用平台账号）。 */
    public Map<String, Object> syncComputeSourceAll(DorisCluster cluster) {
        requireActiveComputeSource(cluster);
        Long clusterId = cluster.getId();
        LocalDateTime startedAt = LocalDateTime.now();
        DorisMetadataSyncService.SyncResult result;
        try {
            result = DatasourceSubjectAccessService.platform(clusterId,
                    () -> dorisMetadataSyncService.syncAllMetadata(clusterId));
        } catch (Exception e) {
            result = new DorisMetadataSyncService.SyncResult();
            result.addError("元数据同步失败: " + e.getMessage());
        }
        MetadataSyncHistory history = metadataSyncHistoryService.record(cluster, "manual", "all", null, startedAt, result);
        return buildSyncResponse(result, history);
    }

    /** 平台管理员对 Doris 计算源执行指定数据库同步（使用平台账号）。 */
    public Map<String, Object> syncComputeSourceDatabase(DorisCluster cluster, String database) {
        requireActiveComputeSource(cluster);
        Long clusterId = cluster.getId();
        LocalDateTime startedAt = LocalDateTime.now();
        DorisMetadataSyncService.SyncResult result;
        try {
            result = DatasourceSubjectAccessService.platform(clusterId,
                    () -> dorisMetadataSyncService.syncDatabase(clusterId, database, null));
        } catch (Exception e) {
            result = new DorisMetadataSyncService.SyncResult();
            result.addError("数据库元数据同步失败: " + e.getMessage());
        }
        MetadataSyncHistory history = metadataSyncHistoryService.record(cluster, "manual", "database", database, startedAt, result);
        Map<String, Object> response = buildSyncResponse(result, history);
        response.put("database", database);
        return response;
    }

    /** 平台管理员对 Doris 计算源执行指定表同步（使用平台账号）。 */
    public Map<String, Object> syncComputeSourceTableByName(DorisCluster cluster, String database, String tableName) {
        requireActiveComputeSource(cluster);
        Long clusterId = cluster.getId();
        LocalDateTime startedAt = LocalDateTime.now();
        DorisMetadataSyncService.SyncResult result;
        try {
            result = DatasourceSubjectAccessService.platform(clusterId,
                    () -> dorisMetadataSyncService.syncTable(clusterId, database, tableName));
        } catch (Exception e) {
            result = new DorisMetadataSyncService.SyncResult();
            result.addError("表元数据同步失败: " + e.getMessage());
        }
        String scopeTarget = database + "." + tableName;
        MetadataSyncHistory history = metadataSyncHistoryService.record(cluster, "manual", "table", scopeTarget, startedAt, result);
        Map<String, Object> response = buildSyncResponse(result, history);
        DataTable syncedTable = dataTableService.getByDbAndTableName(clusterId, database, tableName);
        response.put("database", database);
        response.put("tableName", tableName);
        response.put("tableId", syncedTable != null ? syncedTable.getId() : null);
        return response;
    }

    private void requireActiveComputeSource(DorisCluster cluster) {
        if (cluster == null || !ComputeSourceService.isDoris(cluster.getSourceType())) {
            throw new IllegalArgumentException("计算源不存在");
        }
        if (!"active".equals(cluster.getStatus())) {
            throw new IllegalArgumentException("计算源已停用");
        }
    }

    private DorisCluster requireCluster(Long clusterId) {
        spaces.requireTableWriter();
        if (clusterId == null) {
            throw new RuntimeException("请指定数据源");
        }
        DorisCluster cluster = dorisClusterService.getById(clusterId);
        if (cluster == null) {
            throw new RuntimeException("未找到指定数据源: " + clusterId);
        }
        if (!"active".equals(cluster.getStatus())) {
            throw new IllegalArgumentException("数据源已停用");
        }
        return cluster;
    }

    private Map<String, Object> buildSyncResponse(DorisMetadataSyncService.SyncResult result, MetadataSyncHistory history) {
        Map<String, Object> response = new HashMap<>();
        response.put("success", "SUCCESS".equals(result.getStatus()));
        response.put("status", result.getStatus());
        response.put("syncRunId", history != null ? history.getId() : null);
        response.put("newTables", result.getNewTables());
        response.put("updatedTables", result.getUpdatedTables());
        response.put("deletedTables", result.getDeletedTables());
        response.put("blockedDeletedTables", result.getBlockedDeletedTables());
        response.put("newFields", result.getNewFields());
        response.put("updatedFields", result.getUpdatedFields());
        response.put("deletedFields", result.getDeletedFields());
        response.put("inactivatedTables", result.getInactivatedTables());
        response.put("errors", result.getErrors());
        response.put("syncTime", LocalDateTime.now());
        return response;
    }
}
