package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.config.DatasourceJdbcProperties;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.service.datasource.adapters.Descriptors;
import com.onedata.portal.service.datasource.adapters.postgresql.PostgresqlAdapter;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.datasource.driver.JdbcDriverRegistry;
import com.onedata.portal.service.datasource.model.DatasourceDescriptor;
import com.onedata.portal.service.datasource.spi.DatasourceAdapter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

class DorisClusterServiceTest {
    private DorisClusterMapper mapper;
    private DataTableMapper tableMapper;
    private DataFieldMapper fieldMapper;
    private DatasourceAdapterRegistry registry;
    private DorisClusterService service;

    @BeforeEach
    void setUp() {
        mapper = mock(DorisClusterMapper.class);
        tableMapper = mock(DataTableMapper.class);
        fieldMapper = mock(DataFieldMapper.class);
        registry = DatasourceAdapterFixtures.registry(new DatasourceJdbcProperties());
        service = new DorisClusterService(mapper, tableMapper, fieldMapper, registry, event -> {});
    }

    private DorisCluster datasource() {
        DorisCluster cluster = new DorisCluster();
        cluster.setClusterName("pgsql");
        cluster.setSourceType(" postgresql ");
        cluster.setDatabaseName(" business ");
        cluster.setFeHost("127.0.0.1");
        cluster.setFePort(5432);
        cluster.setUsername("reader");
        return cluster;
    }

    @Test void spaceSourcesReuseThePhysicalKeyWithoutEditingItsCredentialsOrMetadata() {
        var existing = datasource();
        existing.setId(4L);
        existing.setSourceType("POSTGRESQL");
        existing.setDatabaseName("business");
        existing.setPassword("original");
        when(mapper.findActiveEndpointConflict("POSTGRESQL", "127.0.0.1", 5432, "business", null)).thenReturn(existing);
        when(mapper.selectById(4L)).thenReturn(existing);
        var requested = datasource();
        requested.setSourceType("POSTGRESQL");
        requested.setDatabaseName("business");
        assertEquals(4L, service.reuseOrInsertEndpoint(requested));
        verify(mapper, never()).updateById(any(DorisCluster.class));
        assertEquals("original", existing.getPassword());
        requested.setDatabaseName("other");
        assertFalse(service.sameEndpoint(existing, requested));
        service.reuseOrInsertEndpoint(requested);
        verify(mapper).insert(requested);
        assertEquals("", requested.getUsername());
        assertEquals("", requested.getPassword());
        assertEquals(0, requested.getAutoSync());
        when(mapper.countSpaceBindings(4L)).thenReturn(1);
        assertThrows(BusinessException.class, () -> service.delete(4L));
        verifyNoInteractions(tableMapper, fieldMapper);
    }

    @Test
    void createNormalizesPostgresqlAndDatabase() {
        var events = mock(org.springframework.context.ApplicationEventPublisher.class);
        var source = datasource();
        source.setId(12L);
        DorisCluster cluster =
                new DorisClusterService(mapper, tableMapper, fieldMapper, registry, events)
                        .create(source);
        assertEquals(1, cluster.getAutoSync());
        assertEquals("0 0 2 * * ?", cluster.getSyncCron());
        verify(events).publishEvent(new MetadataRefresh(12L, null, null, false));
        assertEquals("POSTGRESQL", cluster.getSourceType());
        assertEquals("business", cluster.getDatabaseName());
        verify(mapper).insert(cluster);
    }

    @Test
    void missingPostgresqlDatabaseCannotBeSaved() {
        DorisCluster cluster = datasource();
        cluster.setDatabaseName("  ");
        assertThrows(IllegalArgumentException.class, () -> service.create(cluster));
        verifyNoInteractions(mapper);
    }

    @Test
    void updatePreservesDatabaseAndPasswordWhenOmitted() {
        DorisCluster existing = datasource();
        existing.setDatabaseName("business");
        existing.setPassword("secret");
        when(mapper.selectById(3L)).thenReturn(existing);
        DorisCluster update = datasource();
        update.setDatabaseName(null);
        update.setPassword("");
        service.update(3L, update);
        assertEquals("business", update.getDatabaseName());
        assertEquals("secret", update.getPassword());
        verify(mapper).updateById(update);
    }

