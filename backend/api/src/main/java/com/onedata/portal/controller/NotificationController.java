package com.onedata.portal.controller;

import com.onedata.portal.dto.Result;
import com.onedata.portal.dto.portal.NotificationModels.*;
import com.onedata.portal.service.NotificationService;
import com.onedata.portal.service.PendingService;
import java.util.List;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/portal")
@RequiredArgsConstructor
public class NotificationController {
    private final NotificationService notificationService;
    private final PendingService pendingService;

    @GetMapping("/notifications")
    public Result<NotificationPage> listNotifications(
            @RequestParam(required = false) Boolean unreadOnly,
            @RequestParam(required = false) String spaceId,
            @RequestParam(required = false) String category,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.success(notificationService.listNotifications(unreadOnly, spaceId, category, page, size));
    }

    @PutMapping("/notifications/{eventId}/read")
    public Result<ReadResult> markRead(@PathVariable Long eventId) {
        return Result.success(notificationService.markRead(eventId));
    }

    @PutMapping("/notifications/read-all")
    public Result<ReadAllResult> markAllRead() {
        return Result.success(notificationService.markAllRead());
    }

    @GetMapping("/notifications/settings")
    public Result<List<NotificationSettingItem>> getSettings() {
        return Result.success(notificationService.getSettings());
    }

    @PutMapping("/notifications/settings/{category}")
    public Result<NotificationSettingItem> updateSetting(@PathVariable String category, @RequestBody UpdateSettingRequest req) {
        if (req == null || req.getEnabled() == null) throw new IllegalArgumentException("enabled 不能为空");
        return Result.success(notificationService.updateSetting(category, req.getEnabled()));
    }

    @GetMapping("/me/pending")
    public Result<PendingPage> listPending(
            @RequestParam(required = false) Long spaceId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "5") int size) {
        return Result.success(pendingService.listPending(spaceId, page, size));
    }

    @Data
    public static class UpdateSettingRequest { private Boolean enabled; }
}
