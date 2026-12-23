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
import com.onedata.portal.service.backup.BackupDorisClient.DorisTableInfo;
import java.util.List;
import org.junit.jupiter.api.Test;

class BackupManifestServiceTest {

    private final BackupDorisClient doris = mock(BackupDorisClient.class);
    private final BackupItemMapper itemMapper = mock(BackupItemMapper.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final BackupManifestService service = new BackupManifestService(doris, itemMapper, mapper);

    private static final String PART_DDL = """
            CREATE TABLE `orders` (
              `dt` date NOT NULL,
              `id` bigint NOT NULL
            ) ENGINE=OLAP
            DUPLICATE KEY(`dt`, `id`)
            PARTITION BY RANGE(`dt`)
            (PARTITION p1220 VALUES [('2026-12-20'), ('2026-12-21')),
            PARTITION p1221 VALUES [('2026-12-21'), ('2026-12-22')),
            PARTITION p1222 VALUES [('2026-12-22'), ('2026-12-23')))
            DISTRIBUTED BY HASH(`id`) BUCKETS 4
            PROPERTIES ("replication_allocation" = "tag.location.default: 1")
            """;

    private static final String PART_DDL_EXTRA_PART = """
            CREATE TABLE `orders` (
              `dt` date NOT NULL,
              `id` bigint NOT NULL
            ) ENGINE=OLAP
            DUPLICATE KEY(`dt`, `id`)
            PARTITION BY RANGE(`dt`)
            (PARTITION p1220 VALUES [('2026-12-20'), ('2026-12-21')),
            PARTITION p1223 VALUES [('2026-12-23'), ('2026-12-24')))
            DISTRIBUTED BY HASH(`id`) BUCKETS 4
            PROPERTIES ("replication_allocation" = "tag.location.default: 3")
            """;

    private static final String ADD_COL_DDL = """
            CREATE TABLE `alt_tbl` (
              `dt` date NOT NULL,
              `id` bigint NOT NULL,
              `extra_col` varchar(32) NULL
            ) ENGINE=OLAP
            DUPLICATE KEY(`dt`, `id`)
            PARTITION BY RANGE(`dt`)
            (PARTITION p1 VALUES [('2026-12-01'), ('2026-12-02')))
            DISTRIBUTED BY HASH(`id`) BUCKETS 2
            PROPERTIES ("replication_allocation" = "tag.location.default: 1")
            """;

    private static final String OLD_ALT_DDL = ADD_COL_DDL.replace(",\n  `extra_col` varchar(32) NULL", "");

    private static final String NON_PART_DDL = """
            CREATE TABLE `dim_store` (
              `id` int NOT NULL,
              `name` varchar(64) NULL
            ) ENGINE=OLAP
            UNIQUE KEY(`id`)
            DISTRIBUTED BY HASH(`id`) BUCKETS 2
            PROPERTIES ("replication_allocation" = "tag.location.default: 1")
            """;

    private TablePartitionInfo part(String name, String range, long pid, long ver, String size, String key) {
        TablePartitionInfo p = new TablePartitionInfo();
        p.setPartitionName(name);
        p.setPartitionKey(key);
        p.setRange(range);
        p.setPartitionId(pid);
        p.setVisibleVersion(ver);
        p.setReplicationNum(1);
        p.setDataSize(size);
        return p;
    }

    @Test
    void schemaHashIgnoresConcretePartitionsAndPropertiesButDetectsAddColumn() {
        assertEquals(
                BackupManifestService.computeSchemaHash(PART_DDL),
                BackupManifestService.computeSchemaHash(PART_DDL_EXTRA_PART));
        assertNotEquals(
                BackupManifestService.computeSchemaHash(OLD_ALT_DDL),
                BackupManifestService.computeSchemaHash(ADD_COL_DDL));
    }

    @Test
    void deltaComputesExactChangedPartitionsWholeUpgradesAndOmitsUnchanged() throws Exception {
        BackupScope scope = new BackupScope();
        scope.setId(10L);
        scope.setClusterId(1L);
        scope.setDbName("sales");
        scope.setMode(BackupScope.MODE_EXCLUDE);
        scope.setTablesJson("[\"tmp_skip\"]");

        when(doris.listOlapTables(1L, "sales")).thenReturn(List.of(
                new DorisTableInfo("orders", 1000),
                new DorisTableInfo("unchanged_tbl", 500),
                new DorisTableInfo("new_tbl", 200),
                new DorisTableInfo("dim_store", 300),
                new DorisTableInfo("alt_tbl", 400),
                new DorisTableInfo("tmp_skip", 999)));

        // Baseline from last FULL (round 100)
        BackupItem baseOrders = new BackupItem();
        baseOrders.setTableName("orders");
        baseOrders.setItemKind(BackupItem.KIND_WHOLE);
        baseOrders.setSchemaHash(BackupManifestService.computeSchemaHash(PART_DDL));
        baseOrders.setPartitionsJson(mapper.writeValueAsString(List.of(
                new PartitionEntry("p1220", "[2026-12-20, 2026-12-21)", 100L, 2L, 100, 1, true),
                new PartitionEntry("p1221", "[2026-12-21, 2026-12-22)", 101L, 4L, 100, 1, true),
                new PartitionEntry("p1222", "[2026-12-22, 2026-12-23)", 102L, 2L, 100, 1, true))));

        BackupItem baseUnchanged = new BackupItem();
        baseUnchanged.setTableName("unchanged_tbl");
        baseUnchanged.setItemKind(BackupItem.KIND_WHOLE);
        baseUnchanged.setSchemaHash(BackupManifestService.computeSchemaHash(NON_PART_DDL));
        baseUnchanged.setPartitionsJson(mapper.writeValueAsString(List.of(
                new PartitionEntry("unchanged_tbl", "", 200L, 2L, 100, 1, true))));

        BackupItem baseDim = new BackupItem();
        baseDim.setTableName("dim_store");
        baseDim.setItemKind(BackupItem.KIND_WHOLE);
        baseDim.setSchemaHash(BackupManifestService.computeSchemaHash(NON_PART_DDL));
        baseDim.setPartitionsJson(mapper.writeValueAsString(List.of(
                new PartitionEntry("dim_store", "", 300L, 2L, 100, 1, true))));

        BackupItem baseAlt = new BackupItem();
        baseAlt.setTableName("alt_tbl");
        baseAlt.setItemKind(BackupItem.KIND_WHOLE);
        baseAlt.setSchemaHash(BackupManifestService.computeSchemaHash(OLD_ALT_DDL));
        baseAlt.setPartitionsJson(mapper.writeValueAsString(List.of(
                new PartitionEntry("p1", "[2026-12-01, 2026-12-02)", 400L, 2L, 100, 1, true))));

        when(itemMapper.listSuccessItemsInRound(10L, 100L))
                .thenReturn(List.of(baseOrders, baseUnchanged, baseDim, baseAlt));

        // Current Doris state:
        // orders: p1220 unchanged, p1221 INSERT OVERWRITE (new id 999, version reset 4 -> 2!), p1222 INSERT (version 2 -> 3)
        when(doris.showCreateTable(1L, "sales", "orders")).thenReturn(PART_DDL);
        when(doris.listPartitions(1L, "sales", "orders")).thenReturn(List.of(
                part("p1220", "[2026-12-20, 2026-12-21)", 100L, 2L, "100 B", "dt"),
                part("p1221", "[2026-12-21, 2026-12-22)", 999L, 2L, "120 B", "dt"),
                part("p1222", "[2026-12-22, 2026-12-23)", 102L, 3L, "150 B", "dt")));

        when(doris.showCreateTable(1L, "sales", "unchanged_tbl")).thenReturn(NON_PART_DDL);
        when(doris.listPartitions(1L, "sales", "unchanged_tbl")).thenReturn(List.of(
                part("unchanged_tbl", "", 200L, 2L, "100 B", null)));

        when(doris.showCreateTable(1L, "sales", "new_tbl")).thenReturn(NON_PART_DDL);
        when(doris.listPartitions(1L, "sales", "new_tbl")).thenReturn(List.of(
                part("new_tbl", "", 500L, 2L, "200 B", null)));

        when(doris.showCreateTable(1L, "sales", "dim_store")).thenReturn(NON_PART_DDL);
        when(doris.listPartitions(1L, "sales", "dim_store")).thenReturn(List.of(
                part("dim_store", "", 300L, 3L, "300 B", null)));

        when(doris.showCreateTable(1L, "sales", "alt_tbl")).thenReturn(ADD_COL_DDL);
        when(doris.listPartitions(1L, "sales", "alt_tbl")).thenReturn(List.of(
                part("p1", "[2026-12-01, 2026-12-02)", 400L, 2L, "400 B", "dt")));

        BackupManifestService.Manifest manifest = service.computeManifest(
                scope, BackupRun.TYPE_DELTA, 100L, "odw_backup_c1", "odw_r101_20261223");

        assertFalse(manifest.isEmpty());
        assertEquals(4, manifest.backupTableCount());
        assertEquals(5, manifest.backupPartitionCount()); // orders(2) + new_tbl(1) + dim_store(1) + alt_tbl(1)
        assertEquals(
                "BACKUP SNAPSHOT `sales`.`odw_r101_20261223` TO `odw_backup_c1` ON ("
                        + "`orders` PARTITION (`p1221`, `p1222`), `new_tbl`, `dim_store`, `alt_tbl`)",
                manifest.backupSql());
        assertFalse(manifest.backupSql().contains("unchanged_tbl"));
        assertFalse(manifest.backupSql().contains("tmp_skip"));
    }

    @Test
    void emptyDeltaProducesNoSqlAndNeverOmitsOnClause() throws Exception {
        BackupScope scope = new BackupScope();
        scope.setId(10L);
        scope.setClusterId(1L);
        scope.setDbName("sales");
        scope.setMode(BackupScope.MODE_ALL);

        when(doris.listOlapTables(1L, "sales")).thenReturn(List.of(new DorisTableInfo("dim_store", 100)));
        BackupItem base = new BackupItem();
        base.setTableName("dim_store");
        base.setItemKind(BackupItem.KIND_WHOLE);
        base.setSchemaHash(BackupManifestService.computeSchemaHash(NON_PART_DDL));
        base.setPartitionsJson(mapper.writeValueAsString(List.of(
                new PartitionEntry("dim_store", "", 300L, 2L, 100, 1, true))));
        when(itemMapper.listSuccessItemsInRound(10L, 100L)).thenReturn(List.of(base));
        when(doris.showCreateTable(1L, "sales", "dim_store")).thenReturn(NON_PART_DDL);
        when(doris.listPartitions(1L, "sales", "dim_store")).thenReturn(List.of(
                part("dim_store", "", 300L, 2L, "100 B", null)));

        BackupManifestService.Manifest manifest = service.computeManifest(
                scope, BackupRun.TYPE_DELTA, 100L, "odw_backup_c1", "odw_r102_20261223");

        assertTrue(manifest.isEmpty());
        assertNull(manifest.backupSql());
    }
}
