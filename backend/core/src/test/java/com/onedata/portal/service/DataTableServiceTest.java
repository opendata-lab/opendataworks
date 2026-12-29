package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.onedata.portal.config.DatasourceJdbcProperties;
import com.onedata.portal.dto.TableOption;
import com.onedata.portal.entity.DataField;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataLineageMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.mapper.TaskExecutionLogMapper;
import com.onedata.portal.service.lineage.TaskLineageWriteService;
import com.onedata.portal.service.table.TableEngineHandler;
import com.onedata.portal.service.table.TableEngineHandlerRegistry;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@ExtendWith(MockitoExtension.class)
class DataTableServiceTest {

    @Mock private DataTableMapper dataTableMapper;

    @Mock private DataFieldMapper dataFieldMapper;

    @Mock private TableTaskRelationMapper tableTaskRelationMapper;

    @Mock private DataTaskMapper dataTaskMapper;

    @Mock private TaskExecutionLogMapper taskExecutionLogMapper;

    @Mock private DataLineageMapper dataLineageMapper;

    @Mock private DorisClusterMapper dorisClusterMapper;

    @Mock private TableEngineHandlerRegistry tableEngineHandlerRegistry;

    @Mock private TableEngineHandler dorisHandler;

    @Mock private TableEngineHandler mysqlHandler;

    @Mock private TableMetadataVersionService tableMetadataVersionService;

    @Mock private DatasourceSubjectAccessService access;
    @Mock private SpaceAccessService spaces;
    @Mock private SysConfigService config;
    private DataTableService service;

    @Test
    void catalogFiltersBeforeCountingAndPaging() {
        var hidden = table(1L, 4L, 1);
        var visible = table(2L, 8L, 1);
        when(dataTableMapper.selectList(any())).thenReturn(List.of(hidden, visible));
        when(access.isVisible(4L, null, "metadata_table")).thenReturn(false);
        when(access.isVisible(8L, null, "metadata_table")).thenReturn(true);
        var page = service.list(1, 1, null, null, null, null, null);
        assertEquals(1, page.getTotal());
        assertEquals(2L, page.getRecords().get(0).getId());
    }

    @Test
    void relatedTasksLabelReadableRowsAndOnlySignalOtherSpaces() {
        var relation = new com.onedata.portal.entity.TableTaskRelation();
        relation.setTaskId(8L);
        when(tableTaskRelationMapper.selectList(any())).thenReturn(List.of(relation));
        when(dataTaskMapper.exists(any())).thenReturn(true);
        var hidden = service.getRelatedTasks(1L);
        assertEquals(true, hidden.isOtherSpaceTasks());
        assertEquals(List.of(), hidden.getReadTasks());
        verifyNoInteractions(taskExecutionLogMapper);
        when(spaces.readable(null)).thenReturn(Set.of(2L));
        var task = new com.onedata.portal.entity.DataTask();
        task.setId(8L);
        task.setSpaceId(2L);
        when(dataTaskMapper.selectList(any())).thenReturn(List.of(task));
        assertEquals(2L, service.getRelatedTasks(1L).getReadTasks().get(0).getSpaceId());
    }
    @Mock private org.springframework.context.ApplicationEventPublisher events;

    @Mock private TaskLineageWriteService taskLineageWriteService;

    @BeforeEach
    void setUp() {
        service =
                new DataTableService(spaces, new RecycleBinSettings(config),
                        null,
                        null,
                        null,
                        dataTableMapper,
                        dataFieldMapper,
                        tableTaskRelationMapper,
                        dataTaskMapper,
                        taskExecutionLogMapper,
                        dataLineageMapper,
                        dorisClusterMapper,
                        tableEngineHandlerRegistry,
                        DatasourceAdapterFixtures.registry(new DatasourceJdbcProperties()),
                        tableMetadataVersionService,
                        taskLineageWriteService, access, events);
    }

