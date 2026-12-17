package com.onedata.portal.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.onedata.auth.annotation.RequireAuth;
import com.onedata.auth.annotation.RequireRole;
import com.onedata.portal.dto.MetadataSyncConfigRequest;
import com.onedata.portal.dto.PageResult;
import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.backup.SchemaBackupConfigRequest;
import com.onedata.portal.dto.backup.SchemaBackupItem;
import com.onedata.portal.dto.backup.SchemaBackupRestoreRequest;
import com.onedata.portal.dto.backup.SchemaBackupRestoreResponse;
import com.onedata.portal.dto.backup.SchemaBackupSnapshot;
import com.onedata.portal.dto.backup.SchemaBackupTriggerResponse;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.MetadataSyncHistory;
import com.onedata.portal.service.ComputeSourceService;
import com.onedata.portal.service.DataTableMetadataSyncService;
import com.onedata.portal.service.MetadataSyncHistoryService;
import com.onedata.portal.service.SchemaBackupService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 平台级 Doris 计算源管理 Controller */
@RestController
@RequestMapping("/v1/compute-sources")
@RequiredArgsConstructor
public class ComputeSourceController {

    private final ComputeSourceService computeSourceService;
    private final DataTableMetadataSyncService dataTableMetadataSyncService;
    private final MetadataSyncHistoryService metadataSyncHistoryService;
    private final SchemaBackupService schemaBackupService;
    private final com.onedata.portal.service.SpaceSourceCollectionService spaceSourceCollection;

    /** 元数据采集页：所有空间接入的 MySQL/PostgreSQL 数据源及最近一次采集。 */
    @RequireRole("admin")
    @GetMapping("/space-datasources")
    public Result<List<com.onedata.portal.service.SpaceSourceCollectionService.Status>> spaceDatasources() {
        return Result.success(spaceSourceCollection.all());
    }

    @RequireAuth
    @GetMapping("/options")
    public Result<List<ComputeSourceService.Option>> options() {
        return Result.success(computeSourceService.options());
    }

    @RequireRole("admin")
    @GetMapping
    public Result<List<DorisCluster>> list() {
        return Result.success(computeSourceService.list());
    }

    @RequireRole("admin")
    @GetMapping("/{id}")
    public Result<DorisCluster> getById(@PathVariable Long id) {
        return Result.success(computeSourceService.get(id));
    }

    @RequireRole("admin")
    @PostMapping
    public Result<DorisCluster> create(@RequestBody DorisCluster cluster) {
        return Result.success(computeSourceService.create(cluster));
    }

    @RequireRole("admin")
    @PutMapping("/{id}")
    public Result<DorisCluster> update(@PathVariable Long id, @RequestBody DorisCluster cluster) {
        return Result.success(computeSourceService.update(id, cluster));
    }

