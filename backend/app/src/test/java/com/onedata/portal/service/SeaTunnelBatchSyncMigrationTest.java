package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.DataPortalApplication;
import com.onedata.portal.dto.task.BatchSyncConfig;
import com.onedata.portal.entity.DataField;
import com.onedata.portal.entity.DataLineage;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.TableTaskRelation;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataLineageMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DolphinConfigMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.util.StringUtils;

/**
 * SeaTunnel 批同步 Flyway 迁移（V61 → V62 → V63 → V64）与空库全量迁移验证测试。
 *
 * <p>需要外部隔离的 MySQL 8 实例，通过以下环境变量提供连接信息；任意一项缺失时通过 {@link Assumptions} 干净跳过，
 * 不影响无 MySQL 环境的 CI：
 *
 * <ul>
 *   <li>{@code SPRING_DATASOURCE_URL}: 指向隔离 MySQL 8 实例的 JDBC URL（例如
 *       {@code jdbc:mysql://127.0.0.1:13396/opendataworks?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true}）
 *   <li>{@code SPRING_DATASOURCE_USERNAME}: 具有 {@code CREATE/DROP SCHEMA} 权限的 MySQL 用户名（例如 {@code root}）
 *   <li>{@code SPRING_DATASOURCE_PASSWORD}: 对应密码
 * </ul>
 *
 * <p>测试不会改动 {@code SPRING_DATASOURCE_URL} 指定的默认库，而是动态创建两个独立 schema
 * （{@code odw_bs_mig_empty_*} 与 {@code odw_bs_mig_upgrade_*}），分别验证空库全量迁移与 V61 升级路径，
 * 并在 {@link AfterAll} 中清理删除。
 *
 * <p>本地临时容器复跑示例：
 * <pre>{@code
 * docker run -d --name odw-bs-mig-mysql -p 127.0.0.1:13396:3306 \
 *   -e MYSQL_ROOT_PASSWORD=migrootpass -e MYSQL_DATABASE=opendataworks mysql:8.0
 * SPRING_DATASOURCE_URL="jdbc:mysql://127.0.0.1:13396/opendataworks?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true" \
 * SPRING_DATASOURCE_USERNAME=root SPRING_DATASOURCE_PASSWORD=migrootpass \
 * backend/mvnw -f backend/pom.xml -o -pl app -am test \
 *   -Dtest=SeaTunnelBatchSyncMigrationTest,DatasourceConnectionOptionsIntegrationTest \
 *   -Dsurefire.failIfNoSpecifiedTests=false
 * docker rm -f odw-bs-mig-mysql
 * }</pre>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("SeaTunnel 批同步 Flyway V62–V64 迁移与 ORM 验证")
class SeaTunnelBatchSyncMigrationTest {

    private static final Logger log = LoggerFactory.getLogger(SeaTunnelBatchSyncMigrationTest.class);

    private static final Pattern MYSQL_JDBC_URL_PATTERN =
            Pattern.compile("^(jdbc:mysql://[^/?]+)/([^?]*)(.*)$");

    private static final List<String> DROPPED_DATAX_COLUMNS =
            Arrays.asList("target_datasource_name", "source_table", "target_table", "column_mapping");

    private String rawJdbcUrl;
    private String jdbcPrefix;
    private String jdbcQuerySuffix;
    private String username;
    private String password;
    private final List<String> createdSchemas = new ArrayList<>();

    @BeforeAll
    void resolveIsolatedMysqlEnv() {
        String url = readEnv("SPRING_DATASOURCE_URL");
        String user = readEnv("SPRING_DATASOURCE_USERNAME");
        String pass = readEnv("SPRING_DATASOURCE_PASSWORD");
        this.rawJdbcUrl = url;
        this.username = user != null ? user.trim() : null;
        this.password = pass;

        if (StringUtils.hasText(url)) {
            Matcher matcher = MYSQL_JDBC_URL_PATTERN.matcher(url.trim());
            if (matcher.matches()) {
                this.jdbcPrefix = matcher.group(1);
                String rawQuery = matcher.group(3);
                this.jdbcQuerySuffix =
                        StringUtils.hasText(rawQuery)
                                ? rawQuery
                                : "?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true";
            }
        }
    }

    private void assumeIsolatedMysqlConfigured() {
        Assumptions.assumeTrue(
                StringUtils.hasText(rawJdbcUrl) && StringUtils.hasText(username) && password != null,
                "未设置隔离 MySQL 8 环境变量 SPRING_DATASOURCE_URL / SPRING_DATASOURCE_USERNAME / SPRING_DATASOURCE_PASSWORD，跳过迁移测试");
        Assumptions.assumeTrue(
                jdbcPrefix != null,
                "SPRING_DATASOURCE_URL 不是有效的 MySQL JDBC URL，跳过迁移测试: " + rawJdbcUrl);
    }

    @AfterAll
    void dropCreatedSchemas() {
        if (jdbcPrefix == null || createdSchemas.isEmpty()) {
            return;
        }
        String adminUrl = jdbcPrefix + "/" + jdbcQuerySuffix;
        try (Connection conn = DriverManager.getConnection(adminUrl, username, password);
                Statement stmt = conn.createStatement()) {
            for (String schema : createdSchemas) {
                stmt.execute("DROP SCHEMA IF EXISTS `" + schema + "`");
            }
        } catch (SQLException e) {
            log.warn("清理隔离迁移测试 schema 失败: {}", createdSchemas, e);
        }
    }

    @Test
    @DisplayName("场景 A：空库全量迁移至 V64，核对列结构、Flyway 历史并执行 setup-readme-demo.sql")
    void emptyDatabaseShouldMigrateToV64AndAcceptDemoSql() throws Exception {
        assumeIsolatedMysqlConfigured();
        String schema = createIsolatedSchema("odw_bs_mig_empty");
        String schemaUrl = schemaJdbcUrl(schema);

        Flyway flyway = configureFlyway(schemaUrl).load();
        flyway.migrate();

        try (Connection conn = DriverManager.getConnection(schemaUrl, username, password)) {
            assertFlywayHistoryV62ToV64Success(conn, "empty-full-migrate");
            assertPostV64Schema(conn, schema);

            executeReadmeDemoSql(conn, schema);
            assertDemoSqlSeeded(conn);
        }
    }

    @Test
    @DisplayName("场景 B：V61 预置旧列 SQL 任务/血缘/Dolphin 配置 → 升级 V62–V64 → ORM 读写 SQL 与 SEATUNNEL 任务")
    void upgradeFromV61ToV64ShouldPreserveDataAndSupportOrmReadWrite() throws Exception {
        assumeIsolatedMysqlConfigured();
        String schema = createIsolatedSchema("odw_bs_mig_upgrade");
        String schemaUrl = schemaJdbcUrl(schema);

        // 1. 先迁移到 V61 基线
        Flyway v61Flyway = configureFlyway(schemaUrl).target("61").load();
        v61Flyway.migrate();

        long v61DolphinConfigId;
        long v61SourceTableId;
        long v61TargetTableId;
        long v61TaskId;
        String v61TaskSql = "INSERT INTO dwd.v61_dwd_orders SELECT id, amount FROM ods.v61_ods_orders";

        try (Connection conn = DriverManager.getConnection(schemaUrl, username, password)) {
            // 校验 V61 状态：四个旧列仍在，两个新列尚未出现
            Set<String> v61TaskCols = queryColumnNames(conn, schema, "data_task");
            for (String col : DROPPED_DATAX_COLUMNS) {
                assertTrue(v61TaskCols.contains(col), "V61 基线 data_task 应仍存在旧列: " + col);
            }
            assertFalse(v61TaskCols.contains("sync_config_json"), "V61 基线不应存在 sync_config_json");
            Set<String> v61DolphinCols = queryColumnNames(conn, schema, "dolphin_config");
            assertFalse(
                    v61DolphinCols.contains("seatunnel_environment_code"),
                    "V61 基线不应存在 seatunnel_environment_code");

            // 预置 Dolphin 配置
            v61DolphinConfigId =
                    insertAndReturnId(
                            conn,
                            "INSERT INTO dolphin_config (config_name, url, token, project_name, project_code, tenant_code, worker_group, execution_type, is_active, is_default, deleted) "
                                    + "VALUES ('v61-legacy-env', 'http://v61-dolphin:12345/dolphinscheduler', 'v61-token', 'v61_proj', '90001', 'default', 'default', 'PARALLEL', 1, 0, 0)");

            // 预置源表与目标表（归属 V1/V2 默认集群 1）
            v61SourceTableId =
                    insertAndReturnId(
                            conn,
                            "INSERT INTO data_table (cluster_id, db_name, table_name, table_type, table_comment, layer, status, is_synced, deleted) "
                                    + "VALUES (1, 'ods', 'v61_ods_orders', 'BASE TABLE', 'V61 源表', 'ODS', 'active', 1, 0)");
            v61TargetTableId =
                    insertAndReturnId(
                            conn,
                            "INSERT INTO data_table (cluster_id, db_name, table_name, table_type, table_comment, layer, status, is_synced, deleted) "
                                    + "VALUES (1, 'dwd', 'v61_dwd_orders', 'BASE TABLE', 'V61 目标表', 'DWD', 'active', 1, 0)");

            // 预置带 V7 四列旧数据的 SQL 任务
            v61TaskId =
                    insertAndReturnId(
                            conn,
                            "INSERT INTO data_task ("
                                    + "task_name, task_code, task_type, engine, dolphin_node_type, "
                                    + "datasource_name, datasource_type, target_datasource_name, source_table, target_table, column_mapping, "
                                    + "task_sql, task_desc, owner, status, deleted"
                                    + ") VALUES ("
                                    + "'v61_legacy_sql_task', 'v61_legacy_sql_task', 'batch', 'dolphin', 'SQL', "
                                    + "'doris_main', 'DORIS', 'legacy_target_ds', 'ods.v61_ods_orders', 'dwd.v61_dwd_orders', '[{\"source\":\"id\",\"target\":\"id\"}]', "
                                    + "'" + v61TaskSql + "', 'seeded at V61 with legacy DataX columns', 'migration-test', 'published', 0"
                                    + ")");

            // 预置 data_lineage 与 table_task_relation 血缘
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "INSERT INTO data_lineage (task_id, upstream_table_id, downstream_table_id, lineage_type, deleted) VALUES (?, ?, ?, ?, 0)")) {
                ps.setLong(1, v61TaskId);
                ps.setLong(2, v61SourceTableId);
                ps.setLong(3, v61TargetTableId);
                ps.setString(4, "input");
                ps.executeUpdate();

                ps.setLong(1, v61TaskId);
                ps.setObject(2, null);
                ps.setLong(3, v61TargetTableId);
                ps.setString(4, "output");
                ps.executeUpdate();
            }
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "INSERT INTO table_task_relation (table_id, task_id, relation_type) VALUES (?, ?, ?)")) {
                ps.setLong(1, v61SourceTableId);
                ps.setLong(2, v61TaskId);
                ps.setString(3, "read");
                ps.executeUpdate();

                ps.setLong(1, v61TargetTableId);
                ps.setLong(2, v61TaskId);
                ps.setString(3, "write");
                ps.executeUpdate();
            }
        }

        // 2. 升级迁移 V62 → V63 → V64
        Flyway latestFlyway = configureFlyway(schemaUrl).target(MigrationVersion.LATEST).load();
        latestFlyway.migrate();

        // 3. JDBC 层断言：Flyway 历史、列变化、旧任务/血缘/配置保留且新列为 NULL
        try (Connection conn = DriverManager.getConnection(schemaUrl, username, password)) {
            assertFlywayHistoryV62ToV64Success(conn, "v61-to-v64-upgrade");
            assertPostV64Schema(conn, schema);

            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "SELECT task_name, task_code, dolphin_node_type, datasource_name, datasource_type, task_sql, sync_config_json "
                                    + "FROM data_task WHERE id = ?")) {
                ps.setLong(1, v61TaskId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next(), "V61 预置 SQL 任务应在升级后保留");
                    assertEquals("v61_legacy_sql_task", rs.getString("task_name"));
                    assertEquals("v61_legacy_sql_task", rs.getString("task_code"));
                    assertEquals("SQL", rs.getString("dolphin_node_type"));
                    assertEquals("doris_main", rs.getString("datasource_name"));
                    assertEquals("DORIS", rs.getString("datasource_type"));
                    assertEquals(v61TaskSql, rs.getString("task_sql"));
                    assertNull(rs.getString("sync_config_json"), "已有 SQL 任务的 sync_config_json 应为 NULL");
                }
            }

            assertEquals(
                    2,
                    queryInt(conn, "SELECT COUNT(*) FROM data_lineage WHERE task_id = " + v61TaskId),
                    "V61 预置 data_lineage 应全部保留");
            assertEquals(
                    2,
                    queryInt(
                            conn,
                            "SELECT COUNT(*) FROM table_task_relation WHERE task_id = " + v61TaskId),
                    "V61 预置 table_task_relation 应全部保留");

            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "SELECT config_name, url, project_name, worker_group, seatunnel_environment_code "
                                    + "FROM dolphin_config WHERE id = ?")) {
                ps.setLong(1, v61DolphinConfigId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next(), "V61 预置 dolphin_config 应在升级后保留");
                    assertEquals("v61-legacy-env", rs.getString("config_name"));
                    assertEquals("http://v61-dolphin:12345/dolphinscheduler", rs.getString("url"));
                    assertEquals("v61_proj", rs.getString("project_name"));
                    assertEquals("default", rs.getString("worker_group"));
                    assertNull(
                            rs.getObject("seatunnel_environment_code"),
                            "已有 dolphin_config 的 seatunnel_environment_code 应为 NULL");
                }
            }
        }

        // 4. 启动真实 Spring Boot 上下文（指向升级后的 V64 schema），验证 ORM 读写 SQL 与 SEATUNNEL 任务
        // 注意：必须通过命令行参数传 spring.datasource.*，优先级高于外部 OS 环境变量 SPRING_DATASOURCE_*
        try (ConfigurableApplicationContext ctx =
                new SpringApplicationBuilder(DataPortalApplication.class)
                        .run(
                                "--server.port=0",
                                "--spring.datasource.url=" + schemaUrl,
                                "--spring.datasource.username=" + username,
                                "--spring.datasource.password=" + password,
                                "--spring.task.scheduling.enabled=false",
                                "--workflow.runtime-sync.enabled=false",
                                "--doris.audit-access-sync.enabled=false",
                                "--freshness.check.enabled=false")) {
            DataTaskService dataTaskService = ctx.getBean(DataTaskService.class);
            DataTaskMapper dataTaskMapper = ctx.getBean(DataTaskMapper.class);
            DolphinConfigMapper dolphinConfigMapper = ctx.getBean(DolphinConfigMapper.class);
            DolphinConfigService dolphinConfigService = ctx.getBean(DolphinConfigService.class);
            DorisClusterService dorisClusterService = ctx.getBean(DorisClusterService.class);
            DataTableMapper dataTableMapper = ctx.getBean(DataTableMapper.class);
            DataFieldMapper dataFieldMapper = ctx.getBean(DataFieldMapper.class);
            TableTaskRelationMapper tableTaskRelationMapper =
                    ctx.getBean(TableTaskRelationMapper.class);
            DataLineageMapper dataLineageMapper = ctx.getBean(DataLineageMapper.class);
            ObjectMapper objectMapper = ctx.getBean(ObjectMapper.class);

            // 4a. ORM 读取 V61 留存的 SQL 任务与 DolphinConfig，并验证 seatunnelEnvironmentCode 读写
            DataTask loadedLegacySql = dataTaskService.getById(v61TaskId);
            assertNotNull(loadedLegacySql, "ORM 应能正常读取 V61 升级留存的 SQL 任务");
            assertEquals("v61_legacy_sql_task", loadedLegacySql.getTaskCode());
            assertEquals(v61TaskSql, loadedLegacySql.getTaskSql());
            assertNull(loadedLegacySql.getSyncConfigJson());
            assertNull(loadedLegacySql.getSyncConfig());

            DolphinConfig loadedDolphin = dolphinConfigMapper.selectById(v61DolphinConfigId);
            assertNotNull(loadedDolphin);
            assertNull(loadedDolphin.getSeatunnelEnvironmentCode());
            DolphinConfig dolphinPatch = new DolphinConfig();
            dolphinPatch.setConfigName(loadedDolphin.getConfigName());
            dolphinPatch.setUrl(loadedDolphin.getUrl());
            dolphinPatch.setProjectName(loadedDolphin.getProjectName());
            dolphinPatch.setProjectCode(loadedDolphin.getProjectCode());
            dolphinPatch.setTenantCode(loadedDolphin.getTenantCode());
            dolphinPatch.setWorkerGroup(loadedDolphin.getWorkerGroup());
            dolphinPatch.setExecutionType(loadedDolphin.getExecutionType());
            dolphinPatch.setIsActive(Boolean.TRUE);
            dolphinPatch.setSeatunnelEnvironmentCode(123456789012345L);
            dolphinConfigService.update(v61DolphinConfigId, dolphinPatch);
            assertEquals(
                    Long.valueOf(123456789012345L),
                    dolphinConfigMapper.selectById(v61DolphinConfigId).getSeatunnelEnvironmentCode());

            // 4b. ORM 新建并回读 SQL 任务
            DataTask newSqlTask = new DataTask();
            newSqlTask.setTaskName("orm_sql_task_after_v64");
            newSqlTask.setTaskCode("orm_sql_task_after_v64");
            newSqlTask.setTaskType("batch");
            newSqlTask.setEngine("dolphin");
            newSqlTask.setDolphinNodeType("SQL");
            newSqlTask.setDatasourceName("doris_main");
            newSqlTask.setDatasourceType("DORIS");
            newSqlTask.setTaskSql("INSERT INTO dwd.v61_dwd_orders SELECT * FROM ods.v61_ods_orders");
            newSqlTask.setOwner("migration-test");
            DataTask createdSql =
                    dataTaskService.create(
                            newSqlTask,
                            Collections.singletonList(v61SourceTableId),
                            Collections.singletonList(v61TargetTableId));
            DataTask reloadedSql = dataTaskService.getById(createdSql.getId());
            assertNotNull(reloadedSql);
            assertEquals("SQL", reloadedSql.getDolphinNodeType());
            assertEquals(newSqlTask.getTaskSql(), reloadedSql.getTaskSql());
            assertNull(reloadedSql.getSyncConfigJson());
            assertNull(reloadedSql.getSyncConfig());

            // 4c. 准备 MySQL 源 + Doris UNIQUE 目标数据源、表与字段
            DorisCluster mysqlSource = new DorisCluster();
            mysqlSource.setClusterName("mysql_mig_src");
            mysqlSource.setSourceType("MYSQL");
            mysqlSource.setFeHost("127.0.0.1");
            mysqlSource.setFePort(13306);
            mysqlSource.setUsername("meta_reader");
            mysqlSource.setPassword("meta_pwd");
            mysqlSource.setConnectionOptions(Collections.singletonMap("syncUsername", "odw_sync_mysql"));
            mysqlSource = dorisClusterService.create(mysqlSource);

            DorisCluster dorisTarget = new DorisCluster();
            dorisTarget.setClusterName("doris_mig_tgt");
            dorisTarget.setSourceType("DORIS");
            dorisTarget.setFeHost("127.0.0.1");
            dorisTarget.setFePort(19030);
            dorisTarget.setUsername("doris_reader");
            dorisTarget.setPassword("doris_pwd");
            Map<String, Object> dorisOpts = new LinkedHashMap<>();
            dorisOpts.put("feHttpPort", 18030);
            dorisOpts.put("syncUsername", "odw_sync_doris");
            dorisTarget.setConnectionOptions(dorisOpts);
            dorisTarget = dorisClusterService.create(dorisTarget);

            DataTable srcTable = new DataTable();
            srcTable.setClusterId(mysqlSource.getId());
            srcTable.setDbName("shop");
            srcTable.setTableName("orders_src");
            srcTable.setTableType("BASE TABLE");
            srcTable.setLayer("ODS");
            srcTable.setStatus("active");
            srcTable.setIsSynced(1);
            dataTableMapper.insert(srcTable);

            DataTable tgtTable = new DataTable();
            tgtTable.setClusterId(dorisTarget.getId());
            tgtTable.setDbName("ods");
            tgtTable.setTableName("ods_orders_tgt");
            tgtTable.setTableType("BASE TABLE");
            tgtTable.setLayer("ODS");
            tgtTable.setTableModel("UNIQUE");
            tgtTable.setKeyColumns("id,biz_date");
            tgtTable.setStatus("active");
            tgtTable.setIsSynced(1);
            dataTableMapper.insert(tgtTable);

            insertField(dataFieldMapper, srcTable.getId(), "id", "BIGINT", 1);
            insertField(dataFieldMapper, srcTable.getId(), "biz_date", "DATE", 2);
            insertField(dataFieldMapper, srcTable.getId(), "amt", "DECIMAL(10,2)", 3);

            insertField(dataFieldMapper, tgtTable.getId(), "id", "BIGINT", 1);
            insertField(dataFieldMapper, tgtTable.getId(), "biz_date", "DATE", 2);
            insertField(dataFieldMapper, tgtTable.getId(), "amount", "DECIMAL(10,2)", 3);

            // 4d. ORM 新建并回读 SEATUNNEL 批同步任务（taskSql 为 null，验证 V64 列约束与 syncConfig 往返）
            BatchSyncConfig syncConfig = new BatchSyncConfig();
            BatchSyncConfig.Source src = new BatchSyncConfig.Source();
            src.setDatasource("mysql_mig_src");
            src.setTable("shop.orders_src");
            src.setWhere("id > 0");
            syncConfig.setSource(src);

            BatchSyncConfig.Target tgt = new BatchSyncConfig.Target();
            tgt.setDatasource("doris_mig_tgt");
            tgt.setTable("ods.ods_orders_tgt");
            tgt.setWriteMode(BatchSyncConfigService.WRITE_MODE_OVERWRITE);
            tgt.setPartitionColumn("biz_date");
            syncConfig.setTarget(tgt);

            syncConfig.setColumns(
                    Arrays.asList(
                            new BatchSyncConfig.ColumnMapping("id", "id"),
                            new BatchSyncConfig.ColumnMapping("biz_date", "biz_date"),
                            new BatchSyncConfig.ColumnMapping("amt", "amount")));
            BatchSyncConfig.Settings settings = new BatchSyncConfig.Settings();
            settings.setParallelism(2);
            settings.setBatchSize(1000);
            syncConfig.setSettings(settings);

            DataTask seatunnelTask = new DataTask();
            seatunnelTask.setTaskName("orm_seatunnel_task_after_v64");
            seatunnelTask.setTaskCode("orm_seatunnel_task_after_v64");
            seatunnelTask.setTaskType("batch");
            seatunnelTask.setEngine("dolphin");
            seatunnelTask.setDolphinNodeType(BatchSyncConfigService.NODE_TYPE_SEATUNNEL);
            seatunnelTask.setSyncConfig(syncConfig);
            seatunnelTask.setOwner("migration-test");

            DataTask createdSync = dataTaskService.create(seatunnelTask, null, null);
            assertNotNull(createdSync.getId());

            DataTask rawSyncRow = dataTaskMapper.selectById(createdSync.getId());
            assertNotNull(rawSyncRow);
            assertNull(rawSyncRow.getTaskSql(), "SEATUNNEL 任务的 task_sql 应允许为 NULL");
            assertNotNull(rawSyncRow.getSyncConfigJson(), "SEATUNNEL 任务的 sync_config_json 应已持久化");
            JsonNode canonical = objectMapper.readTree(rawSyncRow.getSyncConfigJson());
            assertEquals(srcTable.getId().longValue(), canonical.path("source").path("tableId").asLong());
            assertEquals(tgtTable.getId().longValue(), canonical.path("target").path("tableId").asLong());

            DataTask hydratedSync = dataTaskService.getById(createdSync.getId());
            assertNotNull(hydratedSync);
            assertNotNull(hydratedSync.getSyncConfig(), "getById 应反查并还原名称视图 syncConfig");
            assertEquals("mysql_mig_src", hydratedSync.getSyncConfig().getSource().getDatasource());
            assertEquals("shop.orders_src", hydratedSync.getSyncConfig().getSource().getTable());
            assertEquals("doris_mig_tgt", hydratedSync.getSyncConfig().getTarget().getDatasource());
            assertEquals("ods.ods_orders_tgt", hydratedSync.getSyncConfig().getTarget().getTable());
            assertEquals("overwrite", hydratedSync.getSyncConfig().getTarget().getWriteMode());
            assertEquals("biz_date", hydratedSync.getSyncConfig().getTarget().getPartitionColumn());
            assertEquals(3, hydratedSync.getSyncConfig().getColumns().size());

            // 校验批同步任务自动写入的血缘
            List<TableTaskRelation> syncRelations =
                    tableTaskRelationMapper.selectList(
                            Wrappers.<TableTaskRelation>lambdaQuery()
                                    .eq(TableTaskRelation::getTaskId, createdSync.getId()));
            assertEquals(2, syncRelations.size());
            assertTrue(
                    syncRelations.stream()
                            .anyMatch(
                                    r ->
                                            srcTable.getId().equals(r.getTableId())
                                                    && "read".equals(r.getRelationType())));
            assertTrue(
                    syncRelations.stream()
                            .anyMatch(
                                    r ->
                                            tgtTable.getId().equals(r.getTableId())
                                                    && "write".equals(r.getRelationType())));
            List<DataLineage> syncLineages =
                    dataLineageMapper.selectList(
                            Wrappers.<DataLineage>lambdaQuery()
                                    .eq(DataLineage::getTaskId, createdSync.getId()));
            assertEquals(2, syncLineages.size());

            // 4e. ORM 更新 SEATUNNEL 任务并再次回读
            BatchSyncConfig updatedConfig = hydratedSync.getSyncConfig();
            updatedConfig.getTarget().setWriteMode(BatchSyncConfigService.WRITE_MODE_APPEND);
            updatedConfig.getTarget().setPartitionColumn(null);
            updatedConfig.getSettings().setBatchSize(2000);
            DataTask updatePayload = new DataTask();
            updatePayload.setId(createdSync.getId());
            updatePayload.setDolphinNodeType(BatchSyncConfigService.NODE_TYPE_SEATUNNEL);
            updatePayload.setSyncConfig(updatedConfig);
            dataTaskService.update(updatePayload, null, null);

            DataTask reloadedAfterUpdate = dataTaskService.getById(createdSync.getId());
            assertEquals("append", reloadedAfterUpdate.getSyncConfig().getTarget().getWriteMode());
            assertNull(reloadedAfterUpdate.getSyncConfig().getTarget().getPartitionColumn());
            assertEquals(Integer.valueOf(2000), reloadedAfterUpdate.getSyncConfig().getSettings().getBatchSize());
        }

        // 5. 在升级后的库上验证更新后的 setup-readme-demo.sql 同样可以执行成功
        try (Connection conn = DriverManager.getConnection(schemaUrl, username, password)) {
            executeReadmeDemoSql(conn, schema);
            assertDemoSqlSeeded(conn);
        }
    }

    private FluentConfiguration configureFlyway(String schemaUrl) {
        return Flyway.configure()
                .dataSource(schemaUrl, username, password)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion("0");
    }

    private String createIsolatedSchema(String prefix) throws SQLException {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String schema = prefix + "_" + suffix;
        String adminUrl = jdbcPrefix + "/" + jdbcQuerySuffix;
        try (Connection conn = DriverManager.getConnection(adminUrl, username, password);
                Statement stmt = conn.createStatement()) {
            stmt.execute(
                    "CREATE SCHEMA `" + schema + "` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        }
        createdSchemas.add(schema);
        return schema;
    }

    private String schemaJdbcUrl(String schema) {
        return jdbcPrefix + "/" + schema + jdbcQuerySuffix;
    }

    private void assertFlywayHistoryV62ToV64Success(Connection conn, String label) throws SQLException {
        int failedCount =
                queryInt(conn, "SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0");
        assertEquals(0, failedCount, "flyway_schema_history 不应有失败记录");

        Map<String, String> versions = new LinkedHashMap<>();
        String latestVersion = null;
        try (PreparedStatement ps =
                        conn.prepareStatement(
                                "SELECT version, description, script, success FROM flyway_schema_history "
                                        + "WHERE version IS NOT NULL ORDER BY installed_rank ASC");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String version = rs.getString("version");
                String description = rs.getString("description");
                String script = rs.getString("script");
                int success = rs.getInt("success");
                latestVersion = version;
                if ("62".equals(version) || "63".equals(version) || "64".equals(version)) {
                    assertEquals(1, success, "Flyway V" + version + " 必须成功");
                    String summary =
                            String.format(
                                    "V%s | %s | %s | success=%d", version, description, script, success);
                    versions.put(version, summary);
                    log.info("[{}] flyway_schema_history: {}", label, summary);
                }
            }
        }
        assertEquals(
                new LinkedHashSet<>(Arrays.asList("62", "63", "64")),
                versions.keySet(),
                "flyway_schema_history 必须包含 V62、V63、V64 成功记录");
        assertEquals("64", latestVersion, "当前最新 Flyway 版本应为 64");
    }

    private void assertPostV64Schema(Connection conn, String schema) throws SQLException {
        Map<String, ColumnMeta> taskCols = queryColumnMeta(conn, schema, "data_task");
        for (String dropped : DROPPED_DATAX_COLUMNS) {
            assertFalse(
                    taskCols.containsKey(dropped),
                    "V64 迁移后 data_task 不应再包含旧 DataX 列: " + dropped);
        }
        ColumnMeta syncConfigCol = taskCols.get("sync_config_json");
        assertNotNull(syncConfigCol, "V63/V64 后 data_task 应包含 sync_config_json");
        assertEquals("text", syncConfigCol.dataType);
        assertEquals("YES", syncConfigCol.isNullable);

        ColumnMeta taskSqlCol = taskCols.get("task_sql");
        assertNotNull(taskSqlCol, "data_task 应保留 task_sql");
        assertEquals("text", taskSqlCol.dataType);
        assertEquals("YES", taskSqlCol.isNullable);

        Map<String, ColumnMeta> dolphinCols = queryColumnMeta(conn, schema, "dolphin_config");
        ColumnMeta envCodeCol = dolphinCols.get("seatunnel_environment_code");
        assertNotNull(envCodeCol, "V62/V64 后 dolphin_config 应包含 seatunnel_environment_code");
        assertEquals("bigint", envCodeCol.dataType);
        assertEquals("YES", envCodeCol.isNullable);
    }

    private void executeReadmeDemoSql(Connection conn, String schema) throws IOException {
        Path scriptPath = resolveRepoFile("scripts/setup-readme-demo.sql");
        String rawSql = Files.readString(scriptPath, StandardCharsets.UTF_8);
        String rewritten =
                rawSql.replaceFirst("(?im)^\\s*USE\\s+opendataworks\\s*;", "USE `" + schema + "`;");
        assertFalse(
                rewritten.equals(rawSql),
                "scripts/setup-readme-demo.sql 应包含 USE opendataworks; 以便重定向到隔离 schema");
        ScriptUtils.executeSqlScript(
                conn,
                new EncodedResource(
                        new ByteArrayResource(rewritten.getBytes(StandardCharsets.UTF_8)),
                        StandardCharsets.UTF_8));
    }

    private void assertDemoSqlSeeded(Connection conn) throws SQLException {
        assertEquals(
                3,
                queryInt(
                        conn,
                        "SELECT COUNT(*) FROM data_task WHERE task_code LIKE 'readme_demo_%' AND sync_config_json IS NULL"),
                "setup-readme-demo.sql 应成功写入 3 条演示任务且 sync_config_json 为 NULL");
        assertEquals(
                7,
                queryInt(conn, "SELECT COUNT(*) FROM table_task_relation"),
                "setup-readme-demo.sql 应成功写入 7 条 table_task_relation 血缘");
        assertEquals(
                7,
                queryInt(conn, "SELECT COUNT(*) FROM data_lineage"),
                "setup-readme-demo.sql 应成功写入 7 条 data_lineage 血缘");
        assertEquals(
                2,
                queryInt(conn, "SELECT COUNT(*) FROM data_workflow"),
                "setup-readme-demo.sql 应成功写入 2 条演示工作流");
    }

    private static void insertField(
            DataFieldMapper mapper, Long tableId, String fieldName, String fieldType, int order) {
        DataField field = new DataField();
        field.setTableId(tableId);
        field.setFieldName(fieldName);
        field.setFieldType(fieldType);
        field.setIsNullable(0);
        field.setIsPartition(0);
        field.setIsPrimary("id".equals(fieldName) ? 1 : 0);
        field.setFieldOrder(order);
        mapper.insert(field);
    }

    private static Path resolveRepoFile(String relativePath) {
        Path current = Path.of("").toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve(relativePath);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("未在当前目录或祖先目录中找到文件: " + relativePath);
    }

    private static String readEnv(String key) {
        String env = System.getenv(key);
        if (env != null) {
            return env;
        }
        return System.getProperty(key);
    }

    private static Set<String> queryColumnNames(Connection conn, String schema, String tableName)
            throws SQLException {
        return queryColumnMeta(conn, schema, tableName).keySet();
    }

    private static Map<String, ColumnMeta> queryColumnMeta(
            Connection conn, String schema, String tableName) throws SQLException {
        Map<String, ColumnMeta> result = new LinkedHashMap<>();
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "SELECT column_name, data_type, is_nullable "
                                + "FROM information_schema.columns "
                                + "WHERE table_schema = ? AND table_name = ?")) {
            ps.setString(1, schema);
            ps.setString(2, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("column_name").toLowerCase(Locale.ROOT);
                    String type = rs.getString("data_type").toLowerCase(Locale.ROOT);
                    String nullable = rs.getString("is_nullable").toUpperCase(Locale.ROOT);
                    result.put(name, new ColumnMeta(type, nullable));
                }
            }
        }
        return result;
    }

    private static long insertAndReturnId(Connection conn, String sql) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                assertTrue(keys.next(), "INSERT 应返回自增主键: " + sql);
                return keys.getLong(1);
            }
        }
    }

    private static int queryInt(Connection conn, String sql) throws SQLException {
        try (Statement stmt = conn.createStatement();
                ResultSet rs = stmt.executeQuery(sql)) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    private record ColumnMeta(String dataType, String isNullable) {}
}
