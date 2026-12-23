package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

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
        service = new DorisClusterService(mapper, tableMapper, registry, mock(DatasourceSubjectAccessService.class));
    }

    @Test
    void namesAndDefaultsComeOnlyFromCurrentSpaceWithoutExposingGlobalCredentials() {
        var access = mock(DatasourceSubjectAccessService.class);
        var scoped = new DorisClusterService(mapper, tableMapper, registry, access);
        var source = new com.onedata.portal.entity.SpaceDatasource();
        source.setClusterId(11L);
        source.setName("orders");
        source.setIsDefault(1);
        var endpoint = datasource();
        endpoint.setId(11L);
        endpoint.setSourceType("DORIS");
        endpoint.setClusterName("global");
        endpoint.setUsername("old");
        when(mapper.selectById(11L)).thenReturn(endpoint);
        when(access.active()).thenReturn(Map.of(11L, source));
        assertThrows(IllegalArgumentException.class, () -> scoped.resolveUniqueByName("global"));
        var option = scoped.resolveUniqueByName("orders");
        assertEquals(11L, option.getId());
        assertEquals(1, option.getIsDefault());
        assertNull(option.getUsername());
        assertEquals("global", endpoint.getClusterName());
    }

    @Test
    void spaceDorisSourceInheritsComputeHttpPortButNotItsSyncUser() {
        var access = mock(DatasourceSubjectAccessService.class);
        var scoped = new DorisClusterService(mapper, tableMapper, registry, access);
        var source = new com.onedata.portal.entity.SpaceDatasource();
        source.setClusterId(11L);
        source.setName("orders");
        source.setConnectionOptions(new java.util.HashMap<>(Map.of("syncUsername", "space_sync")));
        var compute = new DorisCluster();
        compute.setId(11L);
        compute.setSourceType("DORIS");
        compute.setFeHost("10.0.0.11");
        compute.setFePort(9030);
        compute.setConnectionOptions(Map.of("feHttpPort", 8031, "syncUsername", "compute_sync"));
        when(mapper.selectById(11L)).thenReturn(compute);
        when(access.active()).thenReturn(Map.of(11L, source));

        var described = scoped.resolveUniqueByName("orders");
        assertEquals(8031, described.getConnectionOptions().get("feHttpPort"));
        assertEquals("space_sync", described.getConnectionOptions().get("syncUsername"));
        assertEquals(Map.of("syncUsername", "space_sync"), source.getConnectionOptions());

        // 旧数据里空间自带的 HTTP 端口不生效：计算源清空后回到默认值
        source.setConnectionOptions(new java.util.HashMap<>(Map.of("syncUsername", "space_sync", "feHttpPort", 8032)));
        compute.setConnectionOptions(Map.of());
        assertNull(scoped.resolveUniqueByName("orders").getConnectionOptions().get("feHttpPort"));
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
        verifyNoInteractions(tableMapper, fieldMapper);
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
        assertEquals("此数据源不支持SeaTunnel 同步", descriptor.getCapabilities().get("batchSync").getReason());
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
            assertDoesNotThrow(() -> validate(omitted));

            DorisCluster emptyMap = clusterFor(type);
            emptyMap.setConnectionOptions(Collections.emptyMap());
            assertDoesNotThrow(() -> validate(emptyMap));

            DorisCluster blankUser = clusterFor(type);
            blankUser.setConnectionOptions(Collections.singletonMap("syncUsername", ""));
            assertDoesNotThrow(() -> validate(blankUser));

            DorisCluster namedUser = clusterFor(type);
            namedUser.setConnectionOptions(Collections.singletonMap("syncUsername", "odw_sync_01"));
            assertDoesNotThrow(() -> validate(namedUser));
        }

        reset(mapper);
        for (Object invalidUser : Arrays.asList("bad?inject=1", 123)) {
            DorisCluster cluster = clusterFor("MYSQL");
            cluster.setConnectionOptions(Collections.singletonMap("syncUsername", invalidUser));
            assertThrows(IllegalArgumentException.class, () -> validate(cluster));
        }
        for (String nonDoris : Arrays.asList("MYSQL", "POSTGRESQL")) {
            DorisCluster cluster = clusterFor(nonDoris);
            cluster.setConnectionOptions(Collections.singletonMap("feHttpPort", 8030));
            assertThrows(IllegalArgumentException.class, () -> validate(cluster));
        }
        verifyNoInteractions(mapper);
    }

    @Test
    void dorisFeHttpPortValidatesBoundsAndIntegerType() {
        DorisCluster omitted = clusterFor("DORIS");
        assertDoesNotThrow(() -> validate(omitted));

        DorisCluster explicitNull = clusterFor("DORIS");
        Map<String, Object> nullPort = new LinkedHashMap<>();
        nullPort.put("feHttpPort", null);
        explicitNull.setConnectionOptions(nullPort);
        assertDoesNotThrow(() -> validate(explicitNull));

        for (Object validPort :
                Arrays.asList(1, 8030, 65535, 8030L, BigInteger.valueOf(8030))) {
            DorisCluster cluster = clusterFor("DORIS");
            cluster.setConnectionOptions(Collections.singletonMap("feHttpPort", validPort));
            assertDoesNotThrow(() -> validate(cluster), "Expected valid port: " + validPort);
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
                    () -> validate(cluster),
                    "Expected invalid port to fail: " + invalidPort);
        }
        verifyNoInteractions(mapper);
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
        when(mapper.selectReferencingTasksByTableRelation(5L, 8L)).thenReturn(tableRefs);
        when(tableMapper.selectAllIdsByClusterId(5L)).thenReturn(java.util.List.of(501L));
        when(mapper.selectActiveBatchSyncTasks(8L)).thenReturn(java.util.List.of(
                new DorisClusterMapper.BatchSyncTaskReference(
                        11L, "sync_orders", "wf_sync", "{\"source\":{\"tableId\":501},\"target\":{\"tableId\":999}}"),
                new DorisClusterMapper.BatchSyncTaskReference(
                        12L, "sync_by_name", null, "{\"source\":{\"datasource\":\"prod-doris\"}}"),
                new DorisClusterMapper.BatchSyncTaskReference(
                        13L, "unrelated", null, "{\"source\":{\"tableId\":888}}")));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.ensureNoTaskReferences(8L, 5L, "prod-doris"));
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

    private void validate(DorisCluster cluster) {
        registry.validate(cluster.getSourceType(), com.onedata.portal.service.datasource.model.ConnectionConfig.from(cluster));
    }
}
