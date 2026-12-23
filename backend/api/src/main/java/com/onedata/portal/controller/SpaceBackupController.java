package com.onedata.portal.controller;

import com.onedata.portal.dto.PageResult;
import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.backup.DataBackupModels.*;
import com.onedata.portal.service.backup.SpaceBackupService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 空间管理员的备份记录（只读）。表详情的备份状态在 DataTableController（由它绑定 spaceId）。 */
@RestController
@RequestMapping("/v1")
@RequiredArgsConstructor
public class SpaceBackupController {
    private final SpaceBackupService service;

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
}
