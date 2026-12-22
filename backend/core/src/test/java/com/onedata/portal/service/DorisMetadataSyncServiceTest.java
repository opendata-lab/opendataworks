package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.onedata.portal.config.DatasourceJdbcProperties;
import com.onedata.portal.entity.DataField;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.MetadataSyncHistory;
import com.onedata.portal.entity.TableStatisticsHistory;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.TableStatisticsHistoryMapper;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import com.onedata.portal.scheduled.DataSourceMetadataStatisticsSyncTask;
import com.onedata.portal.scheduled.DataSourceMetadataAutoSyncTask;
import java.util.Optional;

@ExtendWith(MockitoExtension.class)
class DorisMetadataSyncServiceTest {

    @Mock private DorisConnectionService dorisConnectionService;

    @Mock private DorisClusterMapper dorisClusterMapper;
    @Mock private com.onedata.portal.mapper.SpaceDatasourceMapper sources;

    @Mock private DataTableMapper dataTableMapper;

    @Mock private DataFieldMapper dataFieldMapper;

    @Mock private MetadataSyncHistoryService history;


    @Mock private TableStatisticsHistoryMapper tableStatisticsHistoryMapper;

    @Mock private TableMetadataVersionService tableMetadataVersionService;

    @Spy
    private DatasourceAdapterRegistry adapterRegistry =
            DatasourceAdapterFixtures.registry(new DatasourceJdbcProperties());

    @InjectMocks private DorisMetadataSyncService service;

    @BeforeEach
    void setUp() {
        var source = new com.onedata.portal.entity.SpaceDatasource();
        source.setClusterId(1L);
        source.setSpaceId(7L);
        source.setId(9L);
        source.setAutoSync(1);
        source.setStatus("active");
        lenient().when(sources.selectOne(any())).thenReturn(source);
        lenient().when(sources.selectList(any())).thenReturn(List.of(source));
        DorisCluster cluster = new DorisCluster();
        cluster.setId(1L);
        cluster.setSourceType("DORIS");
        cluster.setStatus("active");
        cluster.setAutoSync(1);

        lenient().when(dorisClusterMapper.selectById(1L)).thenReturn(cluster);
        lenient().when(dorisClusterMapper.selectList(any())).thenReturn(List.of(cluster));
        lenient()
                .when(
                        dorisConnectionService.getTableCreateInfoAsSystem(
                                anyLong(), anyString(), anyString()))
                .thenReturn(Collections.emptyMap());
        lenient()
                .when(
                        dorisConnectionService.getColumnsInTableAsSystem(
                                anyLong(), anyString(), anyString()))
                .thenReturn(Collections.emptyList());
    }

    @Test
    void syncTableExplainsWhenSourceAccountCannotSeeTable() {
        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(Collections.emptyList());
        when(dorisConnectionService.getTablesInDatabase(1L, "dw"))
                .thenReturn(Collections.singletonList(dorisTable("orders", "")));

        DorisMetadataSyncService.SyncResult result = service.syncTable(1L, "dw", "orders");

        assertEquals("FAILED", result.getStatus());
        assertEquals(
                Collections.singletonList("表 dw.orders 对当前用户可见，但数据源同步账号无权查看，请检查同步账号权限"),
                result.getErrors());
        verifyNoInteractions(dataTableMapper);
    }

    @Test
    void syncTableDoesNotClaimMissingTableWhenNeitherAccountCanSeeIt() {
        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(Collections.emptyList());

        DorisMetadataSyncService.SyncResult result = service.syncTable(1L, "dw", "orders");

        assertEquals(
                Collections.singletonList("数据源同步账号未查到表 dw.orders，请使用有权限的账号确认表是否存在"),
                result.getErrors());
    }

    @Test
    void syncDatabaseMarksNewMysqlTableAsPhysicalObject() {
        DorisCluster cluster = new DorisCluster();
        cluster.setId(1L);
        cluster.setSourceType("MYSQL");
        when(dorisClusterMapper.selectById(1L)).thenReturn(cluster);
        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(Collections.singletonList(dorisTable("fact_orders", "order facts")));
        when(dataTableMapper.selectList(any())).thenReturn(Collections.emptyList());

        service.syncDatabase(1L, "dw", null);

        ArgumentCaptor<DataTable> captor = ArgumentCaptor.forClass(DataTable.class);
        verify(dataTableMapper).insert(captor.capture());
        assertEquals(1, captor.getValue().getIsSynced());
        assertEquals(1L, captor.getValue().getClusterId());
    }

