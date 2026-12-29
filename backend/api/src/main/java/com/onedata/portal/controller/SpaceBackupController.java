package com.onedata.portal.controller;

import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.dto.PageResult;
import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.backup.DataBackupModels.*;
import com.onedata.portal.service.OperationAuditService;
import com.onedata.portal.service.backup.SpaceBackupService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 空间管理员的备份记录（只读）。表详情的备份状态在 DataTableController（由它绑定 spaceId）。 */
@RestController
@RequestMapping("/v1")
@RequiredArgsConstructor
public class SpaceBackupController {
    private final SpaceBackupService service;
    private final com.onedata.portal.service.backup.RestoreService restores;

    @GetMapping("/spaces/{spaceId}/data-backup/summary")
    public Result<SpaceSummaryResponse> summary(@PathVariable Long spaceId) {
        return Result.success(service.summary(spaceId));
    }

    @GetMapping("/spaces/{spaceId}/data-backup/runs")
    public Result<PageResult<RunResponse>> runs(
            @PathVariable Long spaceId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.success(service.runs(spaceId, status, keyword, page, size));
    }

    @GetMapping("/spaces/{spaceId}/data-backup/runs/{id}")
    public Result<RunDetailResponse> runDetail(@PathVariable Long spaceId, @PathVariable Long id) {
        return Result.success(service.runDetail(spaceId, id));
    }

    // ===== 恢复（空间管理员）=====

    @GetMapping("/spaces/{spaceId}/data-backup/restore-tables")
    public Result<java.util.List<RestoreTable>> restoreTables(@PathVariable Long spaceId) {
        return Result.success(restores.tables(spaceId));
    }

    @GetMapping("/spaces/{spaceId}/data-backup/restore-points")
    public Result<RestorePoints> restorePoints(@PathVariable Long spaceId, @RequestParam Long clusterId,
                                               @RequestParam String dbName, @RequestParam String tableName) {
        return Result.success(restores.points(spaceId, clusterId, dbName, tableName));
    }

    @PostMapping("/spaces/{spaceId}/data-backup/restore-preview")
    public Result<RestorePreview> restorePreview(@PathVariable Long spaceId, @RequestBody RestoreRequest body) {
        return Result.success(restores.preview(spaceId, body));
    }

    /** 只生成文本，平台不执行；DBA 用 ADMIN 账号恢复到自选库。 */
    @PostMapping("/spaces/{spaceId}/data-backup/manual-sql")
    public Result<ManualSql> manualSql(@PathVariable Long spaceId, @RequestParam String targetDb, @RequestBody RestoreRequest body) {
        return Result.success(restores.manualSql(spaceId, body, targetDb));
    }

    @AuditOperation(category = OperationAuditService.CAT_TABLE, action = "BACKUP_RESTORE_SUBMIT", objectType = "TABLE")
    @PostMapping("/spaces/{spaceId}/data-backup/restores")
    public Result<Long> restore(@PathVariable Long spaceId, @RequestBody RestoreRequest body) {
        return Result.success(restores.submit(spaceId, body));
    }
}
