package com.onedata.portal.service.backup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.backup.DataBackupModels.*;
import com.onedata.portal.entity.BackupRun;
import com.onedata.portal.entity.BackupScope;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.mapper.BackupRunMapper;
import com.onedata.portal.mapper.BackupScopeMapper;
import com.onedata.portal.service.SpaceAccessService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class SpaceBackupServiceTest {
    private final SpaceAccessService spaces = mock(SpaceAccessService.class);
    private final BackupVisibility visibility = mock(BackupVisibility.class);
    private final BackupRunMapper runs = mock(BackupRunMapper.class);
    private final BackupScopeMapper scopes = mock(BackupScopeMapper.class);
    private final DataBackupService platform = mock(DataBackupService.class);
    private final BackupManifestService manifest = mock(BackupManifestService.class);
    private final SpaceBackupService service = new SpaceBackupService(spaces, visibility, runs, scopes, platform, manifest);

    private static BackupScope scope(long id, String db, String mode, String tablesJson) {
        var s = new BackupScope();
        s.setId(id); s.setClusterId(3L); s.setDbName(db); s.setMode(mode); s.setTablesJson(tablesJson); s.setEnabled(true);
        return s;
    }

    private static RunResponse response(long id, String db) {
        return new RunResponse(id, 9L, 3L, db, null, "DELTA", 1, "FAILED", "DONE", "AUTO", false,
                null, null, 0L, 3, 14, "UPLOAD_FAILED", true);
    }

    @Test
    void recordsListOnlyVisibleDatabasesWithoutRetryAndHideOtherSpacesRuns() {
        when(spaces.currentRole()).thenReturn("ADMIN");
        when(visibility.visibleScopes()).thenReturn(List.of(scope(9L, "sales_dw", "ALL", null)));
        var run = new BackupRun();
        run.setId(70L); run.setClusterId(3L); run.setDbName("sales_dw");
        when(runs.countScopeRuns(List.of(9L), "FAILED", "%orders%")).thenReturn(1L);
        when(runs.searchScopeRuns(List.of(9L), "FAILED", "%orders%", 20, 0)).thenReturn(List.of(run));
        when(platform.toRunResponse(run)).thenReturn(response(70L, "sales_dw"));

        var page = service.runs(1L, "failed", " orders ", 1, 20);
        verify(spaces).bind(1L);
        assertEquals(1L, page.getTotal());
        assertFalse(page.getRecords().get(0).canRetry(), "空间页不提供重试");

        // 看不到任何备份库：不查库，总数为 0
        when(visibility.visibleScopes()).thenReturn(List.of());
        assertEquals(0L, service.runs(1L, null, null, 1, 20).getTotal());
        verify(runs, times(1)).countScopeRuns(any(), any(), any());

        // 猜别的空间的运行 ID：和不存在一样
        var finance = new BackupRun();
        finance.setId(71L); finance.setClusterId(3L); finance.setDbName("finance_dw");
        when(runs.selectById(71L)).thenReturn(finance);
        when(visibility.visible(3L, "finance_dw")).thenReturn(false);
        var hidden = assertThrows(IllegalArgumentException.class, () -> service.runDetail(1L, 71L));
        assertEquals("运行记录不存在: 71", hidden.getMessage());
        assertEquals("运行记录不存在: 72",
                assertThrows(IllegalArgumentException.class, () -> service.runDetail(1L, 72L)).getMessage());
        verify(platform, never()).getRunDetail(anyLong());

        // 开发不能进记录页
        when(spaces.currentRole()).thenReturn("DEVELOPER");
        assertThrows(ForbiddenException.class, () -> service.runs(1L, null, null, 1, 20));
        assertThrows(ForbiddenException.class, () -> service.summary(1L));
    }

    @Test
    void tableStatusFollowsTheScopeModeAndLatestSuccessfulBackup() {
        var table = new DataTable();
        table.setClusterId(3L); table.setDbName("sales_dw"); table.setTableName("sales_dw.orders");
        when(manifest.parseTableList("[\"orders\"]")).thenReturn(List.of("orders"));

        when(scopes.selectOne(any())).thenReturn(null);
        assertEquals(TableBackupStatus.NOT_IN_SCOPE, service.tableStatus(table).state());

        when(scopes.selectOne(any())).thenReturn(scope(9L, "sales_dw", "EXCLUDE", "[\"orders\"]"));
        assertEquals(TableBackupStatus.NOT_IN_SCOPE, service.tableStatus(table).state());

        when(scopes.selectOne(any())).thenReturn(scope(9L, "sales_dw", "ONLY", "[\"orders\"]"));
        assertEquals(TableBackupStatus.PENDING_FIRST, service.tableStatus(table).state());
        verify(runs).findLatestSuccessForTable(9L, "orders");

        var last = new BackupRun();
        last.setFinishedAt(LocalDateTime.of(2026, 12, 22, 2, 14)); last.setRunType("DELTA");
        when(runs.findLatestSuccessForTable(9L, "orders")).thenReturn(last);
        var status = service.tableStatus(table);
        assertEquals(TableBackupStatus.BACKED_UP, status.state());
        assertEquals("DELTA", status.lastRunType());
        assertEquals(LocalDateTime.of(2026, 12, 22, 2, 14), status.lastBackupAt());
    }
}
