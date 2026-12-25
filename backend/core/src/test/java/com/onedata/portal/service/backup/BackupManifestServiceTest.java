package com.onedata.portal.service.backup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.TablePartitionInfo;
import com.onedata.portal.dto.backup.DataBackupModels.PartitionEntry;
import com.onedata.portal.entity.BackupItem;
import com.onedata.portal.entity.BackupRun;
import com.onedata.portal.entity.BackupScope;
import com.onedata.portal.mapper.BackupItemMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class BackupManifestServiceTest {

    private final BackupDorisClient doris = mock(BackupDorisClient.class);
    private final BackupItemMapper itemMapper = mock(BackupItemMapper.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final com.onedata.portal.mapper.DataTableMapper tables = mock(com.onedata.portal.mapper.DataTableMapper.class);
    private final BackupManifestService service = new BackupManifestService(doris, itemMapper, mapper, tables);

    private static final String PART_DDL = "CREATE TABLE `orders` (`dt` date, `id` bigint) ENGINE=OLAP DUPLICATE KEY(`dt`, `id`) "
            + "PARTITION BY RANGE(`dt`) (PARTITION p1220 VALUES [('2026-12-20'), ('2026-12-21')), "
            + "PARTITION p1221 VALUES [('2026-12-21'), ('2026-12-22'))) DISTRIBUTED BY HASH(`id`) BUCKETS 4 PROPERTIES (\"replication_num\"=\"1\")";
    private static final String PART_DDL_MORE = PART_DDL.replace("('2026-12-22'))", "('2026-12-22')), PARTITION p1223 VALUES [('2026-12-23'), ('2026-12-24'))");
    private static final String NON_PART_DDL = "CREATE TABLE `dim_store` (`id` int) ENGINE=OLAP UNIQUE KEY(`id`) DISTRIBUTED BY HASH(`id`) BUCKETS 2 PROPERTIES (\"replication_num\"=\"1\")";
    private static final String ALT_OLD = "CREATE TABLE `alt_tbl` (`dt` date, `id` bigint) ENGINE=OLAP DUPLICATE KEY(`dt`, `id`) PARTITION BY RANGE(`dt`) (PARTITION p1 VALUES [('2026-12-01'), ('2026-12-02'))) DISTRIBUTED BY HASH(`id`) BUCKETS 2 PROPERTIES (\"replication_num\"=\"1\")";
    private static final String ALT_NEW = ALT_OLD.replace("`id` bigint)", "`id` bigint, `extra` varchar(32))");

    private TablePartitionInfo part(String name, String range, long pid, long ver, String key) {
        TablePartitionInfo p = new TablePartitionInfo();
        p.setPartitionName(name); p.setPartitionKey(key); p.setRange(range);
        p.setPartitionId(pid); p.setVisibleVersion(ver); p.setReplicationNum(1); p.setDataSize("100 B");
        return p;
    }

    private BackupItem item(String tbl, String ddl, List<PartitionEntry> parts) throws Exception {
        BackupItem i = new BackupItem();
        i.setTableName(tbl); i.setItemKind(BackupItem.KIND_WHOLE);
        i.setSchemaHash(BackupManifestService.computeSchemaHash(ddl));
        i.setPartitionsJson(mapper.writeValueAsString(parts));
        return i;
    }

    @Test
    void schemaHashIgnoresConcretePartitionsAndDetectsAddColumn() {
        assertEquals(BackupManifestService.computeSchemaHash(PART_DDL), BackupManifestService.computeSchemaHash(PART_DDL_MORE));
        assertNotEquals(BackupManifestService.computeSchemaHash(ALT_OLD), BackupManifestService.computeSchemaHash(ALT_NEW));
    }

    @Test
    void deltaPicksExactChangedPartitionsWholeUpgradesAndOmitsUnchanged() throws Exception {
        BackupScope scope = new BackupScope();
        scope.setId(10L); scope.setClusterId(1L); scope.setDbName("sales");
        scope.setMode(BackupScope.MODE_EXCLUDE); scope.setTablesJson("[\"tmp_skip\"]");

        when(doris.listOlapTables(1L, "sales")).thenReturn(List.of("orders", "unchanged_tbl", "new_tbl", "dim_store", "alt_tbl", "tmp_skip"));
        when(itemMapper.listSuccessItemsInRound(10L, 100L)).thenReturn(List.of(
                item("orders", PART_DDL, List.of(
                        new PartitionEntry("p1220", "[2026-12-20, 2026-12-21)", 100L, 2L, 100, 1, true),
                        new PartitionEntry("p1221", "[2026-12-21, 2026-12-22)", 101L, 4L, 100, 1, true),
                        new PartitionEntry("p1222", "[2026-12-22, 2026-12-23)", 102L, 2L, 100, 1, true))),
                item("unchanged_tbl", NON_PART_DDL, List.of(new PartitionEntry("unchanged_tbl", "", 200L, 2L, 100, 1, true))),
                item("dim_store", NON_PART_DDL, List.of(new PartitionEntry("dim_store", "", 300L, 2L, 100, 1, true))),
                item("alt_tbl", ALT_OLD, List.of(new PartitionEntry("p1", "[2026-12-01, 2026-12-02)", 400L, 2L, 100, 1, true)))));

        // orders: p1221 INSERT OVERWRITE (new id 999, version reset 4 -> 2), p1222 INSERT (2 -> 3)
        when(doris.showCreateTable(1L, "sales", "orders")).thenReturn(PART_DDL);
        when(doris.listPartitions(1L, "sales", "orders")).thenReturn(List.of(
                part("p1220", "[2026-12-20, 2026-12-21)", 100L, 2L, "dt"),
                part("p1221", "[2026-12-21, 2026-12-22)", 999L, 2L, "dt"),
                part("p1222", "[2026-12-22, 2026-12-23)", 102L, 3L, "dt")));
        when(doris.showCreateTable(1L, "sales", "unchanged_tbl")).thenReturn(NON_PART_DDL);
        when(doris.listPartitions(1L, "sales", "unchanged_tbl")).thenReturn(List.of(part("unchanged_tbl", "", 200L, 2L, null)));
        when(doris.showCreateTable(1L, "sales", "new_tbl")).thenReturn(NON_PART_DDL);
        when(doris.listPartitions(1L, "sales", "new_tbl")).thenReturn(List.of(part("new_tbl", "", 500L, 2L, null)));
        when(doris.showCreateTable(1L, "sales", "dim_store")).thenReturn(NON_PART_DDL);
        when(doris.listPartitions(1L, "sales", "dim_store")).thenReturn(List.of(part("dim_store", "", 300L, 3L, null)));
        when(doris.showCreateTable(1L, "sales", "alt_tbl")).thenReturn(ALT_NEW);
        when(doris.listPartitions(1L, "sales", "alt_tbl")).thenReturn(List.of(part("p1", "[2026-12-01, 2026-12-02)", 400L, 2L, "dt")));

        var manifest = service.computeManifest(scope, BackupRun.TYPE_DELTA, 100L, "odw_backup_c1", "odw_r101_20261223");
        assertEquals(
                "BACKUP SNAPSHOT `sales`.`odw_r101_20261223` TO `odw_backup_c1` ON ("
                        + "`orders` PARTITION (`p1221`, `p1222`), `new_tbl`, `dim_store`, `alt_tbl`)",
                manifest.backupSql());
    }

    @Test
    void emptyDeltaProducesNoSqlAndNeverOmitsOnClause() throws Exception {
        BackupScope scope = new BackupScope();
        scope.setId(10L); scope.setClusterId(1L); scope.setDbName("sales"); scope.setMode(BackupScope.MODE_ALL);
        when(doris.listOlapTables(1L, "sales")).thenReturn(List.of("dim_store"));
        when(itemMapper.listSuccessItemsInRound(10L, 100L)).thenReturn(List.of(
                item("dim_store", NON_PART_DDL, List.of(new PartitionEntry("dim_store", "", 300L, 2L, 100, 1, true)))));
        when(doris.showCreateTable(1L, "sales", "dim_store")).thenReturn(NON_PART_DDL);
        when(doris.listPartitions(1L, "sales", "dim_store")).thenReturn(List.of(part("dim_store", "", 300L, 2L, null)));

        var manifest = service.computeManifest(scope, BackupRun.TYPE_DELTA, 100L, "odw_backup_c1", "odw_r102_20261223");
        assertTrue(manifest.isEmpty());
        assertNull(manifest.backupSql());
    }

    @Test
    void tablesThePlatformRecordsAsDeletedAreNotBackedUp() {
        BackupScope scope = new BackupScope();
        scope.setId(11L); scope.setClusterId(1L); scope.setDbName("sales");
        scope.setMode(BackupScope.MODE_EXCLUDE); scope.setTablesJson("[]");
        var recycled = new com.onedata.portal.entity.DataTable();
        recycled.setTableName("odw_del_7_20261224153000");
        when(tables.selectList(any())).thenReturn(List.of(recycled));
        // 名字像回收站但平台没有删除记录的表照常备份：按记录判断，不按名字
        when(doris.listOlapTables(1L, "sales")).thenReturn(List.of("orders", "odw_del_7_20261224153000", "odw_del_lookalike"));
        when(doris.showCreateTable(eq(1L), eq("sales"), anyString())).thenReturn(NON_PART_DDL);
        when(doris.listPartitions(eq(1L), eq("sales"), anyString())).thenReturn(List.of());

        var manifest = service.computeManifest(scope, BackupRun.TYPE_FULL, null, "repo", "snap");
        assertEquals(2, manifest.backupTableCount());
        assertFalse(manifest.backupSql().contains("odw_del_7_"), manifest.backupSql());
        assertTrue(manifest.backupSql().contains("odw_del_lookalike"), manifest.backupSql());
    }
}