    @Test
    void createClearsDorisPhysicalFieldsWhenTableHasNoDatasource() {
        DataTable table = table(null, null, 0);
        table.setDbName("dw");
        table.setTableName("metadata_table");
        table.setTableModel("DUPLICATE");
        table.setBucketNum(10);
        table.setReplicaNum(1);
        table.setPartitionColumn("dt");
        table.setDistributionColumn("id");
        table.setKeyColumns("id");
        table.setDorisDdl("CREATE TABLE ...");
        when(dataTableMapper.selectOne(any())).thenReturn(null);

        DataTable result = service.create(table);

        assertSame(table, result);
        assertNull(table.getTableModel());
        assertNull(table.getBucketNum());
        assertNull(table.getReplicaNum());
        assertNull(table.getPartitionColumn());
        assertNull(table.getDistributionColumn());
        assertNull(table.getKeyColumns());
        assertNull(table.getDorisDdl());
        verify(dataTableMapper).insert(table);
        verifyNoInteractions(dorisClusterMapper);
        verifyNoInteractions(tableEngineHandlerRegistry);
    }

    @Test
    void createClearsDorisPhysicalFieldsForMysqlDatasource() {
        DataTable table = table(null, 8L, 0);
        table.setDbName("dw");
        table.setTableName("metadata_table");
        table.setTableModel("DUPLICATE");
        table.setBucketNum(10);
        table.setReplicaNum(1);
        table.setDistributionColumn("id");
        when(dorisClusterMapper.selectById(8L)).thenReturn(cluster(8L, "MYSQL"));
        when(tableEngineHandlerRegistry.find("MYSQL")).thenReturn(mysqlHandler);
        doAnswer(
                        invocation -> {
                            TableEngineHandler.clearDorisPhysicalMetadata(
                                    invocation.getArgument(0));
                            return null;
                        })
                .when(mysqlHandler)
                .prepareCreateMetadata(eq(table), isNull(), isNull());
        when(dataTableMapper.selectOne(any())).thenReturn(null);

        DataTable result = service.create(table);

        assertSame(table, result);
        assertNull(table.getTableModel());
        assertNull(table.getBucketNum());
        assertNull(table.getReplicaNum());
        assertNull(table.getDistributionColumn());
        verify(dataTableMapper).insert(table);
    }

    @Test
    void createFieldDoesNotTreatDefaultReplicaNumAsDorisWhenTableIsUnsynced() {
        DataTable table = table(10L, null, 0);
        table.setReplicaNum(1);
        when(dataTableMapper.selectById(10L)).thenReturn(table);
        when(dataFieldMapper.selectOne(any())).thenReturn(null);

        DataField field = field("amount", "BIGINT");

        DataField result = service.createField(10L, field, null);

        assertSame(field, result);
        verify(dataFieldMapper).insert(field);
        verify(tableMetadataVersionService)
                .captureVersion(
                        eq(10L), eq(TableMetadataVersionService.TRIGGER_MANUAL_EDIT), eq(null));
        verifyNoInteractions(dorisClusterMapper);
        verifyNoInteractions(tableEngineHandlerRegistry);
    }

    @Test
    void createFieldUsesTableDatasourceWhenSyncedDorisTableDoesNotPassClusterId() {
        DataTable table = table(10L, 7L, 1);
        table.setDbName("dw");
        table.setTableName("fact_orders");
        when(dataTableMapper.selectById(10L)).thenReturn(table);
        when(dataFieldMapper.selectOne(any())).thenReturn(null);
        when(dorisClusterMapper.selectById(7L)).thenReturn(cluster(7L, "DORIS"));
        when(tableEngineHandlerRegistry.require("DORIS")).thenReturn(dorisHandler);

        DataField field = field("amount", "BIGINT");

        DataField result = service.createField(10L, field, null);

        assertSame(field, result);
        verify(dorisHandler).addColumn(7L, table, "dw", "fact_orders", field);
        verify(events).publishEvent(MetadataRefresh.table(7L, "dw", "fact_orders"));
        verify(dataFieldMapper).insert(field);
    }

