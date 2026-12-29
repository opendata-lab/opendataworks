package com.onedata.portal.service.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.config.DatasourceJdbcProperties;
import com.onedata.portal.config.DorisAuditAccessSyncProperties;
import com.onedata.portal.entity.DorisAuditAccessCheckpoint;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DorisAuditAccessCheckpointMapper;
import com.onedata.portal.mapper.DorisAuditProcessedEventMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.TableAccessDailyMapper;
import com.onedata.portal.mapper.TableAccessUserDailyMapper;
import com.onedata.portal.service.DatasourceAdapterFixtures;
import com.onedata.portal.service.DorisConnectionService;
import com.onedata.portal.service.TableAccessSummaryCache;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

@ExtendWith(MockitoExtension.class)
class DorisAuditAccessSyncServiceTest {

    @Mock private DorisConnectionService dorisConnectionService;
    @Mock private DorisClusterMapper dorisClusterMapper;
    @Mock private DataTableMapper dataTableMapper;
    @Mock private DorisAuditAccessCheckpointMapper checkpointMapper;
    @Mock private DorisAuditProcessedEventMapper processedEventMapper;
    @Mock private TableAccessDailyMapper tableAccessDailyMapper;
    @Mock private TableAccessUserDailyMapper tableAccessUserDailyMapper;
    @Mock private DorisAuditAccessBatchService batchService;

    private DorisAuditAccessSyncService syncService;

    @BeforeEach
    void setUp() {
        PrincipalContextHolder.clear();
        DatasourceJdbcProperties jdbcProperties = new DatasourceJdbcProperties();
        DorisAuditAccessSyncProperties syncProperties = new DorisAuditAccessSyncProperties();
        syncProperties.setSafetyLagMinutes(0);
        syncProperties.setOverlapMinutes(5);
        syncProperties.setBatchSize(100);
        syncService =
                new DorisAuditAccessSyncService(
                        DatasourceAdapterFixtures.registry(jdbcProperties),
                        syncProperties,
                        dorisConnectionService,
                        dorisClusterMapper,
                        dataTableMapper,
                        checkpointMapper,
                        processedEventMapper,
                        tableAccessDailyMapper,
                        tableAccessUserDailyMapper,
                        new DorisAuditSqlTableParser(),
                        batchService,
                        new TableAccessSummaryCache());
    }

    @AfterEach
    void tearDown() {
        PrincipalContextHolder.clear();
    }

