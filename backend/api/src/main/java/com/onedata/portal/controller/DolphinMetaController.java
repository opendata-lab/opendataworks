package com.onedata.portal.controller;

import com.onedata.portal.service.SpaceAccessService;
import com.onedata.portal.dto.DolphinAlertGroupOption;
import com.onedata.portal.dto.DolphinEnvironmentOption;
import com.onedata.portal.dto.Result;
import com.onedata.portal.service.DolphinSchedulerService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * DolphinScheduler 元数据/选项接口（用于前端表单下拉框）
 */
@RestController
@RequestMapping("/v1/dolphin")
@RequiredArgsConstructor
public class DolphinMetaController {

    private final SpaceAccessService spaces;

    private final DolphinSchedulerService dolphinSchedulerService;

    @GetMapping("/worker-groups")
    public Result<List<String>> listWorkerGroups(@RequestParam(required = false) Long dolphinConfigId,
            @RequestParam(required = false) Long workflowId,
            @RequestParam(required = false) Long spaceId) {
        var target = spaces.optionTarget(dolphinSchedulerService, spaceId, workflowId, dolphinConfigId);
        return Result.success(dolphinSchedulerService.listWorkerGroupsAtTarget(target));
    }

    @GetMapping("/tenants")
    public Result<List<String>> listTenants(@RequestParam(required = false) Long dolphinConfigId,
            @RequestParam(required = false) Long workflowId,
            @RequestParam(required = false) Long spaceId) {
        var target = spaces.optionTarget(dolphinSchedulerService, spaceId, workflowId, dolphinConfigId);
        return Result.success(dolphinSchedulerService.listTenantsAtTarget(target));
    }

    @GetMapping("/alert-groups")
    public Result<List<DolphinAlertGroupOption>> listAlertGroups(
            @RequestParam(required = false) Long dolphinConfigId,
            @RequestParam(required = false) Long workflowId,
            @RequestParam(required = false) Long spaceId) {
        var target = spaces.optionTarget(dolphinSchedulerService, spaceId, workflowId, dolphinConfigId);
        return Result.success(dolphinSchedulerService.listAlertGroupsAtTarget(target));
    }

    @GetMapping("/environments")
    public Result<List<DolphinEnvironmentOption>> listEnvironments(
            @RequestParam(required = false) Long dolphinConfigId,
            @RequestParam(required = false) Long workflowId,
            @RequestParam(required = false) Long spaceId) {
        // Admin config editor can inspect an environment before binding it to a space.
        var principal = com.onedata.auth.context.PrincipalContextHolder.getContext();
        if (spaceId == null && workflowId == null && dolphinConfigId != null
                && principal != null && principal.isAdmin())
            return Result.success(dolphinSchedulerService.listEnvironments(dolphinConfigId));
        var target = spaces.optionTarget(dolphinSchedulerService, spaceId, workflowId, dolphinConfigId);
        return Result.success(dolphinSchedulerService.listEnvironmentsAtTarget(target));
    }

    @PostMapping("/schedules/preview")
    public Result<List<String>> previewSchedule(@RequestBody SchedulePreviewRequest request,
            @RequestParam(required = false) Long dolphinConfigId,
            @RequestParam(required = false) Long workflowId,
            @RequestParam(required = false) Long spaceId) {
        var target = spaces.optionTarget(dolphinSchedulerService, spaceId, workflowId, dolphinConfigId);
        if (request == null || !StringUtils.hasText(request.getSchedule())) {
            return Result.fail("schedule is required");
        }
        return Result.success(dolphinSchedulerService.previewScheduleAtTarget(target, request.getSchedule()));
    }

    @Data
    public static class SchedulePreviewRequest {
        /**
         * schedule JSON string (startTime/endTime/timezoneId/crontab)
         */
        private String schedule;
    }
}
