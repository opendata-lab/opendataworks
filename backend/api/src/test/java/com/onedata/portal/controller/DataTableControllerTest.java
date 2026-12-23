package com.onedata.portal.controller;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.service.DataTableMetadataSyncService;
import com.onedata.portal.service.DataTableQueryService;
import com.onedata.portal.service.DataTableService;
import com.onedata.portal.service.freshness.TableFreshnessService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.HashMap;
import java.util.Map;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class DataTableControllerTest {

    @Mock
    private DataTableService dataTableService;

    @Mock
    private DataTableQueryService dataTableQueryService;

    @Mock
    private DataTableMetadataSyncService dataTableMetadataSyncService;

    @Mock
    private TableFreshnessService tableFreshnessService;

    private MockMvc mockMvc;

    @Test
    void restorePassesOptionalNameOnlyAfterVisibilityCheck() throws Exception {
        mockMvc.perform(post("/v1/tables/8/restore?clusterId=6&newName=copy"))
                .andExpect(jsonPath("$.code").value(200));
        var order = org.mockito.Mockito.inOrder(dataTableService);
        order.verify(dataTableService).requireVisible(8L, 6L);
        order.verify(dataTableService).restoreTable(8L, 6L, "copy");
        mockMvc.perform(post("/v1/tables/8/restore?clusterId=6"));
        verify(dataTableService).restoreTable(8L, 6L, null);
    }

    @Test
    void onlyPlatformAdminCanChangeRetention() {
        var settings = org.mockito.Mockito.mock(com.onedata.portal.service.RecycleBinSettings.class);
        var factory = new org.springframework.aop.aspectj.annotation.AspectJProxyFactory(
                new RecycleBinSettingsController(settings));
        factory.addAspect(new com.onedata.auth.aspect.AuthorizationAspect());
        RecycleBinSettingsController controller = factory.getProxy();
        try {
            PrincipalContextHolder.setContext(new CurrentPrincipal("2", "alice", "user", "local"));
            controller.get();
            org.junit.jupiter.api.Assertions.assertThrows(com.onedata.auth.exception.ForbiddenException.class,
                    () -> controller.save(7));
            PrincipalContextHolder.setContext(new CurrentPrincipal("1", "admin", "admin", "local"));
            controller.save(7);
            verify(settings).save(7);
        } finally {
            PrincipalContextHolder.clear();
        }
    }

    @BeforeEach
    void setUp() {
        DataTableController controller = new DataTableController(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class),
                dataTableService,
                dataTableQueryService,
                dataTableMetadataSyncService,
                tableFreshnessService,
                org.mockito.Mockito.mock(com.onedata.portal.service.backup.SpaceBackupService.class));
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void syncTableMetadataByNameDelegatesAndMapsSuccessMessage() throws Exception {
        Map<String, Object> response = new HashMap<>();
        response.put("success", true);
        response.put("status", "SUCCESS");
        response.put("syncRunId", 77L);
        response.put("database", "dw");
        response.put("tableName", "fact_orders");
        response.put("tableId", 42L);

        when(dataTableMetadataSyncService.syncTableByName(1L, "dw", "fact_orders")).thenReturn(response);

        mockMvc.perform(post("/v1/tables/sync-metadata/database/dw/table/fact_orders")
                        .param("clusterId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("表元数据同步成功"))
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.syncRunId").value(77))
                .andExpect(jsonPath("$.data.database").value("dw"))
                .andExpect(jsonPath("$.data.tableName").value("fact_orders"))
                .andExpect(jsonPath("$.data.tableId").value(42));

        verify(dataTableMetadataSyncService).syncTableByName(1L, "dw", "fact_orders");
    }

    @Test
    void syncTableMetadataByNameSurfacesMissingClusterIdMessage() throws Exception {
        when(dataTableMetadataSyncService.syncTableByName(isNull(), eq("dw"), eq("fact_orders")))
                .thenThrow(new RuntimeException("请指定数据源"));

        mockMvc.perform(post("/v1/tables/sync-metadata/database/dw/table/fact_orders"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("请指定数据源"));
    }
}
