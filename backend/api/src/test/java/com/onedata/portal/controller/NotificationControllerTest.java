package com.onedata.portal.controller;

import static com.onedata.portal.dto.portal.NotificationModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.onedata.portal.dto.Result;
import com.onedata.portal.service.NotificationService;
import com.onedata.portal.service.PendingService;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NotificationControllerTest {

    private final NotificationService notificationService = mock(NotificationService.class);
    private final PendingService pendingService = mock(PendingService.class);
    private final NotificationController controller = new NotificationController(notificationService, pendingService);

    @Test
    void delegatesListReadSettingsAndPendingContracts() {
        var page = new NotificationPage(List.of(), 0, 2, 1, 5);
        when(notificationService.listNotifications(true, "1", "RUN_FAILED", 1, 5)).thenReturn(page);
        Result<NotificationPage> listRes = controller.listNotifications(true, "1", "RUN_FAILED", 1, 5);
        assertEquals(200, listRes.getCode());
        assertEquals(2L, listRes.getData().unreadCount());

        var read = new ReadResult("42", LocalDateTime.of(2026, 12, 17, 9, 0), 1);
        when(notificationService.markRead(42L)).thenReturn(read);
        assertEquals("42", controller.markRead(42L).getData().eventId());

        var readAll = new ReadAllResult(3, 0);
        when(notificationService.markAllRead()).thenReturn(readAll);
        assertEquals(0L, controller.markAllRead().getData().unreadCount());

        var setting = new NotificationSettingItem(CAT_BACKUP, "平台备份失败", "desc", true, true, true);
        when(notificationService.getSettings()).thenReturn(List.of(setting));
        assertEquals(1, controller.getSettings().getData().size());

        var req = new NotificationController.UpdateSettingRequest();
        req.setEnabled(false);
        when(notificationService.updateSetting(CAT_RUN_FAILED, false))
                .thenReturn(new NotificationSettingItem(CAT_RUN_FAILED, "工作流运行失败", "desc", false, false, false));
        assertFalse(controller.updateSetting(CAT_RUN_FAILED, req).getData().enabled());
        assertThrows(IllegalArgumentException.class, () -> controller.updateSetting(CAT_RUN_FAILED, new NotificationController.UpdateSettingRequest()));

        var pending = new PendingPage(List.of(), 0, Map.of("1", 2L), 1, 5);
        when(pendingService.listPending(1L, 1, 5)).thenReturn(pending);
        assertEquals(Map.of("1", 2L), controller.listPending(1L, 1, 5).getData().bySpace());
    }
}