    @Test
    void syncActiveClustersUsesSystemConnectionWithoutPrincipal() throws Exception {
        assertNull(PrincipalContextHolder.getContext());

        DorisCluster cluster = new DorisCluster();
        cluster.setId(1L);
        cluster.setClusterName("doris-prod");
        cluster.setSourceType("DORIS");
        cluster.setStatus("active");

        when(dorisClusterMapper.selectList(any())).thenReturn(Collections.singletonList(cluster));
        when(dataTableMapper.selectCount(any())).thenReturn(1L);

        LocalDateTime now = LocalDateTime.of(2026, 12, 9, 12, 0, 0);
        LocalDateTime eventTime = now.minusMinutes(1);
        DorisAuditAccessCheckpoint checkpoint = new DorisAuditAccessCheckpoint();
        checkpoint.setClusterId(1L);
        checkpoint.setCoverageStart(now.minusHours(1));
        checkpoint.setWatermarkTime(now.minusMinutes(5));
        checkpoint.setWatermarkEventKey("");
        checkpoint.setSyncStatus("READY");
        when(checkpointMapper.selectById(1L)).thenReturn(checkpoint);

        // 1. resolveAuditSource connection
        Connection metaConn = mock(Connection.class);
        Statement metaStmt = mock(Statement.class);
        ResultSet metaRs = mock(ResultSet.class);
        ResultSetMetaData rsMeta = mock(ResultSetMetaData.class);
        String[] columns = {"time", "db", "stmt", "user", "query_time", "query_id", "stmt_id"};
        when(metaConn.createStatement()).thenReturn(metaStmt);
        when(metaStmt.executeQuery(anyString())).thenReturn(metaRs);
        when(metaRs.getMetaData()).thenReturn(rsMeta);
        when(rsMeta.getColumnCount()).thenReturn(columns.length);
        for (int i = 0; i < columns.length; i++) {
            when(rsMeta.getColumnLabel(i + 1)).thenReturn(columns[i]);
        }

        // 2. queryAuditSourceNow connection
        Connection nowConn = mock(Connection.class);
        Statement nowStmt = mock(Statement.class);
        ResultSet nowRs = mock(ResultSet.class);
        when(nowConn.createStatement()).thenReturn(nowStmt);
        when(nowStmt.executeQuery("SELECT NOW() AS source_now")).thenReturn(nowRs);
        when(nowRs.next()).thenReturn(true);
        when(nowRs.getObject("source_now")).thenReturn(Timestamp.valueOf(now));

        // 3. queryBatch connection
        Connection batchConn = mock(Connection.class);
        PreparedStatement batchStmt = mock(PreparedStatement.class);
        ResultSet batchRs = mock(ResultSet.class);
        when(batchConn.prepareStatement(anyString())).thenReturn(batchStmt);
        when(batchStmt.executeQuery()).thenReturn(batchRs);
        when(batchRs.next()).thenReturn(true, false);
        when(batchRs.getObject("event_time")).thenReturn(Timestamp.valueOf(eventTime));
        when(batchRs.getString("cursor_key")).thenReturn("q-100");
        when(batchRs.getString("statement_text")).thenReturn("SELECT * FROM orders");
        when(batchRs.getString("database_name")).thenReturn("sales");
        when(batchRs.getString("user_name")).thenReturn("alice");
        when(batchRs.getString("statement_id")).thenReturn("stmt-100");
        when(batchRs.getString("query_id")).thenReturn("q-100");
        when(batchRs.getObject("query_time_ms")).thenReturn(15L);

        when(dorisConnectionService.getSystemConnection(1L))
                .thenReturn(metaConn, nowConn, batchConn);
        when(batchService.applyBatch(
                        eq(1L),
                        eq("`__internal_schema`.`audit_log`"),
                        eq(checkpoint.getCoverageStart()),
                        anyList(),
                        eq(eventTime),
                        eq("q-100"),
                        eq("READY")))
                .thenReturn(new DorisAuditAccessBatchService.BatchApplyResult(1, 0, 1, 1));

        syncService.syncActiveClusters();

        verify(dorisConnectionService, times(3)).getSystemConnection(1L);
        verify(dorisConnectionService, never()).getConnection(any());
        verify(dorisConnectionService, never()).getConnection(any(), any());
        verify(batchService, never()).markFailure(any(), any(), any());
        // #604：窗口边界按审计源墙钟时间绑定，不能走 setTimestamp 的 JVM 时区换算。
        verify(batchStmt, never()).setTimestamp(anyInt(), any());
        verify(batchStmt, times(3)).setObject(anyInt(), any(LocalDateTime.class));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<DorisAuditAccessEvent>> eventsCaptor =
                ArgumentCaptor.forClass(List.class);
        verify(batchService)
                .applyBatch(
                        eq(1L),
                        eq("`__internal_schema`.`audit_log`"),
                        eq(checkpoint.getCoverageStart()),
                        eventsCaptor.capture(),
                        eq(eventTime),
                        eq("q-100"),
                        eq("READY"));
        List<DorisAuditAccessEvent> events = eventsCaptor.getValue();
        assertEquals(1, events.size());
        assertEquals("q-100", events.get(0).getEventKey());
        assertEquals("alice", events.get(0).getUserName());
        assertEquals(1, events.get(0).getTableReferences().size());
        assertEquals("sales", events.get(0).getTableReferences().get(0).getDatabaseName());
        assertEquals("orders", events.get(0).getTableReferences().get(0).getTableName());

        verify(batchService)
                .advanceCheckpoint(
                        1L,
                        "`__internal_schema`.`audit_log`",
                        checkpoint.getCoverageStart(),
                        now,
                        "READY");
    }

