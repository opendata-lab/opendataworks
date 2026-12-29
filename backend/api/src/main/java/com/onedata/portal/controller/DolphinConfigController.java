package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.auth.annotation.RequireAuth;
import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.dto.Result;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.service.DolphinConfigService;
import com.onedata.portal.service.DolphinSchedulerService;
import com.onedata.portal.service.OperationAuditService;
import com.onedata.portal.service.dolphin.DolphinOpenApiClient;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/v1/settings/dolphin")
@RequiredArgsConstructor
public class DolphinConfigController {

    private final DolphinConfigService dolphinConfigService;
    private final DolphinOpenApiClient dolphinOpenApiClient;
    private final DolphinSchedulerService dolphinSchedulerService;

    @RequireAuth
    @RequireRole("admin")
    @PostMapping("/test")
    public Result<Boolean> testConnection(@RequestBody DolphinConfig config) {
        // Use the API client to test connection with the provided config
        // Pass the temporary config to the client method
        boolean success = dolphinOpenApiClient.testConnection(config);
        return Result.success(success);
    }

    @RequireRole("admin")
    @GetMapping("/configs")
    public Result<List<DolphinConfig>> listConfigs(
            @RequestParam(required = false) Boolean activeOnly) {
        return Result.success(dolphinConfigService.listAll(activeOnly));
    }

    @RequireRole("admin")
    @GetMapping("/configs/{id}")
    public Result<DolphinConfig> getById(@PathVariable Long id) {
        return Result.success(dolphinConfigService.getById(id));
    }

    @RequireAuth
    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SETTINGS, action = "DOLPHIN_CREATE", objectType = "DOLPHIN_CONFIG")
    @PostMapping("/configs")
    public Result<DolphinConfig> create(@RequestBody DolphinConfig config) {
        DolphinConfig created = dolphinConfigService.create(config);
        dolphinSchedulerService.clearProjectCodeCache();
        return Result.success(created);
    }

    @RequireAuth
    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SETTINGS, action = "DOLPHIN_UPDATE", objectType = "DOLPHIN_CONFIG")
    @PutMapping("/configs/{id}")
    public Result<DolphinConfig> update(@PathVariable Long id, @RequestBody DolphinConfig config) {
        DolphinConfig updated = dolphinConfigService.update(id, config);
        dolphinSchedulerService.clearProjectCodeCache();
        return Result.success(updated);
    }

    @RequireAuth
    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SETTINGS, action = "DOLPHIN_DELETE", objectType = "DOLPHIN_CONFIG")
    @DeleteMapping("/configs/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        dolphinConfigService.delete(id);
        dolphinSchedulerService.clearProjectCodeCache();
        return Result.success();
    }

    @RequireAuth
    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SETTINGS, action = "DOLPHIN_DEFAULT", objectType = "DOLPHIN_CONFIG")
    @PostMapping("/configs/{id}/default")
    public Result<Void> setDefault(@PathVariable Long id) {
        dolphinConfigService.setDefault(id);
        dolphinSchedulerService.clearProjectCodeCache();
        return Result.success();
    }

    @RequireAuth
    @RequireRole("admin")
    @PostMapping("/configs/{id}/test")
    public Result<Boolean> testSavedConnection(@PathVariable Long id) {
        return Result.success(dolphinSchedulerService.testConnection(id));
    }
}
