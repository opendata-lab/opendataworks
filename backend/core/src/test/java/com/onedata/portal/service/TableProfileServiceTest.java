package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.TableLocation;
import com.onedata.portal.dto.TablePartitionInfo;
import com.onedata.portal.dto.TableProfileDtos.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.DorisClusterMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

@ExtendWith(MockitoExtension.class)
class TableProfileServiceTest {
    @Mock private DataTableService dataTableService;
    @Mock private DatasourceSubjectAccessService datasourceAccess;
    @Mock private DorisConnectionService dorisConnectionService;
    @Mock private DorisClusterMapper dorisClusterMapper;
    @Mock private SpaceAccessService spaces;
    @Mock private Connection connection;
    @Mock private Statement statement;
    @Mock private ResultSet resultSet;

    private TableProfileService service;
    private DataTable orders;
    private DataField idField, statusField, amountField, dateField, restrictedField, jsonField, extra1, extra2;

    @BeforeEach
    void setUp() {
        service = new TableProfileService(
                dataTableService, datasourceAccess, dorisConnectionService, dorisClusterMapper, spaces);
        orders = new DataTable();
        orders.setId(10L);
        orders.setClusterId(1L);
        orders.setDbName("sales");
        orders.setTableName("orders");
        orders.setStatus("active");
        orders.setRowCount(480_000L);

        idField = field(1L, "order_id", "BIGINT", "订单ID");
        statusField = field(2L, "status", "VARCHAR(16)", "状态");
        amountField = field(3L, "amount", "DECIMAL(12,2)", "金额");
        dateField = field(4L, "biz_date", "DATEV2", "日期");
        restrictedField = field(5L, "buyer_phone", "VARCHAR(20)", "手机号");
        jsonField = field(6L, "extra_json", "JSONB", "扩展");
        extra1 = field(7L, "c1", "INT", "c1");
        extra2 = field(8L, "c2", "INT", "c2");

        DorisCluster doris = new DorisCluster();
        doris.setId(1L);
        doris.setSourceType("DORIS");
        lenient().when(dorisClusterMapper.selectById(1L)).thenReturn(doris);
        lenient().when(dataTableService.requireVisible(10L, null)).thenReturn(orders);
        lenient().when(dataTableService.requireTableLocation(orders)).thenReturn(new TableLocation("sales", "orders"));
        lenient().when(dataTableService.visibleFields(orders))
                .thenReturn(List.of(idField, statusField, amountField, dateField, restrictedField, jsonField, extra1, extra2));
        lenient().when(spaces.current()).thenReturn(7L);
        PrincipalContextHolder.setContext(new CurrentPrincipal("101", "dev1", "user", "local"));
    }

    @AfterEach
    void tearDown() {
        PrincipalContextHolder.clear();
    }

    @Test
    void optionsUsesViewerAccountOnlyMarksRestrictedAndPicksLatestByDateRangeUpperBound() throws Exception {
        when(datasourceAccess.openViewerConnection(1L, "sales")).thenReturn(connection);
        when(datasourceAccess.readableColumns(1L, connection, "sales", "orders"))
                .thenReturn(Set.of("order_id", "status", "amount", "biz_date", "extra_json"));
        // 故意让更新分区的名称字典序靠前（p_a < p_b），验证按日期上界而非字典序判最新
        TablePartitionInfo older = partition(201L, "p_b", "dt", "[types: [DATEV2]; keys: [2026-12-26]; ..types: [DATEV2]; keys: [2026-12-27]; )", 100L);
        TablePartitionInfo newer = partition(202L, "p_a", "dt", "[types: [DATEV2]; keys: [2026-12-27]; ..types: [DATEV2]; keys: [2026-12-28]; )", 150L);
        when(dorisConnectionService.listPartitions(connection, "sales", "orders", 20)).thenReturn(List.of(older, newer));

        OptionsResponse opts = service.options(10L);
        assertTrue(opts.supported());
        assertTrue(opts.partitioned());
        assertEquals(202L, opts.defaultPartitionId());
        assertEquals(250L, opts.tableEstimatedRows());
        assertTrue(opts.partitions().get(0).latest());
        assertEquals("p_a", opts.partitions().get(0).partitionName());

        FieldOption phoneOpt = opts.fields().stream().filter(f -> f.name().equals("buyer_phone")).findFirst().orElseThrow();
        assertFalse(phoneOpt.selectable());
        assertEquals("无权限", phoneOpt.disabledReason());
        FieldOption jsonOpt = opts.fields().stream().filter(f -> f.name().equals("extra_json")).findFirst().orElseThrow();
        assertFalse(jsonOpt.selectable());
        assertNotNull(jsonOpt.disabledReason());

        verify(datasourceAccess).openViewerConnection(1L, "sales");
        verify(datasourceAccess, never()).openPrincipalConnection(anyLong(), any(), anyBoolean());
        verify(connection).close();

        // MAXVALUE 或非日期分区无法判定最新 -> defaultPartitionId=null
        TablePartitionInfo maxPart = partition(203L, "p_max", "dt", "[types: [DATEV2]; keys: [2026-12-28]; ..types: [DATEV2]; keys: [MAXVALUE]; )", 10L);
        assertNull(TableProfileService.resolvePartitionOptions(orders, List.of(newer, maxPart)).defaultPartitionId());
        // 非分区表固定全表
        TablePartitionInfo single = partition(301L, "orders", null, null, 500L);
        assertFalse(TableProfileService.resolvePartitionOptions(orders, List.of(single)).partitioned());
    }