    @Test
    void createFieldDelegatesSyncedMysqlTableToMysqlHandler() {
        DataTable table = table(10L, 8L, 1);
        table.setDbName("dw");
        table.setTableName("fact_orders");
        when(dataTableMapper.selectById(10L)).thenReturn(table);
        when(dataFieldMapper.selectOne(any())).thenReturn(null);
        when(dorisClusterMapper.selectById(8L)).thenReturn(cluster(8L, "MYSQL"));
        when(tableEngineHandlerRegistry.require("MYSQL")).thenReturn(mysqlHandler);

        DataField field = field("amount", "BIGINT");
        DataField result = service.createField(10L, field, null);

        assertSame(field, result);
        verify(mysqlHandler).addColumn(8L, table, "dw", "fact_orders", field);
        verify(dataFieldMapper).insert(field);
    }

    @Test
    void updateTableAllowsMetadataOnlyChangeForSyncedNonDorisTable() {
        DataTable existing = table(10L, 8L, 1);
        existing.setDbName("dw");
        existing.setTableName("fact_orders");
        when(dataTableMapper.selectById(10L)).thenReturn(existing);

        DataTable update = new DataTable();
        update.setLayer("ADS");
        update.setOwner("alice");
        update.setStatus("deprecated");
        update.setPurgeAt(java.time.LocalDateTime.now());
        update.setDeprecatedAt(java.time.LocalDateTime.now().minusDays(30));
        update.setOriginTableName("original");
        update.setDeleted(1);
        update.setIsSynced(1);
        update.setClusterId(9L);
        update.setDbName("other");

        DataTable result = service.updateTable(10L, update, null);

        assertEquals(10L, result.getId());
        assertEquals("alice", result.getOwner());
        assertEquals("ADS", result.getLayer());
        assertNull(result.getStatus());
        assertNull(result.getPurgeAt());
        assertNull(result.getDeprecatedAt());
        assertNull(result.getOriginTableName());
        assertNull(result.getDeleted());
        assertNull(result.getIsSynced());
        assertNull(result.getClusterId());
        assertNull(result.getDbName());
        verify(dataTableMapper).updateById(result);
        verifyNoInteractions(dorisClusterMapper);
        verifyNoInteractions(tableEngineHandlerRegistry);
    }

    @Test
    void updateTableDelegatesPhysicalChangeForSyncedMysqlTable() {
        DataTable existing = table(10L, 8L, 1);
        existing.setDbName("dw");
        existing.setTableName("fact_orders");
        existing.setTableComment("old comment");
        when(dataTableMapper.selectById(10L)).thenReturn(existing);
        when(dorisClusterMapper.selectById(8L)).thenReturn(cluster(8L, "MYSQL"));

        DataTable update = new DataTable();
        update.setLayer("DWD");
        update.setTableComment("new comment");
        when(tableEngineHandlerRegistry.require("MYSQL")).thenReturn(mysqlHandler);

        DataTable result = service.updateTable(10L, update, null);

        assertEquals(10L, result.getId());
        verify(mysqlHandler).alterTableComment(8L, "dw", "fact_orders", "new comment");
        verify(dataTableMapper).updateById(result);
    }

    private DataTable table(Long id, Long clusterId, Integer isSynced) {
        DataTable table = new DataTable();
        table.setId(id);
        table.setClusterId(clusterId);
        table.setTableName("metadata_table");
        table.setLayer("DWD");
        table.setIsSynced(isSynced);
        return table;
    }

    private DataField field(String name, String type) {
        DataField field = new DataField();
        field.setFieldName(name);
        field.setFieldType(type);
        return field;
    }