    @Test
    void syncDatabaseRepairsMysqlPhysicalStateAndKeepsNextSyncUnchanged() {
        DorisCluster cluster = new DorisCluster();
        cluster.setId(1L);
        cluster.setSourceType("MYSQL");
        when(dorisClusterMapper.selectById(1L)).thenReturn(cluster);
        DataTable existing = existingTable("dw", "fact_orders", "order facts");
        existing.setIsSynced(0);
        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(Collections.singletonList(dorisTable("fact_orders", "order facts")));
        when(dataTableMapper.selectList(any())).thenReturn(Collections.singletonList(existing));
        when(dataFieldMapper.selectList(any())).thenReturn(Collections.emptyList());

        DorisMetadataSyncService.SyncResult repaired = service.syncDatabase(1L, "dw", null);
        DorisMetadataSyncService.SyncResult repeated = service.syncDatabase(1L, "dw", null);

        verify(dataTableMapper).updateById(any(DataTable.class));
        assertEquals(1, existing.getIsSynced());
        assertEquals(1, repaired.getUpdatedTables());
        assertEquals(0, repeated.getUpdatedTables());
    }

    @Test
    void syncDatabaseSetsLayerFromPrefixForNewTable() {
        Map<String, Object> dorisTable = new HashMap<>();
        dorisTable.put("tableName", "dwd_order_detail");
        dorisTable.put("tableComment", "order detail");

        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(Collections.singletonList(dorisTable));
        when(dataTableMapper.selectList(any())).thenReturn(Collections.emptyList());

        service.syncDatabase(1L, "dw", null);

        ArgumentCaptor<DataTable> captor = ArgumentCaptor.forClass(DataTable.class);
        verify(dataTableMapper).insert(captor.capture());
        assertEquals("DWD", captor.getValue().getLayer());
    }

    @Test
    void syncDatabaseCorrectsLayerFromPrefixForExistingTable() {
        DataTable existing = new DataTable();
        existing.setId(10L);
        existing.setClusterId(1L);
        existing.setDbName("dw");
        existing.setTableName("ads_sales_summary");
        existing.setLayer("ODS");
        existing.setStatus("active");

        Map<String, Object> dorisTable = new HashMap<>();
        dorisTable.put("tableName", "ads_sales_summary");
        dorisTable.put("tableComment", "sales summary");

        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(Collections.singletonList(dorisTable));
        when(dataTableMapper.selectList(any())).thenReturn(Collections.singletonList(existing));
        when(dataFieldMapper.selectList(any())).thenReturn(Collections.emptyList());

        service.syncDatabase(1L, "dw", null);

        ArgumentCaptor<DataTable> captor = ArgumentCaptor.forClass(DataTable.class);
        verify(dataTableMapper).updateById(captor.capture());
        assertEquals("ADS", captor.getValue().getLayer());
    }

    @Test
    void syncDatabaseLeavesUnchangedExistingTableUntouched() {
        DataTable existing = existingTable("dw", "fact_orders", "order facts");

        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(Collections.singletonList(dorisTable("fact_orders", "order facts")));
        when(dataTableMapper.selectList(any())).thenReturn(Collections.singletonList(existing));
        when(dataFieldMapper.selectList(any())).thenReturn(Collections.emptyList());

        DorisMetadataSyncService.SyncResult result = service.syncDatabase(1L, "dw", null);

        verify(dataTableMapper, never()).updateById(any(DataTable.class));
        assertEquals(0, result.getUpdatedTables());
    }

    @Test
    void syncDatabaseUpdatesTableCommentAndCountsUpdatedTable() {
        DataTable existing = existingTable("dw", "fact_orders", "old comment");

        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(Collections.singletonList(dorisTable("fact_orders", "new comment")));
        when(dataTableMapper.selectList(any())).thenReturn(Collections.singletonList(existing));
        when(dataFieldMapper.selectList(any())).thenReturn(Collections.emptyList());

        DorisMetadataSyncService.SyncResult result = service.syncDatabase(1L, "dw", null);

        ArgumentCaptor<DataTable> captor = ArgumentCaptor.forClass(DataTable.class);
        verify(dataTableMapper).updateById(captor.capture());
        assertEquals("new comment", captor.getValue().getTableComment());
        assertNotNull(captor.getValue().getSyncTime());
        assertEquals(1, result.getUpdatedTables());
    }