    @Test
    void mysqlAndDorisDoNotRequireConnectionDatabase() {
        for (String type : new String[] {"MYSQL", "DORIS"}) {
            DorisCluster cluster = datasource();
            cluster.setSourceType(type);
            cluster.setDatabaseName(null);
            assertDoesNotThrow(() -> service.create(cluster));
        }
    }

    @Test
    void unsupportedTypeCannotBeSaved() {
        DorisCluster cluster = datasource();
        cluster.setSourceType("UNKNOWN");
        assertThrows(RuntimeException.class, () -> service.create(cluster));
        verifyNoInteractions(mapper);
    }

    @Test
    void connectionUpdateCannotOverwriteCollectionConfig() {
        DorisCluster existing = datasource();
        existing.setAutoSync(1);
        existing.setSyncCron("0 0 2 * * ?");
        when(mapper.selectById(3L)).thenReturn(existing);
        DorisCluster update = datasource();
        update.setAutoSync(0);
        update.setSyncCron("0 * * * * ?");
        service.update(3L, update);
        assertNull(update.getAutoSync());
        assertNull(update.getSyncCron());
        assertNull(update.getLastSyncTime());
    }

    @Test
    void collectionConfigRejectsInvalidCronBeforeWriting() {
        when(mapper.selectById(3L)).thenReturn(datasource());
        com.onedata.portal.dto.MetadataSyncConfigRequest request =
                new com.onedata.portal.dto.MetadataSyncConfigRequest();
        request.setAutoSync(1);
        request.setSyncCron("invalid");
        assertThrows(
                IllegalArgumentException.class,
                () -> service.updateMetadataSyncConfig(3L, request));
        verify(mapper, never()).update(any(), any());
    }

