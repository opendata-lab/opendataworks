package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;

import com.onedata.portal.dto.task.BatchSyncConfig;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DorisCluster;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SeaTunnelConfigRendererTest {

    private final SeaTunnelConfigRenderer renderer = new SeaTunnelConfigRenderer();

    @Test
    void rendersMysqlToDorisAppendWithDefaultFeHttpPortAndNoPlaintextSecret() {
        DorisCluster mysql = cluster(10L, "mysql_order", "MYSQL", "10.0.1.10", 3306, null, "mysql_sync", null);
        mysql.setUsername("root_admin");
        mysql.setPassword("MYSQL_PLAIN_SECRET_123");

        DorisCluster doris = cluster(20L, "doris_dw", "DORIS", "10.0.2.20", 9030, null, "doris_sync", null);
        doris.setUsername("doris_admin");
        doris.setPassword("DORIS_PLAIN_SECRET_456");

        DataTable src = table(101L, 10L, "shop", "orders", null);
        DataTable tgt = table(202L, 20L, "ods", "ods_orders", "UNIQUE");

        List<BatchSyncConfig.ColumnMapping> cols = Arrays.asList(
                new BatchSyncConfig.ColumnMapping("id", "id"),
                new BatchSyncConfig.ColumnMapping("biz_date", "biz_date"),
                new BatchSyncConfig.ColumnMapping("amount", "amount"));

        BatchSyncConfigService.ResolvedBatchSyncConfig resolved = buildResolved(
                mysql, doris, src, tgt, "status = 1 AND biz_date = '${biz_date}'",
                "append", null, null, cols, 2, 500);

        String hocon = renderer.render(42L, resolved, "Asia/Shanghai");

        assertTrue(hocon.contains("job.mode = \"BATCH\""));
        assertTrue(hocon.contains("parallelism = 2"));
        assertTrue(hocon.contains("url = \"jdbc:mysql://10.0.1.10:3306/shop?useSSL=false&allowPublicKeyRetrieval=true\""));
        assertFalse(hocon.contains("serverTimezone"), "MySQL URL 禁止包含 serverTimezone");
        assertTrue(hocon.contains("driver = \"com.mysql.cj.jdbc.Driver\""));
        assertTrue(hocon.contains("user = \"mysql_sync\""));
        assertTrue(hocon.contains("password = ${ODW_DS_10_SYNC_PWD}"));
        assertFalse(hocon.contains("\"${ODW_DS_10_SYNC_PWD}\""), "密码占位符不能加引号");
        assertTrue(hocon.contains(
                "query = \"SELECT `id`, `biz_date`, `amount` FROM `shop`.`orders` WHERE status = 1 AND biz_date = '${biz_date}'\""));

        assertFalse(hocon.contains("FieldMapper"), "同名列映射不应插入 FieldMapper");
        assertFalse(hocon.contains("plugin_output"));
        assertFalse(hocon.contains("plugin_input"));

        assertTrue(hocon.contains("fenodes = \"10.0.2.20:8030\""), "feHttpPort 缺省时应默认 8030");
        assertTrue(hocon.contains("query-port = 9030"));
        assertTrue(hocon.contains("username = \"doris_sync\""));
        assertTrue(hocon.contains("password = ${ODW_DS_20_SYNC_PWD}"));
        assertTrue(hocon.contains("database = \"ods\""));
        assertTrue(hocon.contains("table = \"ods_orders\""));
        assertTrue(hocon.contains("sink.label-prefix = \"odw_42\""));
        assertTrue(hocon.contains("sink.enable-2pc = \"false\""));
        assertTrue(hocon.contains("schema_save_mode = \"ERROR_WHEN_SCHEMA_NOT_EXIST\""));
        assertTrue(hocon.contains("data_save_mode = \"APPEND_DATA\""));
        assertTrue(hocon.contains("doris.batch.size = 500"));
        assertTrue(hocon.contains("format = \"json\""));
        assertTrue(hocon.contains("read_json_by_line = \"true\""));
        assertTrue(hocon.contains("timezone = \"Asia/Shanghai\""));

        assertFalse(hocon.contains("MYSQL_PLAIN_SECRET_123"));
        assertFalse(hocon.contains("DORIS_PLAIN_SECRET_456"));
        assertFalse(hocon.contains("root_admin"));
        assertFalse(hocon.contains("doris_admin"));
    }

    @Test
    void rendersPostgresqlToDorisAppendWithNonPublicSchemaRenamedColumnsAndCustomFeHttpPort() {
        DorisCluster pg = cluster(30L, "pg_biz", "POSTGRESQL", "10.0.3.30", 5432, "biz_db", "pg_sync", null);
        DorisCluster doris = cluster(20L, "doris_dw", "DORIS", "10.0.2.20", 19030, null, "doris_sync", 18030);
        DataTable src = table(301L, 30L, "biz_schema", "pg_orders", null);
        DataTable tgt = table(202L, 20L, "ods", "ods_pg_orders", "UNIQUE");

        List<BatchSyncConfig.ColumnMapping> cols = Arrays.asList(
                new BatchSyncConfig.ColumnMapping("order_id", "id"),
                new BatchSyncConfig.ColumnMapping("biz_date", "biz_date"),
                new BatchSyncConfig.ColumnMapping("amt", "amount"));

        BatchSyncConfigService.ResolvedBatchSyncConfig resolved = buildResolved(
                pg, doris, src, tgt, "region = 'East'", "append", null, null, cols, 1, 1000);

        String hocon = renderer.render(99L, resolved, "Etc/UTC");

        assertTrue(hocon.contains("url = \"jdbc:postgresql://10.0.3.30:5432/biz_db\""));
        assertTrue(hocon.contains("driver = \"org.postgresql.Driver\""));
        assertTrue(hocon.contains("plugin_output = \"odw_source\""));
        assertTrue(hocon.contains(
                "query = \"SELECT \\\"order_id\\\", \\\"biz_date\\\", \\\"amt\\\" FROM \\\"biz_schema\\\".\\\"pg_orders\\\" WHERE region = 'East'\""));

        assertTrue(hocon.contains("transform {\n  FieldMapper {"));
        assertTrue(hocon.contains("plugin_input = \"odw_source\""));
        assertTrue(hocon.contains("plugin_output = \"odw_mapped\""));
        int idxOrderId = hocon.indexOf("\"order_id\" = \"id\"");
        int idxBizDate = hocon.indexOf("\"biz_date\" = \"biz_date\"");
        int idxAmt = hocon.indexOf("\"amt\" = \"amount\"");
        assertTrue(idxOrderId > 0 && idxBizDate > idxOrderId && idxAmt > idxBizDate, "FieldMapper 必须保留列映射顺序");

        assertTrue(hocon.contains("plugin_input = \"odw_mapped\""));
        assertTrue(hocon.contains("fenodes = \"10.0.2.20:18030\""));
        assertTrue(hocon.contains("query-port = 19030"));
        assertTrue(hocon.contains("sink.label-prefix = \"odw_99\""));
        assertTrue(hocon.contains("timezone = \"Etc/UTC\""));
    }

    @Test
    void rendersDorisToMysqlAppendUpsertAndOverwrite() {
        DorisCluster doris = cluster(20L, "doris_dw", "DORIS", "10.0.2.20", 9030, null, "doris_sync", null);
        DorisCluster mysql = cluster(10L, "mysql_app", "MYSQL", "10.0.1.10", 3306, null, "mysql_sync", null);
        DataTable src = table(201L, 20L, "ads", "ads_summary", "UNIQUE");
        DataTable tgt = table(102L, 10L, "app", "ads_summary", null);
        List<BatchSyncConfig.ColumnMapping> cols = Arrays.asList(
                new BatchSyncConfig.ColumnMapping("biz_date", "biz_date"),
                new BatchSyncConfig.ColumnMapping("city", "city"),
                new BatchSyncConfig.ColumnMapping("total_amt", "total_amt"));

        // 1) append
        String appendHocon = renderer.render(
                7L,
                buildResolved(doris, mysql, src, tgt, null, "append", null, null, cols, 1, 1000));
        assertTrue(appendHocon.contains("fenodes = \"10.0.2.20:8030\""));
        assertTrue(appendHocon.contains("query-port = 9030"));
        assertTrue(appendHocon.contains("doris.read.field = \"biz_date,city,total_amt\""));
        assertFalse(appendHocon.contains("doris.filter.query"));
        assertTrue(appendHocon.contains(
                "url = \"jdbc:mysql://10.0.1.10:3306/app?useSSL=false&allowPublicKeyRetrieval=true&rewriteBatchedStatements=true\""));
        assertFalse(appendHocon.contains("serverTimezone"));
        assertTrue(appendHocon.contains("generate_sink_sql = true"));
        assertTrue(appendHocon.contains("enable_upsert = false"));
        assertFalse(appendHocon.contains("primary_keys"));
        assertTrue(appendHocon.contains("schema_save_mode = \"ERROR_WHEN_SCHEMA_NOT_EXIST\""));
        assertTrue(appendHocon.contains("data_save_mode = \"APPEND_DATA\""));
        assertTrue(appendHocon.contains("batch_size = 1000"));

        // 2) upsert
        String upsertHocon = renderer.render(
                7L,
                buildResolved(
                        doris, mysql, src, tgt, "city = 'Beijing'", "upsert", null,
                        Arrays.asList("biz_date", "city"), cols, 2, 2000));
        assertTrue(upsertHocon.contains("doris.filter.query = \"city = 'Beijing'\""));
        assertTrue(upsertHocon.contains("primary_keys = [\"biz_date\", \"city\"]"));
        assertTrue(upsertHocon.contains("enable_upsert = true"));
        assertTrue(upsertHocon.contains("data_save_mode = \"APPEND_DATA\""));
        assertTrue(upsertHocon.contains("batch_size = 2000"));

        // 3) overwrite with where clause (preserves parentheses + same partitionColumn on source & sink)
        String overwriteHocon = renderer.render(
                7L,
                buildResolved(
                        doris, mysql, src, tgt, "city = 'Beijing' OR city = 'Shanghai'", "overwrite",
                        "biz_date", null, cols, 1, 1000));
        assertTrue(overwriteHocon.contains(
                "doris.filter.query = \"(city = 'Beijing' OR city = 'Shanghai') AND `biz_date` = '${biz_date}'\""));
        assertTrue(overwriteHocon.contains("enable_upsert = false"));
        assertFalse(overwriteHocon.contains("primary_keys"));
        assertTrue(overwriteHocon.contains("data_save_mode = \"CUSTOM_PROCESSING\""));
        assertTrue(overwriteHocon.contains(
                "custom_sql = \"DELETE FROM `app`.`ads_summary` WHERE `biz_date` = '${biz_date}'\""));
    }

    @Test
    void rendersDorisToPostgresqlOverwriteWithNonPublicSchemaAndRenamedColumn() {
        DorisCluster doris = cluster(20L, "doris_dw", "DORIS", "10.0.2.20", 9030, null, "doris_sync", 8030);
        DorisCluster pg = cluster(30L, "pg_crm", "POSTGRESQL", "10.0.3.30", 5432, "crm_prod", "pg_sync", null);
        DataTable src = table(201L, 20L, "ads", "ads_order_summary", "UNIQUE");
        DataTable tgt = table(302L, 30L, "reporting", "order_summary", null);

        List<BatchSyncConfig.ColumnMapping> cols = Arrays.asList(
                new BatchSyncConfig.ColumnMapping("biz_date", "biz_date"),
                new BatchSyncConfig.ColumnMapping("region", "region"),
                new BatchSyncConfig.ColumnMapping("total_amt", "total_amount"));

        BatchSyncConfigService.ResolvedBatchSyncConfig resolved = buildResolved(
                doris, pg, src, tgt, "status = 1 OR status = 2", "overwrite", "biz_date", null, cols, 1, 1000);

        String hocon = renderer.render(55L, resolved);

        assertTrue(hocon.contains("doris.read.field = \"biz_date,region,total_amt\""));
        assertTrue(hocon.contains(
                "doris.filter.query = \"(status = 1 OR status = 2) AND `biz_date` = '${biz_date}'\""));
        assertTrue(hocon.contains("FieldMapper"));
        assertTrue(hocon.contains("\"total_amt\" = \"total_amount\""));
        assertTrue(hocon.contains("url = \"jdbc:postgresql://10.0.3.30:5432/crm_prod\""));
        assertTrue(hocon.contains("user = \"pg_sync\""));
        assertTrue(hocon.contains("password = ${ODW_DS_30_SYNC_PWD}"));
        assertTrue(hocon.contains("database = \"crm_prod\""));
        assertTrue(hocon.contains("table = \"reporting.order_summary\""));
        assertTrue(hocon.contains("generate_sink_sql = true"));
        assertTrue(hocon.contains("enable_upsert = false"));
        assertTrue(hocon.contains("schema_save_mode = \"ERROR_WHEN_SCHEMA_NOT_EXIST\""));
        assertTrue(hocon.contains("data_save_mode = \"CUSTOM_PROCESSING\""));
        assertTrue(hocon.contains(
                "custom_sql = \"DELETE FROM \\\"reporting\\\".\\\"order_summary\\\" WHERE \\\"biz_date\\\" = '${biz_date}'\""));
        assertTrue(hocon.contains("batch_size = 1000"));
    }

    @Test
    void escapesSqlIdentifiersAndHoconStringsSeparately() {
        DorisCluster pg = cluster(30L, "pg_biz", "POSTGRESQL", "10.0.3.30", 5432, "biz_db", "sync\"user\\1", null);
        DorisCluster doris = cluster(20L, "doris_dw", "DORIS", "10.0.2.20", 9030, null, "doris_sync", null);
        DataTable src = table(301L, 30L, "biz\"schema", "orders\"v1", null);
        DataTable tgt = table(202L, 20L, "ods", "ods_orders", "UNIQUE");

        List<BatchSyncConfig.ColumnMapping> cols = Collections.singletonList(
                new BatchSyncConfig.ColumnMapping("col\"a", "col_a"));

        String hocon = renderer.render(
                8L,
                buildResolved(pg, doris, src, tgt, "note = 'say \"hi\" \\ test'", "append", null, null, cols, 1, 1000),
                "Etc/UTC");

        assertTrue(hocon.contains("user = \"sync\\\"user\\\\1\""));
        // SQL identifier quotes " as "", then HOCON quotes " as \" -> \"\" inside outer \"
        assertTrue(hocon.contains("SELECT \\\"col\\\"\\\"a\\\" FROM \\\"biz\\\"\\\"schema\\\".\\\"orders\\\"\\\"v1\\\""));
        assertTrue(hocon.contains("note = 'say \\\"hi\\\" \\\\ test'"));
        assertTrue(hocon.contains("\"col\\\"a\" = \"col_a\""));
    }

    @Test
    void rejectsDisallowedParameterReferencesInWhereAndIdentifiers() {
        DorisCluster mysql = cluster(10L, "mysql_order", "MYSQL", "10.0.1.10", 3306, null, "mysql_sync", null);
        DorisCluster doris = cluster(20L, "doris_dw", "DORIS", "10.0.2.20", 9030, null, "doris_sync", null);
        DataTable src = table(101L, 10L, "shop", "orders", null);
        DataTable tgt = table(202L, 20L, "ods", "ods_orders", "UNIQUE");
        List<BatchSyncConfig.ColumnMapping> cols = Collections.singletonList(
                new BatchSyncConfig.ColumnMapping("id", "id"));

        // Non-biz_date placeholder in where
        assertThrows(
                IllegalArgumentException.class,
                () -> renderer.render(
                        1L,
                        buildResolved(mysql, doris, src, tgt, "status = '${other_param}'", "append", null, null, cols, 1, 1000),
                        "Asia/Shanghai"));

        // Dolphin time expression in where
        assertThrows(
                IllegalArgumentException.class,
                () -> renderer.render(
                        1L,
                        buildResolved(mysql, doris, src, tgt, "dt = '$[yyyy-MM-dd-1]'", "append", null, null, cols, 1, 1000),
                        "Asia/Shanghai"));

        // ODW_ placeholder in where
        assertThrows(
                IllegalArgumentException.class,
                () -> renderer.render(
                        1L,
                        buildResolved(mysql, doris, src, tgt, "token = '${ODW_DS_10_SYNC_PWD}'", "append", null, null, cols, 1, 1000),
                        "Asia/Shanghai"));

        // Placeholder in syncUsername
        DorisCluster badUser = cluster(10L, "mysql_order", "MYSQL", "10.0.1.10", 3306, null, "${ODW_DS_10_SYNC_PWD}", null);
        assertThrows(
                IllegalArgumentException.class,
                () -> renderer.render(
                        1L,
                        buildResolved(badUser, doris, src, tgt, null, "append", null, null, cols, 1, 1000),
                        "Asia/Shanghai"));
    }

    @Test
    void rejectsDoubleQuoteInDorisSourceWhereAndTargetDialectQuotesInColumns() {
        DorisCluster doris = cluster(20L, "doris_dw", "DORIS", "10.0.2.20", 9030, null, "doris_sync", null);
        DorisCluster pg = cluster(30L, "pg_crm", "POSTGRESQL", "10.0.3.30", 5432, "crm_prod", "pg_sync", null);
        DorisCluster mysql = cluster(10L, "mysql_app", "MYSQL", "10.0.1.10", 3306, null, "mysql_sync", null);
        DataTable dorisTbl = table(201L, 20L, "ads", "orders", "UNIQUE");
        DataTable pgTbl = table(302L, 30L, "reporting", "orders", null);
        DataTable mysqlTbl = table(102L, 10L, "app", "orders", null);

        List<BatchSyncConfig.ColumnMapping> okCols = Collections.singletonList(
                new BatchSyncConfig.ColumnMapping("id", "id"));

        // Doris source where containing double quote -> rejected (invalid JSON in SeaTunnel Doris RestService)
        IllegalArgumentException dorisWhereEx = assertThrows(
                IllegalArgumentException.class,
                () -> renderer.render(
                        1L, buildResolved(doris, pg, dorisTbl, pgTbl, "note = 'say \"hi\"'", "append", null, null, okCols, 1, 1000)));
        assertTrue(dorisWhereEx.getMessage().contains("双引号"));

        // PG target column containing double quote -> rejected
        List<BatchSyncConfig.ColumnMapping> pgBadCols = Collections.singletonList(
                new BatchSyncConfig.ColumnMapping("amount", "gross\"amount"));
        IllegalArgumentException pgColEx = assertThrows(
                IllegalArgumentException.class,
                () -> renderer.render(
                        1L, buildResolved(doris, pg, dorisTbl, pgTbl, null, "append", null, null, pgBadCols, 1, 1000)));
        assertTrue(pgColEx.getMessage().contains("gross\"amount"));

        // MySQL target column containing backtick -> rejected
        List<BatchSyncConfig.ColumnMapping> mysqlBadCols = Collections.singletonList(
                new BatchSyncConfig.ColumnMapping("amount", "gross`amount"));
        IllegalArgumentException mysqlColEx = assertThrows(
                IllegalArgumentException.class,
                () -> renderer.render(
                        1L, buildResolved(doris, mysql, dorisTbl, mysqlTbl, null, "append", null, null, mysqlBadCols, 1, 1000)));
        assertTrue(mysqlColEx.getMessage().contains("gross`amount"));
    }

    @Test
    void rendersMysqlAndPostgresqlToDorisOverwriteWithCustomProcessingAndCombinedSourceFilter() {
        DorisCluster mysql = cluster(10L, "mysql_order", "MYSQL", "10.0.1.10", 3306, null, "mysql_sync", null);
        DorisCluster pg = cluster(30L, "pg_biz", "POSTGRESQL", "10.0.3.30", 5432, "biz_db", "pg_sync", null);
        DorisCluster doris = cluster(20L, "doris_dw", "DORIS", "10.0.2.20", 9030, null, "doris_sync", 8030);
        DataTable mysqlSrc = table(101L, 10L, "shop", "orders", null);
        DataTable pgSrc = table(301L, 30L, "biz_schema", "pg_orders", null);
        DataTable dorisDupTgt = table(202L, 20L, "ods", "ods_orders_dup", "DUPLICATE");
        DataTable dorisUniqTgt = table(203L, 20L, "ods", "ods_orders_uniq", "UNIQUE");

        List<BatchSyncConfig.ColumnMapping> cols = Arrays.asList(
                new BatchSyncConfig.ColumnMapping("biz_date", "biz_date"),
                new BatchSyncConfig.ColumnMapping("order_id", "order_id"),
                new BatchSyncConfig.ColumnMapping("amt", "amount"));

        // 1) MySQL -> Doris DUPLICATE overwrite with where clause (preserves parentheses + FieldMapper)
        String mysqlToDoris = renderer.render(
                88L,
                buildResolved(
                        mysql, doris, mysqlSrc, dorisDupTgt, "status = 1 OR status = 2",
                        "overwrite", "biz_date", null, cols, 2, 500),
                "Etc/UTC");
        assertTrue(mysqlToDoris.contains(
                "query = \"SELECT `biz_date`, `order_id`, `amt` FROM `shop`.`orders` WHERE (status = 1 OR status = 2) AND `biz_date` = '${biz_date}'\""));
        assertTrue(mysqlToDoris.contains("transform {\n  FieldMapper {"));
        assertTrue(mysqlToDoris.contains("\"amt\" = \"amount\""));
        assertTrue(mysqlToDoris.contains("sink.label-prefix = \"odw_88\""));
        assertTrue(mysqlToDoris.contains("sink.enable-2pc = \"false\""));
        assertTrue(mysqlToDoris.contains("schema_save_mode = \"ERROR_WHEN_SCHEMA_NOT_EXIST\""));
        assertTrue(mysqlToDoris.contains("data_save_mode = \"CUSTOM_PROCESSING\""));
        assertTrue(mysqlToDoris.contains(
                "custom_sql = \"DELETE FROM `ods`.`ods_orders_dup` WHERE `biz_date` = '${biz_date}'\""));
        assertFalse(mysqlToDoris.contains("data_save_mode = \"APPEND_DATA\""));
        assertTrue(mysqlToDoris.contains("doris.batch.size = 500"));
        assertTrue(mysqlToDoris.contains("timezone = \"Etc/UTC\""));

        // 2) PostgreSQL -> Doris UNIQUE overwrite without where clause (same-name columns, no FieldMapper)
        List<BatchSyncConfig.ColumnMapping> sameCols = Arrays.asList(
                new BatchSyncConfig.ColumnMapping("biz_date", "biz_date"),
                new BatchSyncConfig.ColumnMapping("order_id", "order_id"));
        String pgToDoris = renderer.render(
                89L,
                buildResolved(
                        pg, doris, pgSrc, dorisUniqTgt, null,
                        "overwrite", "biz_date", null, sameCols, 1, 1000),
                "Etc/UTC");
        assertTrue(pgToDoris.contains(
                "query = \"SELECT \\\"biz_date\\\", \\\"order_id\\\" FROM \\\"biz_schema\\\".\\\"pg_orders\\\" WHERE \\\"biz_date\\\" = '${biz_date}'\""));
        assertFalse(pgToDoris.contains("FieldMapper"));
        assertTrue(pgToDoris.contains("data_save_mode = \"CUSTOM_PROCESSING\""));
        assertTrue(pgToDoris.contains(
                "custom_sql = \"DELETE FROM `ods`.`ods_orders_uniq` WHERE `biz_date` = '${biz_date}'\""));
        assertTrue(pgToDoris.contains("timezone = \"Etc/UTC\""));

        // 3) Identifier quoting + HOCON escaping in Doris custom_sql
        DataTable specialDorisTgt = table(204L, 20L, "ods\"db", "ods`tbl", "DUPLICATE");
        String escapedHocon = renderer.render(
                90L,
                buildResolved(
                        mysql, doris, mysqlSrc, specialDorisTgt, null,
                        "overwrite", "biz_date", null, sameCols, 1, 1000),
                "+08:00");
        assertTrue(escapedHocon.contains(
                "custom_sql = \"DELETE FROM `ods\\\"db`.`ods``tbl` WHERE `biz_date` = '${biz_date}'\""));
        assertTrue(escapedHocon.contains("timezone = \"+08:00\""));
    }

    @Test
    void rendersDorisSinkTimezoneHeaderAndRejectsMissingOrUnsafeTimezone() {
        DorisCluster pg = cluster(30L, "pg_biz", "POSTGRESQL", "10.0.3.30", 5432, "biz_db", "pg_sync", null);
        DorisCluster doris = cluster(20L, "doris_dw", "DORIS", "10.0.2.20", 9030, null, "doris_sync", 8030);
        DataTable pgSrc = table(301L, 30L, "biz_schema", "pg_sales", null);
        DataTable dorisTgt = table(202L, 20L, "ods", "ods_pg_sales", "UNIQUE");
        List<BatchSyncConfig.ColumnMapping> cols = Collections.singletonList(
                new BatchSyncConfig.ColumnMapping("created_at", "created_at"));
        BatchSyncConfigService.ResolvedBatchSyncConfig resolved = buildResolved(
                pg, doris, pgSrc, dorisTgt, null, "append", null, null, cols, 1, 1000);

        String trimmedHocon = renderer.render(77L, resolved, "  Etc/UTC  ");
        assertTrue(
                trimmedHocon.contains(
                        "    doris.config {\n"
                                + "      format = \"json\"\n"
                                + "      read_json_by_line = \"true\"\n"
                                + "      timezone = \"Etc/UTC\"\n"
                                + "    }\n"),
                "doris.config 应原样输出去空白后的 timezone 头: " + trimmedHocon);

        IllegalArgumentException missingDefaultEx = assertThrows(
                IllegalArgumentException.class, () -> renderer.render(77L, resolved));
        assertTrue(missingDefaultEx.getMessage().contains("timezone"));

        IllegalArgumentException blankEx = assertThrows(
                IllegalArgumentException.class, () -> renderer.render(77L, resolved, "   "));
        assertTrue(blankEx.getMessage().contains("timezone"));

        assertThrows(
                IllegalArgumentException.class, () -> renderer.render(77L, resolved, "${biz_date}"));
        assertThrows(
                IllegalArgumentException.class, () -> renderer.render(77L, resolved, "$[yyyy-MM-dd]"));
        assertThrows(
                IllegalArgumentException.class, () -> renderer.render(77L, resolved, "Etc/UTC\r\nX-Injected: 1"));
    }

    @Test
    void rejectsUnsupportedEngineDirectionsAndDorisUpsert() {
        DorisCluster mysql1 = cluster(10L, "m1", "MYSQL", "10.0.1.10", 3306, null, "u1", null);
        DorisCluster mysql2 = cluster(11L, "m2", "MYSQL", "10.0.1.11", 3306, null, "u2", null);
        DorisCluster doris = cluster(20L, "d1", "DORIS", "10.0.2.20", 9030, null, "u3", null);
        DataTable t1 = table(101L, 10L, "db1", "t1", null);
        DataTable t2 = table(102L, 11L, "db2", "t2", null);
        DataTable t3 = table(201L, 20L, "ods", "t3", "UNIQUE");
        List<BatchSyncConfig.ColumnMapping> cols = Collections.singletonList(
                new BatchSyncConfig.ColumnMapping("biz_date", "biz_date"));

        assertThrows(
                IllegalArgumentException.class,
                () -> renderer.render(1L, buildResolved(mysql1, mysql2, t1, t2, null, "append", null, null, cols, 1, 1000)));

        IllegalArgumentException upsertEx = assertThrows(
                IllegalArgumentException.class,
                () -> renderer.render(
                        1L,
                        buildResolved(mysql1, doris, t1, t3, null, "upsert", null, Collections.singletonList("biz_date"), cols, 1, 1000),
                        "Asia/Shanghai"));
        assertTrue(upsertEx.getMessage().contains("upsert"));
    }

    private DorisCluster cluster(
            Long id,
            String name,
            String sourceType,
            String host,
            int port,
            String dbName,
            String syncUsername,
            Integer feHttpPort) {
        DorisCluster c = new DorisCluster();
        c.setId(id);
        c.setClusterName(name);
        c.setSourceType(sourceType);
        c.setFeHost(host);
        c.setFePort(port);
        c.setDatabaseName(dbName);
        Map<String, Object> opts = new LinkedHashMap<>();
        if (syncUsername != null) {
            opts.put(BatchSyncConfigService.OPTION_SYNC_USERNAME, syncUsername);
        }
        if (feHttpPort != null) {
            opts.put("feHttpPort", feHttpPort);
        }
        c.setConnectionOptions(opts);
        return c;
    }

    private DataTable table(Long id, Long clusterId, String dbName, String tableName, String tableModel) {
        DataTable t = new DataTable();
        t.setId(id);
        t.setClusterId(clusterId);
        t.setDbName(dbName);
        t.setTableName(tableName);
        t.setTableModel(tableModel);
        t.setIsSynced(1);
        t.setStatus("active");
        t.setDeleted(0);
        return t;
    }

    private BatchSyncConfigService.ResolvedBatchSyncConfig buildResolved(
            DorisCluster sourceCluster,
            DorisCluster targetCluster,
            DataTable sourceTable,
            DataTable targetTable,
            String where,
            String writeMode,
            String partitionColumn,
            List<String> primaryKeys,
            List<BatchSyncConfig.ColumnMapping> columns,
            int parallelism,
            int batchSize) {
        BatchSyncConfigService.CanonicalConfig canonical = new BatchSyncConfigService.CanonicalConfig();
        BatchSyncConfigService.CanonicalSource cs = new BatchSyncConfigService.CanonicalSource();
        cs.setTableId(sourceTable.getId());
        cs.setWhere(where);
        canonical.setSource(cs);

        BatchSyncConfigService.CanonicalTarget ct = new BatchSyncConfigService.CanonicalTarget();
        ct.setTableId(targetTable.getId());
        ct.setWriteMode(writeMode);
        ct.setPartitionColumn(partitionColumn);
        ct.setPrimaryKeys(primaryKeys);
        canonical.setTarget(ct);

        canonical.setColumns(columns);
        BatchSyncConfig.Settings settings = new BatchSyncConfig.Settings();
        settings.setParallelism(parallelism);
        settings.setBatchSize(batchSize);
        canonical.setSettings(settings);

        return new BatchSyncConfigService.ResolvedBatchSyncConfig(
                canonical,
                "{}",
                new BatchSyncConfig(),
                sourceCluster,
                targetCluster,
                sourceTable,
                targetTable,
                columns);
    }
}