    @Test
    void syncSkipsShowStatementsAndStillCountsSelect() throws Exception {
        DorisCluster cluster = new DorisCluster();
        cluster.setId(1L);
        cluster.setClusterName("doris-prod");
        cluster.setSourceType("DORIS");
        cluster.setStatus("active");
        when(dorisClusterMapper.selectList(any())).thenReturn(Collections.singletonList(cluster));
        when(dataTableMapper.selectCount(any())).thenReturn(1L);

        LocalDateTime now = LocalDateTime.of(2026, 12, 28, 12, 0, 0);
        LocalDateTime showTime = now.minusMinutes(2);
        LocalDateTime selectTime = now.minusMinutes(1);
        DorisAuditAccessCheckpoint checkpoint = new DorisAuditAccessCheckpoint();
        checkpoint.setClusterId(1L);
        checkpoint.setCoverageStart(now.minusHours(1));
        checkpoint.setWatermarkTime(now.minusMinutes(5));
        checkpoint.setWatermarkEventKey("");
        checkpoint.setSyncStatus("READY");
        when(checkpointMapper.selectById(1L)).thenReturn(checkpoint);

        Connection metaConn = mock(Connection.class);
        Statement metaStmt = mock(Statement.class);
        ResultSet metaRs = mock(ResultSet.class);
        ResultSetMetaData rsMeta = mock(ResultSetMetaData.class);
        String[] columns = {"time", "db", "stmt", "user", "query_time", "query_id", "stmt_id"};
        when(metaConn.createStatement()).thenReturn(metaStmt);
        when(metaStmt.executeQuery(anyString())).thenReturn(metaRs);
        when(metaRs.getMetaData()).thenReturn(rsMeta);
        when(rsMeta.getColumnCount()).thenReturn(columns.length);
        for (int i = 0; i < columns.length; i++) {
            when(rsMeta.getColumnLabel(i + 1)).thenReturn(columns[i]);
        }

        Connection nowConn = mock(Connection.class);
        Statement nowStmt = mock(Statement.class);
        ResultSet nowRs = mock(ResultSet.class);
        when(nowConn.createStatement()).thenReturn(nowStmt);
        when(nowStmt.executeQuery("SELECT NOW() AS source_now")).thenReturn(nowRs);
        when(nowRs.next()).thenReturn(true);
        when(nowRs.getObject("source_now")).thenReturn(Timestamp.valueOf(now));

        Connection batchConn = mock(Connection.class);
        PreparedStatement batchStmt = mock(PreparedStatement.class);
        ResultSet batchRs = mock(ResultSet.class);
        when(batchConn.prepareStatement(anyString())).thenReturn(batchStmt);
        when(batchStmt.executeQuery()).thenReturn(batchRs);
        when(batchRs.next()).thenReturn(true, true, false);
        when(batchRs.getObject("event_time"))
                .thenReturn(Timestamp.valueOf(showTime), Timestamp.valueOf(selectTime));
        when(batchRs.getString("cursor_key")).thenReturn("q-show", "q-select");
        when(batchRs.getString("statement_text"))
                .thenReturn("  SHOW PARTITIONS FROM sales.orders", "SELECT * FROM sales.orders");
        when(batchRs.getString("database_name")).thenReturn("sales");
        when(batchRs.getString("user_name")).thenReturn("alice");
        when(batchRs.getString("statement_id")).thenReturn("stmt-2");
        when(batchRs.getString("query_id")).thenReturn("q-select");
        when(batchRs.getObject("query_time_ms")).thenReturn(12L);

        when(dorisConnectionService.getSystemConnection(1L))
                .thenReturn(metaConn, nowConn, batchConn);
        when(batchService.applyBatch(
                        eq(1L),
                        eq("`__internal_schema`.`audit_log`"),
                        eq(checkpoint.getCoverageStart()),
                        anyList(),
                        eq(selectTime),
                        eq("q-select"),
                        eq("READY")))
                .thenReturn(new DorisAuditAccessBatchService.BatchApplyResult(1, 0, 1, 1));

        syncService.syncActiveClusters();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<DorisAuditAccessEvent>> eventsCaptor =
                ArgumentCaptor.forClass(List.class);
        verify(batchService)
                .applyBatch(
                        eq(1L),
                        eq("`__internal_schema`.`audit_log`"),
                        eq(checkpoint.getCoverageStart()),
                        eventsCaptor.capture(),
                        eq(selectTime),
                        eq("q-select"),
                        eq("READY"));
        List<DorisAuditAccessEvent> events = eventsCaptor.getValue();
        assertEquals(1, events.size());
        assertEquals("q-select", events.get(0).getEventKey());
        assertEquals("orders", events.get(0).getTableReferences().get(0).getTableName());
    }

