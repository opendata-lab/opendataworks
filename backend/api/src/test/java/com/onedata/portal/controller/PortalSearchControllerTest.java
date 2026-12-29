package com.onedata.portal.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.onedata.auth.annotation.RequireAuth;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.auth.exception.UnauthorizedException;
import com.onedata.portal.dto.portal.ObjectRef;
import com.onedata.portal.dto.portal.PersonalObjectDtos.*;
import com.onedata.portal.dto.portal.PortalSearchDtos.*;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.service.PersonalObjectService;
import com.onedata.portal.service.PortalSearchService;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.ControllerAdvice;

class PortalSearchControllerTest {

    private PortalSearchService searchService;
    private PersonalObjectService personalObjectService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        searchService = mock(PortalSearchService.class);
        personalObjectService = mock(PersonalObjectService.class);
        mvc = MockMvcBuilders.standaloneSetup(
                        new PortalSearchController(searchService),
                        new PersonalObjectController(personalObjectService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @AfterEach
    void tearDown() {
        PrincipalContextHolder.clear();
    }

    @Test
    void controllersAreNotBoundByDataSpaceAdviceAndRequireAuth() throws Exception {
        ControllerAdvice advice = DataSpaceAdvice.class.getAnnotation(ControllerAdvice.class);
        var bound = Arrays.asList(advice.assignableTypes());
        assertFalse(bound.contains(PortalSearchController.class));
        assertFalse(bound.contains(PersonalObjectController.class));

        assertNotNull(PortalSearchController.class.getMethod("search",
                String.class, String.class, String.class, String.class, String.class,
                String.class, String.class, String.class, Integer.class, Integer.class)
                .getAnnotation(RequireAuth.class));
        assertNotNull(PersonalObjectController.class.getMethod("listObjects", String.class, Integer.class)
                .getAnnotation(RequireAuth.class));
    }

    @Test
    void searchCatalogAndPersonalEndpointsReturnStringIdsAndMapErrors() throws Exception {
        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "alice", "user", "local"));
        ObjectRef tableRef = ObjectRef.of(ObjectRef.TABLE, 42L, 7L);
        SearchItem item = new SearchItem(tableRef, "orders", "订单", "销售", true, "dw", "DWD",
                "交易", "订单", "王", null, List.of(new SpaceItem(
                        tableRef, "7", "销售", "101", "主库", "10", true,
                        List.of("TABLE_NAME"), List.of())));
        when(searchService.search("results", "订单", "all", "all", null, null, null, null, null, null))
                .thenReturn(new SearchResponse(List.of(item), new SearchCounts(1, 1, 0, 0), 1, 1, 20,
                        new SearchFacets(List.of(), List.of("DWD"), List.of("王"))));

        mvc.perform(get("/v1/portal/search").param("q", "订单"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items[0].ref.id").value("42"))
                .andExpect(jsonPath("$.data.items[0].ref.spaceId").value("7"))
                .andExpect(jsonPath("$.data.counts.table").value(1));

        when(searchService.catalogTree(null, null))
                .thenReturn(new CatalogTreeResponse(1, List.of(), List.of(), List.of()));
        mvc.perform(get("/v1/portal/catalog/tree"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalTables").value(1));

        when(personalObjectService.setFavorite(any()))
                .thenReturn(new FavoriteResponse(tableRef, true));
        mvc.perform(put("/v1/portal/me/favorite")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"TABLE\",\"id\":\"42\",\"spaceId\":\"7\",\"enabled\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.favorite").value(true));

        when(personalObjectService.recoverQuery("900", "7"))
                .thenReturn(new QueryRecoveryResponse(
                        ObjectRef.of(ObjectRef.QUERY_HISTORY, 900L, 7L),
                        "101", "10", "主库", "dw", "SELECT 1", LocalDateTime.of(2026, 12, 17, 10, 0)));
        mvc.perform(get("/v1/portal/me/queries/900").param("spaceId", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sql").value("SELECT 1"));

        when(personalObjectService.recoverQuery("901", "7"))
                .thenThrow(new ForbiddenException("无权恢复该查询历史"));
        mvc.perform(get("/v1/portal/me/queries/901").param("spaceId", "7"))
                .andExpect(status().isForbidden());

        when(searchService.search(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new UnauthorizedException("未登录"));
        mvc.perform(get("/v1/portal/search").param("q", "订单"))
                .andExpect(status().isUnauthorized());

        Map<String, CatalogTableMetrics> metrics = new LinkedHashMap<>();
        metrics.put("42", new CatalogTableMetrics(0L, LocalDateTime.of(2026, 11, 1, 0, 0), false, "READY",
                LocalDateTime.of(2026, 12, 28, 3, 12)));
        metrics.put("43", new CatalogTableMetrics(null, null, false, "UNSUPPORTED", null));
        when(searchService.catalogTables(null, null, null, null, null, null, null, null, null, null, true, "hot_desc"))
                .thenReturn(new CatalogTablesResponse(List.of(item), 1, 1, 20,
                        new SearchFacets(List.of(), List.of("DWD"), List.of("王")), metrics, 15L));
        mvc.perform(get("/v1/portal/catalog/tables").param("favoriteOnly", "true").param("sort", "hot_desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.maxAccessCount30d").value(15))
                .andExpect(jsonPath("$.data.metrics['42'].accessCount30d").value(0))
                .andExpect(jsonPath("$.data.metrics['43'].accessCount30d").value(nullValue()))
                .andExpect(jsonPath("$.data.metrics['43'].status").value("UNSUPPORTED"));

        when(searchService.catalogTables(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean(), eq("bad")))
                .thenThrow(new IllegalArgumentException("不支持的 sort: bad"));
        mvc.perform(get("/v1/portal/catalog/tables").param("sort", "bad"))
                .andExpect(status().isBadRequest());
    }
}
