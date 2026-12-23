package com.onedata.portal.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.service.datasource.adapters.Descriptors;
import com.onedata.portal.service.datasource.adapters.postgresql.PostgresqlAdapter;
import com.onedata.portal.service.datasource.core.DatasourceConnectionFactory;
import com.onedata.portal.service.datasource.model.ConnectionConfig;
import com.onedata.portal.service.datasource.model.DatasourceDescriptor;
import com.onedata.portal.service.datasource.model.JdbcConnectionSpec;
import com.onedata.portal.service.datasource.spi.DatasourceAdapter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** 使用真实配置 mapper，证明新增适配器无须改通用服务或数据库专用表单。 */
@SpringBootTest
@Import(DatasourceConnectionOptionsIntegrationTest.Configuration.class)
@Transactional
class DatasourceConnectionOptionsIntegrationTest implements SpaceTestPrincipal {
    @Autowired private com.onedata.portal.mapper.SpaceDatasourceMapper sources;
    @Autowired private com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry registry;

    private DorisCluster save(DorisCluster input) {
        registry.validate(input.getSourceType(), ConnectionConfig.from(input));
        input.setSourceType(input.getSourceType().toUpperCase(java.util.Locale.ROOT));
        var source = new com.onedata.portal.entity.SpaceDatasource();
        // HTTP 端口配在计算源上，其余选项（如同步用户名）配在空间数据源上
        Map<String, Object> sourceOptions = input.getConnectionOptions() == null ? null
                : new LinkedHashMap<>(input.getConnectionOptions());
        Object httpPort = sourceOptions == null ? null : sourceOptions.remove("feHttpPort");
        source.setConnectionOptions(sourceOptions);
        source.setName(input.getClusterName());
        source.setSpaceId(1L);
        source.setRoIsolated(false);
        input.setConnectionOptions(httpPort == null ? null : new LinkedHashMap<>(Map.of("feHttpPort", httpPort)));
        source.setClusterId(clusters.reuseOrInsertEndpoint(input));
        sources.insert(source);
        com.onedata.auth.context.PrincipalContextHolder.bindSpace(1L);
        return clusters.getById(source.getClusterId());
    }


    private static final Connection CONNECTION = mock(Connection.class);
    private static final ExtraDriver DRIVER = new ExtraDriver(CONNECTION);

    @Autowired
    private DorisClusterService clusters;
    @Autowired
    private DatasourceConnectionFactory connections;
    @Autowired
    private ObjectMapper json;

    @BeforeAll
    static void registerDriver() throws SQLException {
        DriverManager.registerDriver(DRIVER);
    }

    @AfterAll
    static void removeDriver() throws SQLException {
        DriverManager.deregisterDriver(DRIVER);
    }

    @Test
    void declaredOptionsSurviveStorageAndReachConnectionWithoutLeakingSecrets() throws Exception {
        DorisCluster input = new DorisCluster();
        input.setClusterName("test-extra-connection");
        input.setSourceType("test_db");
        input.setFeHost("test-options.local");
        input.setFePort(15400);
        input.setUsername("reader");
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("serviceName", "sales");
        options.put("accessToken", "extra-secret");
        input.setConnectionOptions(options);
        DorisCluster saved = save(input);
        DorisCluster restored = clusters.getById(saved.getId());
        assertEquals(options, restored.getConnectionOptions());
        assertEquals("TEST_DB", restored.getTypeDefinition().getDescriptor().getType());
        assertFalse(json.writeValueAsString(restored).contains("extra-secret"));

        try (Connection ignored = connections.open("test_db", new ConnectionConfig(
                restored.getFeHost(), restored.getFePort(), "reader", null, restored.getConnectionOptions()),
                "sales", "reader", "", true)) {
            verify(CONNECTION).setReadOnly(true);
            verify(CONNECTION).setSchema("sales");
        }
        Map<String, Object> invalid = new LinkedHashMap<>(options);
        invalid.put("serviceName", "sales?readOnlyMode=never");
        input.setConnectionOptions(invalid);
        assertThrows(IllegalArgumentException.class, () -> save(input));
        invalid.put("serviceName", 123);
        assertThrows(IllegalArgumentException.class, () -> save(input));
        invalid.remove("serviceName");
        assertThrows(IllegalArgumentException.class, () -> save(input));
        invalid.put("readOnlyMode", "never");
        assertThrows(IllegalArgumentException.class, () -> save(input));
    }

    @Test
    void dorisBatchSyncOptionsSurviveStorageWithoutLeakingPassword() throws Exception {
        DorisCluster input = new DorisCluster();
        input.setClusterName("test-doris-batch-sync-options");
        input.setSourceType("DORIS");
        input.setFeHost("127.0.0.1");
        input.setFePort(29030);
        input.setUsername("doris_reader");
        input.setPassword("doris-secret");
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("feHttpPort", 18030);
        options.put("syncUsername", "odw_sync");
        input.setConnectionOptions(options);

        DorisCluster saved = save(input);
        DorisCluster restored = clusters.getById(saved.getId());
        assertEquals(18030, restored.getConnectionOptions().get("feHttpPort"));
        assertEquals("odw_sync", restored.getConnectionOptions().get("syncUsername"));
        String body = json.writeValueAsString(restored);
        assertFalse(body.contains("doris-secret"));
        com.fasterxml.jackson.databind.JsonNode root = json.readTree(body);
        assertEquals(18030, root.path("connectionOptions").path("feHttpPort").asInt());
        assertEquals("odw_sync", root.path("connectionOptions").path("syncUsername").asText());
    }

    @TestConfiguration
    static class Configuration {

        @Bean
        DatasourceAdapter extraAdapter() {
            return new PostgresqlAdapter() {
                private final DatasourceDescriptor descriptor = Descriptors.builder("TEST_DB", "Test DB")
                        .agentEngine("test_db").defaultPort(15400).namespaceLabel("服务")
                        .identifierQuote("\"").editorDialect("standard")
                        .driverClass(ExtraDriver.class.getName())
                        .connectionField(new DatasourceDescriptor.ConnectionField(
                                "serviceName", "服务名", "text", true, "", ""))
                        .connectionField(new DatasourceDescriptor.ConnectionField(
                                "accessToken", "令牌", "password", false, "", ""))
                        .build();

                @Override
                public DatasourceDescriptor descriptor() {
                    return descriptor;
                }

                @Override
                public void validate(ConnectionConfig config) {
                    assertEquals("sales", config.getOptions().get("serviceName"));
                }

                @Override
                public JdbcConnectionSpec connectionSpec(ConnectionConfig config, String namespace) {
                    assertEquals("extra-secret", config.getOptions().get("accessToken"));
                    return new JdbcConnectionSpec("jdbc:extras-test:" + config.getOptions().get("serviceName"),
                            ExtraDriver.class.getName());
                }
            };
        }
    }

    public static class ExtraDriver extends DatasourceAdapterContractTest.TestDriver {

        ExtraDriver(Connection connection) {
            super(connection);
        }

        @Override
        public boolean acceptsURL(String url) {
            return url.startsWith("jdbc:extras-test:");
        }
    }
}