    @Test
    void dorisViewIsProfiledAsFullTableWithoutShowPartitions() throws Exception {
        orders.setTableType("VIEW");
        when(datasourceAccess.openViewerConnection(1L, "sales")).thenReturn(connection);
        when(datasourceAccess.readableColumns(1L, connection, "sales", "orders")).thenReturn(Set.of("status"));

        OptionsResponse opts = service.options(10L);
        assertTrue(opts.supported());
        assertFalse(opts.partitioned());
        assertTrue(opts.partitions().isEmpty());
        verify(dorisConnectionService, never()).listPartitions(any(), any(), any(), anyInt());
        assertThrows(IllegalArgumentException.class, () -> service.preview(10L, new PreviewRequest(List.of(2L), 202L)));
    }

    @Test
    void optionsDisablesNonDorisWithoutOpeningViewerConnection() throws Exception {
        DorisCluster mysql = new DorisCluster();
        mysql.setId(2L);
        mysql.setSourceType("MYSQL");
        orders.setClusterId(2L);
        when(dorisClusterMapper.selectById(2L)).thenReturn(mysql);

        OptionsResponse opts = service.options(10L);
        assertFalse(opts.supported());
        assertEquals("MYSQL", opts.sourceType());
        verify(datasourceAccess, never()).openViewerConnection(anyLong(), any());
        assertThrows(IllegalArgumentException.class, () -> service.preview(10L, new PreviewRequest(List.of(2L), null)));
    }

    @Test
    void previewBuildsQuotedSqlWithoutReadingDataAndRejectsForgedInputs() throws Exception {
        when(datasourceAccess.openViewerConnection(1L, "sales")).thenReturn(connection);
        when(datasourceAccess.readableColumns(1L, connection, "sales", "orders"))
                .thenReturn(Set.of("order_id", "status", "amount", "biz_date", "c1", "c2"));
        TablePartitionInfo p27 = partition(202L, "p20261227", "dt", "[types: [DATEV2]; keys: [2026-12-27]; ..types: [DATEV2]; keys: [2026-12-28]; )", 100L);
        when(dorisConnectionService.listPartitions(connection, "sales", "orders", 20)).thenReturn(List.of(p27));

        PreviewResponse prev = service.preview(10L, new PreviewRequest(List.of(2L, 3L), 202L));
        assertEquals("SELECT `status`, `amount`\nFROM `sales`.`orders` PARTITION (`p20261227`)\nLIMIT 10000", prev.sql());
        assertEquals("PARTITION", prev.scope().type());
        assertEquals(100L, prev.estimatedRows());
        // 预览不执行数据查询 Statement
        verify(connection, never()).createStatement(anyInt(), anyInt());

        // 伪造/受限列（仅开发可读、VIEWER 不可读）、跨表列、6 列、非法分区在预览和运行均拒绝
        assertThrows(ForbiddenException.class, () -> service.preview(10L, new PreviewRequest(List.of(2L, 5L), 202L)));
        assertThrows(ForbiddenException.class, () -> service.run(10L, new RunRequest(List.of(2L, 5L), 202L, "q-forged-1")));
        assertThrows(ForbiddenException.class, () -> service.preview(10L, new PreviewRequest(List.of(999L), null)));
        assertThrows(ForbiddenException.class, () -> service.run(10L, new RunRequest(List.of(999L), null, "q-forged-2")));
        assertThrows(IllegalArgumentException.class, () -> service.preview(10L, new PreviewRequest(List.of(1L, 2L, 3L, 4L, 7L, 8L), null)));
        assertThrows(IllegalArgumentException.class, () -> service.run(10L, new RunRequest(List.of(1L, 2L, 3L, 4L, 7L, 8L), null, "q-forged-3")));
        assertThrows(IllegalArgumentException.class, () -> service.preview(10L, new PreviewRequest(List.of(2L, 2L), null)));
        assertThrows(IllegalArgumentException.class, () -> service.preview(10L, new PreviewRequest(List.of(6L), null)));
        assertThrows(IllegalArgumentException.class, () -> service.preview(10L, new PreviewRequest(List.of(2L), 9999L)));
        assertThrows(IllegalArgumentException.class, () -> service.run(10L, new RunRequest(List.of(2L), 9999L, "q-forged-4")));
        assertEquals(0, service.activeQueryCount());

        // 标识符反引号转义
        assertEquals("SELECT `a``b`\nFROM `db``1`.`t``1` PARTITION (`p``1`)\nLIMIT 10000",
                TableProfileService.buildProfileSql("db`1", "t`1", List.of("a`b"), "p`1"));

        // 权限无法验证时拒绝
        when(datasourceAccess.readableColumns(1L, connection, "sales", "orders"))
                .thenThrow(new ForbiddenException("无法验证只读账号的列读取权限"));
        assertThrows(ForbiddenException.class, () -> service.options(10L));
        assertThrows(ForbiddenException.class, () -> service.preview(10L, new PreviewRequest(List.of(2L), null)));
        assertThrows(ForbiddenException.class, () -> service.run(10L, new RunRequest(List.of(2L), null, "q-unverified")));
    }

