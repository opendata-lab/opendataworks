package com.onedata.portal.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.onedata.auth.aspect.AuthorizationAspect;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.MetadataSyncConfigRequest;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.service.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

import java.util.Collections;
import java.util.Map;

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
                        mock(SchemaBackupService.class),
                        null));
    }

    @AfterEach
    void clearIdentity() {
        PrincipalContextHolder.clear();
    }

    @Test
    void ordinaryUserCannotMutateSourceCoordinatesOrTestManagementConnection() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("17", "alice", "user", "local"));
        DorisClusterController controller = controller();
        assertThrows(ForbiddenException.class, () -> controller.create(new DorisCluster()));
        assertThrows(ForbiddenException.class, () -> controller.update(1L, new DorisCluster()));
        assertThrows(ForbiddenException.class, () -> controller.delete(1L));
        assertThrows(ForbiddenException.class, () -> controller.setDefault(1L));
        assertThrows(ForbiddenException.class, () -> controller.testConnection(1L));
        verifyNoInteractions(clusters, connections);
    }

    @Test
    void ordinaryUserCannotPreviewConfigureOrReadCollectionHistory() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("17", "alice", "user", "local"));
        DorisClusterController controller = controller();
        assertThrows(ForbiddenException.class, () -> controller.metadataScope(1L, null));
        assertThrows(
                ForbiddenException.class,
                () -> controller.metadataSyncConfig(1L, new MetadataSyncConfigRequest()));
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
    void ordinaryUserCannotTriggerSyncOrAudit() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("17", "alice", "user", "local"));
        DataTableController controller =
                proxy(
                        new DataTableController(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class),
                                tables,
                                mock(DataTableQueryService.class),
                                sync,
                                mock(
                                        com.onedata.portal.service.freshness.TableFreshnessService
                                                .class)));
        assertThrows(
                ForbiddenException.class,
                () -> controller.syncTableMetadataByName("dw", "orders", 1L));
        assertThrows(ForbiddenException.class, () -> controller.auditAllMetadata(1L));
        verifyNoInteractions(sync);
    }

    @Test
    void adminSyncDoesNotRequirePersonalTableVisibility() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("17", "alice", "admin", "local"));
        DataTableController controller = proxy(new DataTableController(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class), tables, null, sync, null));
        when(sync.syncTable(2L, 7L)).thenReturn(java.util.Map.of("status", "SUCCESS"));
        assertEquals(200, controller.syncTableMetadata(2L, 7L).getCode());
        verifyNoInteractions(tables);
    }

    @Test
    void adminScopeUsesSystemAccountAndDoesNotCallUserDirectory() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("17", "alice", "admin", "local"));
        DorisCluster source = new DorisCluster();
        source.setId(1L);
        source.setUsername("collector");
        source.setStatus("active");
        when(clusters.getById(1L)).thenReturn(source);
        when(connections.getAllDatabasesAsSystem(1L))
                .thenReturn(Collections.singletonList("public"));
        Map<String, Object> scope = controller().metadataScope(1L, null).getData();
        assertEquals("collector", scope.get("accountUsername"));
        assertEquals(Collections.singletonList("public"), scope.get("databases"));

        verify(connections, never()).getSchemaObjects(anyLong(), any());
    }
}
