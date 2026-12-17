package com.onedata.portal.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.onedata.auth.aspect.AuthorizationAspect;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.service.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;


class MetadataCollectionAuthorizationTest {
    private final DorisClusterService clusters = mock(DorisClusterService.class);
    private final DorisConnectionService connections = mock(DorisConnectionService.class);
    private final DataTableService tables = mock(DataTableService.class);
    private final MetadataSyncHistoryService history = mock(MetadataSyncHistoryService.class);
    private final DataTableMetadataSyncService sync = mock(DataTableMetadataSyncService.class);

    private <T> T proxy(T target) {
        AspectJProxyFactory factory = new AspectJProxyFactory(target);
        factory.addAspect(new AuthorizationAspect());
        return factory.getProxy();
    }

    private DorisClusterController controller() {
        return proxy(
                new DorisClusterController(
                        clusters,
                        connections,
                        tables,
                        history,
                        mock(SchemaBackupService.class), mock(SpaceAccessService.class)));
    }

    @AfterEach
    void clearIdentity() {
        PrincipalContextHolder.clear();
    }

    @Test
    void ordinaryUserCannotPreviewConfigureOrReadCollectionHistory() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("17", "alice", "user", "local"));
        DorisClusterController controller = controller();
        assertThrows(ForbiddenException.class, () -> controller.metadataScope(1L, null));
        assertThrows(
                ForbiddenException.class, () -> controller.listSyncHistory(1L, 1, 20, null, null));
        assertThrows(ForbiddenException.class, () -> controller.getSyncHistoryDetail(1L, 7L));
        // 检查权限切面确实执行，而不只检查注解存在。
        verifyNoInteractions(clusters, connections);
    }

    @Test
    void aliceRefreshesOnlyVisibleTable() throws Exception {
        PrincipalContextHolder.setContext(new CurrentPrincipal("17", "alice", "user", "local"));
        var access = mock(DatasourceSubjectAccessService.class);
        var collector = mock(DorisMetadataSyncService.class);
        var service = new DataTableMetadataSyncService(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class), collector, history, clusters, tables, access);
        var controller = proxy(new DataTableController(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class), tables, null, service, null));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new com.onedata.portal.exception.GlobalExceptionHandler()).build();
        var source = new DorisCluster();
        source.setStatus("active");
        when(clusters.getById(1L)).thenReturn(source);
        when(access.isVisible(1L, "dw", "alice")).thenReturn(true);
        when(collector.syncTable(1L, "dw", "alice")).thenReturn(new DorisMetadataSyncService.SyncResult());
        var table = new com.onedata.portal.entity.DataTable();
        table.setId(5L);
        when(tables.getByDbAndTableName(1L, "dw", "alice")).thenReturn(table);
        assertEquals(5L, controller.refresh(1L, "dw", "alice").getData());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/v1/tables/refresh?clusterId=1&database=dw&tableName=bob"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        verify(collector, never()).syncTable(1L, "dw", "bob");
    }

    @Test
    void viewerCannotTriggerSyncOrAuditEvenAsPlatformAdmin() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("17", "alice", "admin", "local"));
        var spaces = mock(SpaceAccessService.class);
        doThrow(new ForbiddenException("需要空间管理员")).when(spaces).requireTableWriter();
        var controller = new DataTableController(spaces, tables, null, sync, null);
        assertThrows(ForbiddenException.class, () -> controller.syncTableMetadataByName("dw", "orders", 1L));
        assertThrows(ForbiddenException.class, () -> controller.auditAllMetadata(1L));
        verifyNoInteractions(sync);
    }
}
