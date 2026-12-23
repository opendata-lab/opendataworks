package com.onedata.portal.agentapi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.config.DatasourceJdbcProperties;
import com.onedata.portal.dto.DatasourceResolutionDto;
import com.onedata.portal.dto.MetadataCompleteRequest;
import com.onedata.portal.dto.MetadataCompleteResponse;
import com.onedata.portal.dto.TableDdlResponse;
import com.onedata.portal.dto.TableFreshnessRequest;
import com.onedata.portal.dto.TableInspectionResponse;
import com.onedata.portal.entity.BusinessDomain;
import com.onedata.portal.entity.DataDomain;
import com.onedata.portal.entity.DataField;
import com.onedata.portal.entity.DataLineage;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.mapper.BusinessDomainMapper;
import com.onedata.portal.mapper.DataDomainMapper;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataLineageMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.service.DataTableService;
import com.onedata.portal.service.DatasourceAdapterFixtures;
import com.onedata.portal.service.LineageService;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.freshness.TableFreshnessService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

@ExtendWith(MockitoExtension.class)
class DataTableMetadataQueryTest {
    @org.mockito.Mock private com.onedata.portal.service.SpaceAccessService spaces;

    @Mock private DataTableMapper dataTableMapper;

    @Mock private DataFieldMapper dataFieldMapper;

    @Mock private DataLineageMapper dataLineageMapper;

    @Mock private DorisClusterMapper dorisClusterMapper;

    @Mock private com.onedata.portal.service.DatasourceSubjectAccessService datasourceAccess;

    @Spy @InjectMocks private LineageService lineageService;

    @Mock private DataTableService dataTableService;

    @Mock private TableFreshnessService tableFreshnessService;

    @Mock private BusinessDomainMapper businessDomainMapper;

    @Mock private DataDomainMapper dataDomainMapper;

    @Spy
    private DatasourceAdapterRegistry adapterRegistry =
            DatasourceAdapterFixtures.registry(new DatasourceJdbcProperties());

    @InjectMocks
    private com.onedata.portal.service.DataTableQueryService backendAgentMetadataService;

