package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.config.DatasourceJdbcProperties;
import com.onedata.portal.dto.task.BatchSyncConfig;
import com.onedata.portal.entity.DataField;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.service.datasource.adapters.Descriptors;
import com.onedata.portal.service.datasource.adapters.doris.DorisAdapter;
import com.onedata.portal.service.datasource.adapters.mysql.MysqlAdapter;
import com.onedata.portal.service.datasource.adapters.postgresql.PostgresqlAdapter;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.datasource.driver.JdbcDriverRegistry;
import com.onedata.portal.service.datasource.model.ConnectionConfig;
import com.onedata.portal.service.datasource.model.DatasourceDescriptor;
import com.onedata.portal.service.datasource.model.JdbcConnectionSpec;
import com.onedata.portal.service.datasource.spi.DatasourceAdapter;
import com.onedata.portal.service.datasource.spi.DatasourceMetadataReader;
import com.onedata.portal.service.datasource.spi.DatasourceSqlDialect;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BatchSyncConfigServiceTest {

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, DorisCluster.class);
        TableInfoHelper.initTableInfo(assistant, DataTable.class);
        TableInfoHelper.initTableInfo(assistant, DataField.class);
    }

    private DorisClusterMapper dorisClusterMapper;
    private DataTableMapper dataTableMapper;
    private DataFieldMapper dataFieldMapper;
    private DatasourceAdapterRegistry adapterRegistry;
    private DorisClusterService dorisClusterService;
    private ObjectMapper objectMapper;
    private BatchSyncConfigService service;

    @BeforeEach
    void setUp() {
        dorisClusterMapper = mock(DorisClusterMapper.class);
        dataTableMapper = mock(DataTableMapper.class);
        dataFieldMapper = mock(DataFieldMapper.class);
        DatasourceJdbcProperties jdbcProps = new DatasourceJdbcProperties();
        adapterRegistry = new DatasourceAdapterRegistry(
                Arrays.asList(
                        new DorisAdapter(jdbcProps),
                        new MysqlAdapter(jdbcProps),
                        new PostgresqlAdapter(),
                        noBatchSyncAdapter()),
                new JdbcDriverRegistry());
        dorisClusterService = new DorisClusterService(
                dorisClusterMapper, dataTableMapper, dataFieldMapper, adapterRegistry, event -> {});
        objectMapper = new ObjectMapper();
        service = new BatchSyncConfigService(
                dorisClusterService, dataTableMapper, dataFieldMapper, adapterRegistry, objectMapper);
    }

    @Test
    void mysqlToDorisAppendRoundTripStoresOnlyTableIdsAndReflectsRenames() throws Exception {
        DorisCluster mysql = cluster(1L, "mysql_order", "MYSQL", null, "sync_mysql");
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        DataTable srcTable = table(101L, 1L, "shop", "orders", null);
        DataTable tgtTable = table(202L, 2L, "ods", "ods_orders", "UNIQUE");

        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(mysql),
                Collections.singletonList(doris));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(srcTable),
                Collections.singletonList(tgtTable));
        when(dataFieldMapper.selectList(any())).thenReturn(
                fields(101L, "id", "amt", "status"),
                fields(202L, "id", "amount", "status"));

        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source("mysql_order", "shop.orders", "status = 1"));
        input.setTarget(target("doris_dw", "ods.ods_orders", "append", null, null));
        input.setColumns(Arrays.asList(
                new BatchSyncConfig.ColumnMapping("id", "id"),
                new BatchSyncConfig.ColumnMapping("amt", "amount")));
        BatchSyncConfig.Settings settings = new BatchSyncConfig.Settings();
        settings.setParallelism(2);
        settings.setBatchSize(500);
        input.setSettings(settings);

        BatchSyncConfigService.ResolvedBatchSyncConfig resolved = service.resolveAndValidate(input);
        assertEquals(101L, resolved.getSourceTableId());
        assertEquals(202L, resolved.getTargetTableId());

        // 规范 JSON 仅存 tableId，不存数据源名称和表名
        JsonNode canonical = objectMapper.readTree(resolved.getCanonicalJson());
        assertEquals(101L, canonical.path("source").path("tableId").asLong());
        assertEquals(202L, canonical.path("target").path("tableId").asLong());
        assertFalse(canonical.path("source").has("datasource"));
        assertFalse(canonical.path("source").has("table"));
        assertFalse(canonical.path("target").has("datasource"));
        assertFalse(canonical.path("target").has("table"));
        assertEquals("status = 1", canonical.path("source").path("where").asText());
        assertEquals("append", canonical.path("target").path("writeMode").asText());

        // 对外响应对象仅含名称，且 DataTask 序列化绝不泄露 syncConfigJson 或 tableId
        DataTask task = new DataTask();
        task.setDolphinNodeType("SEATUNNEL");
        task.setSyncConfigJson(resolved.getCanonicalJson());
        task.setSyncConfig(resolved.getExternalConfig());
        JsonNode serializedTask = objectMapper.readTree(objectMapper.writeValueAsString(task));
        assertFalse(serializedTask.has("syncConfigJson"));
        assertEquals("mysql_order", serializedTask.path("syncConfig").path("source").path("datasource").asText());
        assertEquals("shop.orders", serializedTask.path("syncConfig").path("source").path("table").asText());
        assertFalse(serializedTask.path("syncConfig").path("source").has("tableId"));
        assertFalse(serializedTask.path("syncConfig").path("target").has("tableId"));

        // 模拟数据源和表改名后，通过存储的 canonicalJson 反查仍指向同一张表并返回最新名称
        mysql.setClusterName("mysql_order_v2");
        doris.setClusterName("doris_dw_v2");
        srcTable.setDbName("shop_v2");
        srcTable.setTableName("orders_v2");
        tgtTable.setDbName("ods_v2");
        tgtTable.setTableName("ods_orders_v2");

        when(dataTableMapper.selectById(101L)).thenReturn(srcTable);
        when(dataTableMapper.selectById(202L)).thenReturn(tgtTable);
        when(dorisClusterMapper.selectById(1L)).thenReturn(mysql);
        when(dorisClusterMapper.selectById(2L)).thenReturn(doris);

        BatchSyncConfig hydrated = service.hydrateForDisplay(resolved.getCanonicalJson());
        assertEquals("mysql_order_v2", hydrated.getSource().getDatasource());
        assertEquals("shop_v2.orders_v2", hydrated.getSource().getTable());
        assertEquals("doris_dw_v2", hydrated.getTarget().getDatasource());
        assertEquals("ods_v2.ods_orders_v2", hydrated.getTarget().getTable());
        assertEquals("status = 1", hydrated.getSource().getWhere());
        assertEquals(2, hydrated.getSettings().getParallelism());
        assertEquals(500, hydrated.getSettings().getBatchSize());

        // 改名后按存储 ID 重新校验依然通过
        when(dataFieldMapper.selectList(any())).thenReturn(
                fields(101L, "id", "amt", "status"),
                fields(202L, "id", "amount", "status"));
        BatchSyncConfigService.ResolvedBatchSyncConfig revalidated =
                service.resolveAndValidateStored(resolved.getCanonicalJson());
        assertEquals(101L, revalidated.getSourceTableId());
        assertEquals(202L, revalidated.getTargetTableId());
        assertEquals("mysql_order_v2", revalidated.getExternalConfig().getSource().getDatasource());
        assertEquals("ods_v2.ods_orders_v2", revalidated.getExternalConfig().getTarget().getTable());
    }

    @Test
    void postgresqlHandlesDatabaseSeparatelyFromSchemaAndSupportsDorisToPgOverwrite() {
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        DorisCluster pg = cluster(3L, "pg_crm", "POSTGRESQL", "crm_prod_db", "sync_pg");
        DataTable srcTable = table(202L, 2L, "ads", "ads_order_summary", "UNIQUE");
        DataTable tgtTable = table(303L, 3L, "reporting", "order_summary", null);

        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(doris),
                Collections.singletonList(pg));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(srcTable),
                Collections.singletonList(tgtTable));
        when(dataFieldMapper.selectList(any())).thenReturn(
                fields(202L, "id", "amt", "biz_date"),
                fields(303L, "id", "amount", "biz_date"));

        // §4.3 形态：overwrite 含同名 biz_date 映射且不传 primaryKeys
        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source("doris_dw", "ads.ads_order_summary", "status = 1 AND dt = '${biz_date}'"));
        input.setTarget(target("pg_crm", "reporting.order_summary", "overwrite", "biz_date", null));
        input.setColumns(Arrays.asList(
                new BatchSyncConfig.ColumnMapping("id", "id"),
                new BatchSyncConfig.ColumnMapping("amt", "amount"),
                new BatchSyncConfig.ColumnMapping("biz_date", "biz_date")));

        BatchSyncConfigService.ResolvedBatchSyncConfig resolved = service.resolveAndValidate(input);
        assertEquals(202L, resolved.getSourceTableId());
        assertEquals(303L, resolved.getTargetTableId());
        assertEquals("crm_prod_db", resolved.getTargetCluster().getDatabaseName());
        assertEquals("reporting.order_summary", resolved.getExternalConfig().getTarget().getTable());
        assertEquals(1, resolved.getExternalConfig().getSettings().getParallelism());
        assertEquals(1000, resolved.getExternalConfig().getSettings().getBatchSize());
    }

    @Test
    void omittedColumnsUsesSameNameIntersectionAndSupportsDorisToMysqlUpsert() {
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        DorisCluster mysql = cluster(1L, "mysql_app", "MYSQL", null, "sync_mysql");
        DataTable srcTable = table(201L, 2L, "ads", "user_metrics", "UNIQUE");
        DataTable tgtTable = table(102L, 1L, "app", "user_metrics", null);

        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(doris),
                Collections.singletonList(mysql));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(srcTable),
                Collections.singletonList(tgtTable));
        when(dataFieldMapper.selectList(any())).thenReturn(
                fields(201L, "user_id", "score", "src_only"),
                fields(102L, "score", "user_id", "tgt_only"));

        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source("doris_dw", "ads.user_metrics", null));
        input.setTarget(target("mysql_app", "app.user_metrics", "upsert", null, Collections.singletonList("user_id")));
        input.setColumns(null);

        BatchSyncConfigService.ResolvedBatchSyncConfig resolved = service.resolveAndValidate(input);
        assertNull(resolved.getCanonicalConfig().getColumns());
        assertEquals(2, resolved.getEffectiveColumns().size());
        assertEquals("user_id", resolved.getEffectiveColumns().get(0).getSource());
        assertEquals("score", resolved.getEffectiveColumns().get(1).getSource());
    }

    @Test
    void rejectsAmbiguousDatasourceNameWithoutLimit1() {
        DorisCluster first = cluster(1L, "dup_mysql", "MYSQL", null, "sync_u");
        DorisCluster second = cluster(2L, "dup_mysql", "MYSQL", null, "sync_u");
        when(dorisClusterMapper.selectList(any())).thenReturn(Arrays.asList(first, second));

        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source("dup_mysql", "shop.orders", null));
        input.setTarget(target("doris_dw", "ods.orders", "append", null, null));

        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(input));
        assertTrue(ex.getMessage().contains("歧义"));
    }

    @Test
    void rejectsMissingDatasource() {
        when(dorisClusterMapper.selectList(any())).thenReturn(Collections.emptyList());

        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source("missing_ds", "shop.orders", null));
        input.setTarget(target("doris_dw", "ods.orders", "append", null, null));

        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(input));
        assertTrue(ex.getMessage().contains("不存在"));
    }

    @Test
    void rejectsDatasourceWithoutBatchSyncCapability() {
        DorisCluster clickhouse = cluster(9L, "ch_ds", "CLICKHOUSE", null, "sync_ch");
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(clickhouse),
                Collections.singletonList(doris));

        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source("ch_ds", "db.tbl", null));
        input.setTarget(target("doris_dw", "ods.tbl", "append", null, null));

        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(input));
        assertTrue(ex.getMessage().contains("不支持批同步"));
    }

    @Test
    void rejectsMissingSyncUsernameWithoutFallingBackToQueryUsername() {
        DorisCluster mysqlNoSyncUser = cluster(1L, "mysql_order", "MYSQL", null, null);
        mysqlNoSyncUser.setUsername("high_priv_admin");
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(mysqlNoSyncUser),
                Collections.singletonList(doris));

        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source("mysql_order", "shop.orders", null));
        input.setTarget(target("doris_dw", "ods.orders", "append", null, null));

        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(input));
        assertTrue(ex.getMessage().contains("syncUsername"));
    }

    @Test
    void rejectsDisallowedEngineDirections() {
        String[][] forbiddenPairs = {
                {"MYSQL", "MYSQL"},
                {"MYSQL", "POSTGRESQL"},
                {"POSTGRESQL", "MYSQL"},
                {"POSTGRESQL", "POSTGRESQL"},
                {"DORIS", "DORIS"}
        };
        for (String[] pair : forbiddenPairs) {
            DorisCluster src = cluster(1L, "src_ds", pair[0], "POSTGRESQL".equals(pair[0]) ? "db1" : null, "sync_u");
            DorisCluster tgt = cluster(2L, "tgt_ds", pair[1], "POSTGRESQL".equals(pair[1]) ? "db2" : null, "sync_u");
            when(dorisClusterMapper.selectList(any())).thenReturn(
                    Collections.singletonList(src),
                    Collections.singletonList(tgt));

            BatchSyncConfig input = new BatchSyncConfig();
            input.setSource(source("src_ds", "s.t1", null));
            input.setTarget(target("tgt_ds", "s.t2", "append", null, null));

            IllegalArgumentException ex = assertThrows(
                    IllegalArgumentException.class,
                    () -> service.resolveAndValidate(input),
                    pair[0] + " -> " + pair[1]);
            assertTrue(ex.getMessage().contains("不支持的同步引擎方向"));
        }
    }

    @Test
    void rejectsPostgresqlWithoutConnectionDatabaseOrThreePartTableName() {
        DorisCluster pgNoDb = cluster(3L, "pg_no_db", "POSTGRESQL", "  ", "sync_pg");
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(pgNoDb),
                Collections.singletonList(doris));

        BatchSyncConfig missingDb = new BatchSyncConfig();
        missingDb.setSource(source("pg_no_db", "public.orders", null));
        missingDb.setTarget(target("doris_dw", "ods.orders", "append", null, null));
        assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(missingDb));

        // 3-part name rejected (PG uses schema.table, not database.schema.table)
        DorisCluster pgValid = cluster(3L, "pg_ok", "POSTGRESQL", "crm_db", "sync_pg");
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(pgValid),
                Collections.singletonList(doris));
        BatchSyncConfig threePart = new BatchSyncConfig();
        threePart.setSource(source("pg_ok", "crm_db.public.orders", null));
        threePart.setTarget(target("doris_dw", "ods.orders", "append", null, null));
        assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(threePart));

        // 1-part name rejected
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(pgValid),
                Collections.singletonList(doris));
        BatchSyncConfig onePart = new BatchSyncConfig();
        onePart.setSource(source("pg_ok", "orders", null));
        onePart.setTarget(target("doris_dw", "ods.orders", "append", null, null));
        assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(onePart));
    }

    @Test
    void rejectsNotCollectedDeprecatedDeletedAndWrongClusterTables() {
        DorisCluster mysql = cluster(1L, "mysql_order", "MYSQL", null, "sync_mysql");
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        DataTable validTarget = table(202L, 2L, "ods", "ods_orders", "UNIQUE");

        // Not collected (isSynced = 0)
        DataTable notSynced = table(101L, 1L, "shop", "orders", null);
        notSynced.setIsSynced(0);
        assertTableRejected(mysql, doris, notSynced, validTarget, "尚未采集");

        // Deprecated
        DataTable deprecated = table(101L, 1L, "shop", "orders", null);
        deprecated.setStatus("deprecated");
        assertTableRejected(mysql, doris, deprecated, validTarget, "已废弃");

        // Soft-deleted
        DataTable deleted = table(101L, 1L, "shop", "orders", null);
        deleted.setDeleted(1);
        assertTableRejected(mysql, doris, deleted, validTarget, "不存在");

        // Wrong clusterId
        DataTable wrongCluster = table(101L, 99L, "shop", "orders", null);
        assertTableRejected(mysql, doris, wrongCluster, validTarget, "不存在");
    }

    @Test
    void rejectsAmbiguousPhysicalTableMatch() {
        DorisCluster mysql = cluster(1L, "mysql_order", "MYSQL", null, "sync_mysql");
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        DataTable t1 = table(101L, 1L, "shop", "orders", null);
        DataTable t2 = table(102L, 1L, "shop", "shop.orders", null);

        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(mysql),
                Collections.singletonList(doris));
        when(dataTableMapper.selectList(any())).thenReturn(Arrays.asList(t1, t2));

        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source("mysql_order", "shop.orders", null));
        input.setTarget(target("doris_dw", "ods.ods_orders", "append", null, null));

        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(input));
        assertTrue(ex.getMessage().contains("歧义"));
    }

    @Test
    void supportsDorisTargetOverwriteForDuplicateAndUniqueModelsAndEnforcesModelRules() {
        DorisCluster mysql = cluster(1L, "mysql_order", "MYSQL", null, "sync_mysql");
        DorisCluster pg = cluster(3L, "pg_crm", "POSTGRESQL", "crm_db", "sync_pg");
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        DataTable mysqlSrc = table(101L, 1L, "shop", "orders", null);
        DataTable pgSrc = table(301L, 3L, "biz_schema", "orders", null);

        // Doris DUPLICATE + overwrite -> accepted (MySQL -> Doris, DATE family both sides)
        DataTable dupTarget = table(202L, 2L, "ods", "ods_orders_dup", "DUPLICATE");
        assertOverwritePartitionTypesAccepted(mysql, doris, mysqlSrc, dupTarget, "DATE", "DATEV2");

        // Doris UNIQUE + overwrite -> accepted when slice column is in keyColumns (PG -> Doris, STRING family both sides)
        DataTable uniqueTarget = table(203L, 2L, "ods", "ods_orders_uniq", "UNIQUE");
        uniqueTarget.setKeyColumns("`biz_date`, `order_id`");
        assertOverwritePartitionTypesAccepted(pg, doris, pgSrc, uniqueTarget, "character varying(10)", "VARCHAR(10)");

        // Doris overwrite rejects DATETIME / cross-family slice columns
        IllegalArgumentException dtEx = assertOverwritePartitionTypesRejected(
                mysql, doris, mysqlSrc, dupTarget, "DATETIME", "DATETIME");
        assertTrue(dtEx.getMessage().contains("biz_date"));
        IllegalArgumentException mismatchEx = assertOverwritePartitionTypesRejected(
                mysql, doris, mysqlSrc, uniqueTarget, "DATE", "VARCHAR(10)");
        assertTrue(mismatchEx.getMessage().contains("类型族不一致"));

        // Doris DUPLICATE + append -> rejected (DUPLICATE allows only overwrite)
        assertDorisModeRejected(mysql, doris, mysqlSrc, dupTarget, "append", null, null, "UNIQUE");

        // Doris DUPLICATE + upsert -> rejected
        assertDorisModeRejected(mysql, doris, mysqlSrc, dupTarget, "upsert", null, Collections.singletonList("id"), "upsert");

        // Doris UNIQUE + upsert -> rejected
        assertDorisModeRejected(mysql, doris, mysqlSrc, uniqueTarget, "upsert", null, Collections.singletonList("id"), "upsert");

        // Doris AGGREGATE + append / overwrite -> rejected
        DataTable aggTarget = table(204L, 2L, "ods", "ods_orders_agg", "AGGREGATE");
        assertDorisModeRejected(mysql, doris, mysqlSrc, aggTarget, "append", null, null, "UNIQUE");
        assertDorisModeRejected(mysql, doris, mysqlSrc, aggTarget, "overwrite", "biz_date", null, "DUPLICATE");

        // Doris null tableModel + append / overwrite -> rejected
        DataTable unknownModel = table(205L, 2L, "ods", "ods_orders_unknown", null);
        assertDorisModeRejected(mysql, doris, mysqlSrc, unknownModel, "append", null, null, "UNIQUE");
        assertDorisModeRejected(mysql, doris, mysqlSrc, unknownModel, "overwrite", "biz_date", null, "未知");

        // Doris overwrite missing partitionColumn -> rejected
        assertDorisModeRejected(mysql, doris, mysqlSrc, dupTarget, "overwrite", null, null, "partitionColumn");

        // Doris overwrite with primaryKeys -> rejected
        assertDorisModeRejected(mysql, doris, mysqlSrc, dupTarget, "overwrite", "biz_date", Collections.singletonList("id"), "primaryKeys");

        // Doris overwrite with renamed partitionColumn -> rejected (must be same-name mapping)
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(mysql), Collections.singletonList(doris));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(mysqlSrc), Collections.singletonList(dupTarget));
        when(dataFieldMapper.selectList(any())).thenReturn(
                Collections.singletonList(typedField(mysqlSrc.getId(), 1L, "src_dt", "DATE")),
                Collections.singletonList(typedField(dupTarget.getId(), 1L, "biz_date", "DATE")));
        BatchSyncConfig renamedSlice = new BatchSyncConfig();
        renamedSlice.setSource(source("mysql_order", "shop.orders", null));
        renamedSlice.setTarget(target("doris_dw", "ods.ods_orders_dup", "overwrite", "biz_date", null));
        renamedSlice.setColumns(Collections.singletonList(new BatchSyncConfig.ColumnMapping("src_dt", "biz_date")));
        IllegalArgumentException renameEx = assertThrows(
                IllegalArgumentException.class, () -> service.resolveAndValidate(renamedSlice));
        assertTrue(renameEx.getMessage().contains("同名列映射"));
    }

    @Test
    void enforcesDorisUniqueKeyAndPartitionColumnConstraintsForOverwrite() {
        DorisCluster mysql = cluster(1L, "mysql_order", "MYSQL", null, "sync_mysql");
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        DataTable mysqlSrc = table(101L, 1L, "shop", "orders", null);

        // 1) UNIQUE target with biz_date NOT in keyColumns -> rejected, naming table and key columns
        DataTable uniqueKeyMismatch = table(210L, 2L, "ods", "ods_orders_uniq_id", "UNIQUE");
        uniqueKeyMismatch.setKeyColumns("`order_id`, `tenant_id`");
        IllegalArgumentException keyMismatchEx = assertOverwritePartitionTypesRejected(
                mysql, doris, mysqlSrc, uniqueKeyMismatch, "DATE", "DATEV2");
        assertTrue(keyMismatchEx.getMessage().contains("ods.ods_orders_uniq_id"), keyMismatchEx.getMessage());
        assertTrue(keyMismatchEx.getMessage().contains("order_id, tenant_id"), keyMismatchEx.getMessage());

        // 2) UNIQUE target with missing keyColumns metadata -> rejected with re-collect hint
        DataTable uniqueNoKeyMeta = table(211L, 2L, "ods", "ods_orders_no_key", "UNIQUE");
        uniqueNoKeyMeta.setKeyColumns(null);
        IllegalArgumentException missingKeyEx = assertOverwritePartitionTypesRejected(
                mysql, doris, mysqlSrc, uniqueNoKeyMeta, "DATE", "DATEV2");
        assertTrue(missingKeyEx.getMessage().contains("ods.ods_orders_no_key"), missingKeyEx.getMessage());
        assertTrue(missingKeyEx.getMessage().contains("重新采集"), missingKeyEx.getMessage());

        // 3) UNIQUE target with keyColumns containing biz_date (including escaped backticks) -> accepted
        DataTable uniqueKeyMatch = table(212L, 2L, "ods", "ods_orders_uniq_ok", "UNIQUE");
        uniqueKeyMatch.setKeyColumns("\\`order_id\\`, \\`biz_date\\`");
        assertOverwritePartitionTypesAccepted(mysql, doris, mysqlSrc, uniqueKeyMatch, "DATE", "DATEV2");

        // 4) Partitioned DUPLICATE target where partitionColumn == slice column -> accepted
        DataTable dupPartMatch = table(213L, 2L, "ods", "ods_dup_part_ok", "DUPLICATE");
        dupPartMatch.setPartitionColumn("`biz_date`");
        assertOverwritePartitionTypesAccepted(mysql, doris, mysqlSrc, dupPartMatch, "DATE", "DATEV2");

        // 5) Partitioned UNIQUE target where partitionColumn == slice column and in keyColumns -> accepted
        DataTable uniqPartMatch = table(214L, 2L, "ods", "ods_uniq_part_ok", "UNIQUE");
        uniqPartMatch.setKeyColumns("`biz_date`, `order_id`");
        uniqPartMatch.setPartitionColumn("biz_date");
        assertOverwritePartitionTypesAccepted(mysql, doris, mysqlSrc, uniqPartMatch, "DATE", "DATEV2");

        // 6) Partitioned target where partitionColumn != slice column -> rejected, naming table and partition col
        DataTable dupPartMismatch = table(215L, 2L, "ods", "ods_dup_part_mismatch", "DUPLICATE");
        dupPartMismatch.setPartitionColumn("dt");
        IllegalArgumentException partMismatchEx = assertOverwritePartitionTypesRejected(
                mysql, doris, mysqlSrc, dupPartMismatch, "DATE", "DATEV2");
        assertTrue(partMismatchEx.getMessage().contains("ods.ods_dup_part_mismatch"), partMismatchEx.getMessage());
        assertTrue(partMismatchEx.getMessage().contains("dt"), partMismatchEx.getMessage());

        // 7) Multi-column partitioned target -> rejected
        DataTable dupMultiPart = table(216L, 2L, "ods", "ods_dup_multi_part", "DUPLICATE");
        dupMultiPart.setPartitionColumn("`biz_date`, `region`");
        IllegalArgumentException multiPartEx = assertOverwritePartitionTypesRejected(
                mysql, doris, mysqlSrc, dupMultiPart, "DATE", "DATEV2");
        assertTrue(multiPartEx.getMessage().contains("ods.ods_dup_multi_part"), multiPartEx.getMessage());
        assertTrue(multiPartEx.getMessage().contains("多列或表达式"), multiPartEx.getMessage());

        // 8) Expression partitioned target -> rejected
        DataTable dupExprPart = table(217L, 2L, "ods", "ods_dup_expr_part", "DUPLICATE");
        dupExprPart.setPartitionColumn("date_trunc(`biz_date`, 'day')");
        IllegalArgumentException exprPartEx = assertOverwritePartitionTypesRejected(
                mysql, doris, mysqlSrc, dupExprPart, "DATE", "DATEV2");
        assertTrue(exprPartEx.getMessage().contains("ods.ods_dup_expr_part"), exprPartEx.getMessage());
        assertTrue(exprPartEx.getMessage().contains("多列或表达式"), exprPartEx.getMessage());

        // 9) Unpartitioned DUPLICATE target -> still accepted
        DataTable dupUnpartitioned = table(218L, 2L, "ods", "ods_dup_unpart", "DUPLICATE");
        dupUnpartitioned.setPartitionColumn(null);
        assertOverwritePartitionTypesAccepted(mysql, doris, mysqlSrc, dupUnpartitioned, "DATE", "DATEV2");
    }

    @Test
    void rejectsInvalidWriteModeFieldsAndColumnRules() {
        // overwrite missing partitionColumn
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "overwrite", null, null),
                Arrays.asList(new BatchSyncConfig.ColumnMapping("id", "id"), new BatchSyncConfig.ColumnMapping("biz_date", "biz_date")),
                null,
                "partitionColumn");

        // overwrite with primaryKeys (raw §4.3 example has both)
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "overwrite", "biz_date", Collections.singletonList("id")),
                Arrays.asList(new BatchSyncConfig.ColumnMapping("id", "id"), new BatchSyncConfig.ColumnMapping("biz_date", "biz_date")),
                null,
                "primaryKeys");

        // overwrite partitionColumn not in mapped columns
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "overwrite", "biz_date", null),
                Collections.singletonList(new BatchSyncConfig.ColumnMapping("id", "id")),
                null,
                "切片列");

        // overwrite partitionColumn renamed across source -> target
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "overwrite", "biz_date", null),
                Arrays.asList(
                        new BatchSyncConfig.ColumnMapping("id", "id"),
                        new BatchSyncConfig.ColumnMapping("src_dt", "biz_date")),
                null,
                "同名列映射");

        // upsert missing primaryKeys
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "upsert", null, Collections.emptyList()),
                Collections.singletonList(new BatchSyncConfig.ColumnMapping("id", "id")),
                null,
                "primaryKeys");

        // upsert duplicate primaryKeys
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "upsert", null, Arrays.asList("id", "id")),
                Collections.singletonList(new BatchSyncConfig.ColumnMapping("id", "id")),
                null,
                "重复");

        // upsert primaryKey not in mapped target columns
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "upsert", null, Collections.singletonList("biz_date")),
                Collections.singletonList(new BatchSyncConfig.ColumnMapping("id", "id")),
                null,
                "映射列");

        // upsert with partitionColumn
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "upsert", "biz_date", Collections.singletonList("id")),
                Arrays.asList(
                        new BatchSyncConfig.ColumnMapping("id", "id"),
                        new BatchSyncConfig.ColumnMapping("biz_date", "biz_date")),
                null,
                "partitionColumn");

        // append with partitionColumn
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "append", "biz_date", null),
                Collections.singletonList(new BatchSyncConfig.ColumnMapping("id", "id")),
                null,
                "partitionColumn");

        // unknown source column
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "append", null, null),
                Collections.singletonList(new BatchSyncConfig.ColumnMapping("no_such_col", "id")),
                null,
                "源表");

        // unknown target column
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "append", null, null),
                Collections.singletonList(new BatchSyncConfig.ColumnMapping("id", "no_such_col")),
                null,
                "目标表");

        // duplicate target column
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "append", null, null),
                Arrays.asList(
                        new BatchSyncConfig.ColumnMapping("id", "id"),
                        new BatchSyncConfig.ColumnMapping("amt", "id")),
                null,
                "重复的目标列");

        // duplicate source column
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "append", null, null),
                Arrays.asList(
                        new BatchSyncConfig.ColumnMapping("id", "id"),
                        new BatchSyncConfig.ColumnMapping("id", "amount")),
                null,
                "重复的源列");

        // non-positive settings
        BatchSyncConfig.Settings badParallelism = new BatchSyncConfig.Settings();
        badParallelism.setParallelism(0);
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "append", null, null),
                Collections.singletonList(new BatchSyncConfig.ColumnMapping("id", "id")),
                badParallelism,
                "parallelism");

        BatchSyncConfig.Settings badBatchSize = new BatchSyncConfig.Settings();
        badBatchSize.setBatchSize(-100);
        assertDorisToMysqlRejected(
                target("mysql_app", "app.orders", "append", null, null),
                Collections.singletonList(new BatchSyncConfig.ColumnMapping("id", "id")),
                badBatchSize,
                "batchSize");
    }

    @Test
    void rejectsOmittedColumnsWhenNoSameNameIntersectionExists() {
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        DorisCluster mysql = cluster(1L, "mysql_app", "MYSQL", null, "sync_mysql");
        DataTable src = table(201L, 2L, "ads", "src_t", "UNIQUE");
        DataTable tgt = table(102L, 1L, "app", "tgt_t", null);

        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(doris),
                Collections.singletonList(mysql));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(src),
                Collections.singletonList(tgt));
        when(dataFieldMapper.selectList(any())).thenReturn(
                fields(201L, "a", "b"),
                fields(102L, "x", "y"));

        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source("doris_dw", "ads.src_t", null));
        input.setTarget(target("mysql_app", "app.tgt_t", "append", null, null));

        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(input));
        assertTrue(ex.getMessage().contains("没有同名列"));
    }

    @Test
    void acceptsWhereWithSourceFunctionsAndPreservesTrimmedText() throws Exception {
        String where = "date_trunc('day', ts) = '${biz_date}' AND from_unixtime(t) > '2026-01-01'";
        BatchSyncConfig input = mockDorisToMysqlConfigWithWhere("  " + where + "  ");

        BatchSyncConfigService.ResolvedBatchSyncConfig resolved = service.resolveAndValidate(input);

        JsonNode canonical = objectMapper.readTree(resolved.getCanonicalJson());
        assertEquals(where, canonical.path("source").path("where").asText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"note = 'say \"hi\"'", "\"status\" = 1"})
    void rejectsDoubleQuotesInDorisSourceWhere(String where) {
        BatchSyncConfig input = mockDorisToMysqlConfigWithWhere(where);

        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(input));
        assertTrue(ex.getMessage().contains("双引号"), ex.getMessage());
    }

    @Test
    void rejectsReservedPlaceholderInSourceWhere() {
        BatchSyncConfig input = mockDorisToMysqlConfigWithWhere("note = '${ODW_DS_1_SYNC_PWD}'");

        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(input));
        assertTrue(ex.getMessage().contains("ODW_ 保留参数"), ex.getMessage());
    }

    @Test
    void validatesOverwritePartitionColumnTypeFamiliesAcrossEngines() {
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        DorisCluster mysql = cluster(1L, "mysql_app", "MYSQL", null, "sync_mysql");
        DorisCluster pg = cluster(3L, "pg_crm", "POSTGRESQL", "crm_db", "sync_pg");
        DataTable dorisSrc = table(201L, 2L, "ads", "orders", "UNIQUE");
        DataTable mysqlTgt = table(102L, 1L, "app", "orders", null);
        DataTable pgTgt = table(302L, 3L, "reporting", "orders", null);

        // Both DATE (Doris DATEV2 -> MySQL date) -> accepted
        assertOverwritePartitionTypesAccepted(doris, mysql, dorisSrc, mysqlTgt, "DATEV2", "date");
        // Both STRING (Doris STRING -> PG character varying(10)) -> accepted
        assertOverwritePartitionTypesAccepted(doris, pg, dorisSrc, pgTgt, "STRING", "character varying(10)");
        // Both STRING (Doris CHAR(10) -> MySQL text) -> accepted
        assertOverwritePartitionTypesAccepted(doris, mysql, dorisSrc, mysqlTgt, "CHAR(10)", "text");

        // DATETIME -> DATE rejected with column name and both types
        IllegalArgumentException dtEx = assertOverwritePartitionTypesRejected(
                doris, mysql, dorisSrc, mysqlTgt, "DATETIME", "DATE");
        assertTrue(dtEx.getMessage().contains("biz_date"));
        assertTrue(dtEx.getMessage().contains("DATETIME"));
        assertTrue(dtEx.getMessage().contains("DATE"));

        // TIMESTAMP -> TIMESTAMP rejected
        IllegalArgumentException tsEx = assertOverwritePartitionTypesRejected(
                doris, pg, dorisSrc, pgTgt, "TIMESTAMP", "timestamp without time zone");
        assertTrue(tsEx.getMessage().contains("biz_date"));
        assertTrue(tsEx.getMessage().contains("TIMESTAMP"));
        assertTrue(tsEx.getMessage().contains("timestamp without time zone"));

        // DATE -> VARCHAR(10) mismatch rejected
        IllegalArgumentException mismatchEx = assertOverwritePartitionTypesRejected(
                doris, mysql, dorisSrc, mysqlTgt, "DATE", "VARCHAR(10)");
        assertTrue(mismatchEx.getMessage().contains("biz_date"));
        assertTrue(mismatchEx.getMessage().contains("DATE"));
        assertTrue(mismatchEx.getMessage().contains("VARCHAR(10)"));

        // INT -> INT rejected
        IllegalArgumentException intEx = assertOverwritePartitionTypesRejected(
                doris, mysql, dorisSrc, mysqlTgt, "INT", "INT");
        assertTrue(intEx.getMessage().contains("biz_date"));
        assertTrue(intEx.getMessage().contains("INT"));
    }

    @Test
    void rejectsMappedTargetColumnsContainingTargetDialectIdentifierQuote() {
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        DorisCluster pg = cluster(3L, "pg_crm", "POSTGRESQL", "crm_db", "sync_pg");
        DorisCluster mysql = cluster(1L, "mysql_app", "MYSQL", null, "sync_mysql");
        DataTable dorisTbl = table(201L, 2L, "ads", "orders", "UNIQUE");
        DataTable pgTbl = table(302L, 3L, "reporting", "orders", null);
        DataTable mysqlTbl = table(102L, 1L, "app", "orders", null);

        // Doris -> PG explicit mapping with double quote in PG target column
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(doris), Collections.singletonList(pg));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(dorisTbl), Collections.singletonList(pgTbl));
        when(dataFieldMapper.selectList(any())).thenReturn(
                fields(201L, "amount"), fields(302L, "gross\"amount"));
        BatchSyncConfig pgBadExplicit = new BatchSyncConfig();
        pgBadExplicit.setSource(source("doris_dw", "ads.orders", null));
        pgBadExplicit.setTarget(target("pg_crm", "reporting.orders", "append", null, null));
        pgBadExplicit.setColumns(Collections.singletonList(
                new BatchSyncConfig.ColumnMapping("amount", "gross\"amount")));
        IllegalArgumentException pgEx = assertThrows(
                IllegalArgumentException.class, () -> service.resolveAndValidate(pgBadExplicit));
        assertTrue(pgEx.getMessage().contains("gross\"amount"));

        // Doris -> MySQL implicit same-name intersection with backtick in MySQL target column
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(doris), Collections.singletonList(mysql));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(dorisTbl), Collections.singletonList(mysqlTbl));
        when(dataFieldMapper.selectList(any())).thenReturn(
                fields(201L, "gross`amount"), fields(102L, "gross`amount"));
        BatchSyncConfig mysqlBadImplicit = new BatchSyncConfig();
        mysqlBadImplicit.setSource(source("doris_dw", "ads.orders", null));
        mysqlBadImplicit.setTarget(target("mysql_app", "app.orders", "append", null, null));
        IllegalArgumentException mysqlEx = assertThrows(
                IllegalArgumentException.class, () -> service.resolveAndValidate(mysqlBadImplicit));
        assertTrue(mysqlEx.getMessage().contains("gross`amount"));

        // MySQL -> Doris explicit mapping with backtick in Doris target column
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(mysql), Collections.singletonList(doris));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(mysqlTbl), Collections.singletonList(dorisTbl));
        when(dataFieldMapper.selectList(any())).thenReturn(
                fields(102L, "amount"), fields(201L, "col`a"));
        BatchSyncConfig dorisBad = new BatchSyncConfig();
        dorisBad.setSource(source("mysql_app", "app.orders", null));
        dorisBad.setTarget(target("doris_dw", "ads.orders", "append", null, null));
        dorisBad.setColumns(Collections.singletonList(
                new BatchSyncConfig.ColumnMapping("amount", "col`a")));
        IllegalArgumentException dorisEx = assertThrows(
                IllegalArgumentException.class, () -> service.resolveAndValidate(dorisBad));
        assertTrue(dorisEx.getMessage().contains("col`a"));
    }

    private void assertOverwritePartitionTypesAccepted(
            DorisCluster srcCluster, DorisCluster tgtCluster, DataTable srcTbl, DataTable tgtTbl,
            String srcType, String tgtType) {
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(srcCluster), Collections.singletonList(tgtCluster));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(srcTbl), Collections.singletonList(tgtTbl));
        when(dataFieldMapper.selectList(any())).thenReturn(
                Collections.singletonList(typedField(srcTbl.getId(), 1L, "biz_date", srcType)),
                Collections.singletonList(typedField(tgtTbl.getId(), 1L, "biz_date", tgtType)));

        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source(srcCluster.getClusterName(), srcTbl.getDbName() + "." + srcTbl.getTableName(), null));
        input.setTarget(target(tgtCluster.getClusterName(), tgtTbl.getDbName() + "." + tgtTbl.getTableName(), "overwrite", "biz_date", null));
        assertDoesNotThrow(() -> service.resolveAndValidate(input));
    }

    private IllegalArgumentException assertOverwritePartitionTypesRejected(
            DorisCluster srcCluster, DorisCluster tgtCluster, DataTable srcTbl, DataTable tgtTbl,
            String srcType, String tgtType) {
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(srcCluster), Collections.singletonList(tgtCluster));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(srcTbl), Collections.singletonList(tgtTbl));
        when(dataFieldMapper.selectList(any())).thenReturn(
                Collections.singletonList(typedField(srcTbl.getId(), 1L, "biz_date", srcType)),
                Collections.singletonList(typedField(tgtTbl.getId(), 1L, "biz_date", tgtType)));

        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source(srcCluster.getClusterName(), srcTbl.getDbName() + "." + srcTbl.getTableName(), null));
        input.setTarget(target(tgtCluster.getClusterName(), tgtTbl.getDbName() + "." + tgtTbl.getTableName(), "overwrite", "biz_date", null));
        return assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(input));
    }

    private DataField typedField(Long tableId, Long id, String name, String fieldType) {
        DataField field = new DataField();
        field.setId(id);
        field.setTableId(tableId);
        field.setFieldName(name);
        field.setFieldType(fieldType);
        field.setFieldOrder(1);
        field.setDeleted(0);
        return field;
    }

    @Test
    void postgresqlTableResolutionIsCaseSensitiveWhileMysqlRemainsCaseInsensitive() {
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        DorisCluster pg = cluster(3L, "pg_crm", "POSTGRESQL", "crm_prod_db", "sync_pg");
        DataTable dorisSrc = table(202L, 2L, "ads", "orders", "UNIQUE");
        DataTable pgLower = table(301L, 3L, "reporting", "orders", null);
        DataTable pgUpper = table(302L, 3L, "reporting", "Orders", null);

        // PG: asking for reporting.Orders when only reporting.orders exists -> NOT FOUND
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(doris),
                Collections.singletonList(pg));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(dorisSrc),
                Collections.singletonList(pgLower));
        BatchSyncConfig pgCaseMismatch = new BatchSyncConfig();
        pgCaseMismatch.setSource(source("doris_dw", "ads.orders", null));
        pgCaseMismatch.setTarget(target("pg_crm", "reporting.Orders", "append", null, null));
        IllegalArgumentException notFound = assertThrows(
                IllegalArgumentException.class, () -> service.resolveAndValidate(pgCaseMismatch));
        assertTrue(notFound.getMessage().contains("不存在"), "Actual: " + notFound.getMessage());

        // PG: schema case mismatch Reporting.orders vs reporting.orders -> NOT FOUND
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(doris),
                Collections.singletonList(pg));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(dorisSrc),
                Collections.singletonList(pgLower));
        BatchSyncConfig pgSchemaMismatch = new BatchSyncConfig();
        pgSchemaMismatch.setSource(source("doris_dw", "ads.orders", null));
        pgSchemaMismatch.setTarget(target("pg_crm", "Reporting.orders", "append", null, null));
        assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(pgSchemaMismatch));

        // PG: when both reporting.orders and reporting.Orders exist, reporting.Orders binds to exact match
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(doris),
                Collections.singletonList(pg));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(dorisSrc),
                Arrays.asList(pgLower, pgUpper));
        when(dataFieldMapper.selectList(any())).thenReturn(
                fields(202L, "id"),
                fields(302L, "id"));
        BatchSyncConfigService.ResolvedBatchSyncConfig exactResolved =
                service.resolveAndValidate(pgCaseMismatch);
        assertEquals(302L, exactResolved.getTargetTableId());
        assertEquals("reporting.Orders", exactResolved.getExternalConfig().getTarget().getTable());

        // PG: two exact matches -> AMBIGUOUS
        DataTable pgUpperDup = table(303L, 3L, "reporting", "Orders", null);
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(doris),
                Collections.singletonList(pg));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(dorisSrc),
                Arrays.asList(pgUpper, pgUpperDup));
        IllegalArgumentException ambiguous = assertThrows(
                IllegalArgumentException.class, () -> service.resolveAndValidate(pgCaseMismatch));
        assertTrue(ambiguous.getMessage().contains("歧义"), "Actual: " + ambiguous.getMessage());

        // MySQL: keeps case-insensitive portal DB lookup behavior
        DorisCluster mysql = cluster(1L, "mysql_app", "MYSQL", null, "sync_mysql");
        DataTable mysqlLower = table(101L, 1L, "app", "orders", null);
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(doris),
                Collections.singletonList(mysql));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(dorisSrc),
                Collections.singletonList(mysqlLower));
        when(dataFieldMapper.selectList(any())).thenReturn(
                fields(202L, "id"),
                fields(101L, "id"));
        BatchSyncConfig mysqlInput = new BatchSyncConfig();
        mysqlInput.setSource(source("doris_dw", "ads.orders", null));
        mysqlInput.setTarget(target("mysql_app", "app.Orders", "append", null, null));
        BatchSyncConfigService.ResolvedBatchSyncConfig mysqlResolved =
                service.resolveAndValidate(mysqlInput);
        assertEquals(101L, mysqlResolved.getTargetTableId());
    }

    @Test
    void validatesReservedOdwWorkflowGlobalParams() {
        assertDoesNotThrow(() -> BatchSyncConfigService.validateNoReservedOdwParams(null, objectMapper));
        assertDoesNotThrow(() -> BatchSyncConfigService.validateNoReservedOdwParams("[]", objectMapper));
        assertDoesNotThrow(() -> BatchSyncConfigService.validateNoReservedOdwParams(
                "[{\"prop\":\"biz_date\",\"value\":\"$[yyyy-MM-dd-1]\"}]", objectMapper));

        assertThrows(IllegalArgumentException.class, () ->
                BatchSyncConfigService.validateNoReservedOdwParams(
                        "[{\"prop\":\"ODW_DS_1_SYNC_PWD\",\"value\":\"secret\"}]", objectMapper));
        assertThrows(IllegalArgumentException.class, () ->
                BatchSyncConfigService.validateNoReservedOdwParams(
                        "[{\"prop\":\"odw_custom\",\"value\":\"1\"}]", objectMapper));
        assertThrows(IllegalArgumentException.class, () ->
                BatchSyncConfigService.validateNoReservedOdwParams(
                        "not-json", objectMapper));
    }

    private BatchSyncConfig mockDorisToMysqlConfigWithWhere(String where) {
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        DorisCluster mysql = cluster(1L, "mysql_app", "MYSQL", null, "sync_mysql");
        DataTable src = table(201L, 2L, "ads", "orders", "UNIQUE");
        DataTable tgt = table(102L, 1L, "app", "orders", null);

        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(doris),
                Collections.singletonList(mysql));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(src),
                Collections.singletonList(tgt));
        when(dataFieldMapper.selectList(any())).thenReturn(
                fields(201L, "id", "ts", "t"),
                fields(102L, "id"));

        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source("doris_dw", "ads.orders", where));
        input.setTarget(target("mysql_app", "app.orders", "append", null, null));
        return input;
    }

    private void assertTableRejected(
            DorisCluster mysql, DorisCluster doris, DataTable srcTable, DataTable tgtTable, String expectedKeyword) {
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(mysql),
                Collections.singletonList(doris));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(srcTable),
                Collections.singletonList(tgtTable));

        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source("mysql_order", "shop.orders", null));
        input.setTarget(target("doris_dw", "ods.ods_orders", "append", null, null));

        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(input));
        assertTrue(ex.getMessage().contains(expectedKeyword), "Actual message: " + ex.getMessage());
    }

    private void assertDorisModeRejected(
            DorisCluster mysql,
            DorisCluster doris,
            DataTable src,
            DataTable tgt,
            String writeMode,
            String partitionColumn,
            List<String> primaryKeys,
            String expectedKeyword) {
        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(mysql),
                Collections.singletonList(doris));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(src),
                Collections.singletonList(tgt));

        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source("mysql_order", "shop.orders", null));
        input.setTarget(target("doris_dw", "ods.ods_orders", writeMode, partitionColumn, primaryKeys));

        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(input));
        assertTrue(ex.getMessage().contains(expectedKeyword), "Actual message: " + ex.getMessage());
    }

    private void assertDorisToMysqlRejected(
            BatchSyncConfig.Target target,
            List<BatchSyncConfig.ColumnMapping> columns,
            BatchSyncConfig.Settings settings,
            String expectedKeyword) {
        DorisCluster doris = cluster(2L, "doris_dw", "DORIS", null, "sync_doris");
        DorisCluster mysql = cluster(1L, "mysql_app", "MYSQL", null, "sync_mysql");
        DataTable src = table(201L, 2L, "ads", "orders", "UNIQUE");
        DataTable tgt = table(102L, 1L, "app", "orders", null);

        when(dorisClusterMapper.selectList(any())).thenReturn(
                Collections.singletonList(doris),
                Collections.singletonList(mysql));
        when(dataTableMapper.selectList(any())).thenReturn(
                Collections.singletonList(src),
                Collections.singletonList(tgt));
        when(dataFieldMapper.selectList(any())).thenReturn(
                fields(201L, "id", "amt", "src_dt", "biz_date"),
                fields(102L, "id", "amount", "biz_date"));

        BatchSyncConfig input = new BatchSyncConfig();
        input.setSource(source("doris_dw", "ads.orders", null));
        input.setTarget(target);
        input.setColumns(columns);
        input.setSettings(settings);

        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> service.resolveAndValidate(input));
        assertTrue(ex.getMessage().contains(expectedKeyword), "Actual message: " + ex.getMessage());
    }

    private DorisCluster cluster(Long id, String name, String sourceType, String databaseName, String syncUsername) {
        DorisCluster c = new DorisCluster();
        c.setId(id);
        c.setClusterName(name);
        c.setSourceType(sourceType);
        c.setDatabaseName(databaseName);
        c.setFeHost("127.0.0.1");
        c.setFePort(3306);
        c.setUsername("meta_user");
        c.setStatus("active");
        c.setDeleted(0);
        if (syncUsername != null) {
            Map<String, Object> opts = new LinkedHashMap<>();
            opts.put("syncUsername", syncUsername);
            c.setConnectionOptions(opts);
        }
        return c;
    }

    private DataTable table(Long id, Long clusterId, String dbName, String tableName, String tableModel) {
        DataTable t = new DataTable();
        t.setId(id);
        t.setClusterId(clusterId);
        t.setDbName(dbName);
        t.setTableName(tableName);
        t.setTableModel(tableModel);
        t.setStatus("active");
        t.setIsSynced(1);
        t.setDeleted(0);
        return t;
    }

    private List<DataField> fields(Long tableId, String... names) {
        List<DataField> list = new ArrayList<>();
        int order = 1;
        for (String name : names) {
            DataField field = new DataField();
            field.setId((long) order);
            field.setTableId(tableId);
            field.setFieldName(name);
            field.setFieldType("VARCHAR(64)");
            field.setFieldOrder(order++);
            field.setDeleted(0);
            list.add(field);
        }
        return list;
    }

    private BatchSyncConfig.Source source(String ds, String table, String where) {
        BatchSyncConfig.Source s = new BatchSyncConfig.Source();
        s.setDatasource(ds);
        s.setTable(table);
        s.setWhere(where);
        return s;
    }

    private BatchSyncConfig.Target target(
            String ds, String table, String writeMode, String partitionColumn, List<String> primaryKeys) {
        BatchSyncConfig.Target t = new BatchSyncConfig.Target();
        t.setDatasource(ds);
        t.setTable(table);
        t.setWriteMode(writeMode);
        t.setPartitionColumn(partitionColumn);
        t.setPrimaryKeys(primaryKeys);
        return t;
    }

    private DatasourceAdapter noBatchSyncAdapter() {
        DatasourceDescriptor descriptor = Descriptors.builder("CLICKHOUSE", "ClickHouse")
                .defaultPort(8123)
                .namespaceLabel("数据库")
                .identifierQuote("`")
                .editorDialect("mysql")
                .driverClass("com.clickhouse.jdbc.ClickHouseDriver")
                .connectionField(Descriptors.syncUsernameField())
                .build();
        return new DatasourceAdapter() {
            @Override
            public DatasourceDescriptor descriptor() {
                return descriptor;
            }

            @Override
            public void validate(ConnectionConfig config) {
            }

            @Override
            public JdbcConnectionSpec connectionSpec(ConnectionConfig config, String namespace) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void initializeSession(java.sql.Connection connection, String namespace) {
            }

            @Override
            public DatasourceMetadataReader metadata() {
                return mock(DatasourceMetadataReader.class);
            }

            @Override
            public DatasourceSqlDialect dialect() {
                return mock(DatasourceSqlDialect.class);
            }
        };
    }
}