    @Test
    void syncDatabaseUpdatesChangedFieldsWithoutCountingTableUpdate() {
        DataTable existing = existingTable("dw", "fact_orders", "order facts");
        DataField localField = localField(100L, 10L, "amount", "DECIMAL(10,2)", "amount", 1);

        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(Collections.singletonList(dorisTable("fact_orders", "order facts")));
        when(dorisConnectionService.getColumnsInTableAsSystem(1L, "dw", "fact_orders"))
                .thenReturn(
                        Collections.singletonList(
                                dorisColumn("amount", "DECIMAL(20,2)", "order amount", 2)));
        when(dataTableMapper.selectList(any())).thenReturn(Collections.singletonList(existing));
        when(dataFieldMapper.selectList(any())).thenReturn(Collections.singletonList(localField));

        DorisMetadataSyncService.SyncResult result = service.syncDatabase(1L, "dw", null);

        ArgumentCaptor<DataField> fieldCaptor = ArgumentCaptor.forClass(DataField.class);
        verify(dataFieldMapper).update(fieldCaptor.capture(), any());
        assertEquals("DECIMAL(20,2)", fieldCaptor.getValue().getFieldType());
        assertEquals("order amount", fieldCaptor.getValue().getFieldComment());
        assertEquals(2, fieldCaptor.getValue().getFieldOrder());

        ArgumentCaptor<DataTable> tableCaptor = ArgumentCaptor.forClass(DataTable.class);
        verify(dataTableMapper).updateById(tableCaptor.capture());
        assertEquals(10L, tableCaptor.getValue().getId());
        assertNotNull(tableCaptor.getValue().getSyncTime());
        assertEquals(0, result.getUpdatedTables());
        assertEquals(1, result.getUpdatedFields());
    }

    @Test
    void removedDefaultIsExplicitlyClearedAndNextSyncHasNoFieldChanges() {
        DataField field = localField(100L, 10L, "amount", "DECIMAL(10,2)", "amount", 1);
        field.setDefaultValue("");
        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(Collections.singletonList(dorisTable("fact_orders", "order facts")));
        when(dorisConnectionService.getColumnsInTableAsSystem(1L, "dw", "fact_orders"))
                .thenReturn(
                        Collections.singletonList(
                                dorisColumn("amount", "DECIMAL(10,2)", "amount", 1)));
        when(dataTableMapper.selectList(any()))
                .thenReturn(
                        Collections.singletonList(
                                existingTable("dw", "fact_orders", "order facts")));
        when(dataFieldMapper.selectList(any())).thenReturn(Collections.singletonList(field));

        DorisMetadataSyncService.SyncResult first = service.syncDatabase(1L, "dw", null);
        DorisMetadataSyncService.SyncResult repeated = service.syncDatabase(1L, "dw", null);

        ArgumentCaptor<UpdateWrapper> wrapper = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(dataFieldMapper).update(any(DataField.class), wrapper.capture());
        assertEquals(
                "default_value=#{ew.paramNameValuePairs.MPGENVAL1}",
                wrapper.getValue().getSqlSet());
        assertEquals(null, wrapper.getValue().getParamNameValuePairs().get("MPGENVAL1"));
        assertEquals(null, field.getDefaultValue());
        assertEquals(1, first.getUpdatedFields());
        assertEquals(0, repeated.getUpdatedFields());
    }

    @Test
    void sqlEmptyStringDefaultRemainsDifferentFromNoDefault() {
        DataField field = localField(100L, 10L, "amount", "DECIMAL(10,2)", "amount", 1);
        Map<String, Object> column = dorisColumn("amount", "DECIMAL(10,2)", "amount", 1);
        column.put("defaultValue", "");
        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(Collections.singletonList(dorisTable("fact_orders", "order facts")));
        when(dorisConnectionService.getColumnsInTableAsSystem(1L, "dw", "fact_orders"))
                .thenReturn(Collections.singletonList(column));
        when(dataTableMapper.selectList(any()))
                .thenReturn(
                        Collections.singletonList(
                                existingTable("dw", "fact_orders", "order facts")));
        when(dataFieldMapper.selectList(any())).thenReturn(Collections.singletonList(field));

        DorisMetadataSyncService.SyncResult first = service.syncDatabase(1L, "dw", null);
        DorisMetadataSyncService.SyncResult repeated = service.syncDatabase(1L, "dw", null);

        verify(dataFieldMapper).update(any(DataField.class), any());
        assertEquals("", field.getDefaultValue());
        assertEquals(1, first.getUpdatedFields());
        assertEquals(0, repeated.getUpdatedFields());
    }

