package com.onedata.portal.controller;

import com.onedata.portal.dto.Result;
import com.onedata.portal.service.DolphinExecutionMapper;
import com.onedata.portal.service.PortalOverviewService;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 门户跨空间数据总览、运维概览与统一运行记录控制器。
 * 独立于强制单空间的 DataSpaceAdvice，由 PortalOverviewService 按范围严格鉴权。
 */
@RestController
@RequestMapping("/v1/portal")
@RequiredArgsConstructor
public class PortalOverviewController {

    private final PortalOverviewService portalOverviewService;

    @GetMapping("/overview/data")
    public Result<PortalOverviewService.DataOverview> getDataOverview() {
        return Result.success(portalOverviewService.getDataOverview());
    }

    @GetMapping("/overview/ops")
    public Result<PortalOverviewService.OpsOverview> getOpsOverview(
            @RequestParam(defaultValue = "current") String scope,
            @RequestParam(required = false) Long spaceId) {
        return Result.success(portalOverviewService.getOpsOverview(scope, spaceId));
    }

    @GetMapping("/runs")
    public Result<PortalOverviewService.PortalRunPage> listRuns(
            @RequestParam(defaultValue = "current") String scope,
            @RequestParam(required = false) Long spaceId,
            @RequestParam(required = false) Long workflowId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) Long ownerId,
            @RequestParam(required = false) Long runId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.success(portalOverviewService.listRuns(
                scope, spaceId, workflowId, status, parseDateTimeParam("from", from),
                parseDateTimeParam("to", to), ownerId, runId, page, size));
    }

    private static LocalDateTime parseDateTimeParam(String name, String raw) {
        if (!StringUtils.hasText(raw)) return null;
        LocalDateTime parsed = DolphinExecutionMapper.parseDateTime(raw);
        if (parsed == null) {
            throw new IllegalArgumentException("无效时间参数 " + name + ": " + raw);
        }
        return parsed;
    }
}