    @Test
    void runCoversAnchor2AndCapsSampleAt10000RowsForAnchor3() throws Exception {
        when(datasourceAccess.openViewerConnection(1L, "sales")).thenReturn(connection);
        when(datasourceAccess.readableColumns(1L, connection, "sales", "orders"))
                .thenReturn(Set.of("order_id", "status", "amount", "biz_date"));
        TablePartitionInfo p27 = partition(202L, "p20261227", "dt", "[types: [DATEV2]; keys: [2026-12-27]; ..types: [DATEV2]; keys: [2026-12-28]; )", 100L);
        when(dorisConnectionService.listPartitions(connection, "sales", "orders", 20)).thenReturn(List.of(p27));
        when(connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(resultSet);

        // 目2: 同一样本 100 行 status + amount + biz_date
        AtomicInteger rowIdx = new AtomicInteger(0);
        when(resultSet.next()).thenAnswer(inv -> rowIdx.incrementAndGet() <= 100);
        when(resultSet.getString(1)).thenAnswer(inv -> {
            int r = rowIdx.get();
            if (r <= 10) return null;
            return r <= 70 ? "A" : "B";
        });
        when(resultSet.getObject(2)).thenAnswer(inv -> new BigDecimal("10.50"));
        when(resultSet.getObject(3)).thenAnswer(inv -> LocalDate.of(2026, 12, 27));

        RunResponse res2 = service.run(10L, new RunRequest(List.of(2L, 3L, 4L), 202L, "q-anchor2"));
        assertFalse(res2.cancelled());
        assertEquals(100L, res2.sampleRows());
        verify(statement).setFetchSize(Integer.MIN_VALUE); // Connector/J streaming, so the byte budget bounds memory
        verify(statement).setMaxRows(10_000);
        assertEquals(10_000, res2.limit());
        assertEquals(10L, res2.columns().get(0).nullCount());
        assertEquals(0.1d, res2.columns().get(0).nullRate(), 1e-9);
        assertEquals(2L, res2.columns().get(0).distinctCount());
        assertEquals(List.of(new ValueCount("A", 60), new ValueCount("B", 30)), res2.columns().get(0).topValues());
        assertEquals("10.50", res2.columns().get(1).min());
        assertEquals("2026-12-27", res2.columns().get(2).min());
        assertEquals(0, service.activeQueryCount());

        // 目3: 底层有 10,001 行唯一 ID，服务端最多读 10,000 行且不再调用第 10,001 次 next()
        AtomicInteger bigRow = new AtomicInteger(0);
        when(resultSet.next()).thenAnswer(inv -> bigRow.incrementAndGet() <= 10_001);
        when(resultSet.getObject(1)).thenAnswer(inv -> (long) bigRow.get());

        RunResponse res3 = service.run(10L, new RunRequest(List.of(1L), null, "q-anchor3"));
        assertEquals(10_000L, res3.sampleRows());
        assertEquals(10_000, bigRow.get());
        assertEquals(10_000L, res3.columns().get(0).distinctCount());
        assertTrue(res3.columns().get(0).allUnique());

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(statement, times(2)).executeQuery(sqlCaptor.capture());
        assertEquals("SELECT `status`, `amount`, `biz_date`\nFROM `sales`.`orders` PARTITION (`p20261227`)\nLIMIT 10000", sqlCaptor.getAllValues().get(0));
        assertEquals("SELECT `order_id`\nFROM `sales`.`orders`\nLIMIT 10000", sqlCaptor.getAllValues().get(1));
        verify(statement, times(2)).setQueryTimeout(20);
        verify(statement, times(2)).setMaxRows(10_000);
        verify(connection, times(2)).close();
    }

    @Test
    void runReleasesResourcesOnTimeoutAndDisconnectAndSupportsScopedCancel() throws Exception {
        when(datasourceAccess.openViewerConnection(1L, "sales")).thenReturn(connection);
        when(datasourceAccess.readableColumns(1L, connection, "sales", "orders")).thenReturn(Set.of("status"));
        when(connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)).thenReturn(statement);

        // 超时与断连都必须释放连接与登记项
        doThrow(new SQLTimeoutException("timeout")).when(statement).executeQuery(anyString());
        assertThrows(IllegalStateException.class, () -> service.run(10L, new RunRequest(List.of(2L), null, "q-timeout")));
        assertEquals(0, service.activeQueryCount());
        verify(connection, times(1)).close();

        doThrow(new SQLException("Communications link failure")).when(statement).executeQuery(anyString());
        assertThrows(IllegalStateException.class, () -> service.run(10L, new RunRequest(List.of(2L), null, "q-drop")));
        assertEquals(0, service.activeQueryCount());
        verify(connection, times(2)).close();

        // 取消隔离：跨用户、跨空间、跨表均无效；本人本空间本表调用 Statement.cancel() 并清理登记项
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch cancelledLatch = new CountDownLatch(1);
        doAnswer(inv -> {
            cancelledLatch.countDown();
            return null;
        }).when(statement).cancel();
        doAnswer(inv -> {
            entered.countDown();
            assertTrue(cancelledLatch.await(5, TimeUnit.SECONDS));
            throw new SQLException("Query cancelled");
        }).when(statement).executeQuery(anyString());

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<RunResponse> future = pool.submit(() -> PrincipalContextHolder.runWith(
                    new CurrentPrincipal("101", "dev1", "user", "local"),
                    () -> service.run(10L, new RunRequest(List.of(2L), null, "q-slow"))));
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            // 重复活动键拒绝
            assertThrows(IllegalArgumentException.class,
                    () -> service.run(10L, new RunRequest(List.of(2L), null, "q-slow")));

            // 跨用户取消无效
            CancelResponse otherUser = PrincipalContextHolder.runWith(
                    new CurrentPrincipal("202", "other", "user", "local"),
                    () -> service.cancel(10L, new CancelRequest("q-slow")));
            assertFalse(otherUser.cancelled());

            // 跨空间取消无效
            when(spaces.current()).thenReturn(8L);
            assertFalse(service.cancel(10L, new CancelRequest("q-slow")).cancelled());
            when(spaces.current()).thenReturn(7L);

            // 跨表取消无效
            assertFalse(service.cancel(99L, new CancelRequest("q-slow")).cancelled());
            verify(statement, never()).cancel();

            // 本人本空间本表取消成功
            assertTrue(service.cancel(10L, new CancelRequest("q-slow")).cancelled());
            RunResponse res = future.get(5, TimeUnit.SECONDS);
            assertTrue(res.cancelled());
            assertEquals(0, service.activeQueryCount());
            verify(statement, times(1)).cancel();
        } finally {
            pool.shutdownNow();
        }
    }

    private static DataField field(Long id, String name, String type, String comment) {
        DataField f = new DataField();
        f.setId(id);
        f.setTableId(10L);
        f.setFieldName(name);
        f.setFieldType(type);
        f.setFieldComment(comment);
        return f;
    }

    private static TablePartitionInfo partition(Long id, String name, String key, String range, Long rows) {
        TablePartitionInfo p = new TablePartitionInfo();
        p.setPartitionId(id);
        p.setPartitionName(name);
        p.setPartitionKey(key);
        p.setRange(range);
        p.setRowCount(rows);
        return p;
    }
}
