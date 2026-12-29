package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.config.DatasourceJdbcProperties;
import com.onedata.portal.dto.SqlExportRequest;
import com.onedata.portal.dto.SqlQueryColumnMeta;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.mapper.DataQueryHistoryMapper;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

class DataExportServiceTest {

    private DorisClusterService clusterService;
    private DatasourceSubjectAccessService datasourceAccess;
    private DataExportService exportService;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper();
        clusterService = mock(DorisClusterService.class);
        datasourceAccess = mock(DatasourceSubjectAccessService.class);
        DatasourceAdapterRegistry adapterRegistry =
                DatasourceAdapterFixtures.registry(new DatasourceJdbcProperties());

        DataQueryService queryService =
                new DataQueryService(
                        mock(DorisConnectionService.class),
                        clusterService,
                        mock(DataQueryHistoryMapper.class),
                        objectMapper,
                        datasourceAccess, event -> {});

        exportService =
                new DataExportService(
                        queryService,
                        clusterService,
                        datasourceAccess,
                        adapterRegistry,
                        objectMapper);

        DorisCluster doris = new DorisCluster();
        doris.setId(1L);
        doris.setSourceType("DORIS");
        when(clusterService.getById(1L)).thenReturn(doris);

        DorisCluster pg = new DorisCluster();
        pg.setId(2L);
        pg.setSourceType("POSTGRESQL");
        when(clusterService.getById(2L)).thenReturn(pg);

