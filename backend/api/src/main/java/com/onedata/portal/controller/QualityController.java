package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireAuth;
import com.onedata.portal.dto.PageResult;
import com.onedata.portal.dto.Result;
import com.onedata.portal.service.quality.TableQualityService;
import com.onedata.portal.service.quality.TableQualityService.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/quality")
@RequiredArgsConstructor
public class QualityController {
    private final TableQualityService quality;

    @RequireAuth
    @GetMapping("/summary")
    public Result<Dashboard> summary() {
        return Result.success(quality.dashboard());
    }

    @RequireAuth
    @GetMapping("/rules")
    public Result<PageResult<Rule>> rules(@RequestParam(required = false) String keyword,
            @RequestParam(required = false) String strength, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.success(quality.listRules(keyword, strength, page, size));
    }

    @RequireAuth
    @GetMapping("/results")
    public Result<PageResult<Run>> results(@RequestParam(required = false) String keyword,
            @RequestParam(required = false) Long tableId, @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "7") int days,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return Result.success(quality.listResults(keyword, tableId, status, days, page, size));
    }
}
