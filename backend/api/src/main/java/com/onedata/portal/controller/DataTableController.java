package com.onedata.portal.controller;

import com.onedata.portal.service.SpaceAccessService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.onedata.auth.annotation.RequireAuth;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.service.OperationAuditService;
import com.onedata.portal.dto.ColumnValueProfile;
import com.onedata.portal.dto.PageResult;
import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.TableAccessStats;
import com.onedata.portal.dto.TableDetailResponse;
import com.onedata.portal.dto.TableFreshnessRequest;
import com.onedata.portal.dto.TableFreshnessResponse;
import com.onedata.portal.dto.TableOption;
import com.onedata.portal.dto.TablePartitionInfo;
import com.onedata.portal.dto.TableProfileDtos;
import com.onedata.portal.dto.TableRelatedLineageResponse;
import com.onedata.portal.dto.TableRelatedTasksResponse;
import com.onedata.portal.dto.TableSearchResult;
import com.onedata.portal.dto.TableStatistics;
import com.onedata.portal.entity.DataField;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.TableFreshnessResult;
import com.onedata.portal.entity.TableStatisticsHistory;
import com.onedata.portal.service.DataTableMetadataSyncService;
import com.onedata.portal.service.DataTableQueryService;
import com.onedata.portal.service.DataTableService;
import com.onedata.portal.service.TableProfileService;
import com.onedata.portal.service.freshness.TableFreshnessService;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 数据表管理 Controller。
 *
 * <p>仅负责请求绑定、鉴权注解、HTTP 响应组装与 {@code try/catch → Result} 映射； 表生命周期、Doris 只读查询与元数据同步/稽核等业务编排已下沉到
 * {@link DataTableService}、{@link DataTableQueryService}、{@link DataTableMetadataSyncService}。
 */
@RestController
@RequestMapping("/v1/tables")
@RequiredArgsConstructor
public class DataTableController {

    private final SpaceAccessService spaces;

    private final DataTableService dataTableService;
    private final DataTableQueryService dataTableQueryService;
    private final DataTableMetadataSyncService dataTableMetadataSyncService;
    private final TableFreshnessService tableFreshnessService;
    private final com.onedata.portal.service.backup.SpaceBackupService spaceBackupService;
    private final TableProfileService tableProfileService;

    /** 分页查询表列表 */
    @GetMapping
    public Result<PageResult<DataTable>> list(
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String layer,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String sortField,
            @RequestParam(required = false) String sortOrder,
            @RequestParam(required = false) Long clusterId) {
        Page<DataTable> page =
                dataTableService.list(
                        pageNum, pageSize, layer, keyword, sortField, sortOrder, clusterId);
        return Result.success(PageResult.of(page.getTotal(), page.getRecords()));
    }

    /** 获取所有数据库列表（用于左侧导航） */
    @GetMapping("/databases")
    public Result<List<String>> listDatabases(@RequestParam(required = false) Long clusterId) {
        List<String> databases = dataTableService.listDatabases(clusterId);
        return Result.success(databases);
    }

    /** 根据数据库获取表列表（包含统计信息） */
    @GetMapping("/by-database")
    public Result<List<DataTable>> listByDatabase(
            @RequestParam String database,
            @RequestParam(required = false) String sortField,
            @RequestParam(required = false) String sortOrder,
            @RequestParam(required = false) Long clusterId) {
        List<DataTable> tables =
                dataTableService.listByDatabase(database, sortField, sortOrder, clusterId);
        return Result.success(tables);
    }

    @RequireAuth
    @GetMapping("/search")
    public Result<List<TableSearchResult>> search(@RequestParam String keyword) {
        return Result.success(dataTableQueryService.globalSearch(keyword));
    }

    /** 搜索用于下拉的表选项 */
    @GetMapping("/options")
    public Result<List<TableOption>> searchTableOptions(
            @RequestParam String keyword,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String layer,
            @RequestParam(required = false) String dbName,
            @RequestParam(required = false) Long clusterId) {
        return Result.success(
                dataTableService.searchTableOptions(keyword, limit, layer, dbName, clusterId));
    }

