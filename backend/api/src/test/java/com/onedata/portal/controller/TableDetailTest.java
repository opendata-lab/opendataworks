package com.onedata.portal.controller;

import com.onedata.portal.dto.TableAccessStats;
import com.onedata.portal.dto.TableFreshnessResponse;
import com.onedata.portal.entity.DataField;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.TableFreshnessResult;
import com.onedata.portal.entity.TableTaskRelation;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.service.DataTableQueryService;
import com.onedata.portal.service.DataTableService;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.service.DorisTableAccessService;
import com.onedata.portal.service.freshness.TableFreshnessService;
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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@ExtendWith(MockitoExtension.class)
class TableDetailTest {
    @Mock DataTableMapper tables;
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
        var query = new DataTableQueryService(service, null, null, null, audit, null,
                tables, fields, null, null, access, freshness);
        mvc = MockMvcBuilders.standaloneSetup(
                new DataTableController(service, query, null, freshness)).build();
        when(tables.selectById(1L)).thenReturn(orders);
    }

    @Test
    void sharedLinkDeniesInvisibleAccountBeforeReadingStructure() throws Exception {
        when(access.isVisible(7L, "dw", "orders")).thenReturn(false);
        mvc.perform(get("/v1/tables/1/detail"))
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.message").value("无权查看"))
                .andExpect(jsonPath("$.data").doesNotExist());
        verifyNoInteractions(fields, relations, freshness, audit);
    }

    @Test
    void visibleAccountGetsOnlyVisibleColumnsAndNeighborsAndUpdatedUsage() throws Exception {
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
