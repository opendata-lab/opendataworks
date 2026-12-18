package com.onedata.portal.controller;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.onedata.portal.service.PortalOverviewService;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.ControllerAdvice;

@ExtendWith(MockitoExtension.class)
class PortalOverviewControllerTest {

    @Mock private PortalOverviewService portalOverviewService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new PortalOverviewController(portalOverviewService)).build();
    }

    @Test
    void controllerIsIndependentOfSingleSpaceAdvice() {
        ControllerAdvice advice = DataSpaceAdvice.class.getAnnotation(ControllerAdvice.class);
        assertFalse(Arrays.asList(advice.assignableTypes()).contains(PortalOverviewController.class));
    }

    @Test
    void dataOverviewEndpointReturnsServicePayload() throws Exception {
        LocalDateTime now = LocalDateTime.of(2026, 12, 17, 10, 0);
        PortalOverviewService.DataOverview payload = new PortalOverviewService.DataOverview(
                now, "截至本次查询", 2, 12L, 3, List.of(), List.of(),
                30, 90, List.of(), List.of(), true, "audit", "READY", now, true, now, null,
                new PortalOverviewService.StorageSummary(1024L, 10L, List.of(), now),
                new PortalOverviewService.StorageTrend(30, List.of(), now),
                new PortalOverviewService.CompletenessSummary(12L, 10L, 83.33, 9L, 75.0, 12L, 100.0, List.of(), now));
        when(portalOverviewService.getDataOverview()).thenReturn(payload);

        mockMvc.perform(get("/v1/portal/overview/data"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sourceCount").value(2))
                .andExpect(jsonPath("$.data.totalTables").value(12))
                .andExpect(jsonPath("$.data.totalDomains").value(3));
    }

    @Test
    void opsOverviewAndRunsEndpointsPassScopeAndParsedTimeRange() throws Exception {
        LocalDateTime from = LocalDateTime.of(2026, 12, 17, 0, 0);
        LocalDateTime to = LocalDateTime.of(2026, 12, 18, 0, 0);
        PortalOverviewService.OpsOverview ops = new PortalOverviewService.OpsOverview(
                "all", null, from, from, from, 0L, true, from, to, from.minusDays(6), to,
                5L, List.of(), 2L, 1L, List.of(),
                10L, 1L, 6L, 3L, 0L, 60.0,
                4L, 1L, 3L, 0L, 0L, 25.0,
                10L, 6L, 3L, 1L, 0L, 60.0,
                List.of(), List.of(), List.of());
        when(portalOverviewService.getOpsOverview("all", null)).thenReturn(ops);

        mockMvc.perform(get("/v1/portal/overview/ops").param("scope", "all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scope").value("all"))
                .andExpect(jsonPath("$.data.todayFailedExecutions").value(3));

        PortalOverviewService.PortalRunPage page = new PortalOverviewService.PortalRunPage(
                List.of(), Map.of("all", 3L, "failed", 3L), 3L, 1, 20, from, from, 0L, List.of(), List.of());
        when(portalOverviewService.listRuns("current", 1L, 10L, "failed", from, to, 5L, 77L, 2, 50))
                .thenReturn(page);

        mockMvc.perform(get("/v1/portal/runs")
                        .param("scope", "current")
                        .param("spaceId", "1")
                        .param("workflowId", "10")
                        .param("status", "failed")
                        .param("from", "2026-12-17T00:00:00")
                        .param("to", "2026-12-18T00:00:00")
                        .param("ownerId", "5")
                        .param("runId", "77")
                        .param("page", "2")
                        .param("size", "50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.counts.failed").value(3));

        verify(portalOverviewService).listRuns("current", 1L, 10L, "failed", from, to, 5L, 77L, 2, 50);
    }
}
