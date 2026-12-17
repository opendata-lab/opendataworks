package com.onedata.portal.controller;

import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.exception.BusinessException;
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
import com.onedata.portal.service.SchemaBackupService;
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

    @Mock
    private SchemaBackupService schemaBackupService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        DorisClusterController controller = new DorisClusterController(
                dorisClusterService,
                dorisConnectionService,
                dataTableService,
                metadataSyncHistoryService,
                schemaBackupService,
                null);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test void spaceManagementChecksBothPathAndOwnershipAndNeverCachesAccountSql() throws Exception {
        var access = mock(SpaceAccessService.class);
        var sources = mock(SpaceDatasourceMapper.class);
        var foreign = new SpaceDatasource();
        foreign.setSpaceId(2L);
        when(sources.selectById(8L)).thenReturn(foreign);
        doThrow(new ForbiddenException("无权管理")).when(access).requireManager(2L);
        var service = new SpaceDatasourceService(access, sources, null, null, null, null, null);
        var mvc = MockMvcBuilders.standaloneSetup(new SpaceDatasourceController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        String base = "/v1/spaces/1/datasources";
        for (var call : List.of(get("/v1/spaces/2/datasources"), get(base + "/8"), delete(base + "/8"),
                post(base + "/8/default"), put(base + "/8").contentType(MediaType.APPLICATION_JSON).content("{}")))
            mvc.perform(call).andExpect(status().isForbidden());
        mvc.perform(post(base + "/account-sql?sourceType=MYSQL")).andExpect(status().isBadRequest());
        mvc.perform(post(base + "/account-sql?sourceType=DORIS")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.accounts.VIEWER.password").isNotEmpty())
                .andExpect(jsonPath("$.data.sql").value(org.hamcrest.Matchers.containsString("CREATE USER")));
    }

    @Test
    void createReturnsHttp400WithConflictingDatasourceName() throws Exception {
        when(dorisClusterService.create(any(DorisCluster.class)))
                .thenThrow(new BusinessException("已存在相同地址的数据源：生产 PG"));

        mockMvc.perform(post("/v1/doris-clusters")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clusterName\":\"新 PG\",\"sourceType\":\"POSTGRESQL\","
                                + "\"feHost\":\"127.0.0.1\",\"fePort\":5432,\"databaseName\":\"orders\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("已存在相同地址的数据源：生产 PG"));
    }

    @Test
    void updateReturnsHttp400WithConflictingDatasourceName() throws Exception {
        when(dorisClusterService.update(eq(7L), any(DorisCluster.class)))
                .thenThrow(new BusinessException("已存在相同地址的数据源：PG 订单库"));

        mockMvc.perform(put("/v1/doris-clusters/7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clusterName\":\"PG 报表库\",\"sourceType\":\"POSTGRESQL\","
                                + "\"feHost\":\"127.0.0.1\",\"fePort\":5432,\"databaseName\":\"orders\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("已存在相同地址的数据源：PG 订单库"));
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
