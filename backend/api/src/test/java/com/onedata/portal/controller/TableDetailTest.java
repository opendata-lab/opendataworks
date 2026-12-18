package com.onedata.portal.controller;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.service.DorisConnectionService;
import com.onedata.portal.dto.DashboardTableAccessItem;
import com.onedata.portal.dto.DashboardTableAccessSummary;
import com.onedata.portal.dto.TableAccessStats;
import com.onedata.portal.dto.TableFreshnessResponse;
import com.onedata.portal.entity.DataField;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.TableFreshnessResult;
import com.onedata.portal.entity.TableTaskRelation;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.service.DataTableQueryService;
import com.onedata.portal.service.DataTableService;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.service.DorisTableAccessService;
import com.onedata.portal.service.freshness.TableFreshnessService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@ExtendWith(MockitoExtension.class)
class TableDetailTest {
    @org.mockito.Mock private com.onedata.portal.service.SpaceAccessService spaces;
    @Mock DataTableMapper tables;
    @Mock DorisClusterMapper clusters;
    @Mock DorisConnectionService connections;
    @Mock DataFieldMapper fields;
    @Mock TableTaskRelationMapper relations;
    @Mock DatasourceSubjectAccessService access;
    @Mock TableFreshnessService freshness;
    @Mock DorisTableAccessService audit;
    @InjectMocks DataTableService service;
    MockMvc mvc;
    DataTable orders = table(1L, "dw.orders");