    @Test
    void auditDatabaseDoesNotWriteTableStatistics() {
        DataTable existing = existingTable("dw", "fact_orders", "order facts");
        existing.setRowCount(1L);
        existing.setStorageSize(2L);
        existing.setDorisUpdateTime(LocalDateTime.of(2026, 5, 13, 10, 0));

        Map<String, Object> dorisTable = dorisTable("fact_orders", "order facts");
        dorisTable.put("tableRows", 9L);
        dorisTable.put("dataLength", 20L);
        dorisTable.put("updateTime", Timestamp.valueOf(LocalDateTime.of(2026, 5, 14, 10, 0)));

        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(Collections.singletonList(dorisTable));
        when(dataTableMapper.selectList(any())).thenReturn(Collections.singletonList(existing));
        when(dataFieldMapper.selectList(any())).thenReturn(Collections.emptyList());
        lenient()
                .when(
                        dorisConnectionService.getTableRuntimeStats(
                                eq(1L), eq("dw"), eq("fact_orders")))
                .thenReturn(Optional.empty());

        DorisMetadataSyncService.AuditResult result = service.auditDatabase(1L, "dw", null);

        verify(dataTableMapper, never()).updateById(any(DataTable.class));
        assertEquals(0, result.getStatisticsSynced());
    }

    @Test
    void syncTableStatisticsOnlyUpdatesChangedStatsAndRecordsHistory() {
        LocalDateTime updateTime = LocalDateTime.of(2026, 5, 14, 11, 0);
        DataTable existing = existingTable("dw", "fact_orders", "order facts");
        existing.setRowCount(1L);
        existing.setStorageSize(2L);
        existing.setDorisUpdateTime(LocalDateTime.of(2026, 5, 13, 11, 0));

        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(Collections.singletonList(dorisTable("fact_orders", "order facts")));
        when(dataTableMapper.selectOne(any())).thenReturn(existing);
        when(dorisConnectionService.getTableRuntimeStats(eq(1L), eq("dw"), eq("fact_orders")))
                .thenReturn(Optional.of(runtimeStats(9L, 20L, updateTime)));

        DorisMetadataSyncService.SyncResult result =
                service.syncTableStatisticsOnly(1L, "dw", "fact_orders");

        ArgumentCaptor<DataTable> tableCaptor = ArgumentCaptor.forClass(DataTable.class);
        verify(dataTableMapper).updateById(tableCaptor.capture());
        assertEquals(9L, tableCaptor.getValue().getRowCount());
        assertEquals(20L, tableCaptor.getValue().getStorageSize());
        assertEquals(updateTime, tableCaptor.getValue().getDorisUpdateTime());
        assertNotNull(tableCaptor.getValue().getSyncTime());

        ArgumentCaptor<TableStatisticsHistory> historyCaptor =
                ArgumentCaptor.forClass(TableStatisticsHistory.class);
        verify(tableStatisticsHistoryMapper).insert(historyCaptor.capture());
        assertEquals(10L, historyCaptor.getValue().getTableId());
        assertEquals(1L, historyCaptor.getValue().getClusterId());
        assertEquals("dw", historyCaptor.getValue().getDatabaseName());
        assertEquals("fact_orders", historyCaptor.getValue().getTableName());
        assertEquals(9L, historyCaptor.getValue().getRowCount());
        assertEquals(20L, historyCaptor.getValue().getDataSize());
        assertEquals(updateTime, historyCaptor.getValue().getTableLastUpdateTime());

        assertEquals(1, result.getUpdatedTables());
        verifyNoInteractions(dataFieldMapper);
        verify(dorisConnectionService, never())
                .getTableCreateInfoAsSystem(anyLong(), anyString(), anyString());
        verify(dorisConnectionService, never())
                .getColumnsInTableAsSystem(anyLong(), anyString(), anyString());
    }

