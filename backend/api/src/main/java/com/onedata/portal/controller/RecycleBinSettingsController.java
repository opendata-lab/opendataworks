package com.onedata.portal.controller;

import static com.onedata.portal.audit.OperationAuditContext.enrich;

import com.onedata.auth.annotation.RequireAuth;
import com.onedata.auth.annotation.RequireRole;
import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.dto.Result;
import com.onedata.portal.service.OperationAuditService;
import com.onedata.portal.service.RecycleBinSettings;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/settings/recycle-bin")
@RequiredArgsConstructor
public class RecycleBinSettingsController {
    private final RecycleBinSettings settings;

    @RequireAuth
    @GetMapping
    public Result<Integer> get() {
        return Result.success(settings.retentionDays());
    }

    @RequireAuth
    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SETTINGS, action = "SETTINGS_UPDATE", objectType = "RECYCLE_BIN")
    @PutMapping
    public Result<Integer> save(@RequestParam int days) {
        enrich(h -> h.target(null, "回收站").putSummary("retentionDays", days));
        settings.save(days);
        return Result.success(days);
    }
}
