package com.onedata.portal.controller;

import static com.onedata.portal.audit.OperationAuditContext.enrich;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.dto.PageResult;
import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.backup.DataBackupModels.*;
import com.onedata.portal.service.OperationAuditService;
import com.onedata.portal.service.backup.DataBackupService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 平台级 Doris 数据备份管理 Controller（仅平台管理员可访问） */
@RestController
@RequestMapping("/v1/data-backup")
@RequiredArgsConstructor
public class DataBackupController {

    private final DataBackupService dataBackupService;
    private final com.onedata.portal.service.backup.RestoreService restoreService;

    @RequireRole("admin")
    @GetMapping("/settings")
    public Result<SettingsResponse> getSettings() {
        return Result.success(dataBackupService.getSettings());
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SETTINGS, action = "SETTINGS_UPDATE", objectType = "BACKUP")
    @PutMapping("/settings")
    public Result<SettingsResponse> updateSettings(@RequestBody SettingsRequest request) {
        enrich(h -> h.target(null, "数据备份"));
        var saved = dataBackupService.updateSettings(request);
        enrich(h -> h.putSummary("minioConfigName", saved.minioConfigName())
                .putSummary("retentionWeeks", saved.retentionWeeks()).putSummary("fullWeekday", saved.fullWeekday()));
        return Result.success(saved);
    }

    @RequireRole("admin")
    @GetMapping("/scopes")
    public Result<List<ScopeResponse>> listScopes(@RequestParam(required = false) Long clusterId) {
        return Result.success(dataBackupService.listScopes(clusterId));
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SETTINGS, action = "BACKUP_SCOPE_SAVE", objectType = "BACKUP")
    @PutMapping("/scopes")
    public Result<ScopeResponse> saveScope(@RequestBody ScopeRequest request) {
        enrich(h -> h.target(null, "备份范围"));
        var saved = dataBackupService.saveScope(request);
        enrich(h -> h.target(saved.id(), "备份范围").putSummary("clusterName", saved.clusterName())
                .putSummary("backupMode", saved.mode()).putSummary("enabled", saved.enabled()));
        return Result.success(saved);
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SETTINGS, action = "BACKUP_SCOPE_DELETE", objectType = "BACKUP")
    @DeleteMapping("/scopes/{id}")
    public Result<Void> removeScope(@PathVariable Long id) {
        enrich(h -> h.target(id, "备份范围"));
        dataBackupService.removeScope(id);
        return Result.success();
    }

    @RequireRole("admin")
    @GetMapping("/runs")
    public Result<PageResult<RunResponse>> listRuns(
            @RequestParam(required = false) Long clusterId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.success(dataBackupService.listRuns(clusterId, status, keyword, page, size));
    }

    @RequireRole("admin")
    @GetMapping("/runs/{id}")
    public Result<RunDetailResponse> getRunDetail(@PathVariable Long id) {
        return Result.success(dataBackupService.getRunDetail(id));
    }

    /** 需要人工处理的恢复：平台管理员按手册核实后解除保护、恢复调度。 */
    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SETTINGS, action = "BACKUP_RESOLVE", objectType = "BACKUP")
    @PostMapping("/runs/{id}/resolve")
    public Result<Void> resolveRestore(@PathVariable Long id) {
        enrich(h -> h.target(id, "恢复处理"));
        restoreService.resolveAttention(id);
        return Result.success();
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SETTINGS, action = "BACKUP_RUN", objectType = "BACKUP")
    @PostMapping("/scopes/{id}/run")
    public Result<RunResponse> runNow(@PathVariable Long id) {
        enrich(h -> h.target(id, "备份范围"));
        var run = dataBackupService.runNow(id);
        enrich(h -> h.putSummary("runId", run.id()));
        return Result.success(run);
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SETTINGS, action = "BACKUP_RETRY", objectType = "BACKUP")
    @PostMapping("/runs/{id}/retry")
    public Result<RunResponse> retryRun(@PathVariable Long id) {
        enrich(h -> h.target(id, "备份重试"));
        var run = dataBackupService.retryRun(id);
        enrich(h -> h.putSummary("runId", run.id()));
        return Result.success(run);
    }
}
