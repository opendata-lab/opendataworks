package com.onedata.portal.controller;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.dto.TableProfileDtos;
import com.onedata.portal.service.DataTableMetadataSyncService;
import com.onedata.portal.service.DataTableQueryService;
import com.onedata.portal.service.DataTableService;
import com.onedata.portal.service.TableProfileService;
import com.onedata.portal.service.freshness.TableFreshnessService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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

    @Mock
    private TableProfileService tableProfileService;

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
                org.mockito.Mockito.mock(com.onedata.portal.service.backup.SpaceBackupService.class),
                tableProfileService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new com.onedata.portal.exception.GlobalExceptionHandler())
                .build();
    }

    @Test
    void profilePreviewAndRunRequireAnAuthorizedSpaceBeforeProfiling() throws Exception {
        var spaces = org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class);
        org.mockito.Mockito.doThrow(new com.onedata.auth.exception.ForbiddenException("无权访问该空间"))
                .when(spaces).bind(8L);
        DataTableController controller = new DataTableController(spaces, dataTableService, dataTableQueryService,
                dataTableMetadataSyncService, tableFreshnessService,
                org.mockito.Mockito.mock(com.onedata.portal.service.backup.SpaceBackupService.class), tableProfileService);
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new DataSpaceAdvice(spaces), new com.onedata.portal.exception.GlobalExceptionHandler())
                .build();
        String previewBody = "{\"fieldIds\":[1],\"partitionId\":null}";
        String runBody = "{\"fieldIds\":[1],\"partitionId\":null,\"queryId\":\"q-1\"}";
        for (String[] call : new String[][] {{"preview", previewBody}, {"run", runBody}}) {
            mvc.perform(post("/v1/tables/9/profile/" + call[0]).contentType(MediaType.APPLICATION_JSON).content(call[1]))
                    .andExpect(status().isBadRequest());
            mvc.perform(post("/v1/tables/9/profile/" + call[0] + "?spaceId=8").contentType(MediaType.APPLICATION_JSON).content(call[1]))
                    .andExpect(status().isForbidden());
        }
        org.mockito.Mockito.verifyNoInteractions(tableProfileService);
    }

    @Test
    void profileEndpointsDelegateAndPropagateAuthErrors() throws Exception {
        var opts = new TableProfileDtos.OptionsResponse(true, "DORIS", null, false, null, 100L, 5, 10_000, List.of(), List.of());
        when(tableProfileService.options(9L)).thenReturn(opts);
        mockMvc.perform(get("/v1/tables/9/profile/options"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.supported").value(true));

        var preview = new TableProfileDtos.PreviewResponse("SELECT `status`\nFROM `dw`.`orders`\nLIMIT 10000",
                new TableProfileDtos.ScopeInfo("FULL_TABLE", null, null, null), 10_000, 100L, "note");
        when(tableProfileService.preview(eq(9L), any())).thenReturn(preview);
        mockMvc.perform(post("/v1/tables/9/profile/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fieldIds\":[1],\"partitionId\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sql").value(preview.sql()));

        var run = new TableProfileDtos.RunResponse("q-1", false, preview.scope(), 100L, 10_000, 100L, 12L, preview.sql(), List.of());
        when(tableProfileService.run(eq(9L), any())).thenReturn(run);
        mockMvc.perform(post("/v1/tables/9/profile/run")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fieldIds\":[1],\"partitionId\":null,\"queryId\":\"q-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sampleRows").value(100));

        when(tableProfileService.cancel(eq(9L), any())).thenReturn(new TableProfileDtos.CancelResponse("q-1", true));
        mockMvc.perform(post("/v1/tables/9/profile/cancel")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"queryId\":\"q-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.cancelled").value(true));

        when(tableProfileService.preview(eq(99L), any())).thenThrow(new com.onedata.auth.exception.ForbiddenException("无权访问指定字段"));
        mockMvc.perform(post("/v1/tables/99/profile/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fieldIds\":[999],\"partitionId\":null}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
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
