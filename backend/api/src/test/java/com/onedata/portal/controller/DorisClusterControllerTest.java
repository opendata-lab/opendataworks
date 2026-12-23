package com.onedata.portal.controller;

import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.service.DataTableService;
import com.onedata.portal.service.SpaceAccessService;
import com.onedata.portal.service.SpaceDatasourceService;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.service.DorisClusterService;
import com.onedata.portal.service.DorisConnectionService;
import com.onedata.portal.service.MetadataSyncHistoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class DorisClusterControllerTest {

    @Mock
    private DorisClusterService dorisClusterService;

    @Mock
    private DorisConnectionService dorisConnectionService;

    @Mock
    private DataTableService dataTableService;

    @Mock
    private MetadataSyncHistoryService metadataSyncHistoryService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        DorisClusterController controller = new DorisClusterController(
                dorisClusterService,
                dorisConnectionService,
                dataTableService,
                metadataSyncHistoryService,
                mock(SpaceAccessService.class));
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test void memberListAndDetailExposeOnlyIdentityAndEngine() throws Exception {
        var cluster = new com.onedata.portal.entity.DorisCluster();
        cluster.setId(7L);
        cluster.setClusterName("sales");
        cluster.setSourceType("DORIS");
        cluster.setFeHost("internal");
        cluster.setFePort(9031);
        cluster.setUsername("platform");
        cluster.setConnectionOptions(Map.of("feHttpPort", 8031));
        when(dorisClusterService.listAll()).thenReturn(List.of(cluster));
        when(dorisClusterService.getById(7L)).thenReturn(cluster);
        for (String suffix : List.of("", "/7")) {
            String path = suffix.isEmpty() ? "$.data[0]" : "$.data";
            mockMvc.perform(get("/v1/doris-clusters" + suffix))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath(path + ".clusterName").value("sales"))
                    .andExpect(jsonPath(path + ".sourceType").value("DORIS"))
                    .andExpect(jsonPath(path + ".feHost").doesNotHaveJsonPath())
                    .andExpect(jsonPath(path + ".fePort").doesNotHaveJsonPath())
                    .andExpect(jsonPath(path + ".username").doesNotHaveJsonPath())
                    .andExpect(jsonPath(path + ".connectionOptions").doesNotHaveJsonPath());
        }
    }

    @Test void spaceManagementChecksBothPathAndOwnershipAndNeverCachesAccountSql() throws Exception {
        var access = mock(SpaceAccessService.class);
        var sources = mock(SpaceDatasourceMapper.class);
        var foreign = new SpaceDatasource();
        foreign.setSpaceId(2L);
        when(sources.selectById(8L)).thenReturn(foreign);
        doThrow(new ForbiddenException("无权管理")).when(access).requireManager(2L);
        var service = new SpaceDatasourceService(access, sources, null, null, null, null, null, null);
        var mvc = MockMvcBuilders.standaloneSetup(new SpaceDatasourceController(service, org.mockito.Mockito.mock(com.onedata.portal.service.SpaceSourceCollectionService.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        String base = "/v1/spaces/1/datasources";
        for (var call : List.of(get("/v1/spaces/2/datasources"), get(base + "/8"), delete(base + "/8"),
                post(base + "/8/default"), put(base + "/8").contentType(MediaType.APPLICATION_JSON).content("{}")))
            mvc.perform(call).andExpect(status().isForbidden());
        String body = "{\"databases\":[\"sales_dw\"],\"prefix\":\"odw_sales\"}";
        mvc.perform(post(base + "/account-sql?sourceType=MYSQL").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        mvc.perform(post(base + "/account-sql?sourceType=DORIS").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"databases\":[\"bad`name\"],\"prefix\":\"odw_sales\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(base + "/account-sql?sourceType=DORIS").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.accounts.VIEWER.password").isNotEmpty())
                .andExpect(jsonPath("$.data.sql").value(org.hamcrest.Matchers.containsString("CREATE USER")))
                .andExpect(jsonPath("$.data.sql").value(org.hamcrest.Matchers.containsString("`internal`.`sales_dw`.*")));
    }

    @Test
    void listSchemaObjectsReturnsLimitedObjectsAndFiltersSoftDeletedTables() throws Exception {
        Map<String, Object> active = schemaObject("dw", "fact_orders", "BASE TABLE", "订单明细");
        Map<String, Object> deleted = schemaObject("dw", "old_orders", "BASE TABLE", "废弃订单");
        Map<String, Object> view = schemaObject("mart", "v_order_summary", "VIEW", "订单汇总");

        when(dorisConnectionService.getSchemaObjects(1L, "ord"))
                .thenReturn(Arrays.asList(active, deleted, view));
        when(dataTableService.listSoftDeletedTableKeys(1L))
                .thenReturn(Collections.singleton(DataTableService.buildDbTableKey("dw", "old_orders")));

        mockMvc.perform(get("/v1/doris-clusters/1/schema-objects")
                        .param("keyword", "ord")
                        .param("limit", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].schemaName").value("dw"))
                .andExpect(jsonPath("$.data[0].tableName").value("fact_orders"))
                .andExpect(jsonPath("$.data[0].tableComment").value("订单明细"))
                .andExpect(jsonPath("$.data[1].schemaName").value("mart"))
                .andExpect(jsonPath("$.data[1].tableName").value("v_order_summary"));

        verify(dorisConnectionService).getSchemaObjects(1L, "ord");
        verify(dataTableService).listSoftDeletedTableKeys(1L);
    }

    @Test
    void listTableColumnsDelegatesToDorisMetadata() throws Exception {
        List<Map<String, Object>> columns = Arrays.asList(
                column("order_id", "BIGINT", "订单 ID"),
                column("pay_amount", "DECIMAL(18,2)", "支付金额"));
        when(dorisConnectionService.getColumnsInTable(1L, "dw", "fact_orders")).thenReturn(columns);

        mockMvc.perform(get("/v1/doris-clusters/1/databases/dw/tables/fact_orders/columns"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].columnName").value("order_id"))
                .andExpect(jsonPath("$.data[0].dataType").value("BIGINT"))
                .andExpect(jsonPath("$.data[1].columnName").value("pay_amount"));

        verify(dorisConnectionService).getColumnsInTable(1L, "dw", "fact_orders");
    }

    private Map<String, Object> schemaObject(String schemaName, String tableName, String tableType, String comment) {
        Map<String, Object> object = new LinkedHashMap<>();
        object.put("schemaName", schemaName);
        object.put("tableName", tableName);
        object.put("tableType", tableType);
        object.put("tableComment", comment);
        return object;
    }

    private Map<String, Object> column(String name, String type, String comment) {
        Map<String, Object> column = new HashMap<>();
        column.put("columnName", name);
        column.put("dataType", type);
        column.put("columnComment", comment);
        return column;
    }
}
