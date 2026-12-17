package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireAuth;
import com.onedata.auth.annotation.RequireRole;
import com.onedata.portal.dto.Result;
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
    @PutMapping
    public Result<Integer> save(@RequestParam int days) {
        settings.save(days);
        return Result.success(days);
    }
}
