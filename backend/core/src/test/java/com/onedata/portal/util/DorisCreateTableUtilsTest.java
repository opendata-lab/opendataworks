package com.onedata.portal.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DorisCreateTableUtilsTest {

    @Test
    void parseReplicationNum_prefersReplicationAllocationForNonDynamicPartition() {
        String ddl = "CREATE TABLE `db`.`t` (\n" +
                "  `id` INT NULL\n" +
                ") ENGINE=OLAP\n" +
                "DUPLICATE KEY(`id`)\n" +
                "DISTRIBUTED BY HASH(`id`) BUCKETS 10\n" +
                "PROPERTIES (\n" +
                "  \"replication_allocation\" = \"tag.location.default: 3\",\n" +
                "  \"storage_format\" = \"V2\"\n" +
                ");";

        assertEquals(3, DorisCreateTableUtils.parseReplicationNum(ddl));
    }

    @Test
    void parseReplicationNum_sumsReplicaCountAcrossTags() {
        String ddl = "PROPERTIES (\n" +
                "  \"replication_allocation\" = \"tag.location.default: 2, tag.location.other: 1\"\n" +
                ");";

        assertEquals(3, DorisCreateTableUtils.parseReplicationNum(ddl));
    }

    @Test
    void parseReplicationNum_prefersDynamicPartitionReplicationAllocationWhenEnabled() {
        String ddl = "PROPERTIES (\n" +
                "  \"dynamic_partition.enable\" = \"true\",\n" +
                "  \"dynamic_partition.replication_allocation\" = \"tag.location.default: 3\",\n" +
                "  \"replication_allocation\" = \"tag.location.default: 1\"\n" +
                ");";

        assertEquals(3, DorisCreateTableUtils.parseReplicationNum(ddl));
    }

    @Test
    void parseReplicationNum_fallsBackToReplicationNum() {
        String ddl = "PROPERTIES (\n" +
                "  \"replication_num\" = \"3\"\n" +
                ");";

        assertEquals(3, DorisCreateTableUtils.parseReplicationNum(ddl));
    }

    @Test
    void parseReplicationNum_fallsBackToDynamicPartitionReplicationNum() {
        String ddl = "PROPERTIES (\n" +
                "  \"dynamic_partition.enable\" = \"true\",\n" +
                "  \"dynamic_partition.replication_num\" = \"2\"\n" +
                ");";

        assertEquals(2, DorisCreateTableUtils.parseReplicationNum(ddl));
    }

    @Test
    void parseReplicationNum_returnsNullWhenMissing() {
        assertNull(DorisCreateTableUtils.parseReplicationNum(""));
        assertNull(DorisCreateTableUtils.parseReplicationNum(null));
        assertNull(DorisCreateTableUtils.parseReplicationNum("CREATE TABLE t (id INT)"));
    }

    @Test
    void parsePartitionColumn_parsesRangePartitionColumn() {
        String ddl = "CREATE TABLE `db`.`t` (\n" +
                "  `id` BIGINT,\n" +
                "  `dt` DATE\n" +
                ") ENGINE=OLAP\n" +
                "DUPLICATE KEY(`id`)\n" +
                "PARTITION BY RANGE(`dt`) (\n" +
                "  PARTITION p202601 VALUES LESS THAN ('2026-02-01')\n" +
                ")\n" +
                "DISTRIBUTED BY HASH(`id`) BUCKETS 10\n" +
                "PROPERTIES (\"replication_allocation\" = \"tag.location.default: 3\");";

        assertEquals("dt", DorisCreateTableUtils.parsePartitionColumn(ddl));
    }

    @Test
    void parsePartitionColumn_supportsLowercaseAndWhitespace() {
        String ddl = "create table t (\n" +
                "  id bigint,\n" +
                "  biz_date date\n" +
                ") engine=olap\n" +
                "partition   by   range (  `biz_date`  )\n" +
                "(partition p1 values less than ('2026-01-01'))";

        assertEquals("biz_date", DorisCreateTableUtils.parsePartitionColumn(ddl));
    }

    @Test
    void parsePartitionColumn_unescapesEscapedBackticks() {
        String ddl = "CREATE TABLE t (\n" +
                "  id BIGINT,\n" +
                "  dt DATE\n" +
                ") ENGINE=OLAP\n" +
                "PARTITION BY RANGE(\\`dt\\`) ()\n" +
                "DISTRIBUTED BY HASH(`id`) BUCKETS 8";

        assertEquals("dt", DorisCreateTableUtils.parsePartitionColumn(ddl));
    }

    @Test
    void parsePartitionColumn_supportsExpressionPartition() {
        String ddl = "CREATE TABLE t (\n" +
                "  id BIGINT,\n" +
                "  event_time DATETIME\n" +
                ") ENGINE=OLAP\n" +
                "PARTITION BY RANGE(date_trunc('day', `event_time`)) ()\n" +
                "DISTRIBUTED BY HASH(`id`) BUCKETS 8";

        assertEquals("date_trunc('day', `event_time`)", DorisCreateTableUtils.parsePartitionColumn(ddl));
    }

    @Test
    void parsePartitionColumn_returnsNullWhenNoPartitionBy() {
        assertNull(DorisCreateTableUtils.parsePartitionColumn(""));
        assertNull(DorisCreateTableUtils.parsePartitionColumn(null));
        assertNull(DorisCreateTableUtils.parsePartitionColumn("CREATE TABLE t (id INT) ENGINE=OLAP"));
    }

    @Test
    void normalizeCreateTableDdl_stripsRangeHalfOpenAndLessThanPartitions() {
        String raw = "CREATE TABLE `orders` (\n" +
                "  `id` bigint NOT NULL,\n" +
                "  `dt` date NOT NULL\n" +
                ") ENGINE=OLAP\n" +
                "DUPLICATE KEY(`id`, `dt`)\n" +
                "PARTITION BY RANGE(`dt`)\n" +
                "(PARTITION p20260101 VALUES [('2026-01-01'), ('2026-01-02')),\n" +
                "PARTITION p20260102 VALUES [('2026-01-02'), ('2026-01-03')),\n" +
                "PARTITION p_legacy VALUES LESS THAN ('2025-12-31'))\n" +
                "DISTRIBUTED BY HASH(`id`) BUCKETS 10\n" +
                "PROPERTIES (\n" +
                "\"replication_allocation\" = \"tag.location.default: 3\",\n" +
                "\"dynamic_partition.enable\" = \"true\",\n" +
                "\"dynamic_partition.time_unit\" = \"DAY\",\n" +
                "\"dynamic_partition.start\" = \"-30\",\n" +
                "\"dynamic_partition.end\" = \"3\"\n" +
                ");";

        String expected = "CREATE TABLE `orders` (\n" +
                "  `id` bigint NOT NULL,\n" +
                "  `dt` date NOT NULL\n" +
                ") ENGINE=OLAP\n" +
                "DUPLICATE KEY(`id`, `dt`)\n" +
                "PARTITION BY RANGE(`dt`) ()\n" +
                "DISTRIBUTED BY HASH(`id`) BUCKETS 10\n" +
                "PROPERTIES (\n" +
                "\"replication_allocation\" = \"tag.location.default: 3\",\n" +
                "\"dynamic_partition.enable\" = \"true\",\n" +
                "\"dynamic_partition.time_unit\" = \"DAY\",\n" +
                "\"dynamic_partition.start\" = \"-30\",\n" +
                "\"dynamic_partition.end\" = \"3\"\n" +
                ");";

        String normalized = DorisCreateTableUtils.normalizeCreateTableDdl(raw);
        assertEquals(expected, normalized);
        // Idempotent
        assertEquals(expected, DorisCreateTableUtils.normalizeCreateTableDdl(normalized));
        // Preserves downstream parsers & inspection signals
        assertEquals("dt", DorisCreateTableUtils.parsePartitionColumn(normalized));
        assertEquals(3, DorisCreateTableUtils.parseReplicationNum(normalized));
        assertEquals("true", DorisCreateTableUtils.extractProperties(normalized).get("dynamic_partition.enable"));
        assertEquals("-30", DorisCreateTableUtils.extractProperties(normalized).get("dynamic_partition.start"));
        assertTrue(normalized.contains("DUPLICATE KEY"));
        assertTrue(normalized.contains("PARTITION BY"));
    }

    @Test
    void normalizeCreateTableDdl_stripsListPartitionsIncludingQuotedParens() {
        String raw = "CREATE TABLE `regional_sales` (\n" +
                "  `region` varchar(32) NOT NULL,\n" +
                "  `amount` decimal(18, 2)\n" +
                ") ENGINE=OLAP\n" +
                "AGGREGATE KEY(`region`)\n" +
                "PARTITION BY LIST(`region`)\n" +
                "(PARTITION p_east VALUES IN (\"CN(East)\", \"JP)\"),\n" +
                "PARTITION p_west VALUES IN ('US[1)', 'EU''s'))\n" +
                "DISTRIBUTED BY HASH(`region`) BUCKETS 8\n" +
                "PROPERTIES (\"replication_allocation\" = \"tag.location.default: 3\");";

        String normalized = DorisCreateTableUtils.normalizeCreateTableDdl(raw);
        assertTrue(normalized.contains("PARTITION BY LIST(`region`) ()"));
        assertFalse(normalized.contains("PARTITION p_east"));
        assertFalse(normalized.contains("PARTITION p_west"));
        assertTrue(normalized.contains("DISTRIBUTED BY HASH(`region`) BUCKETS 8"));
        assertEquals("region", DorisCreateTableUtils.parsePartitionColumn(normalized));
        assertEquals(3, DorisCreateTableUtils.parseReplicationNum(normalized));
    }

    @Test
    void normalizeCreateTableDdl_supportsAutoPartitionRangeAndList() {
        String autoRange = "CREATE TABLE `events_auto` (\n" +
                "  `event_time` datetime NOT NULL,\n" +
                "  `uid` bigint\n" +
                ") ENGINE=OLAP\n" +
                "DUPLICATE KEY(`event_time`, `uid`)\n" +
                "AUTO PARTITION BY RANGE (date_trunc(`event_time`, 'day'))\n" +
                "(PARTITION p20260101000000 VALUES [('2026-01-01 00:00:00'), ('2026-01-02 00:00:00')),\n" +
                "PARTITION p20260102000000 VALUES [('2026-01-02 00:00:00'), ('2026-01-03 00:00:00')))\n" +
                "DISTRIBUTED BY HASH(`uid`) BUCKETS AUTO\n" +
                "PROPERTIES (\"replication_allocation\" = \"tag.location.default: 3\");";

        String normalizedRange = DorisCreateTableUtils.normalizeCreateTableDdl(autoRange);
        assertTrue(normalizedRange.contains("AUTO PARTITION BY RANGE (date_trunc(`event_time`, 'day')) ()"));
        assertFalse(normalizedRange.contains("p20260101000000"));
        assertEquals("date_trunc(`event_time`, 'day')", DorisCreateTableUtils.parsePartitionColumn(normalizedRange));

        String autoList = "CREATE TABLE `events_auto_list` (\n" +
                "  `region` varchar(16) NOT NULL\n" +
                ") ENGINE=OLAP\n" +
                "DUPLICATE KEY(`region`)\n" +
                "AUTO PARTITION BY LIST (`region`)\n" +
                "(PARTITION p1 VALUES IN (\"CN\"), PARTITION p2 VALUES IN (\"US\"))\n" +
                "DISTRIBUTED BY HASH(`region`) BUCKETS 4;";
        String normalizedList = DorisCreateTableUtils.normalizeCreateTableDdl(autoList);
        assertTrue(normalizedList.contains("AUTO PARTITION BY LIST (`region`) ()"));
        assertFalse(normalizedList.contains("VALUES IN"));
    }

    @Test
    void normalizeCreateTableDdl_rollingDynamicPartitionsProduceIdenticalTemplate() {
        String day1 = "CREATE TABLE `ods_log` (\n" +
                "  `dt` date NOT NULL,\n" +
                "  `msg` string\n" +
                ") ENGINE=OLAP\n" +
                "DUPLICATE KEY(`dt`)\n" +
                "PARTITION BY RANGE(`dt`)\n" +
                "(PARTITION p20261220 VALUES [('2026-12-20'), ('2026-12-21')),\n" +
                "PARTITION p20261221 VALUES [('2026-12-21'), ('2026-12-22')))\n" +
                "DISTRIBUTED BY HASH(`dt`) BUCKETS 10\n" +
                "PROPERTIES (\n" +
                "\"dynamic_partition.enable\" = \"true\",\n" +
                "\"dynamic_partition.start\" = \"-7\",\n" +
                "\"dynamic_partition.end\" = \"3\"\n" +
                ");";
        String day2 = day1.replace("p20261220 VALUES [('2026-12-20'), ('2026-12-21'))",
                "p20261222 VALUES [('2026-12-22'), ('2026-12-23'))");

        assertEquals(
                DorisCreateTableUtils.normalizeCreateTableDdl(day1),
                DorisCreateTableUtils.normalizeCreateTableDdl(day2));
    }

    @Test
    void normalizeCreateTableDdl_keepsNonPartitionedTablesAndViewsUnchanged() {
        String nonPartitioned = "CREATE TABLE `dim_user` (\n" +
                "  `id` bigint NOT NULL COMMENT 'user id'\n" +
                ") ENGINE=OLAP\n" +
                "UNIQUE KEY(`id`)\n" +
                "DISTRIBUTED BY HASH(`id`) BUCKETS 10\n" +
                "PROPERTIES (\"replication_allocation\" = \"tag.location.default: 3\");";
        assertEquals(nonPartitioned, DorisCreateTableUtils.normalizeCreateTableDdl(nonPartitioned));

        String viewDdl = "CREATE VIEW `v_orders` AS SELECT id, dt FROM `orders` WHERE dt >= '2026-01-01'";
        assertEquals(viewDdl, DorisCreateTableUtils.normalizeCreateTableDdl(viewDdl));

        String orReplaceView = "CREATE OR REPLACE VIEW `v_orders` AS SELECT * FROM (SELECT 1) t";
        assertEquals(orReplaceView, DorisCreateTableUtils.normalizeCreateTableDdl(orReplaceView));

        assertNull(DorisCreateTableUtils.normalizeCreateTableDdl(null));
        assertEquals("", DorisCreateTableUtils.normalizeCreateTableDdl(""));
    }

    @Test
    void normalizeCreateTableDdl_ignoresKeywordsInsideCommentsAndStringLiterals() {
        String trickyNonPartitioned = "CREATE TABLE `t_comments` (\n" +
                "  `id` bigint COMMENT 'PARTITION BY RANGE(`dt`) (PARTITION p1 VALUES LESS THAN (\"2026\"))',\n" +
                "  `note` varchar(64)\n" +
                ") ENGINE=OLAP\n" +
                "DUPLICATE KEY(`id`)\n" +
                "COMMENT 'PARTITION BY LIST(`note`) (PARTITION p0 VALUES IN (\"a\"))'\n" +
                "/* PARTITION BY RANGE(`id`) (PARTITION p_blk VALUES LESS THAN (100)) */\n" +
                "-- PARTITION BY RANGE(`id`) (PARTITION p_line VALUES LESS THAN (200))\n" +
                "DISTRIBUTED BY HASH(`id`) BUCKETS 4\n" +
                "PROPERTIES (\"replication_allocation\" = \"tag.location.default: 1\");";
        assertEquals(trickyNonPartitioned, DorisCreateTableUtils.normalizeCreateTableDdl(trickyNonPartitioned));

        String trickyPartitioned = "CREATE TABLE `t_real_part` (\n" +
                "  `id` bigint COMMENT 'PARTITION BY RANGE(`id`) (PARTITION fake VALUES LESS THAN (1))',\n" +
                "  `dt` date\n" +
                ") ENGINE=OLAP\n" +
                "/* PARTITION BY RANGE(`dt`) (PARTITION comment_fake VALUES LESS THAN ('2025')) */\n" +
                "-- PARTITION BY LIST(`dt`) (PARTITION line_fake VALUES IN ('x'))\n" +
                "PARTITION BY RANGE(`dt`)\n" +
                "(PARTITION p202601 VALUES [('2026-01-01'), ('2026-02-01')))\n" +
                "DISTRIBUTED BY HASH(`id`) BUCKETS 4;";
        String normalized = DorisCreateTableUtils.normalizeCreateTableDdl(trickyPartitioned);
        assertTrue(normalized.contains("COMMENT 'PARTITION BY RANGE(`id`) (PARTITION fake VALUES LESS THAN (1))'"));
        assertTrue(normalized.contains("/* PARTITION BY RANGE(`dt`) (PARTITION comment_fake VALUES LESS THAN ('2025')) */"));
        assertTrue(normalized.contains("PARTITION BY RANGE(`dt`) ()"));
        assertFalse(normalized.contains("PARTITION p202601"));
    }
}