    @org.junit.jupiter.api.BeforeEach
    void liveVisibility() {
        org.springframework.test.util.ReflectionTestUtils.setField(dataTableService, "spaces", spaces);
        org.springframework.test.util.ReflectionTestUtils.setField(
                backendAgentMetadataService, "lineageService", lineageService);
        org.springframework.test.util.ReflectionTestUtils.setField(
                dataTableService, "datasourceAccess", datasourceAccess);
        org.mockito.Mockito.lenient()
                .doCallRealMethod()
                .when(dataTableService)
                .completeMetadata(any(), any());
        org.springframework.test.util.ReflectionTestUtils.setField(
                dataTableService, "dataTableMapper", dataTableMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(
                dataTableService, "dataFieldMapper", dataFieldMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(
                dataTableService, "businessDomainMapper", businessDomainMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(
                dataTableService, "dataDomainMapper", dataDomainMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(
                dataTableService, "tableFreshnessService", tableFreshnessService);

        org.mockito.Mockito.lenient()
                .when(datasourceAccess.resolveClusterDatasource(any(), any(), any(), any()))
                .thenAnswer(
                        call -> {
                            DatasourceResolutionDto result = new DatasourceResolutionDto();
                            result.setClusterId(call.getArgument(0));
                            result.setDatabase(call.getArgument(1));
                            result.setEngine("doris");
                            return result;
                        });
        org.mockito.Mockito.lenient()
                .when(datasourceAccess.engineForSourceType(any()))
                .thenAnswer(
                        call -> ((String) call.getArgument(0)).toLowerCase(java.util.Locale.ROOT));
        org.mockito.Mockito.lenient()
                .when(datasourceAccess.normalizeSourceType(any()))
                .thenAnswer(
                        call -> ((String) call.getArgument(0)).toUpperCase(java.util.Locale.ROOT));
        org.mockito.Mockito.lenient()
                .when(datasourceAccess.isVisible(any(), any(), any()))
                .thenReturn(true);
        org.mockito.Mockito.lenient()
                .when(datasourceAccess.isColumnVisible(any(), any(), any(), any()))
                .thenReturn(true);
    }

    @Test
    void inspectPreservesMetadataSnapshotShape() {
        DataTable table = new DataTable();
        table.setId(8L);
        table.setClusterId(3L);
        table.setDbName("doris_ods");
        table.setTableName("ads_sales_di");
        table.setTableComment("销售日报");
        table.setStatus("active");

        DataField field = new DataField();
        field.setTableId(8L);
        field.setFieldName("stat_day");
        field.setFieldType("date");
        field.setFieldComment("统计日期");

        DataLineage lineage = new DataLineage();
        lineage.setId(15L);
        lineage.setLineageType("table");
        lineage.setUpstreamTableId(8L);
        lineage.setDownstreamTableId(9L);

        DataTable downstream = new DataTable();
        downstream.setId(9L);
        downstream.setClusterId(3L);
        downstream.setDbName("doris_ads");
        downstream.setTableName("ads_sales_summary_di");

        when(dataTableMapper.selectList(any())).thenReturn(Collections.singletonList(table));
        when(dataFieldMapper.selectList(any())).thenReturn(Collections.singletonList(field));
        when(dataLineageMapper.selectList(any())).thenReturn(Collections.singletonList(lineage));
        when(dataTableMapper.selectBatchIds(any())).thenReturn(Arrays.asList(table, downstream));

        TableInspectionResponse response =
                backendAgentMetadataService.inspect("doris_ods", "ads_sales_di", null, 12);

        assertEquals("metadata_snapshot", response.getKind());
        assertEquals(1, response.getTableCount());
        assertEquals("doris_ods", response.getDatabase());
        assertEquals("ads_sales_di", response.getTable());
        assertEquals("stat_day", response.getTables().get(0).getFields().get(0).getFieldName());
        assertEquals("doris_ads", response.getLineage().get(0).getDownstreamDb());
    }

    @Test
    void inspectRanksGlobalMatchesBeforeAlphabeticalFallback() {
        DataTable commentMatched = new DataTable();
        commentMatched.setId(11L);
        commentMatched.setDbName("a_finance");
        commentMatched.setTableName("finance_summary");
        commentMatched.setTableComment("包含 order_id 的汇总");
        commentMatched.setStatus("active");

        DataTable fieldMatched = new DataTable();
        fieldMatched.setId(22L);
        fieldMatched.setClusterId(3L);
        fieldMatched.setDbName("z_sales");
        fieldMatched.setTableName("sales_detail");
        fieldMatched.setTableComment("销售明细");
        fieldMatched.setStatus("active");
        fieldMatched.setLayer("DWD");
        fieldMatched.setBusinessDomain("sales");

        DataField field = new DataField();
        field.setTableId(22L);
        field.setFieldName("order_id");
        field.setFieldType("bigint");
        field.setFieldComment("订单ID");

        when(dataTableMapper.selectList(any()))
                .thenReturn(Collections.singletonList(commentMatched));
        when(dataFieldMapper.selectList(any()))
                .thenReturn(Collections.singletonList(field), Collections.singletonList(field));
        when(dataTableMapper.selectBatchIds(any()))
                .thenReturn(Collections.singletonList(fieldMatched));
        when(dataLineageMapper.selectList(any())).thenReturn(Collections.emptyList());

        TableInspectionResponse response =
                backendAgentMetadataService.inspect(null, null, "order_id", 1);

        assertEquals(1, response.getTableCount());
        assertEquals("z_sales", response.getTables().get(0).getDbName());
        assertEquals("sales_detail", response.getTables().get(0).getTableName());
        assertEquals("order_id", response.getTables().get(0).getFields().get(0).getFieldName());
        // Agents answer layer/domain/status questions from this projection.
        assertEquals("DWD", response.getTables().get(0).getLayer());
        assertEquals("sales", response.getTables().get(0).getBusinessDomain());
        assertEquals("active", response.getTables().get(0).getStatus());
    }

    @Test
    void exportDatasourceRedactsConnectionFields() {
        DataTable table = new DataTable();
        table.setId(1L);
        table.setClusterId(12L);
        table.setDbName("doris_ods");
        table.setStatus("active");

        DorisCluster cluster = new DorisCluster();
        cluster.setId(12L);
        cluster.setClusterName("cluster-a");
        cluster.setSourceType("DORIS");
        cluster.setFeHost("doris-fe");
        cluster.setFePort(9030);
        cluster.setUsername("cluster_user");
        cluster.setPassword("cluster_pass");
        var source = new com.onedata.portal.entity.SpaceDatasource();
        source.setName("space-a");
        when(datasourceAccess.source(12L)).thenReturn(source);

        when(dataTableMapper.selectList(any())).thenReturn(Collections.singletonList(table));
        when(dorisClusterMapper.selectBatchIds(any()))
                .thenReturn(Collections.singletonList(cluster));

        List<Map<String, Object>> rows = backendAgentMetadataService.exportDatasource(null);

        assertEquals(1, rows.size());
        Map<String, Object> row = rows.get(0);
        assertEquals("doris", row.get("engine"));
        assertEquals("space-a", row.get("cluster_name"));
        assertEquals("space_datasource", row.get("resolved_by"));
        assertTrue(!row.containsKey("fe_host"));
        assertTrue(!row.containsKey("password"));
        assertTrue(!row.containsKey("readonly_password"));
    }

    @Test
    void invisibleMcpDdlAndMetadataWritesFailBeforeReadingOrChangingData() {
        var table = new DataTable();
        table.setId(8L);
        table.setClusterId(12L);
        table.setDbName("dw");
        table.setTableName("private_orders");
        when(dataTableMapper.selectById(8L)).thenReturn(table);
        when(dataTableMapper.selectList(any())).thenReturn(List.of(table));
        when(datasourceAccess.isVisible(12L, "dw", "private_orders")).thenReturn(false);
        var datasource = new DatasourceResolutionDto();
        datasource.setClusterId(12L);
        when(datasourceAccess.resolveDatasource("dw", null)).thenReturn(datasource);
        var request = new MetadataCompleteRequest();
        request.setTableId(8L);
        request.setTableComment("changed");
        assertThrows(ForbiddenException.class, () -> dataTableService.completeMetadata(request, "agent"));
        assertThrows(ForbiddenException.class, () -> backendAgentMetadataService.ddl(null, null, 8L));
        assertThrows(ForbiddenException.class, () -> backendAgentMetadataService.ddl("dw", "private_orders", null));
        assertThrows(ForbiddenException.class, () -> lineageService.inspectLineage("private_orders", "dw", null, 1));
        assertThrows(ForbiddenException.class, () -> lineageService.inspectLineage(null, null, 8L, 1));
        verify(datasourceAccess, never()).fetchTableDdl(any(), any(), any(), anyInt());
        verify(dataTableService, never()).updateTableComment(any(), any(), any());
    }

    @Test
    void ddlReturnsMetadataAndLiveDdlForMatchedTable() {
        DataTable table = new DataTable();
        table.setId(8L);
        table.setClusterId(12L);
        table.setDbName("doris_ods");
        table.setTableName("ads_sales_di");
        table.setTableComment("销售日报");
        table.setStatus("active");

        DataField field = new DataField();
        field.setTableId(8L);
        field.setFieldName("stat_day");
        field.setFieldType("date");
        field.setFieldComment("统计日期");

        DorisCluster cluster = new DorisCluster();
        cluster.setId(12L);
        cluster.setClusterName("cluster-a");
        cluster.setSourceType("DORIS");
        cluster.setFeHost("doris-fe");
        cluster.setFePort(9030);
        cluster.setUsername("cluster_user");
        cluster.setPassword("cluster_pass");

        when(dataTableMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(table));
        when(dataTableMapper.selectList(any())).thenReturn(Collections.singletonList(table));
        when(dataFieldMapper.selectList(any())).thenReturn(Collections.singletonList(field));
        org.mockito.Mockito.lenient().when(dorisClusterMapper.selectById(12L)).thenReturn(cluster);
        when(datasourceAccess.fetchTableDdl(any(), any(), any(), anyInt()))
                .thenReturn("CREATE TABLE ads_sales_di (...)");

        TableDdlResponse response =
                backendAgentMetadataService.ddl("doris_ods", "ads_sales_di", null);

        assertEquals("table_ddl", response.getKind());
        assertEquals("doris_ods", response.getDatabase());
        assertEquals("ads_sales_di", response.getTableName());
        assertEquals(Long.valueOf(8L), response.getTableId());
        assertEquals(Long.valueOf(12L), response.getClusterId());
        assertEquals("doris", response.getEngine());
        assertEquals("销售日报", response.getTableComment());
        assertEquals("CREATE TABLE ads_sales_di (...)", response.getDdl());
        assertEquals("stat_day", response.getFields().get(0).getFieldName());
    }

    @Test
    void completeAppliesAllSectionsForValidRequest() {
        DataTable table = new DataTable();
        table.setId(1L);
        table.setClusterId(7L);
        table.setDbName("dwd");
        table.setTableName("dwd_order");
        table.setLayer(null);
        when(dataTableMapper.selectById(1L)).thenReturn(table);
        when(dataTableService.normalizeLayer("DWD", false)).thenReturn("DWD");
        BusinessDomain businessDomain = new BusinessDomain();
        businessDomain.setDomainCode("TRADE");
        when(businessDomainMapper.selectOne(any())).thenReturn(businessDomain);
        DataDomain dataDomain = new DataDomain();
        dataDomain.setDomainCode("ORDER");
        dataDomain.setBusinessDomain("TRADE");
        when(dataDomainMapper.selectOne(any())).thenReturn(dataDomain);
        DataField field = new DataField();
        field.setId(11L);
        field.setTableId(1L);
        field.setFieldName("etl_time");
        field.setFieldComment("");
        when(dataFieldMapper.selectList(any())).thenReturn(Collections.singletonList(field));

        MetadataCompleteRequest request = new MetadataCompleteRequest();
        request.setTableId(1L);
        request.setTableComment("订单明细表");
        MetadataCompleteRequest.Attributes attributes = new MetadataCompleteRequest.Attributes();
        attributes.setLayer("DWD");
        attributes.setBusinessDomain("TRADE");
        attributes.setDataDomain("ORDER");
        request.setAttributes(attributes);
        MetadataCompleteRequest.FieldComment fieldComment =
                new MetadataCompleteRequest.FieldComment();
        fieldComment.setFieldName("etl_time");
        fieldComment.setComment("ETL 加载时间");
        request.setFields(Collections.singletonList(fieldComment));
        MetadataCompleteRequest.Freshness freshness = new MetadataCompleteRequest.Freshness();
        freshness.setLoadedAtField("etl_time");
        freshness.setWarnAfterCount(1);
        freshness.setWarnAfterPeriod("day");
        freshness.setErrorAfterCount(1);
        freshness.setErrorAfterPeriod("day");
        request.setFreshness(freshness);

        MetadataCompleteResponse response =
                dataTableService.completeMetadata(request, "agent:topic-1");

        assertTrue(response.getApplied().contains("table_comment"));
        assertTrue(response.getApplied().contains("attributes"));
        assertTrue(response.getApplied().contains("field:etl_time"));
        assertTrue(response.getApplied().contains("freshness"));
        assertTrue(response.getSkipped().isEmpty());
        assertTrue(response.getFailed().isEmpty());
        verify(dataTableService).updateTableComment(1L, "订单明细表", 7L);
        verify(dataTableService).updateTable(eq(1L), any(DataTable.class), eq(7L));
        verify(dataTableService).updateField(eq(1L), eq(11L), any(DataField.class), eq(7L));
        verify(tableFreshnessService)
                .saveFreshness(eq(1L), any(TableFreshnessRequest.class), eq("agent:topic-1"));

        org.mockito.Mockito.doThrow(new IllegalStateException("denied"))
                .when(dataTableService).updateTableComment(1L, "订单明细表", 7L);
        var mixed = dataTableService.completeMetadata(request, "agent:topic-1");
        assertTrue(mixed.getApplied().contains("attributes"));
        assertTrue(mixed.getFailed().stream().anyMatch(item -> item.contains("table_comment") && item.contains("denied")));
    }

    @Test
    void completeSkipsInvalidAttributesAndUnknownFields() {
        DataTable table = new DataTable();
        table.setId(2L);
        table.setClusterId(7L);
        table.setDbName("dwd");
        table.setTableName("t2");
        table.setLayer(null);
        when(dataTableMapper.selectById(2L)).thenReturn(table);
        when(dataTableService.normalizeLayer("DWM", false))
                .thenThrow(new RuntimeException("数据分层非法"));
        when(businessDomainMapper.selectOne(any())).thenReturn(null); // FAKE 不在平台清单
        DataField field = new DataField();
        field.setId(21L);
        field.setTableId(2L);
        field.setFieldName("etl_time");
        when(dataFieldMapper.selectList(any())).thenReturn(Collections.singletonList(field));

        MetadataCompleteRequest request = new MetadataCompleteRequest();
        request.setTableId(2L);
        MetadataCompleteRequest.Attributes attributes = new MetadataCompleteRequest.Attributes();
        attributes.setLayer("DWM");
        attributes.setBusinessDomain("FAKE");
        request.setAttributes(attributes);
        MetadataCompleteRequest.FieldComment fieldComment =
                new MetadataCompleteRequest.FieldComment();
        fieldComment.setFieldName("ghost");
        fieldComment.setComment("x");
        request.setFields(Collections.singletonList(fieldComment));

        MetadataCompleteResponse response = dataTableService.completeMetadata(request, null);

        assertTrue(response.getSkipped().stream().anyMatch(item -> item.contains("attributes")));
        assertTrue(response.getSkipped().stream().anyMatch(item -> item.contains("field:ghost")));
        verify(dataTableService, never()).updateTable(any(), any(), any());
        verify(dataTableService, never()).updateField(any(), any(), any(), any());
    }

    @Test
    void completeSkipsAttributesWhenNoEffectiveLayer() {
        DataTable table = new DataTable();
        table.setId(3L);
        table.setClusterId(7L);
        table.setDbName("dwd");
        table.setTableName("t3");
        table.setLayer(null);
        when(dataTableMapper.selectById(3L)).thenReturn(table);
        BusinessDomain businessDomain = new BusinessDomain();
        businessDomain.setDomainCode("TRADE");
        when(businessDomainMapper.selectOne(any())).thenReturn(businessDomain);

        MetadataCompleteRequest request = new MetadataCompleteRequest();
        request.setTableId(3L);
        MetadataCompleteRequest.Attributes attributes = new MetadataCompleteRequest.Attributes();
        attributes.setBusinessDomain("TRADE"); // 未给分层，表上也无分层
        request.setAttributes(attributes);

        MetadataCompleteResponse response = dataTableService.completeMetadata(request, null);

        assertTrue(response.getSkipped().stream().anyMatch(item -> item.contains("缺少有效分层")));
        verify(dataTableService, never()).updateTable(any(), any(), any());
    }

    @Test
    void completeRejectsRequestWithoutLocator() {
        MetadataCompleteRequest request = new MetadataCompleteRequest();
        assertThrows(
                IllegalArgumentException.class,
                () -> dataTableService.completeMetadata(request, null));
    }

    @Test
    void oversizedMetadataExportFailsExplicitlyRatherThanLosingRows() {
        List<DataTable> tables = new java.util.ArrayList<>();
        for (long i = 1; i <= 5001; i++) {
            DataTable table = new DataTable();
            table.setId(i);
            table.setClusterId(3L);
            table.setDbName("demo");
            table.setTableName("table" + i);
            tables.add(table);
        }
        when(dataTableMapper.selectList(any())).thenReturn(tables);
        IllegalArgumentException error =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> backendAgentMetadataService.exportTables("demo"));
        assertTrue(error.getMessage().contains("5000"));
    }
}