    @RequireRole("admin")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        computeSourceService.delete(id);
        return Result.success();
    }

    @RequireRole("admin")
    @PostMapping("/{id}/default")
    public Result<Void> setDefault(@PathVariable Long id) {
        computeSourceService.setDefault(id);
        return Result.success();
    }

    @RequireRole("admin")
    @PostMapping("/{id}/test")
    public Result<Boolean> testConnection(@PathVariable Long id) {
        return Result.success(computeSourceService.testConnection(id));
    }

    @RequireRole("admin")
    @GetMapping("/{id}/metadata-scope")
    public Result<Map<String, Object>> metadataScope(
            @PathVariable Long id, @RequestParam(required = false) String database) {
        return Result.success(computeSourceService.previewScope(id, database));
    }

    @RequireRole("admin")
    @PutMapping("/{id}/metadata-sync-config")
    public Result<DorisCluster> metadataSyncConfig(
            @PathVariable Long id, @Valid @RequestBody MetadataSyncConfigRequest request) {
        return Result.success(computeSourceService.updateMetadataSyncConfig(id, request));
    }

    @RequireRole("admin")
    @GetMapping("/{id}/sync-history")
    public Result<PageResult<MetadataSyncHistory>> listSyncHistory(
            @PathVariable Long id,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String triggerType) {
        computeSourceService.requireComputeSource(id);
        Page<MetadataSyncHistory> page = metadataSyncHistoryService.listByCluster(
                id, pageNum, pageSize, status, triggerType);
        return Result.success(PageResult.of(page.getTotal(), page.getRecords()));
    }

    @RequireRole("admin")
    @GetMapping("/{id}/sync-history/{runId}")
    public Result<MetadataSyncHistory> getSyncHistoryDetail(
            @PathVariable Long id, @PathVariable Long runId) {
        computeSourceService.requireComputeSource(id);
        MetadataSyncHistory history = metadataSyncHistoryService.getById(runId);
        if (history == null || !Objects.equals(history.getClusterId(), id)) {
            return Result.fail("同步记录不存在");
        }
        return Result.success(history);
    }

    @RequireRole("admin")
    @PostMapping("/{id}/audit-metadata")
    public Result<Map<String, Object>> auditMetadata(@PathVariable Long id) {
        DorisCluster cluster = computeSourceService.requireComputeSource(id);
        Map<String, Object> response = dataTableMetadataSyncService.auditComputeSource(cluster);
        boolean hasDifferences = Boolean.TRUE.equals(response.get("hasDifferences"));
        return hasDifferences
                ? Result.success(response, String.format("发现 %d 处差异，请确认后同步", response.get("totalDifferences")))
                : Result.success(response, "元数据一致，无需同步");
    }

    @RequireRole("admin")
    @PostMapping("/{id}/sync-metadata")
    public Result<Map<String, Object>> syncAllMetadata(@PathVariable Long id) {
        DorisCluster cluster = computeSourceService.requireComputeSource(id);
        return respondSync(dataTableMetadataSyncService.syncComputeSourceAll(cluster),
                "元数据同步成功", "元数据同步完成，但存在部分错误", "元数据同步失败");
    }

    @RequireRole("admin")
    @PostMapping("/{id}/sync-metadata/database/{database}")
    public Result<Map<String, Object>> syncDatabaseMetadata(
            @PathVariable Long id, @PathVariable String database) {
        DorisCluster cluster = computeSourceService.requireComputeSource(id);
        return respondSync(dataTableMetadataSyncService.syncComputeSourceDatabase(cluster, database),
                "数据库元数据同步成功", "数据库元数据同步完成，但存在部分错误", "数据库元数据同步失败");
    }

    @RequireRole("admin")
    @PostMapping("/{id}/sync-metadata/database/{database}/table/{tableName}")
    public Result<Map<String, Object>> syncTableMetadataByName(
            @PathVariable Long id, @PathVariable String database, @PathVariable String tableName) {
        DorisCluster cluster = computeSourceService.requireComputeSource(id);
        return respondSync(dataTableMetadataSyncService.syncComputeSourceTableByName(cluster, database, tableName),
                "表元数据同步成功", "表元数据同步完成，但存在部分错误", "表元数据同步失败");
    }

    @RequireRole("admin")
    @GetMapping("/{id}/schema-backups")
    public Result<List<SchemaBackupItem>> listSchemaBackups(@PathVariable Long id) {
        computeSourceService.requireComputeSource(id);
        return Result.success(schemaBackupService.listSchemaBackupItems(id));
    }

    @RequireRole("admin")
    @GetMapping("/{id}/schema-backups/{schema}")
    public Result<SchemaBackupItem> getSchemaBackup(
            @PathVariable Long id, @PathVariable String schema) {
        computeSourceService.requireComputeSource(id);
        return Result.success(schemaBackupService.getSchemaBackupItem(id, schema));
    }

    @RequireRole("admin")
    @PutMapping("/{id}/schema-backups/{schema}")
    public Result<SchemaBackupItem> saveSchemaBackup(
            @PathVariable Long id,
            @PathVariable String schema,
            @RequestBody SchemaBackupConfigRequest request) {
        computeSourceService.requireComputeSource(id);
        return Result.success(schemaBackupService.upsertConfig(id, schema, request));
    }

    @RequireRole("admin")
    @PostMapping("/{id}/schema-backups/{schema}/backup")
    public Result<SchemaBackupTriggerResponse> triggerSchemaBackup(
            @PathVariable Long id, @PathVariable String schema) {
        computeSourceService.requireComputeSource(id);
        return Result.success(schemaBackupService.triggerBackup(id, schema, "manual"));
    }

    @RequireRole("admin")
    @GetMapping("/{id}/schema-backups/{schema}/snapshots")
    public Result<List<SchemaBackupSnapshot>> listSnapshots(
            @PathVariable Long id, @PathVariable String schema) {
        computeSourceService.requireComputeSource(id);
        return Result.success(schemaBackupService.listSnapshots(id, schema));
    }

    @RequireRole("admin")
    @PostMapping("/{id}/schema-backups/{schema}/restore")
    public Result<SchemaBackupRestoreResponse> restoreSnapshot(
            @PathVariable Long id,
            @PathVariable String schema,
            @RequestBody SchemaBackupRestoreRequest request) {
        computeSourceService.requireComputeSource(id);
        return Result.success(schemaBackupService.restoreSnapshot(id, schema, request));
    }

    private Result<Map<String, Object>> respondSync(
            Map<String, Object> response,
            String successMessage,
            String partialMessage,
            String failMessage) {
        String status = (String) response.get("status");
        if ("SUCCESS".equals(status)) return Result.success(response, successMessage);
        if ("PARTIAL".equals(status)) return Result.success(response, partialMessage);
        return Result.success(response, failMessage);
    }
}