        PrincipalContextHolder.setContext(new CurrentPrincipal("42", "alice", "user", "local"));
    }

    @AfterEach
    void tearDown() {
        OperationAuditContext.clear();
        PrincipalContextHolder.clear();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "sales.orders, sales.orders",
        "private.SENTINEL, SELECT … FROM sales.orders",
        ", SELECT … FROM sales.orders",
        "SENTINEL, 来源未提供"
    })
    void rowsAuditOnlyUsesVisibleSources(String source, String expected) throws Exception {
        var audit = new OperationAuditService(null, null, null, null, null, null).open("EXPORT", "DATA_EXPORT", "QUERY_RESULT");
        when(datasourceAccess.isVisible(1L, "sales", "orders")).thenReturn(!"SENTINEL".equals(source));
        var req = rerunRequest(1L, "sales", "SELECT 'SENTINEL' FROM \"sales\".\"orders\" JOIN hidden ON 1=1", "CSV");
        req.setMode("ROWS");
        req.setSourceTable(source);
        req.setTargetTable("SENTINEL");
        req.setColumns(List.of("id"));
        req.setRows(java.util.Collections.nCopies(3, Map.of("id", "SENTINEL")));
        var result = exportService.export(req, m -> new ByteArrayOutputStream());
        assertEquals(3, result.rowCount());
        assertFalse(result.truncated());
        assertEquals(expected, audit.objectName());
        assertEquals(Map.of("mode", "ROWS", "format", "CSV"), audit.summary());
        verify(datasourceAccess, never()).openPrincipalConnection(anyLong(), any(), anyBoolean());
    }

    @Test
    void revokedSourceRejectsBothRowsAndRerunBeforeOpeningOutput() {
        when(clusterService.getById(9L)).thenThrow(new com.onedata.auth.exception.ForbiddenException("已撤权"));
        for (String mode : List.of("ROWS", "RERUN")) {
            var request = rerunRequest(9L, "sales", "SELECT 1", "CSV");
            request.setMode(mode);
            assertThrows(com.onedata.auth.exception.ForbiddenException.class,
                    () -> exportService.export(request, ignored -> { throw new AssertionError(); }));
        }
        org.mockito.Mockito.verifyNoInteractions(datasourceAccess);
    }

    @Test
    void rerunRejectsWriteAndMultiStatementWithoutOpeningConnection() throws Exception {
        for (String writeSql :
                List.of(
                        "INSERT INTO orders VALUES (1)",
                        "UPDATE orders SET status = 'ok'",
                        "DELETE FROM orders WHERE id = 1",
                        "DROP TABLE orders",
                        "TRUNCATE TABLE orders",
                        "ALTER TABLE orders ADD COLUMN x INT")) {
            SqlExportRequest req = rerunRequest(1L, "demo", writeSql, "CSV");
            IllegalArgumentException ex =
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> exportService.export(req, m -> new ByteArrayOutputStream()));
            assertTrue(ex.getMessage().contains("只读"), "SQL: " + writeSql);
        }

        for (String multiSql :
                List.of("SELECT 1; SELECT 2", "SELECT 1; DROP TABLE orders")) {
            SqlExportRequest req = rerunRequest(1L, "demo", multiSql, "CSV");
            IllegalArgumentException ex =
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> exportService.export(req, m -> new ByteArrayOutputStream()));
            assertTrue(ex.getMessage().contains("单条"), "SQL: " + multiSql);
        }

        verify(datasourceAccess, never()).openPrincipalConnection(anyLong(), any(), anyBoolean());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"20000,10000", "10,10"})
    void rerunTruncatesAtLimitAndKeepsFullCellValues(int requested, int limit) throws Exception {
        var audit = new OperationAuditService(null, null, null, null, null, null).open("EXPORT", "DATA_EXPORT", "QUERY_RESULT");
        when(datasourceAccess.isVisible(1L, "sales", "orders")).thenReturn(true);
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData rsMeta = mock(ResultSetMetaData.class);

        when(datasourceAccess.openPrincipalConnection(1L, "sales", true)).thenReturn(conn);
        when(conn.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY))
                .thenReturn(stmt);
        when(stmt.execute("SELECT id, payload FROM orders")).thenReturn(true);
        when(stmt.getResultSet()).thenReturn(rs);
        when(rs.getMetaData()).thenReturn(rsMeta);
        when(rsMeta.getColumnCount()).thenReturn(2);
        when(rsMeta.getColumnLabel(1)).thenReturn("id");
        when(rsMeta.getColumnLabel(2)).thenReturn("payload");
        when(rsMeta.getColumnTypeName(1)).thenReturn("BIGINT");
        when(rsMeta.getColumnTypeName(2)).thenReturn("VARCHAR");
        when(rsMeta.getColumnType(1)).thenReturn(Types.BIGINT);
        when(rsMeta.getColumnType(2)).thenReturn(Types.VARCHAR);

        AtomicInteger cursor = new AtomicInteger(0);
        when(rs.next()).thenAnswer(inv -> cursor.incrementAndGet() <= limit + 1);
        when(rs.getObject(1)).thenAnswer(inv -> (long) cursor.get());
        when(rs.getObject(2)).thenAnswer(inv -> cursor.get() == 1 ? "L".repeat(70_000) : "ok");

        SqlExportRequest req = rerunRequest(1L, "sales", "SELECT id, payload FROM orders;", "CSV");
        req.setLimit(requested);
        req.setSourceTable("SENTINEL");
        req.setFileName("orders_full");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataExportService.ExportMetadata meta = exportService.export(req, m -> out);

        verify(datasourceAccess).openPrincipalConnection(1L, "sales", true);
        verify(stmt).setMaxRows(limit + 1);
        assertEquals(limit, meta.rowCount());
        assertEquals("SELECT … FROM sales.orders", audit.objectName());
        assertEquals(Map.of("mode", "RERUN", "format", "CSV"), audit.summary());
        assertTrue(meta.truncated());
        assertEquals("orders_full.csv", meta.fileName());

        // Verify full 70,000-char value was NOT truncated at 64 KiB during RERUN export
        String content = out.toString(StandardCharsets.UTF_8);
        assertTrue(content.contains("L".repeat(70_000)));
    }

    @Test
    void rerunPermissionDeniedReturnsDriverMessageWithoutDorisPrefix() throws Exception {
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        when(datasourceAccess.openPrincipalConnection(1L, "sales", true)).thenReturn(conn);
        when(conn.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY))
                .thenReturn(stmt);
        when(stmt.execute("SELECT * FROM secret"))
                .thenThrow(
                        new SQLException(
                                "errCode = 2, detailMessage = SELECT command denied to user"
                                        + " 'default_cluster:odw_m_42_x'@'172.30.80.1' for table"
                                        + " 'default_cluster:sales.secret'",
                                "42000",
                                1142));

        SqlExportRequest req = rerunRequest(1L, "sales", "SELECT * FROM secret", "CSV");
        ForbiddenException ex =
                assertThrows(
                        ForbiddenException.class,
                        () -> exportService.export(req, m -> new ByteArrayOutputStream()));

        assertEquals(
                "没有权限：SELECT command denied to user 'default_cluster:odw_m_42_x'@'172.30.80.1'"
                        + " for table 'default_cluster:sales.secret'（请联系数据源管理员授权）",
                ex.getMessage());
    }

    @Test
    void rerunConnectTimeDoris1105DatabaseDenyThrowsForbiddenWithDriverMessage() throws Exception {
        when(datasourceAccess.openPrincipalConnection(1L, "ds_e2e_db", true))
                .thenThrow(
                        new SQLException(
                                "errCode = 2, detailMessage = Access denied for user"
                                        + " 'default_cluster:odw_m_2_0bae195e25c6' to database"
                                        + " 'default_cluster:ds_e2e_db'",
                                "HY000",
                                1105));

        SqlExportRequest req =
                rerunRequest(1L, "ds_e2e_db", "SELECT * FROM ds_e2e_db.public_dummy", "CSV");
        ForbiddenException ex =
                assertThrows(
                        ForbiddenException.class,
                        () -> exportService.export(req, m -> new ByteArrayOutputStream()));

        assertEquals(
                "没有权限：Access denied for user 'default_cluster:odw_m_2_0bae195e25c6' to"
                        + " database 'default_cluster:ds_e2e_db'（请联系数据源管理员授权）",
                ex.getMessage());
    }

    @Test
    void rowsModeRejectsOver5000Rows() {
        List<Map<String, Object>> rows = new ArrayList<>(5001);
        for (int i = 0; i < 5001; i++) {
            rows.add(Map.of("id", i));
        }
        SqlExportRequest req = new SqlExportRequest();
        req.setMode("ROWS");
        req.setFormat("CSV");
        req.setClusterId(1L);
        req.setColumns(List.of("id"));
        req.setRows(rows);

        IllegalArgumentException ex =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> exportService.export(req, m -> new ByteArrayOutputStream()));
        assertTrue(ex.getMessage().contains("5000"));
    }

    @Test
    void rowsModeRejectsExcessiveColumnsAndOverlongLabels() {
        List<String> tooManyCols = new ArrayList<>(1001);
        for (int i = 0; i < 1001; i++) {
            tooManyCols.add("c" + i);
        }
        SqlExportRequest tooManyColsReq = new SqlExportRequest();
        tooManyColsReq.setMode("ROWS");
        tooManyColsReq.setFormat("CSV");
        tooManyColsReq.setClusterId(1L);
        tooManyColsReq.setColumns(tooManyCols);
        tooManyColsReq.setRows(List.of());

        IllegalArgumentException colsEx =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> exportService.export(tooManyColsReq, m -> new ByteArrayOutputStream()));
        assertTrue(colsEx.getMessage().contains("1000"));

        SqlExportRequest longLabelReq = new SqlExportRequest();
        longLabelReq.setMode("ROWS");
        longLabelReq.setFormat("CSV");
        longLabelReq.setClusterId(1L);
        longLabelReq.setColumnMeta(
                List.of(new SqlQueryColumnMeta("k", "a".repeat(257), "VARCHAR")));
        longLabelReq.setRows(List.of());

        IllegalArgumentException labelEx =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> exportService.export(longLabelReq, m -> new ByteArrayOutputStream()));
        assertTrue(labelEx.getMessage().contains("256"));
    }

    @Test
    void rowsModeUsesUniqueKeysLabelHeadersAndClusterDialect() throws Exception {
        SqlExportRequest req = new SqlExportRequest();
        req.setMode("ROWS");
        req.setFormat("SQL");
        req.setClusterId(2L);
        req.setDatabase("public");
        req.setTargetTable("public.orders");
        req.setFileName("订单导出");
        req.setColumnMeta(
                List.of(
                        new SqlQueryColumnMeta("id", "id", "int8"),
                        new SqlQueryColumnMeta("id_2", "id", "int4"),
                        new SqlQueryColumnMeta("path", "file_path", "varchar")));

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 10);
        row.put("id_2", 20);
        row.put("path", "C:\\tmp\\a'b");
        req.setRows(List.of(row));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataExportService.ExportMetadata meta = exportService.export(req, m -> out);

        assertEquals(1, meta.rowCount());
        assertFalse(meta.truncated());
        assertEquals("订单导出.sql", meta.fileName());
        assertEquals(
                "INSERT INTO \"public\".\"orders\" (\"id\", \"id\", \"file_path\") VALUES (10, 20, 'C:\\tmp\\a''b');\n",
                out.toString(StandardCharsets.UTF_8));

        verify(datasourceAccess, never()).openPrincipalConnection(anyLong(), any(), anyBoolean());
    }

    private static SqlExportRequest rerunRequest(
            Long clusterId, String database, String sql, String format) {
        SqlExportRequest req = new SqlExportRequest();
        req.setMode("RERUN");
        req.setFormat(format);
        req.setClusterId(clusterId);
        req.setDatabase(database);
        req.setSql(sql);
        return req;
    }
}