    @Test
    void syncFallsBackToAuditLoaderTableOfDoris12To20() throws Exception {
        DorisCluster cluster = new DorisCluster();
        cluster.setId(1L);
        cluster.setClusterName("doris-2.0");
        cluster.setSourceType("DORIS");
        cluster.setStatus("active");
        when(dorisClusterMapper.selectList(any())).thenReturn(Collections.singletonList(cluster));
        when(dataTableMapper.selectCount(any())).thenReturn(1L);

        LocalDateTime now = LocalDateTime.of(2026, 12, 11, 12, 0, 0);
        DorisAuditAccessCheckpoint checkpoint = new DorisAuditAccessCheckpoint();
        checkpoint.setClusterId(1L);
        checkpoint.setCoverageStart(now.minusHours(1));
        checkpoint.setWatermarkTime(now.minusMinutes(5));
        checkpoint.setWatermarkEventKey("");
        checkpoint.setSyncStatus("READY");
        when(checkpointMapper.selectById(1L)).thenReturn(checkpoint);

        // Doris 2.0 没有 __internal_schema.audit_log，auditloader 插件写 doris_audit_log_tbl__。
        Connection metaConn = mock(Connection.class);
        Statement metaStmt = mock(Statement.class);
        ResultSet metaRs = mock(ResultSet.class);
        ResultSetMetaData rsMeta = mock(ResultSetMetaData.class);
        String[] columns = {"query_id", "time", "user", "db", "query_time", "stmt_id", "stmt"};
        when(metaConn.createStatement()).thenReturn(metaStmt);
        when(metaStmt.executeQuery("SELECT * FROM `__internal_schema`.`audit_log` LIMIT 1"))
                .thenThrow(new java.sql.SQLException("Unknown database '__internal_schema'"));
        when(metaStmt.executeQuery("SELECT * FROM `doris_audit_db__`.`doris_audit_log_tbl__` LIMIT 1"))
                .thenReturn(metaRs);
        when(metaRs.getMetaData()).thenReturn(rsMeta);
        when(rsMeta.getColumnCount()).thenReturn(columns.length);
        for (int i = 0; i < columns.length; i++) {
            when(rsMeta.getColumnLabel(i + 1)).thenReturn(columns[i]);
        }

        Connection nowConn = mock(Connection.class);
        Statement nowStmt = mock(Statement.class);
        ResultSet nowRs = mock(ResultSet.class);
        when(nowConn.createStatement()).thenReturn(nowStmt);
        when(nowStmt.executeQuery("SELECT NOW() AS source_now")).thenReturn(nowRs);
        when(nowRs.next()).thenReturn(true);
        when(nowRs.getObject("source_now")).thenReturn(Timestamp.valueOf(now));

        Connection batchConn = mock(Connection.class);
        PreparedStatement batchStmt = mock(PreparedStatement.class);
        ResultSet batchRs = mock(ResultSet.class);
        ArgumentCaptor<String> batchSql = ArgumentCaptor.forClass(String.class);
        when(batchConn.prepareStatement(batchSql.capture())).thenReturn(batchStmt);
        when(batchStmt.executeQuery()).thenReturn(batchRs);
        when(batchRs.next()).thenReturn(false);

        when(dorisConnectionService.getSystemConnection(1L))
                .thenReturn(metaConn, nowConn, batchConn);

        syncService.syncActiveClusters();

        assertEquals(true, batchSql.getValue().contains("`doris_audit_db__`.`doris_audit_log_tbl__`"));
        verify(batchService, never()).markFailure(any(), any(), any());
        verify(batchService)
                .advanceCheckpoint(
                        1L,
                        "`doris_audit_db__`.`doris_audit_log_tbl__`",
                        checkpoint.getCoverageStart(),
                        now,
                        "READY");
    }