    @Test
    void syncTableStatisticsOnlySkipsUnchangedStats() {
        LocalDateTime updateTime = LocalDateTime.of(2026, 5, 14, 11, 0);
        DataTable existing = existingTable("dw", "fact_orders", "order facts");
        existing.setRowCount(9L);
        existing.setStorageSize(20L);
        existing.setDorisUpdateTime(updateTime);

        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(Collections.singletonList(dorisTable("fact_orders", "order facts")));
        when(dataTableMapper.selectOne(any())).thenReturn(existing);
        when(dorisConnectionService.getTableRuntimeStats(eq(1L), eq("dw"), eq("fact_orders")))
                .thenReturn(Optional.of(runtimeStats(9L, 20L, updateTime)));

        DorisMetadataSyncService.SyncResult result =
                service.syncTableStatisticsOnly(1L, "dw", "fact_orders");

        verify(dataTableMapper, never()).updateById(any(DataTable.class));
        verify(tableStatisticsHistoryMapper, never()).insert(any(TableStatisticsHistory.class));
        assertEquals(0, result.getUpdatedTables());
        verifyNoInteractions(dataFieldMapper);
        verify(dorisConnectionService, never())
                .getTableCreateInfoAsSystem(anyLong(), anyString(), anyString());
        verify(dorisConnectionService, never())
                .getColumnsInTableAsSystem(anyLong(), anyString(), anyString());
    }

    @Test
    void inventoryCollectsNewTableFields() {
        var cluster = dorisClusterMapper.selectById(1L);
        when(dorisConnectionService.getAllDatabasesAsSystem(1L)).thenReturn(List.of("dw"));
        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw")).thenReturn(List.of(dorisTable("t1", "")));
        when(dorisConnectionService.getColumnsInTableAsSystem(1L, "dw", "t1"))
                .thenReturn(List.of(dorisColumn("amount", "INT", "", 1)));
        new DataSourceMetadataStatisticsSyncTask(sources, dorisClusterMapper, service, history).scheduleStatisticsSync();
        var field = ArgumentCaptor.forClass(DataField.class);
        verify(dataFieldMapper).insert(field.capture());
        assertEquals("amount", field.getValue().getFieldName());
    }

    @Test
    void alterRefreshReadsAddedColumn() {
        dorisClusterMapper.selectById(1L).setStatus("active");
        when(dataTableMapper.selectOne(any())).thenReturn(existingTable("dw", "t1", ""));
        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw")).thenReturn(List.of(dorisTable("t1", "")));
        when(dorisConnectionService.getColumnsInTableAsSystem(1L, "dw", "t1"))
                .thenReturn(List.of(dorisColumn("added", "INT", "", 1)));
        new DataSourceMetadataAutoSyncTask(sources, dorisClusterMapper, service, history)
                .refresh(new MetadataRefresh(1L, "dw", "t1", false, 7L));
        var field = ArgumentCaptor.forClass(DataField.class);
        verify(dataFieldMapper).insert(field.capture());
        assertEquals("added", field.getValue().getFieldName());
    }

    @Test
    void partialInventoryNeverDeletesTablesFromAnotherSlot() {
        var cluster = new DorisCluster();
        cluster.setId(1L);
        cluster.setSourceType("MYSQL");
        cluster.setStatus("active");
        when(dorisClusterMapper.selectList(any())).thenReturn(List.of());
        when(dorisClusterMapper.selectById(1L)).thenReturn(cluster);
        when(dataTableMapper.selectList(any())).thenReturn(List.of(
                existingTable("dw", "a", ""), existingTable("hidden", "b", ""), existingTable("hidden", "c", "")));
        when(dorisConnectionService.getAllDatabasesAsSystem(1L)).thenReturn(List.of("dw"));
        new DataSourceMetadataStatisticsSyncTask(sources, dorisClusterMapper, service, history).scheduleStatisticsSync();
        verify(dataTableMapper, never()).deleteById(anyLong());
        verifyNoInteractions(dataFieldMapper);
        var result = ArgumentCaptor.forClass(DorisMetadataSyncService.SyncResult.class);
        verify(history).record(any(), eq(9L), eq("auto"), eq("all"), eq("inventory"), any(), result.capture());
        assertEquals("SUCCESS", result.getValue().getStatus());
        assertEquals(0, result.getValue().getDeletedTables());
        assertTrue(result.getValue().getErrors().isEmpty());
    }