    @Test
    void retentionSettingAppliesToNewDeletesAndDoesNotShortenExistingDeadlines() {
        var settings = new RecycleBinSettings(config);
        when(config.get(any())).thenReturn("", "7", "14", "3");
        assertEquals(30, settings.retentionDays());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> settings.save(0));
        settings.save(7);
        verify(config).set("recycle_bin.retention_days", "7", "回收站保留天数");
        var row = table(5L, 8L, 0);
        row.setDbName("dw");
        when(dataTableMapper.selectById(5L)).thenReturn(row);
        service.softDeleteTable(5L, 8L, "metadata_table");
        assertEquals(row.getDeprecatedAt().plusDays(7), row.getPurgeAt());
        when(dataTableMapper.selectOne(any())).thenReturn(row);
        assertEquals(false, service.purgeIfDue(5L, row.getPurgeAt()));
        assertEquals(false, service.purgeIfDue(5L, row.getPurgeAt().minusSeconds(1)));
        when(config.get(any())).thenReturn("7");
        assertEquals(true, service.purgeIfDue(5L, row.getPurgeAt()));
    }

    @Test
    void restoreRejectsConflictsAndUnsafeTargetsBeforeRenaming() {
        var row = table(5L, 8L, 1);
        row.setDbName("dw");
        row.setStatus("deprecated");
        row.setOriginTableName("orders");
        row.setTableName("orders_deprecated_20261210031500");
        when(dataTableMapper.selectById(5L)).thenReturn(row);
        when(dataTableMapper.selectOne(any())).thenReturn(table(6L, 8L, 1)).thenReturn(null);
        org.junit.jupiter.api.Assertions.assertThrows(DataTableService.RestoreNameConflict.class,
                () -> service.restoreTable(5L, 8L, null));
        // A new physical table can already be visible before the next catalog collection.
        when(access.isVisible(8L, "dw", "orders")).thenReturn(true);
        org.junit.jupiter.api.Assertions.assertThrows(DataTableService.RestoreNameConflict.class,
                () -> service.restoreTable(5L, 8L, null));
        for (String name : List.of(" ", "db.orders", "bad`name")) {
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> service.restoreTable(5L, 8L, name));
        }
        verifyNoInteractions(dorisHandler);
        when(dorisClusterMapper.selectById(8L)).thenReturn(cluster(8L, "DORIS"));
        when(tableEngineHandlerRegistry.require("DORIS")).thenReturn(dorisHandler);
        service.restoreTable(5L, 8L, "orders_copy");
        verify(dorisHandler).renameTable(8L, "dw", row.getTableName(), "orders_copy");
        verify(dataTableMapper).update(isNull(), any());
    }

    @Test
    void scheduledPurgeRechecksLockedRowAndDropsOnlyTheRenamedTable() {
        when(config.get(any())).thenReturn("");
        var now = java.time.LocalDateTime.of(2026, 12, 17, 3, 15);
        var row = table(5L, 8L, 1);
        row.setDbName("dw");
        row.setOriginTableName("orders");
        row.setDeprecatedAt(now.minusDays(30));
        row.setPurgeAt(now);
        row.setStatus("active");
        when(dataTableMapper.selectOne(any())).thenReturn(row);
        assertEquals(false, service.purgeIfDue(5L, now));
        row.setStatus("deprecated");
        assertEquals(false, service.purgeIfDue(5L, now));
        row.setTableName("orders_deprecated_20261117031500");
        assertEquals(false, service.purgeIfDue(5L, now.minusSeconds(1)));
        verifyNoInteractions(access, taskLineageWriteService);
        when(dorisClusterMapper.selectById(8L)).thenReturn(cluster(8L, "DORIS"));
        when(tableEngineHandlerRegistry.require("DORIS")).thenReturn(dorisHandler);
        when(dorisHandler.sourceType()).thenReturn("DORIS");
        assertEquals(true, service.purgeIfDue(5L, now));
        verify(access).executeAsSystem(8L, "dw", "DROP TABLE IF EXISTS `dw`.`orders_deprecated_20261117031500`");
        verify(dataTableMapper).deleteById(5L);
    }

    @Test
    void purgeCollectsAffectedWorkflowsBeforeDeleteAndRefreshesDefinitionOnce() {
        // 删表会让引用它的任务少掉一条边，definitionJson 必须同步重建；
        // 受影响工作流只能在删除关系之前收集，删完就查不到归属了。
        Set<Long> taskIds = new LinkedHashSet<>(Arrays.asList(1L, 2L));
        Set<Long> workflowIds = new LinkedHashSet<>(Arrays.asList(10L));
        when(taskLineageWriteService.findTaskIdsByTableId(5L)).thenReturn(taskIds);
        when(taskLineageWriteService.findWorkflowIdsByTaskIds(taskIds)).thenReturn(workflowIds);

        service.purgeTableMetadata(5L);

        InOrder inOrder = Mockito.inOrder(taskLineageWriteService, dataTableMapper);
        inOrder.verify(taskLineageWriteService).findTaskIdsByTableId(5L);
        inOrder.verify(dataTableMapper).deleteById(5L);
        inOrder.verify(taskLineageWriteService).refreshWorkflowDefinitions(workflowIds, null);
    }

    @Test
    void searchTableOptionsPopulatesIsSyncedFlag() {
        DataTable synced = table(1L, 8L, 1);
        synced.setDbName("shop");
        synced.setTableName("orders");
        DataTable draft = table(2L, 8L, 0);
        draft.setDbName("shop");
        draft.setTableName("orders_draft");

        when(dataTableMapper.selectList(any())).thenReturn(Arrays.asList(synced, draft));
        var source = new com.onedata.portal.entity.SpaceDatasource();
        source.setName("space-8");
        when(access.source(8L)).thenReturn(source);
        when(access.isVisible(eq(8L), eq("shop"), any())).thenReturn(true);
        when(dorisClusterMapper.selectBatchIds(any()))
                .thenReturn(Collections.singletonList(cluster(8L, "MYSQL")));

        List<TableOption> options = service.searchTableOptions("orders", 30, null, "shop", 8L);

        assertEquals(2, options.size());
        assertEquals("space-8", options.get(0).getClusterName());
        assertEquals(Integer.valueOf(1), options.get(0).getIsSynced());
        assertEquals(Integer.valueOf(0), options.get(1).getIsSynced());
    }

    @Test
    void autoPurgeAuditsSystemActorInheritsSoftDeleteSpaceAndSkipsNotDueOrRerun() {
        var auditRows = new java.util.ArrayList<com.onedata.portal.entity.OperationAudit>();
        var auditMapper = Mockito.mock(com.onedata.portal.mapper.OperationAuditMapper.class);
        when(auditMapper.insert(any(com.onedata.portal.entity.OperationAudit.class))).thenAnswer(inv -> {
            auditRows.add(inv.getArgument(0));
            return 1;
        });
        var auditService = new OperationAuditService(auditMapper, null, spaces, null, new com.fasterxml.jackson.databind.ObjectMapper(), null);
        service.setOperationAuditService(auditService);

        when(config.get(any())).thenReturn("");
        var now = java.time.LocalDateTime.of(2026, 12, 17, 3, 15);
        var row = table(5L, 8L, 1);
        row.setDbName("dw");
        row.setOriginTableName("ods_user_tmp");
        row.setDeprecatedAt(now.minusDays(30));
        row.setPurgeAt(now);
        row.setTableName(RecycleBinNames.name(5L, row.getDeprecatedAt()));

        // Skipped (active / not due) -> no audit record
        row.setStatus("active");
        when(dataTableMapper.selectOne(any())).thenReturn(row);
        assertEquals(false, service.purgeIfDue(5L, now));
        row.setStatus("deprecated");
        assertEquals(false, service.purgeIfDue(5L, now.minusSeconds(1)));
        assertEquals(0, auditRows.size());

        // Due with prior soft-delete space -> SYSTEM row inherits original spaceId/spaceName
        var softDel = new com.onedata.portal.entity.OperationAudit();
        softDel.setSpaceId(7L);
        softDel.setSpaceName("用户");
        when(auditMapper.selectLatestSoftDeleteSpace("5")).thenReturn(softDel);
        when(dorisClusterMapper.selectById(8L)).thenReturn(cluster(8L, "DORIS"));
        when(tableEngineHandlerRegistry.require("DORIS")).thenReturn(dorisHandler);
        when(dorisHandler.sourceType()).thenReturn("DORIS");
        assertEquals(true, service.purgeIfDue(5L, now));

        // Rerun after deleted -> returns false, no duplicate row
        when(dataTableMapper.selectOne(any())).thenReturn(null);
        assertEquals(false, service.purgeIfDue(5L, now));
        assertEquals(1, auditRows.size());
        var auto = auditRows.get(0);
        assertEquals("SYSTEM", auto.getActorType());
        assertEquals("系统", auto.getActorName());
        assertEquals("SYSTEM", auto.getSource());
        assertEquals(7L, auto.getSpaceId());
        assertEquals("用户", auto.getSpaceName());
        assertEquals("TABLE_AUTO_PURGE", auto.getAction());
        assertEquals("dw.ods_user_tmp", auto.getObjectName());
        assertEquals("SUCCESS", auto.getResult());

        // Due without prior soft-delete event -> falls back to platform level (spaceId=null)
        var row2 = table(6L, 8L, 1);
        row2.setDbName("dw");
        row2.setOriginTableName("legacy_tmp");
        row2.setStatus("deprecated");
        row2.setDeprecatedAt(now.minusDays(30));
        row2.setPurgeAt(now);
        row2.setTableName(RecycleBinNames.name(6L, row2.getDeprecatedAt()));
        when(dataTableMapper.selectOne(any())).thenReturn(row2);
        when(auditMapper.selectLatestSoftDeleteSpace("6")).thenReturn(null);
        assertEquals(true, service.purgeIfDue(6L, now));
        assertEquals(2, auditRows.size());
        assertNull(auditRows.get(1).getSpaceId());
        assertEquals("dw.legacy_tmp", auditRows.get(1).getObjectName());
    }

    @Test
    void softDeleteRestoreAndPurgeNowEnrichAuditSnapshots() {
        when(config.get(any())).thenReturn("");
        when(dorisClusterMapper.selectById(8L)).thenReturn(cluster(8L, "DORIS"));
        when(tableEngineHandlerRegistry.require("DORIS")).thenReturn(dorisHandler);
        var auditRows = new java.util.ArrayList<com.onedata.portal.entity.OperationAudit>();
        var auditMapper = Mockito.mock(com.onedata.portal.mapper.OperationAuditMapper.class);
        when(auditMapper.insert(any(com.onedata.portal.entity.OperationAudit.class))).thenAnswer(inv -> {
            auditRows.add(inv.getArgument(0));
            return 1;
        });
        var auditService = new OperationAuditService(auditMapper, null, spaces, null, new com.fasterxml.jackson.databind.ObjectMapper(), null);
        service.setOperationAuditService(auditService);

        DataTable t = table(12L, 8L, 1);
        t.setDbName("dw");
        t.setTableName("tmp_orders");
        t.setStatus("active");
        when(dataTableMapper.selectById(12L)).thenReturn(t);

        var alice = new com.onedata.auth.context.CurrentPrincipal("7", "alice", "user", "local");
        var hSoft = auditService.open("r-soft", alice, "PORTAL", null, "10.0.0.1", "TABLE", "TABLE_SOFT_DELETE", "TABLE");
        try {
            service.softDeleteTable(12L, 8L, "tmp_orders");
            auditService.finishSuccess(hSoft);
        } finally { auditService.close(hSoft); }
        assertEquals("dw.tmp_orders", auditRows.get(0).getObjectName());
        assertEquals("recycle_bin", hSoft.summary().get("destination"));

        var hPurge = auditService.open("r-purge", alice, "PORTAL", null, "10.0.0.1", "TABLE", "TABLE_PURGE_NOW", "TABLE");
        try {
            service.purgeTableNow(12L, 8L, t.getTableName());
            auditService.finishSuccess(hPurge);
        } finally { auditService.close(hPurge); }
        assertEquals("dw.tmp_orders", auditRows.get(1).getObjectName());
        assertEquals("IMMEDIATE", hPurge.summary().get("purgeMode"));

        t.setStatus("deprecated");
        when(access.isVisible(8L, "dw", "tmp_orders")).thenReturn(true);
        var hConflict = auditService.open("r-conflict", alice, "PORTAL", null, "10.0.0.1", "TABLE", "TABLE_RESTORE", "TABLE");
        try {
            org.junit.jupiter.api.Assertions.assertThrows(DataTableService.RestoreNameConflict.class,
                    () -> service.restoreTable(12L, 8L, null));
        } finally { auditService.close(hConflict); }
        assertEquals("FAILED", auditRows.get(2).getResult());
        assertEquals("NAME_CONFLICT", auditRows.get(2).getReasonCode());
    }

    private DorisCluster cluster(Long id, String sourceType) {
        DorisCluster cluster = new DorisCluster();
        cluster.setId(id);
        cluster.setClusterName("test-" + id);
        cluster.setSourceType(sourceType);
        return cluster;
    }
}
