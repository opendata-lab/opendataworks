package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.portal.dto.PageResult;
import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.backup.DataBackupModels.EstimateRequest;
import com.onedata.portal.dto.backup.DataBackupModels.EstimateResponse;
import com.onedata.portal.dto.backup.DataBackupModels.RunDetailResponse;
import com.onedata.portal.dto.backup.DataBackupModels.RunResponse;
import com.onedata.portal.dto.backup.DataBackupModels.ScopeRequest;
import com.onedata.portal.dto.backup.DataBackupModels.ScopeResponse;
import com.onedata.portal.dto.backup.DataBackupModels.SettingsRequest;
import com.onedata.portal.dto.backup.DataBackupModels.SettingsResponse;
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

    @RequireRole("admin")
    @GetMapping("/settings")
    public Result<SettingsResponse> getSettings() {
        return Result.success(dataBackupService.getSettings());
    }

    @RequireRole("admin")
    @PutMapping("/settings")
    public Result<SettingsResponse> updateSettings(@RequestBody SettingsRequest request) {
        return Result.success(dataBackupService.updateSettings(request));
    }

    @RequireRole("admin")
    @PostMapping("/estimate")
    public Result<EstimateResponse> estimate(@RequestBody(required = false) EstimateRequest request) {
        return Result.success(dataBackupService.estimate(request));
    }

    @RequireRole("admin")
    @GetMapping("/scopes")
    public Result<List<ScopeResponse>> listScopes(@RequestParam(required = false) Long clusterId) {
        return Result.success(dataBackupService.listScopes(clusterId));
    }

    @RequireRole("admin")
    @PutMapping("/scopes")
    public Result<ScopeResponse> saveScope(@RequestBody ScopeRequest request) {
        return Result.success(dataBackupService.saveScope(request));
    }

    @RequireRole("admin")
    @DeleteMapping("/scopes/{id}")
    public Result<Void> removeScope(@PathVariable Long id) {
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

    @RequireRole("admin")
    @PostMapping("/runs/{id}/retry")
    public Result<RunResponse> retryRun(@PathVariable Long id) {
        return Result.success(dataBackupService.retryRun(id));
    }
}