    @Test
    void dorisComputeSourceFullInventoryDeletesMissingTableAndBlocksHalfDeletion() {
        var keep1 = existingTable("dw", "keep1", "");
        keep1.setId(10L);
        var keep2 = existingTable("dw", "keep2", "");
        keep2.setId(11L);
        var gone = existingTable("dw", "gone", "");
        gone.setId(12L);
        when(dataTableMapper.selectList(any())).thenReturn(List.of(keep1, keep2, gone));
        when(dorisConnectionService.getAllDatabasesAsSystem(1L)).thenReturn(List.of("dw"));
        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(List.of(dorisTable("keep1", ""), dorisTable("keep2", "")));
        new DataSourceMetadataStatisticsSyncTask(sources, dorisClusterMapper, service, history).scheduleStatisticsSync();
        verify(dataTableMapper).deleteById(12L);
        verify(dataFieldMapper).delete(any());

        // > 50% missing is blocked
        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(List.of(dorisTable("keep1", "")));
        var blocked = DatasourceSubjectAccessService.platform(1L, () -> service.syncInventory(1L));
        assertEquals(2, blocked.getBlockedDeletedTables());
        assertEquals(0, blocked.getDeletedTables());
    }

    @Test
    void failedDatabaseListingIsNotAnEmptyInventory() {
        when(dataTableMapper.selectList(any())).thenReturn(List.of(
                existingTable("dw", "t2", ""), existingTable("another", "keep", "")));
        when(dorisConnectionService.getAllDatabasesAsSystem(1L)).thenReturn(List.of("dw", "another"));
        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenThrow(new IllegalStateException("denied"));
        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "another"))
                .thenReturn(List.of(dorisTable("keep", "")));
        var result = service.syncAllMetadata(1L);
        assertEquals(0, result.getDeletedTables());
        assertEquals(0, result.getBlockedDeletedTables());
        assertEquals(1, result.getErrors().size());
        verify(dataTableMapper, never()).deleteById(anyLong());
    }

    @Test
    void concurrentCreationAutoSyncAndManualSyncSerializeAfterCommitWithoutDuplicateKeyFailure()
            throws Exception {
        DorisCluster cluster = dorisClusterMapper.selectById(1L);
        cluster.setStatus("active");
        cluster.setAutoSync(1);
        cluster.setClusterName("e2e_pg");

        List<DataTable> committed = new CopyOnWriteArrayList<>();
        Set<String> activeKeys = ConcurrentHashMap.newKeySet();
        ThreadLocal<List<DataTable>> txBuffer = new ThreadLocal<>();
        TransactionTemplate commitTrackingTx = new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                txBuffer.set(new ArrayList<>());
                try {
                    T value = action.doInTransaction(null);
                    committed.addAll(txBuffer.get());
                    return value;
                } finally {
                    txBuffer.remove();
                }
            }
        };
        var lockedService = new DorisMetadataSyncService(adapterRegistry, dorisConnectionService,
                dorisClusterMapper, dataTableMapper, dataFieldMapper,
                tableStatisticsHistoryMapper, tableMetadataVersionService, commitTrackingTx);

        DorisClusterService clusterService = mock(DorisClusterService.class);
        when(clusterService.getById(1L)).thenReturn(cluster);
        when(history.record(eq(cluster), anyString(), eq("all"), any(), any(), any()))
                .thenAnswer(inv -> { var h = new MetadataSyncHistory(); h.setId(1L); return h; });
        when(dataTableMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(committed));
        when(dataFieldMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(dataTableMapper.insert(any(DataTable.class))).thenAnswer(inv -> {
            DataTable table = inv.getArgument(0);
            String key = table.getClusterId() + ":" + table.getDbName() + ":" + table.getTableName();
            if (!activeKeys.add(key)) {
                throw new DuplicateKeyException("Duplicate entry for key 'uk_cluster_db_table'");
            }
            table.setId(100L);
            txBuffer.get().add(table);
            return 1;
        });

        CountDownLatch autoEntered = new CountDownLatch(1);
        CountDownLatch releaseAuto = new CountDownLatch(1);
        AtomicInteger dbListCalls = new AtomicInteger();
        when(dorisConnectionService.getAllDatabasesAsSystem(1L)).thenAnswer(inv -> {
            if (dbListCalls.incrementAndGet() == 1) {
                autoEntered.countDown();
                assertTrue(releaseAuto.await(5, TimeUnit.SECONDS));
            }
            return List.of("public");
        });
        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "public"))
                .thenReturn(List.of(dorisTable("orders_a", "")));

        var autoTask = new DataSourceMetadataAutoSyncTask(sources, dorisClusterMapper, lockedService, history);
        var manualService = new DataTableMetadataSyncService(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class), lockedService, history, clusterService,
                mock(DataTableService.class), mock(DatasourceSubjectAccessService.class));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> autoFuture = pool.submit(
                    () -> autoTask.refresh(new MetadataRefresh(1L, null, null, false, 7L)));
            assertTrue(autoEntered.await(5, TimeUnit.SECONDS));
            Future<Map<String, Object>> manualFuture = pool.submit(() -> manualService.syncAll(1L));
            Thread.sleep(50);
            assertEquals(1, dbListCalls.get());

            releaseAuto.countDown();
            autoFuture.get(5, TimeUnit.SECONDS);
            Map<String, Object> manual = manualFuture.get(5, TimeUnit.SECONDS);
            assertEquals(true, manual.get("success"));
            assertEquals("SUCCESS", manual.get("status"));
            assertEquals(Collections.emptyList(), manual.get("errors"));
            assertEquals(0, manual.get("newTables"));
            verify(dataTableMapper, times(1)).insert(any(DataTable.class));
        } finally {
            releaseAuto.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void differentClustersSyncConcurrentlyWithoutBlockingEachOther() throws Exception {
        DorisCluster cluster2 = new DorisCluster();
        cluster2.setId(2L);
        cluster2.setSourceType("DORIS");
        when(dorisClusterMapper.selectById(2L)).thenReturn(cluster2);
        when(dataTableMapper.selectList(any())).thenReturn(Collections.emptyList());
        CountDownLatch bothRunning = new CountDownLatch(2);
        when(dorisConnectionService.getAllDatabasesAsSystem(anyLong())).thenAnswer(inv -> {
            bothRunning.countDown();
            assertTrue(bothRunning.await(5, TimeUnit.SECONDS));
            return Collections.emptyList();
        });
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<DorisMetadataSyncService.SyncResult> f1 = pool.submit(() -> service.syncAllMetadata(1L));
            Future<DorisMetadataSyncService.SyncResult> f2 = pool.submit(() -> service.syncAllMetadata(2L));
            assertEquals("SUCCESS", f1.get(5, TimeUnit.SECONDS).getStatus());
            assertEquals("SUCCESS", f2.get(5, TimeUnit.SECONDS).getStatus());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void syncNormalizesDorisPartitionDdlAndAvoidsSpuriousUpdatesOnRollingPartitions() {
        String rawDdlDay1 = "CREATE TABLE `ods_events` (\n" +
                "  `id` bigint,\n" +
                "  `dt` date\n" +
                ") ENGINE=OLAP\n" +
                "DUPLICATE KEY(`id`, `dt`)\n" +
                "PARTITION BY RANGE(`dt`)\n" +
                "(PARTITION p20261220 VALUES [('2026-12-20'), ('2026-12-21')))\n" +
                "DISTRIBUTED BY HASH(`id`) BUCKETS 10\n" +
                "PROPERTIES (\"dynamic_partition.enable\" = \"true\", \"dynamic_partition.start\" = \"-7\");";
        String rawDdlDay2 = rawDdlDay1.replace(
                "PARTITION p20261220 VALUES [('2026-12-20'), ('2026-12-21'))",
                "PARTITION p20261221 VALUES [('2026-12-21'), ('2026-12-22'))");
        String expectedTemplate = "CREATE TABLE `ods_events` (\n" +
                "  `id` bigint,\n" +
                "  `dt` date\n" +
                ") ENGINE=OLAP\n" +
                "DUPLICATE KEY(`id`, `dt`)\n" +
                "PARTITION BY RANGE(`dt`) ()\n" +
                "DISTRIBUTED BY HASH(`id`) BUCKETS 10\n" +
                "PROPERTIES (\"dynamic_partition.enable\" = \"true\", \"dynamic_partition.start\" = \"-7\");";

        // 1. Sync new table stores normalized template DDL
        when(dorisConnectionService.getTablesInDatabaseAsSystem(1L, "dw"))
                .thenReturn(List.of(dorisTable("ods_events", "events")));
        when(dorisConnectionService.getTableCreateInfoAsSystem(1L, "dw", "ods_events"))
                .thenReturn(Map.of("createTableSql", rawDdlDay1, "partitionColumn", "dt", "bucketNum", 10));
        when(dataTableMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(dataTableMapper.insert(any(DataTable.class))).thenAnswer(inv -> {
            ((DataTable) inv.getArgument(0)).setId(100L);
            return 1;
        });

        DorisMetadataSyncService.SyncResult first = service.syncDatabase(1L, "dw", null);
        assertEquals(1, first.getNewTables());
        ArgumentCaptor<DataTable> insertedCaptor = ArgumentCaptor.forClass(DataTable.class);
        verify(dataTableMapper).insert(insertedCaptor.capture());
        assertEquals(expectedTemplate, insertedCaptor.getValue().getDorisDdl());

        // 2. Subsequent sync with rolled dynamic partitions produces 0 updated tables
        DataTable stored = existingTable("dw", "ods_events", "events");
        stored.setLayer("ODS");
        stored.setPartitionColumn("dt");
        stored.setBucketNum(10);
        stored.setDorisDdl(expectedTemplate);
        when(dataTableMapper.selectList(any())).thenReturn(List.of(stored));
        when(dataFieldMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(dorisConnectionService.getTableCreateInfoAsSystem(1L, "dw", "ods_events"))
                .thenReturn(Map.of("createTableSql", rawDdlDay2, "partitionColumn", "dt", "bucketNum", 10));

        DorisMetadataSyncService.SyncResult second = service.syncDatabase(1L, "dw", null);
        assertEquals(0, second.getUpdatedTables());
        assertTrue(second.getChangeDetails().getUpdated().isEmpty());
    }

    private DataTable existingTable(String database, String tableName, String comment) {
        DataTable table = new DataTable();
        table.setId(10L);
        table.setClusterId(1L);
        table.setDbName(database);
        table.setTableName(tableName);
        table.setTableType("BASE TABLE");
        table.setTableComment(comment);
        table.setStatus("active");
        table.setIsSynced(1);
        table.setSyncTime(LocalDateTime.of(2026, 5, 13, 9, 0));
        return table;
    }

    private Map<String, Object> dorisTable(String tableName, String comment) {
        Map<String, Object> table = new HashMap<>();
        table.put("tableName", tableName);
        table.put("tableType", "BASE TABLE");
        table.put("tableComment", comment);
        return table;
    }

    private DataField localField(
            Long id,
            Long tableId,
            String fieldName,
            String fieldType,
            String fieldComment,
            Integer fieldOrder) {
        DataField field = new DataField();
        field.setId(id);
        field.setTableId(tableId);
        field.setFieldName(fieldName);
        field.setFieldType(fieldType);
        field.setFieldComment(fieldComment);
        field.setIsNullable(0);
        field.setIsPrimary(0);
        field.setFieldOrder(fieldOrder);
        return field;
    }

    private Map<String, Object> dorisColumn(
            String columnName, String dataType, String columnComment, Integer ordinalPosition) {
        Map<String, Object> column = new HashMap<>();
        column.put("columnName", columnName);
        column.put("dataType", dataType);
        column.put("columnComment", columnComment);
        column.put("isNullable", 0);
        column.put("isPrimary", 0);
        column.put("defaultValue", null);
        column.put("ordinalPosition", ordinalPosition);
        return column;
    }

    private DorisConnectionService.TableRuntimeStats runtimeStats(
            Long rowCount, Long dataSize, LocalDateTime lastUpdate) {
        DorisConnectionService.TableRuntimeStats stats =
                new DorisConnectionService.TableRuntimeStats();
        stats.setRowCount(rowCount);
        stats.setDataSize(dataSize);
        stats.setLastUpdate(Timestamp.valueOf(lastUpdate));
        return stats;
    }
}