    @Test
    void collectionConfigWritesOnlyScheduleColumns() {
        org.apache.ibatis.session.Configuration configuration =
                new org.apache.ibatis.session.Configuration();
        configuration.setMapUnderscoreToCamelCase(true);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(configuration, "test"),
                DorisCluster.class);
        DorisCluster existing = datasource();
        existing.setId(3L);
        existing.setAutoSync(0);
        when(mapper.selectById(3L)).thenReturn(existing);
        com.onedata.portal.dto.MetadataSyncConfigRequest request =
                new com.onedata.portal.dto.MetadataSyncConfigRequest();
        request.setAutoSync(1);
        request.setSyncCron("0 0 2 * * ?");
        service.updateMetadataSyncConfig(3L, request);
        org.mockito.ArgumentCaptor<
                        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<
                                DorisCluster>>
                captor =
                        org.mockito.ArgumentCaptor.forClass(
                                com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper
                                        .class);
        verify(mapper).update(isNull(), captor.capture());
        String sql = captor.getValue().getSqlSet();
        assertTrue(sql.contains("auto_sync"));
        assertTrue(sql.contains("sync_cron"));
        assertTrue(sql.contains("last_sync_time"));
        assertFalse(sql.contains("username"));
        assertFalse(sql.contains("fe_host"));
    }

    private DorisCluster clusterFor(String type) {
        DorisCluster cluster = new DorisCluster();
        cluster.setClusterName(type.toLowerCase() + "-ds");
        cluster.setSourceType(type);
        cluster.setFeHost("127.0.0.1");
        if ("DORIS".equals(type)) {
            cluster.setFePort(9030);
        } else if ("MYSQL".equals(type)) {
            cluster.setFePort(3306);
        } else {
            cluster.setFePort(5432);
            cluster.setDatabaseName("business");
        }
        cluster.setUsername("reader");
        return cluster;
    }

    private DatasourceDescriptor.ConnectionField findField(
            DatasourceDescriptor descriptor, String key) {
        return descriptor.getConnectionFields().stream()
                .filter(field -> key.equals(field.getKey()))
                .findFirst()
                .orElse(null);
    }

    @Test
    void builtinDescriptorsDeclareBatchSyncAndExtensionFields() {
        for (String type : Arrays.asList("DORIS", "MYSQL", "POSTGRESQL")) {
            DatasourceDescriptor descriptor = registry.require(type).descriptor();
            assertTrue(descriptor.supports("batchSync"), type + " should support batchSync");
            DatasourceDescriptor.ConnectionField syncUser = findField(descriptor, "syncUsername");
            assertNotNull(syncUser, type + " should declare syncUsername");
            assertEquals("text", syncUser.getControl());
            assertFalse(syncUser.isRequired());
            assertEquals("", syncUser.getDefaultValue());

            DatasourceDescriptor.ConnectionField feHttpPort = findField(descriptor, "feHttpPort");
            if ("DORIS".equals(type)) {
                assertNotNull(feHttpPort);
                assertEquals("number", feHttpPort.getControl());
                assertFalse(feHttpPort.isRequired());
                assertEquals(8030, feHttpPort.getDefaultValue());
                DatasourceDescriptor.ConnectionField fePort = findField(descriptor, "fePort");
                assertNotNull(fePort);
                assertEquals(9030, fePort.getDefaultValue());
                assertTrue(fePort.isRequired());
            } else {
                assertNull(feHttpPort, type + " should not declare feHttpPort");
            }
        }
    }

    @Test
    void customAdapterDefaultsBatchSyncToUnsupportedWithoutSyncFields() {
        DatasourceAdapter customAdapter =
                new PostgresqlAdapter() {
                    private final DatasourceDescriptor descriptor =
                            Descriptors.builder("CUSTOM_DB", "Custom DB")
                                    .agentEngine("custom_db")
                                    .defaultPort(15400)
                                    .namespaceLabel("数据库")
                                    .identifierQuote("\"")
                                    .editorDialect("standard")
                                    .driverClass("org.postgresql.Driver")
                                    .connectionDatabaseRequired(false)
                                    .build();

                    @Override
                    public DatasourceDescriptor descriptor() {
                        return descriptor;
                    }
                };
        DatasourceAdapterRegistry customRegistry =
                new DatasourceAdapterRegistry(
                        Collections.singletonList(customAdapter), new JdbcDriverRegistry());

        DatasourceDescriptor descriptor = customRegistry.require("CUSTOM_DB").descriptor();
        assertFalse(descriptor.supports("batchSync"));
        assertEquals("此数据源不支持批同步", descriptor.getCapabilities().get("batchSync").getReason());
        assertThrows(
                UnsupportedOperationException.class,
                () -> customRegistry.requireCapability("CUSTOM_DB", "batchSync"));
        assertNull(findField(descriptor, "syncUsername"));
        assertNull(findField(descriptor, "feHttpPort"));
    }

    @Test
    void optionalSyncUsernameAllowedAcrossBuiltinsAndInvalidValuesRejected() {
        for (String type : Arrays.asList("DORIS", "MYSQL", "POSTGRESQL")) {
            DorisCluster omitted = clusterFor(type);
            assertDoesNotThrow(() -> service.create(omitted));

            DorisCluster emptyMap = clusterFor(type);
            emptyMap.setConnectionOptions(Collections.emptyMap());
            assertDoesNotThrow(() -> service.create(emptyMap));

            DorisCluster blankUser = clusterFor(type);
            blankUser.setConnectionOptions(Collections.singletonMap("syncUsername", ""));
            assertDoesNotThrow(() -> service.create(blankUser));

            DorisCluster namedUser = clusterFor(type);
            namedUser.setConnectionOptions(Collections.singletonMap("syncUsername", "odw_sync_01"));
            assertDoesNotThrow(() -> service.create(namedUser));
        }

        reset(mapper);
        for (Object invalidUser : Arrays.asList("bad?inject=1", 123)) {
            DorisCluster cluster = clusterFor("MYSQL");
            cluster.setConnectionOptions(Collections.singletonMap("syncUsername", invalidUser));
            assertThrows(IllegalArgumentException.class, () -> service.create(cluster));
        }
        for (String nonDoris : Arrays.asList("MYSQL", "POSTGRESQL")) {
            DorisCluster cluster = clusterFor(nonDoris);
            cluster.setConnectionOptions(Collections.singletonMap("feHttpPort", 8030));
            assertThrows(IllegalArgumentException.class, () -> service.create(cluster));
        }
        verifyNoInteractions(mapper);
    }

    @Test
    void dorisFeHttpPortValidatesBoundsAndIntegerType() {
        DorisCluster omitted = clusterFor("DORIS");
        assertDoesNotThrow(() -> service.create(omitted));

        DorisCluster explicitNull = clusterFor("DORIS");
        Map<String, Object> nullPort = new LinkedHashMap<>();
        nullPort.put("feHttpPort", null);
        explicitNull.setConnectionOptions(nullPort);
        assertDoesNotThrow(() -> service.create(explicitNull));

        for (Object validPort :
                Arrays.asList(1, 8030, 65535, 8030L, BigInteger.valueOf(8030))) {
            DorisCluster cluster = clusterFor("DORIS");
            cluster.setConnectionOptions(Collections.singletonMap("feHttpPort", validPort));
            assertDoesNotThrow(() -> service.create(cluster), "Expected valid port: " + validPort);
        }

        reset(mapper);
        for (Object invalidPort :
                Arrays.asList(
                        0,
                        -1,
                        65536,
                        70000L,
                        (1L << 32) | 8030L,
                        BigInteger.valueOf(65536),
                        8030.5d,
                        8030.0d,
                        8030.5f,
                        new BigDecimal("8030.5"),
                        "8030",
                        "abc",
                        true)) {
            DorisCluster cluster = clusterFor("DORIS");
            cluster.setConnectionOptions(Collections.singletonMap("feHttpPort", invalidPort));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> service.create(cluster),
                    "Expected invalid port to fail: " + invalidPort);
        }
        verifyNoInteractions(mapper);
    }

    @Test
    void batchSyncConnectionOptionsRoundTripOnCreateReadAndUpdate() throws Exception {
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();

        DorisCluster doris = clusterFor("DORIS");
        doris.setId(10L);
        doris.setPassword("doris-secret");
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("feHttpPort", 18030);
        options.put("syncUsername", "doris_sync");
        doris.setConnectionOptions(options);

        DorisCluster created = service.create(doris);
        assertTrue(created.getTypeDefinition().getDescriptor().supports("batchSync"));
        assertEquals(18030, created.visibleConnectionOptions().get("feHttpPort"));
        assertEquals("doris_sync", created.visibleConnectionOptions().get("syncUsername"));

        String serialized = json.writeValueAsString(created);
        assertFalse(serialized.contains("doris-secret"));
        JsonNode root = json.readTree(serialized);
        assertEquals(18030, root.path("connectionOptions").path("feHttpPort").asInt());
        assertEquals("doris_sync", root.path("connectionOptions").path("syncUsername").asText());

        DorisCluster deserialized = json.readValue(serialized, DorisCluster.class);
        assertEquals(18030, deserialized.getConnectionOptions().get("feHttpPort"));
        assertEquals("doris_sync", deserialized.getConnectionOptions().get("syncUsername"));

        when(mapper.selectById(10L)).thenReturn(created);
        DorisCluster readBack = service.getById(10L);
        assertEquals(18030, readBack.visibleConnectionOptions().get("feHttpPort"));
        assertEquals("doris_sync", readBack.visibleConnectionOptions().get("syncUsername"));

        DorisCluster omittedOptionsUpdate = clusterFor("DORIS");
        omittedOptionsUpdate.setConnectionOptions(null);
        service.update(10L, omittedOptionsUpdate);
        assertEquals(18030, omittedOptionsUpdate.getConnectionOptions().get("feHttpPort"));
        assertEquals("doris_sync", omittedOptionsUpdate.getConnectionOptions().get("syncUsername"));

        DorisCluster explicitOptionsUpdate = clusterFor("DORIS");
        Map<String, Object> updatedOptions = new LinkedHashMap<>();
        updatedOptions.put("feHttpPort", 8031);
        updatedOptions.put("syncUsername", "");
        explicitOptionsUpdate.setConnectionOptions(updatedOptions);
        service.update(10L, explicitOptionsUpdate);
        assertEquals(8031, explicitOptionsUpdate.getConnectionOptions().get("feHttpPort"));
        assertEquals("", explicitOptionsUpdate.getConnectionOptions().get("syncUsername"));

        for (String type : Arrays.asList("MYSQL", "POSTGRESQL")) {
            DorisCluster jdbc = clusterFor(type);
            jdbc.setPassword("jdbc-secret");
            jdbc.setConnectionOptions(Collections.singletonMap("syncUsername", "jdbc_sync"));
            DorisCluster savedJdbc = service.create(jdbc);
            String jdbcJson = json.writeValueAsString(savedJdbc);
            assertFalse(jdbcJson.contains("jdbc-secret"));
            DorisCluster parsedJdbc = json.readValue(jdbcJson, DorisCluster.class);
            assertEquals("jdbc_sync", parsedJdbc.getConnectionOptions().get("syncUsername"));
        }
    }

    @Test
    void createRejectsDuplicateActiveEndpointNamingConflictingDatasource() {
        DorisCluster existing = clusterFor("DORIS");
        existing.setId(1L);
        existing.setClusterName("生产 Doris");
        when(mapper.findActiveEndpointConflict("DORIS", "127.0.0.1", 9030, "", null))
                .thenReturn(existing);

        DorisCluster duplicate = clusterFor("DORIS");
        duplicate.setClusterName("重复 Doris");
        duplicate.setIsDefault(1);

        BusinessException ex =
                assertThrows(BusinessException.class, () -> service.create(duplicate));
        assertEquals("已存在相同地址的数据源：生产 Doris", ex.getMessage());
        verify(mapper, never()).insert(any());
        verify(mapper, never()).update(any(), any());
    }

    @Test
    void createAllowsTwoPostgresqlDatabasesOnSameHostPortAndRejectsSameDatabase() {
        DorisCluster ordersDb = clusterFor("POSTGRESQL");
        ordersDb.setId(10L);
        ordersDb.setClusterName("PG 订单库");
        ordersDb.setDatabaseName("orders");

        when(mapper.findActiveEndpointConflict("POSTGRESQL", "127.0.0.1", 5432, "orders", null))
                .thenReturn(null)
                .thenReturn(ordersDb);
        when(mapper.findActiveEndpointConflict("POSTGRESQL", "127.0.0.1", 5432, "analytics", null))
                .thenReturn(null);

        // 第一个库创建成功
        service.create(ordersDb);
        verify(mapper).insert(ordersDb);

        // 同主机同端口第二个不同数据库创建成功
        DorisCluster analyticsDb = clusterFor("POSTGRESQL");
        analyticsDb.setClusterName("PG 报表库");
        analyticsDb.setDatabaseName("analytics");
        service.create(analyticsDb);
        verify(mapper).insert(analyticsDb);

        // 同主机同端口同数据库被拒绝并指明已有数据源名
        DorisCluster duplicateOrders = clusterFor("POSTGRESQL");
        duplicateOrders.setClusterName("重复订单库");
        duplicateOrders.setDatabaseName(" orders ");
        BusinessException ex =
                assertThrows(BusinessException.class, () -> service.create(duplicateOrders));
        assertEquals("已存在相同地址的数据源：PG 订单库", ex.getMessage());
        verify(mapper, never()).insert(duplicateOrders);
    }

    @Test
    void createAfterDeleteInsertsNewRecordWithoutRevivingOldRecord() {
        DorisCluster original = clusterFor("POSTGRESQL");
        original.setId(21L);
        original.setClusterName("旧 PG");
        original.setDatabaseName("app");

        when(mapper.findActiveEndpointConflict("POSTGRESQL", "127.0.0.1", 5432, "app", null))
                .thenReturn(null);

        service.delete(21L);
        verify(mapper).deleteById(21L);

        DorisCluster recreated = clusterFor("POSTGRESQL");
        recreated.setClusterName("新 PG");
        recreated.setDatabaseName("app");
        doAnswer(
                        invocation -> {
                            DorisCluster arg = invocation.getArgument(0);
                            arg.setId(22L);
                            return 1;
                        })
                .when(mapper)
                .insert(recreated);

        DorisCluster created = service.create(recreated);
        assertEquals(22L, created.getId());
        verify(mapper).insert(recreated);
        verify(mapper, never()).updateById(any());
    }

    @Test
    void updateAllowsSelfEndpointAndRejectsCollisionWithAnotherActiveDatasource() {
        DorisCluster current = clusterFor("POSTGRESQL");
        current.setId(3L);
        current.setClusterName("PG 报表库");
        current.setDatabaseName("analytics");
        when(mapper.selectById(3L)).thenReturn(current);

        // 更新自身配置，excludeId=3 不冲突
        DorisCluster selfUpdate = clusterFor("POSTGRESQL");
        selfUpdate.setClusterName("PG 报表库（已改名）");
        selfUpdate.setDatabaseName("analytics");
        when(mapper.findActiveEndpointConflict("POSTGRESQL", "127.0.0.1", 5432, "analytics", 3L))
                .thenReturn(null);
        service.update(3L, selfUpdate);
        verify(mapper).updateById(selfUpdate);

        // 改为指向另一个活跃数据源的坐标时被拒绝
        DorisCluster other = clusterFor("POSTGRESQL");
        other.setId(4L);
        other.setClusterName("PG 订单库");
        other.setDatabaseName("orders");
        when(mapper.findActiveEndpointConflict("POSTGRESQL", "127.0.0.1", 5432, "orders", 3L))
                .thenReturn(other);

        DorisCluster conflictingUpdate = clusterFor("POSTGRESQL");
        conflictingUpdate.setClusterName("PG 报表库");
        conflictingUpdate.setDatabaseName("orders");
        BusinessException ex =
                assertThrows(
                        BusinessException.class, () -> service.update(3L, conflictingUpdate));
        assertEquals("已存在相同地址的数据源：PG 订单库", ex.getMessage());
        verify(mapper, never()).updateById(conflictingUpdate);
    }

    @Test
    void mysqlAndDorisIgnoreOptionalDatabaseNameInEndpointUniquenessCheck() {
        for (String type : Arrays.asList("MYSQL", "DORIS")) {
            DorisCluster existing = clusterFor(type);
            existing.setId(30L);
            existing.setClusterName("已有 " + type);
            when(mapper.findActiveEndpointConflict(
                            type, existing.getFeHost(), existing.getFePort(), "", null))
                    .thenReturn(existing);

            DorisCluster withOptionalDb = clusterFor(type);
            withOptionalDb.setDatabaseName("some_optional_db");
            BusinessException ex =
                    assertThrows(BusinessException.class, () -> service.create(withOptionalDb));
            assertEquals("已存在相同地址的数据源：已有 " + type, ex.getMessage());
            verify(mapper)
                    .findActiveEndpointConflict(
                            type, existing.getFeHost(), existing.getFePort(), "", null);
        }
    }

    @Test
    void concurrentDuplicateKeyExceptionTranslatesToBusinessException() {
        // 并发写入时预检为空，落库抛 DuplicateKeyException 后回查到已提交数据源名称
        DorisCluster winner = clusterFor("MYSQL");
        winner.setId(40L);
        winner.setClusterName("并发胜出 MySQL");
        when(mapper.findActiveEndpointConflict("MYSQL", "127.0.0.1", 3306, "", null))
                .thenReturn(null)
                .thenReturn(winner);
        doThrow(
                        new DuplicateKeyException(
                                "Duplicate entry for key"
                                        + " 'doris_cluster.uk_doris_cluster_active_endpoint'"))
                .when(mapper)
                .insert(any(DorisCluster.class));

        BusinessException namedEx =
                assertThrows(BusinessException.class, () -> service.create(clusterFor("MYSQL")));
        assertEquals("已存在相同地址的数据源：并发胜出 MySQL", namedEx.getMessage());

        // 若事务快照下回查仍为空，依然返回清晰的 BusinessException 而非系统异常
        reset(mapper);
        when(mapper.findActiveEndpointConflict("MYSQL", "127.0.0.1", 3306, "", null))
                .thenReturn(null);
        doThrow(
                        new DuplicateKeyException(
                                "Duplicate entry for key"
                                        + " 'doris_cluster.uk_doris_cluster_active_endpoint'"))
                .when(mapper)
                .insert(any(DorisCluster.class));

        BusinessException fallbackEx =
                assertThrows(BusinessException.class, () -> service.create(clusterFor("MYSQL")));
        assertEquals("已存在相同地址的数据源", fallbackEx.getMessage());
    }

    @Test
    void deleteRefusesWhenReferencedByTasksOrBatchSyncAndCapsListAtTen() {
        DorisCluster cluster = clusterFor("DORIS");
        cluster.setId(5L);
        cluster.setClusterName("prod-doris");
        when(mapper.selectById(5L)).thenReturn(cluster);
        var tableRefs = new java.util.ArrayList<DorisClusterMapper.TaskReference>();
        for (int i = 1; i <= 10; i++) {
            tableRefs.add(new DorisClusterMapper.TaskReference(
                    (long) i, "task_" + i, i == 1 ? "wf_daily" : null));
        }
        when(mapper.selectReferencingTasksByTableRelation(5L, null)).thenReturn(tableRefs);
        when(tableMapper.selectAllIdsByClusterId(5L)).thenReturn(java.util.List.of(501L));
        when(mapper.selectActiveBatchSyncTasks(null)).thenReturn(java.util.List.of(
                new DorisClusterMapper.BatchSyncTaskReference(
                        11L, "sync_orders", "wf_sync", "{\"source\":{\"tableId\":501},\"target\":{\"tableId\":999}}"),
                new DorisClusterMapper.BatchSyncTaskReference(
                        12L, "sync_by_name", null, "{\"source\":{\"datasource\":\"prod-doris\"}}"),
                new DorisClusterMapper.BatchSyncTaskReference(
                        13L, "unrelated", null, "{\"source\":{\"tableId\":888}}")));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.delete(5L));
        assertTrue(ex.getMessage().contains("prod-doris"));
        assertTrue(ex.getMessage().contains("工作流「wf_daily」/任务「task_1」"));
        assertTrue(ex.getMessage().contains("任务「task_10」"));
        assertTrue(ex.getMessage().contains("等共 12 个"));
        assertFalse(ex.getMessage().contains("sync_orders"));
        assertFalse(ex.getMessage().contains("unrelated"));
        verify(fieldMapper, never()).softDeleteByClusterId(anyLong());
        verify(tableMapper, never()).softDeleteByClusterId(anyLong());
        verify(mapper, never()).deleteById(anyLong());
    }

    @Test
    void deleteSoftDeletesFieldsTablesAndClusterWhenUnreferenced() {
        DorisCluster cluster = clusterFor("MYSQL");
        cluster.setId(8L);
        when(mapper.selectById(8L)).thenReturn(cluster);
        when(mapper.selectReferencingTasksByTableRelation(8L, null)).thenReturn(Collections.emptyList());
        when(mapper.selectActiveBatchSyncTasks(null)).thenReturn(Collections.emptyList());

        service.delete(8L);

        var order = inOrder(fieldMapper, tableMapper, mapper);
        order.verify(fieldMapper).softDeleteByClusterId(8L);
        order.verify(tableMapper).softDeleteByClusterId(8L);
        order.verify(mapper).deleteById(8L);
    }
}