    @Test
    void querySlowOrLargeQueriesReadsScanMetricsAndSkipsSystemSchemas() throws Exception {
        LocalDateTime now = LocalDateTime.of(2026, 12, 15, 10, 0, 0);

        Connection metaConn = mock(Connection.class);
        Statement metaStmt = mock(Statement.class);
        ResultSet metaRs = mock(ResultSet.class);
        ResultSetMetaData rsMeta = mock(ResultSetMetaData.class);
        String[] columns = {"time", "db", "stmt", "user", "query_time", "query_id", "scan_rows", "scan_bytes"};
        when(metaConn.createStatement()).thenReturn(metaStmt);
        when(metaStmt.executeQuery(anyString())).thenReturn(metaRs);
        when(metaRs.getMetaData()).thenReturn(rsMeta);
        when(rsMeta.getColumnCount()).thenReturn(columns.length);
        for (int i = 0; i < columns.length; i++) {
            when(rsMeta.getColumnLabel(i + 1)).thenReturn(columns[i]);
        }

        Connection nowConn = mock(Connection.class);
        Statement nowStmt = mock(Statement.class);
        ResultSet nowRs = mock(ResultSet.class);
        when(nowConn.createStatement()).thenReturn(nowStmt);
        when(nowStmt.executeQuery("SELECT NOW() AS source_now")).thenReturn(nowRs);
        when(nowRs.next()).thenReturn(true);
        when(nowRs.getObject("source_now")).thenReturn(Timestamp.valueOf(now));

        Connection queryConn = mock(Connection.class);
        PreparedStatement queryStmt = mock(PreparedStatement.class);
        ResultSet queryRs = mock(ResultSet.class);
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        when(queryConn.prepareStatement(sqlCaptor.capture())).thenReturn(queryStmt);
        when(queryStmt.executeQuery()).thenReturn(queryRs);
        when(queryRs.next()).thenReturn(true, true, false);
        when(queryRs.getString("database_name")).thenReturn("__internal_schema", "analytics");
        when(queryRs.getString("query_id")).thenReturn("q-slow-1");
        when(queryRs.getObject("event_time")).thenReturn(Timestamp.valueOf(now.minusMinutes(10)));
        when(queryRs.getString("user_name")).thenReturn("bi_user");
        when(queryRs.getString("statement_text")).thenReturn("SELECT * FROM analytics.big_table");
        when(queryRs.getObject("query_time_ms")).thenReturn(42_000L);
        when(queryRs.getObject("scan_rows")).thenReturn(120_000_000L);
        when(queryRs.getObject("scan_bytes")).thenReturn(60L * 1024 * 1024 * 1024);

        when(dorisConnectionService.getSystemConnection(1L))
                .thenReturn(metaConn, nowConn, queryConn);

        List<DorisAuditQueryRecord> records = syncService.querySlowOrLargeQueries(
                1L, 24, 30_000L, 100_000_000L, 50L * 1024 * 1024 * 1024, 50);

        assertEquals(true, sqlCaptor.getValue().contains("`scan_rows` > ?"));
        assertEquals(true, sqlCaptor.getValue().contains("`scan_bytes` > ?"));
        assertEquals(1, records.size());
        assertEquals("q-slow-1", records.get(0).getQueryId());
        assertEquals("analytics", records.get(0).getDatabaseName());
        assertEquals(42_000L, records.get(0).getQueryTimeMs());
        assertEquals(120_000_000L, records.get(0).getScanRows());
    }
}