    /** 根据ID获取表详情 */
    @GetMapping("/{id}")
    public Result<DataTable> getById(@PathVariable Long id) {
        return Result.success(dataTableService.catalogEntry(dataTableService.requireVisible(id, null)));
    }

    /** 分享链接按访问者自己的数据库账号检查权限。 */
    @RequireAuth
    @GetMapping("/{id}/detail")
    public Result<TableDetailResponse> getDetail(@PathVariable Long id) {
        return dataTableQueryService.getDetail(id)
                .map(Result::success)
                .orElseThrow(() -> new ForbiddenException("无权查看"));
    }

    /** 表详情的备份状态：能看到这张表的人都可读，只有状态没有操作。 */
    @GetMapping("/{id}/backup-status")
    public Result<com.onedata.portal.dto.backup.DataBackupModels.TableBackupStatus> backupStatus(@PathVariable Long id) {
        return Result.success(spaceBackupService.tableStatus(dataTableService.requireVisible(id, null)));
    }

    /** 获取表字段 */
    @GetMapping("/{id}/fields")
    public Result<List<DataField>> getFields(@PathVariable Long id) {
        return Result.success(dataTableService.visibleFields(dataTableService.requireVisible(id, null)));
    }

    /** 新增字段 */
    @PostMapping("/{id}/fields")
    public Result<DataField> createField(
            @PathVariable Long id,
            @RequestBody DataField field,
            @RequestParam(required = false) Long clusterId) {
        spaces.requireTableWriter();
        dataTableService.requireVisible(id, clusterId);
        try {
            return Result.success(dataTableService.createField(id, field, clusterId));
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 更新字段 */
    @PutMapping("/{id}/fields/{fieldId}")
    public Result<DataField> updateField(
            @PathVariable Long id,
            @PathVariable Long fieldId,
            @RequestBody DataField field,
            @RequestParam(required = false) Long clusterId) {
        spaces.requireTableWriter();
        dataTableService.requireVisibleField(dataTableService.requireVisible(id, clusterId), fieldId);
        try {
            return Result.success(dataTableService.updateField(id, fieldId, field, clusterId));
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 删除字段 */
    @DeleteMapping("/{id}/fields/{fieldId}")
    public Result<Void> deleteField(
            @PathVariable Long id,
            @PathVariable Long fieldId,
            @RequestParam(required = false) Long clusterId) {
        spaces.requireTableWriter();
        dataTableService.requireVisibleField(dataTableService.requireVisible(id, clusterId), fieldId);
        try {
            dataTableService.deleteField(id, fieldId, clusterId);
            return Result.success();
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 获取表关联任务 */
    @GetMapping("/{id}/tasks")
    public Result<TableRelatedTasksResponse> getRelatedTasks(@PathVariable Long id) {
        dataTableService.requireVisible(id, null);
        return Result.success(dataTableService.getRelatedTasks(id));
    }

    /** 获取表上下游 */
    @GetMapping("/{id}/lineage")
    public Result<TableRelatedLineageResponse> getRelatedLineage(@PathVariable Long id) {
        dataTableService.requireVisible(id, null);
        return Result.success(dataTableService.getRelatedLineage(id));
    }

    /** 更新表 */
    @PutMapping("/{id}")
    public Result<DataTable> update(
            @PathVariable Long id,
            @RequestBody DataTable dataTable,
            @RequestParam(required = false) Long clusterId) {
        spaces.requireTableWriter();
        DataTable table = dataTableService.requireVisible(id, clusterId);
        if ((dataTable.getClusterId() != null && !dataTable.getClusterId().equals(table.getClusterId()))
                || (dataTable.getDbName() != null && !dataTable.getDbName().equals(table.getDbName()))) {
            throw new ForbiddenException("无权查看");
        }
        try {
            return Result.success(dataTableService.updateTable(id, dataTable, clusterId));
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 删除表 */
    @AuditOperation(category = OperationAuditService.CAT_TABLE, action = "TABLE_DELETE", objectType = "TABLE")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id, @RequestParam String confirmTableName) {
        prepareTableAudit(id);
        spaces.requireTableWriter();
        DataTable table = dataTableService.requireVisible(id, null);
        dataTableService.auditTableTarget(table);
        if (!DataTableService.isConfirmTableNameMatched(confirmTableName, table.getTableName())) {
            return Result.fail("确认失败：请输入正确的表名 " + table.getTableName());
        }
        dataTableService.delete(id);
        return Result.success();
    }

    /** 修改表注释（同时更新Doris和本地） */
    @RequireAuth
    @PutMapping("/{id}/comment")
    public Result<Void> updateTableComment(
            @PathVariable Long id,
            @RequestBody Map<String, String> body,
            @RequestParam(required = false) Long clusterId) {
        spaces.requireTableWriter();
        dataTableService.requireVisible(id, clusterId);
        try {
            dataTableService.updateTableComment(id, body.get("comment"), clusterId);
            return Result.success();
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 软删除表（重命名为 tableName_deprecated_时间戳） */
    @RequireAuth
    @AuditOperation(category = OperationAuditService.CAT_TABLE, action = "TABLE_SOFT_DELETE", objectType = "TABLE")
    @PostMapping("/{id}/soft-delete")
    public Result<Void> softDeleteTable(
            @PathVariable Long id,
            @RequestParam(required = false) Long clusterId,
            @RequestParam String confirmTableName) {
        prepareTableAudit(id);
        spaces.requireTableWriter();
        DataTable table = dataTableService.requireVisible(id, clusterId);
        dataTableService.auditTableTarget(table);
        try {
            dataTableService.softDeleteTable(id, clusterId, confirmTableName);
            return Result.success();
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 待删除表列表 */
    @RequireAuth
    @GetMapping("/pending-deletion")
    public Result<List<Map<String, Object>>> listPendingDeletion(
            @RequestParam(required = false) Long clusterId) {
        return Result.success(dataTableService.listPendingDeletionView(clusterId));
    }

    /** 恢复待删除表 */
    @RequireAuth
    @AuditOperation(category = OperationAuditService.CAT_TABLE, action = "TABLE_RESTORE", objectType = "TABLE")
    @PostMapping("/{id}/restore")
    public Result<DataTable> restoreTable(
            @PathVariable Long id, @RequestParam(required = false) Long clusterId,
            @RequestParam(required = false) String newName) {
        prepareTableAudit(id);
        spaces.requireTableWriter();
        DataTable table = dataTableService.requireVisible(id, clusterId);
        dataTableService.auditTableTarget(table);
        try {
            return Result.success(dataTableService.catalogEntry(dataTableService.restoreTable(id, clusterId, newName)));
        } catch (DataTableService.RestoreNameConflict e) {
            return Result.fail(409, e.getMessage());
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 立即物理删除表 */
    @RequireAuth
    @AuditOperation(category = OperationAuditService.CAT_TABLE, action = "TABLE_PURGE_NOW", objectType = "TABLE")
    @PostMapping("/{id}/purge-now")
    public Result<Void> purgeTableNow(
            @PathVariable Long id,
            @RequestParam(required = false) Long clusterId,
            @RequestParam String confirmTableName) {
        prepareTableAudit(id);
        spaces.requireTableWriter();
        DataTable table = dataTableService.requireVisible(id, clusterId);
        dataTableService.auditTableTarget(table);
        try {
            dataTableService.purgeTableNow(id, clusterId, confirmTableName);
            return Result.success();
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    private void prepareTableAudit(Long id) {
        OperationAuditContext.Handle audit = OperationAuditContext.active();
        if (audit == null) return;
        if (id != null && id > 0) audit.object("TABLE", String.valueOf(id), null);
        Long boundSpace = PrincipalContextHolder.spaceId();
        if (boundSpace != null && spaces.isMember(boundSpace)) {
            audit.space(boundSpace, spaces.verifiedSpaceName(boundSpace));
        }
    }

    /** 获取表在 Doris 中的统计信息 支持缓存机制，默认缓存5分钟 使用 forceRefresh=true 强制刷新 */
    @RequireAuth
    @GetMapping("/{id}/statistics")
    public Result<TableStatistics> getStatistics(
            @PathVariable Long id,
            @RequestParam(required = false) Long clusterId,
            @RequestParam(required = false, defaultValue = "false") boolean forceRefresh) {
        clusterId = dataTableService.requireVisible(id, clusterId).getClusterId();
        try {
            return Result.success(dataTableQueryService.getStatistics(id, clusterId, forceRefresh));
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 获取表访问统计（Doris 层面） */
    @RequireAuth
    @GetMapping("/{id}/access-stats")
    public Result<TableAccessStats> getAccessStats(
            @PathVariable Long id,
            @RequestParam(required = false) Long clusterId,
            @RequestParam(required = false, defaultValue = "30") Integer recentDays,
            @RequestParam(required = false, defaultValue = "14") Integer trendDays,
            @RequestParam(required = false, defaultValue = "5") Integer topUsers) {
        clusterId = dataTableService.requireVisible(id, clusterId).getClusterId();
        try {
            return Result.success(
                    dataTableQueryService.getAccessStats(
                            id, clusterId, recentDays, trendDays, topUsers));
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 获取数据库中所有表的统计信息 */

    /** 获取表的统计历史记录（最近N条） */
    @GetMapping("/{id}/statistics/history")
    public Result<List<TableStatisticsHistory>> getStatisticsHistory(
            @PathVariable Long id, @RequestParam(required = false, defaultValue = "30") int limit) {
        dataTableService.requireVisible(id, null);
        try {
            return Result.success(dataTableQueryService.getStatisticsHistory(id, limit));
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 获取表最近7天的统计历史 */

    /** 获取表最近30天的统计历史 */

    /** 获取表的建表语句（DDL） */
    @RequireAuth
    @GetMapping("/{id}/ddl")
    public Result<String> getTableDdl(
            @PathVariable Long id, @RequestParam(required = false) Long clusterId) {
        clusterId = dataTableService.requireVisibleSchema(id, clusterId).getClusterId();
        try {
            return Result.success(dataTableQueryService.getTableDdl(id, clusterId));
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 根据数据库与表名获取表的建表语句（DDL） */
    @RequireAuth
    @GetMapping("/ddl/by-name")
    public Result<String> getTableDdlByName(
            @RequestParam Long clusterId,
            @RequestParam String database,
            @RequestParam String tableName) {
        dataTableService.requireVisibleName(clusterId, database, tableName);
        try {
            return Result.success(
                    dataTableQueryService.getTableDdlByName(clusterId, database, tableName));
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 获取表的分区列表（分区名、范围、分桶、副本、大小、行数） */
    @RequireAuth
    @GetMapping("/{id}/partitions")
    public Result<List<TablePartitionInfo>> listPartitions(
            @PathVariable Long id, @RequestParam(required = false) Long clusterId) {
        clusterId = dataTableService.requireVisibleSchema(id, clusterId).getClusterId();
        try {
            return Result.success(dataTableQueryService.listPartitions(id, clusterId));
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 统计疑似枚举列的实测取值分布（智能元数据用于校验枚举，避免模型凭空编造取值） */
    @RequireAuth
    @GetMapping("/{id}/column-values")
    public Result<List<ColumnValueProfile>> profileEnumColumns(
            @PathVariable Long id, @RequestParam(required = false) Long clusterId) {
        clusterId = dataTableService.requireVisible(id, clusterId).getClusterId();
        try {
            return Result.success(dataTableQueryService.profileEnumColumns(id, clusterId));
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    // ---- 字段按需剖析（仅 API 与门户使用，固定当前空间 VIEWER 只读账号） ----

    @RequireAuth
    @GetMapping("/{id}/profile/options")
    public Result<TableProfileDtos.OptionsResponse> profileOptions(@PathVariable Long id) {
        return Result.success(tableProfileService.options(id));
    }

    @RequireAuth
    @PostMapping("/{id}/profile/preview")
    public Result<TableProfileDtos.PreviewResponse> profilePreview(
            @PathVariable Long id, @RequestBody TableProfileDtos.PreviewRequest request) {
        return Result.success(tableProfileService.preview(id, request));
    }

    @RequireAuth
    @PostMapping("/{id}/profile/run")
    public Result<TableProfileDtos.RunResponse> profileRun(
            @PathVariable Long id, @RequestBody TableProfileDtos.RunRequest request) {
        return Result.success(tableProfileService.run(id, request));
    }

    @RequireAuth
    @PostMapping("/{id}/profile/cancel")
    public Result<TableProfileDtos.CancelResponse> profileCancel(
            @PathVariable Long id, @RequestBody TableProfileDtos.CancelRequest request) {
        return Result.success(tableProfileService.cancel(id, request));
    }

    /** 预览表数据 */
    @RequireAuth
    @GetMapping("/{id}/preview")
    public Result<List<Map<String, Object>>> previewTableData(
            @PathVariable Long id,
            @RequestParam(required = false) Long clusterId,
            @RequestParam(defaultValue = "100") int limit) {
        clusterId = dataTableService.requireVisible(id, clusterId).getClusterId();
        try {
            return Result.success(dataTableQueryService.previewTableData(id, clusterId, limit));
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    @RequireAuth
    @PostMapping("/refresh")
    public Result<Long> refresh(@RequestParam Long clusterId, @RequestParam String database,
            @RequestParam String tableName) {
        return Result.success(dataTableMetadataSyncService.refreshVisible(clusterId, database, tableName));
    }

    /** 稽核/比对 Doris 元数据（只检查差异，不同步） */
    @PostMapping("/audit-metadata")
    public Result<Map<String, Object>> auditAllMetadata(
            @RequestParam(required = false) Long clusterId) {
        spaces.requireTableWriter();
        try {
            Map<String, Object> response = dataTableMetadataSyncService.auditAllMetadata(clusterId);
            boolean hasDifferences = Boolean.TRUE.equals(response.get("hasDifferences"));
            if (hasDifferences) {
                return Result.success(
                        response,
                        String.format("发现 %d 处差异，请确认后同步", response.get("totalDifferences")));
            }
            return Result.success(response, "元数据一致，无需同步");
        } catch (com.onedata.auth.exception.ForbiddenException e) {
            throw e;
        } catch (Exception e) {
            return Result.fail("元数据稽核失败: " + e.getMessage());
        }
    }

    /** 手动触发 Doris 元数据同步（全量同步） 建议先调用 audit-metadata 接口确认差异后再调用此接口 */
    @PostMapping("/sync-metadata")
    public Result<Map<String, Object>> syncAllMetadata(
            @RequestParam(required = false) Long clusterId) {
        spaces.requireTableWriter();
        try {
            Map<String, Object> response = dataTableMetadataSyncService.syncAll(clusterId);
            return respondSync(response, "元数据同步成功", "元数据同步完成，但存在部分错误", "元数据同步失败");
        } catch (com.onedata.auth.exception.ForbiddenException e) {
            throw e;
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 手动触发指定数据库的元数据同步 */
    @PostMapping("/sync-metadata/database/{database}")
    public Result<Map<String, Object>> syncDatabaseMetadata(
            @PathVariable String database, @RequestParam(required = false) Long clusterId) {
        spaces.requireTableWriter();
        try {
            Map<String, Object> response =
                    dataTableMetadataSyncService.syncDatabase(clusterId, database);
            return respondSync(response, "数据库元数据同步成功", "数据库元数据同步完成，但存在部分错误", "数据库元数据同步失败");
        } catch (com.onedata.auth.exception.ForbiddenException e) {
            throw e;
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 手动按库表名同步指定表的元数据，用于平台尚未有 tableId 的 Doris 表。 */
    @PostMapping("/sync-metadata/database/{database}/table/{tableName}")
    public Result<Map<String, Object>> syncTableMetadataByName(
            @PathVariable String database,
            @PathVariable String tableName,
            @RequestParam(required = false) Long clusterId) {
        spaces.requireTableWriter();
        try {
            Map<String, Object> response =
                    dataTableMetadataSyncService.syncTableByName(clusterId, database, tableName);
            return respondSync(response, "表元数据同步成功", "表元数据同步完成，但存在部分错误", "表元数据同步失败");
        } catch (com.onedata.auth.exception.ForbiddenException e) {
            throw e;
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 手动触发指定表的元数据同步 */
    @PostMapping("/{id}/sync-metadata")
    public Result<Map<String, Object>> syncTableMetadata(
            @PathVariable Long id, @RequestParam(required = false) Long clusterId) {
        spaces.requireTableWriter();
        try {
            Map<String, Object> response = dataTableMetadataSyncService.syncTable(id, clusterId);
            return respondSync(response, "表元数据同步成功", "表元数据同步完成，但存在部分错误", "表元数据同步失败");
        } catch (com.onedata.auth.exception.ForbiddenException e) {
            throw e;
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 按同步结果状态选择端点专属文案。失败结果同样以 {@code Result.success} 返回（保持现状）。 */
    private Result<Map<String, Object>> respondSync(
            Map<String, Object> response,
            String successMessage,
            String partialMessage,
            String failMessage) {
        String status = (String) response.get("status");
        if ("SUCCESS".equals(status)) {
            return Result.success(response, successMessage);
        }
        if ("PARTIAL".equals(status)) {
            return Result.success(response, partialMessage);
        }
        return Result.success(response, failMessage);
    }

    // ---- 数据新鲜度 ----

    /** 查询表的生效新鲜度契约与最近一次结果 */
    @RequireAuth
    @GetMapping("/{id}/freshness")
    public Result<TableFreshnessResponse> getFreshness(@PathVariable Long id) {
        dataTableService.requireVisibleSchema(id, null);
        try {
            return Result.success(tableFreshnessService.getFreshness(id));
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 保存（upsert）表级新鲜度契约 */
    @RequireAuth
    @PutMapping("/{id}/freshness")
    public Result<Map<String, Object>> saveFreshness(
            @PathVariable Long id, @RequestBody TableFreshnessRequest request) {
        spaces.requireTableWriter();
        dataTableService.requireVisibleSchema(id, null);
        try {
            tableFreshnessService.saveFreshness(
                    id, request, TableFreshnessService.currentOperator());
            Map<String, Object> result = new java.util.HashMap<>();
            result.put("success", true);
            return Result.success(result, "新鲜度契约保存成功");
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 删除表级新鲜度契约 */
    @RequireAuth
    @DeleteMapping("/{id}/freshness")
    public Result<Map<String, Object>> deleteFreshness(@PathVariable Long id) {
        spaces.requireTableWriter();
        dataTableService.requireVisible(id, null);
        try {
            tableFreshnessService.deleteFreshness(id);
            Map<String, Object> result = new java.util.HashMap<>();
            result.put("success", true);
            return Result.success(result, "新鲜度契约已删除");
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 新鲜度检查结果历史 */
    @RequireAuth
    @GetMapping("/{id}/freshness/history")
    public Result<List<TableFreshnessResult>> freshnessHistory(
            @PathVariable Long id, @RequestParam(defaultValue = "20") int limit) {
        dataTableService.requireVisibleSchema(id, null);
        try {
            return Result.success(tableFreshnessService.history(id, limit));
        } catch (Exception e) {
            return Result.fail(e.getMessage());
        }
    }
}