    @BeforeEach
    void setup() {
        var query = new DataTableQueryService(service, connections, null, null, audit, null,
                tables, fields, null, null, access, freshness);
        mvc = MockMvcBuilders.standaloneSetup(
                new DataTableController(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class), service, query, null, freshness),
                new DashboardController(spaces, access, service, tables, mock(com.onedata.portal.mapper.DataTaskMapper.class),
                        mock(com.onedata.portal.mapper.DataDomainMapper.class),
                        mock(com.onedata.portal.mapper.TaskExecutionLogMapper.class),
                        mock(com.onedata.portal.mapper.InspectionIssueMapper.class), audit),
                new LineageController(null, service),
                new DataTableVersionController(service, null))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "alice", "admin", "local"));
    }

    @AfterEach
    void clearPrincipal() {
        PrincipalContextHolder.clear();
    }

    @Test
    void usersBrowseOnlyTheirOwnTablesAndOptionsBeforePagination() throws Exception {
        when(access.databases(null)).thenReturn(List.of("dw", "empty"));
        var bob = table(2L, "orders_private");
        var hidden = table(3L, "orders_archived");
        hidden.setDbName("archive");
        when(tables.selectList(any())).thenReturn(List.of(bob, orders, hidden));
        when(access.isVisible(7L, "dw", "orders")).thenAnswer(c -> "alice".equals(PrincipalContextHolder.getCurrentUsername()));
        when(access.isVisible(7L, "dw", "orders_private")).thenAnswer(c -> "bob".equals(PrincipalContextHolder.getCurrentUsername()));
        for (long id : List.of(1L, 2L)) {
            if (id == 2) PrincipalContextHolder.setContext(new CurrentPrincipal("2", "bob", "user", "local"));
            mvc.perform(get("/v1/tables?pageSize=1"))
                    .andExpect(jsonPath("$.data.total").value(1))
                    .andExpect(jsonPath("$.data.records[0].id").value((int) id));
            mvc.perform(get("/v1/tables/by-database?database=dw"))
                    .andExpect(jsonPath("$.data.length()").value(1))
                    .andExpect(jsonPath("$.data[0].id").value((int) id));
            mvc.perform(get("/v1/tables/databases"))
                    .andExpect(jsonPath("$.data.length()").value(2))
                    .andExpect(jsonPath("$.data[0]").value("dw"));
            mvc.perform(get("/v1/tables/options?keyword=orders&limit=1"))
                    .andExpect(jsonPath("$.data.length()").value(1))
                    .andExpect(jsonPath("$.data[0].id").value((int) id));
        }
    }

    @Test
    void dashboardFiltersSharedRankingsWithoutMutatingTheCache() throws Exception {
        when(tables.selectList(any())).thenReturn(List.of(orders, table(2L, "private")));
        when(access.isVisible(7L, "dw", "orders")).thenReturn(true);
        when(spaces.readable(null)).thenReturn(java.util.Set.of(1L, 2L));
        when(access.activeSourceNames()).thenReturn(java.util.Map.of(7L, "crm"),
                java.util.Map.of(7L, "sales", 8L, "inventory"));
        when(spaces.inSpace(org.mockito.ArgumentMatchers.anyLong(), any()))
                .thenAnswer(inv -> inv.<java.util.function.Supplier<?>>getArgument(1).get());
        var item = new DashboardTableAccessItem();
        item.setTableId(2L);
        var summary = new DashboardTableAccessSummary();
        summary.setHotTables(List.of(item));
        summary.setLongUnusedTables(List.of(item));
        when(audit.getDashboardAccessSummary(null, 30, 10, 90, 10)).thenReturn(summary);
        mvc.perform(get("/v1/dashboard/statistics")).andExpect(jsonPath("$.data.totalTables").value(1))
                .andExpect(jsonPath("$.data.sources.length()").value(2))
                .andExpect(jsonPath("$.data.sources[0].id").value(7))
                .andExpect(jsonPath("$.data.sources[0].name").value("crm / sales"))
                .andExpect(jsonPath("$.data.sources[1].id").value(8))
                .andExpect(jsonPath("$.data.hotTables").isEmpty())
                .andExpect(jsonPath("$.data.longUnusedTables").isEmpty());
        org.junit.jupiter.api.Assertions.assertEquals(1, summary.getHotTables().size());
    }

    @Test
    void aliceCannotReadBobsFieldsOrOtherMetadataEvenAsAdmin() throws Exception {
        when(tables.selectById(2L)).thenReturn(table(2L, "orders_private"));
        for (String path : List.of("", "/fields", "/detail", "/ddl", "/statistics", "/statistics/history",
                "/partitions", "/column-values", "/preview", "/tasks", "/lineage", "/access-stats",
                "/freshness", "/freshness/history", "/versions", "/versions/42")) {
            mvc.perform(get("/v1/tables/2" + path))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(403))
                    .andExpect(jsonPath("$.message").value("无权查看"))
                    .andExpect(jsonPath("$.data").doesNotExist());
        }
        mvc.perform(get("/v1/tables/ddl/by-name?clusterId=7&database=dw&tableName=dw.orders_private"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value("无权查看"));
        mvc.perform(get("/v1/lineage?tableId=2")).andExpect(status().isForbidden());
        verifyNoInteractions(fields, relations, freshness, audit, connections);
    }

    @Test
    void hiddenWritesAndCrossTableFieldIdsAreRejectedBeforeConfirmationOrMutation() throws Exception {
        when(tables.selectById(2L)).thenReturn(table(2L, "orders_private"));
        mvc.perform(delete("/v1/tables/2?confirmTableName=wrong"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value("无权查看"));
        mvc.perform(put("/v1/tables/2").contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/v1/tables/2/freshness/check")).andExpect(status().isForbidden());
        when(tables.selectById(1L)).thenReturn(orders);
        when(access.isVisible(7L, "dw", "orders")).thenReturn(true);
        var foreign = field("id");
        foreign.setTableId(2L);
        when(fields.selectById(8L)).thenReturn(foreign);
        mvc.perform(delete("/v1/tables/1/fields/8")).andExpect(status().isForbidden());
        mvc.perform(get("/v1/tables/1/statistics?clusterId=8")).andExpect(status().isForbidden());
        verifyNoInteractions(freshness, connections);
    }

    @Test
    void partialColumnAccessFiltersFieldsAndPreviewAndBlocksFullSchema() throws Exception {
        when(tables.selectById(1L)).thenReturn(orders);
        when(access.isVisible(7L, "dw", "orders")).thenReturn(true);
        when(access.isColumnVisible(7L, "dw", "orders", "id")).thenReturn(true);
        when(fields.selectList(any())).thenReturn(List.of(field("id"), field("secret")));
        when(connections.previewTableData(7L, "dw", "orders", 100))
                .thenReturn(List.of(new java.util.LinkedHashMap<>(java.util.Map.of("id", 1, "secret", 2))));
        mvc.perform(get("/v1/tables/1/fields")).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].fieldName").value("id"));
        mvc.perform(get("/v1/tables/1/preview")).andExpect(jsonPath("$.data[0].id").value(1))
                .andExpect(jsonPath("$.data[0].secret").doesNotExist());
        mvc.perform(get("/v1/tables/1/ddl")).andExpect(status().isForbidden());
        mvc.perform(get("/v1/tables/1/versions")).andExpect(status().isForbidden());
        var hidden = field("secret");
        hidden.setTableId(1L);
        when(fields.selectById(9L)).thenReturn(hidden);
        mvc.perform(delete("/v1/tables/1/fields/9")).andExpect(status().isForbidden());
    }

    @Test
    void sharedLinkDeniesInvisibleAccountBeforeReadingStructure() throws Exception {
        when(tables.selectById(1L)).thenReturn(orders);
        when(access.isVisible(7L, "dw", "orders")).thenReturn(false);
        mvc.perform(get("/v1/tables/1/detail"))
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.message").value("无权查看"))
                .andExpect(jsonPath("$.data").doesNotExist());
        verifyNoInteractions(fields, relations, freshness, audit);
    }

    @Test
    void visibleAccountGetsOnlyVisibleColumnsAndNeighborsAndUpdatedUsage() throws Exception {
        when(tables.selectById(1L)).thenReturn(orders);
        when(access.isVisible(7L, "dw", "orders")).thenReturn(true);
        when(access.isVisible(7L, "dw", "raw")).thenReturn(true);
        when(access.isVisible(7L, "dw", "daily")).thenReturn(true);
        when(access.isColumnVisible(7L, "dw", "orders", "id")).thenReturn(true);
        when(tables.selectBatchIds(List.of(1L))).thenReturn(List.of(orders));
        when(fields.selectList(any())).thenReturn(List.of(field("id"), field("secret")));
        when(relations.selectList(any()))
                .thenReturn(List.of(relation(1)))
                .thenReturn(List.of(relation(1)))
                .thenReturn(List.of(relation(2), relation(4)))
                .thenReturn(List.of(relation(3), relation(4)));
        when(tables.selectList(any())).thenReturn(List.of(
                table(2L, "raw"), table(3L, "daily"), table(4L, "hidden")));
        var latest = new TableFreshnessResult();
        latest.setMaxLoadedAt(LocalDateTime.of(2026, 12, 12, 9, 0));
        var response = new TableFreshnessResponse();
        response.setLatestResult(latest);
        when(freshness.getFreshness(1L)).thenReturn(response);
        var stats = new TableAccessStats();
        stats.setAccessCount30d(9L);
        stats.setTableAccessSyncStatus("READY");
        stats.setTableAccessCoverageComplete(true);
        when(audit.getTableAccessStats(orders, null, 30, 14, 5)).thenReturn(stats);

        mvc.perform(get("/v1/tables/1/detail"))
                .andExpect(jsonPath("$.data.fields.length()").value(1))
                .andExpect(jsonPath("$.data.fields[0].fieldComment").value("订单编号"))
                .andExpect(jsonPath("$.data.lineage.upstreamTables.length()").value(1))
                .andExpect(jsonPath("$.data.lineage.upstreamTables[0].id").value(2))
                .andExpect(jsonPath("$.data.lineage.downstreamTables.length()").value(1))
                .andExpect(jsonPath("$.data.lineage.downstreamTables[0].id").value(3))
                .andExpect(jsonPath("$.data.maxLoadedAt").exists())
                .andExpect(jsonPath("$.data.accessCount30d").value(9));
        stats.setAccessCount30d(10L);
        mvc.perform(get("/v1/tables/1/detail"))
                .andExpect(jsonPath("$.data.accessCount30d").value(10));
    }

    private DataTable table(long id, String name) {
        var table = new DataTable();
        table.setId(id);
        table.setClusterId(7L);
        table.setDbName("dw");
        table.setTableName(name);
        return table;
    }

    private DataField field(String name) {
        var field = new DataField();
        field.setTableId(1L);
        field.setFieldName(name);
        field.setFieldComment("订单编号");
        return field;
    }

    private TableTaskRelation relation(long id) {
        var relation = new TableTaskRelation();
        relation.setTaskId(42L);
        relation.setTableId(id);
        return relation;
    }
}
