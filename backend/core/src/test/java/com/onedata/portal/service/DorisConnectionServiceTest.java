package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.config.DatasourceJdbcProperties;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.mapper.DorisClusterMapper;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Properties;
import java.util.logging.Logger;

@ExtendWith(MockitoExtension.class)
class DorisConnectionServiceTest {

    @Mock private DorisClusterMapper dorisClusterMapper;

    @Mock private DatasourceSubjectAccessService userMappingService;

    @Mock private Connection connection;

    @Mock private PreparedStatement preparedStatement;

    @Mock private Statement statement;

    @Mock private ResultSet resultSet;

    private DorisConnectionService dorisConnectionService;
    private Driver testDriver;

    @BeforeEach
    void setUp() throws Exception {
        DatasourceJdbcProperties dorisJdbcProperties = new DatasourceJdbcProperties();
        dorisJdbcProperties.setUrlTemplate("jdbc:odwtest://%s:%d/%s");
        dorisJdbcProperties.setDefaultDatabase("information_schema");
        dorisJdbcProperties.setSessionCharsetEnabled(false);

        dorisConnectionService =
                new DorisConnectionService(
                        dorisClusterMapper,
                        dorisJdbcProperties,
                        userMappingService,
                        DatasourceAdapterFixtures.registry(dorisJdbcProperties));
        org.mockito.Mockito.lenient().when(userMappingService.openSystemConnection(1L, null)).thenReturn(connection);
        org.mockito.Mockito.lenient()
                .when(
                        userMappingService.openPrincipalConnection(
                                org.mockito.ArgumentMatchers.anyLong(),
                                org.mockito.ArgumentMatchers.nullable(String.class),
                                org.mockito.ArgumentMatchers.eq(false)))
                .thenReturn(connection);

        DorisCluster cluster = new DorisCluster();
        cluster.setId(1L);
        cluster.setClusterName("test-cluster");
        cluster.setFeHost("127.0.0.1");
        cluster.setFePort(9030);
        cluster.setUsername("root");
        cluster.setPassword("root");
        org.mockito.Mockito.lenient().when(dorisClusterMapper.selectById(1L)).thenReturn(cluster);

        org.mockito.Mockito.lenient().when(connection.prepareStatement(anyString())).thenReturn(preparedStatement);
        org.mockito.Mockito.lenient().when(preparedStatement.executeQuery()).thenReturn(resultSet);
        org.mockito.Mockito.lenient().when(resultSet.next()).thenReturn(false);

        testDriver = new TestDriver(connection);
        DriverManager.registerDriver(testDriver);
    }

    @Test
    void freshnessExpressionsUseOnlyTheSpaceReaderEvenInPlatformScope() throws Exception {
        when(userMappingService.openFreshnessConnection(1L, "sales")).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(resultSet);
        DatasourceSubjectAccessService.platform(1L, () -> {
            dorisConnectionService.probeMaxLoadedAtByQuery(1L, "sales", "select max(ts) from orders", 10);
            dorisConnectionService.probeMaxLoadedAt(1L, "sales", "orders", "ts", "id > 0", 10);
        });
        verify(userMappingService, org.mockito.Mockito.times(2)).openFreshnessConnection(1L, "sales");
        verify(userMappingService, never()).openSystemConnection(any(), any());
    }

    @AfterEach
    void tearDown() throws Exception {
        if (testDriver != null) {
            DriverManager.deregisterDriver(testDriver);
        }
    }

    @Test
    void getSchemaObjectsUsesLocatePredicateForKeywordSearch() throws Exception {
        List<?> objects = dorisConnectionService.getSchemaObjects(1L, "  Sales_2024  ");

        assertTrue(objects.isEmpty());

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(connection).prepareStatement(sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("LOCATE(?, LOWER(TABLE_NAME)) > 0"));
        assertTrue(sql.contains("LOCATE(?, LOWER(IFNULL(TABLE_COMMENT, ''))) > 0"));
        assertFalse(sql.contains("ESCAPE"));

        verify(preparedStatement).setString(1, "sales_2024");
        verify(preparedStatement).setString(2, "sales_2024");
    }

    @Test
    void queryDorisTimeZoneAsSystemReadsGlobalTimeZoneAndRejectsNonDorisOrBlank() throws Exception {
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery("SELECT @@global.time_zone")).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(true);
        when(resultSet.getString(1)).thenReturn("  Etc/UTC  ");

        String tz = dorisConnectionService.queryDorisTimeZoneAsSystem(1L);
        assertEquals("Etc/UTC", tz);
        verify(statement).setQueryTimeout(10);

        when(resultSet.getString(1)).thenReturn("   ");
        RuntimeException emptyEx =
                assertThrows(RuntimeException.class, () -> dorisConnectionService.queryDorisTimeZoneAsSystem(1L));
        assertTrue(emptyEx.getMessage().contains("test-cluster"));

        DorisCluster mysql = new DorisCluster();
        mysql.setId(2L);
        mysql.setClusterName("mysql-order");
        mysql.setSourceType("MYSQL");
        when(dorisClusterMapper.selectById(2L)).thenReturn(mysql);
        IllegalArgumentException nonDorisEx =
                assertThrows(IllegalArgumentException.class, () -> dorisConnectionService.queryDorisTimeZoneAsSystem(2L));
        assertTrue(nonDorisEx.getMessage().contains("MYSQL"));
    }

    @Test
    void systemConnectionDelegatesToSpaceAccess() throws Exception {
        PrincipalContextHolder.clear();
        assertNull(PrincipalContextHolder.getContext());

        Connection systemConn = dorisConnectionService.getSystemConnection(1L);

        assertSame(connection, systemConn);
        verify(userMappingService, never())
                .openPrincipalConnection(anyLong(), any(), anyBoolean());
    }

    private static final class TestDriver implements Driver {

        private final Connection connection;

        private TestDriver(Connection connection) {
            this.connection = connection;
        }

        @Override
        public Connection connect(String url, Properties info) {
            if (!acceptsURL(url)) {
                return null;
            }
            return connection;
        }

        @Override
        public boolean acceptsURL(String url) {
            return url != null && url.startsWith("jdbc:odwtest://");
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() {
            return Logger.getGlobal();
        }
    }
}
