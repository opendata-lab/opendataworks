package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.portal.dto.dolphin.DolphinDatasource;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.Space;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.entity.SpaceDatasourceAccount;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.SpaceDatasourceAccountMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.mapper.SpaceMapper;
import com.onedata.portal.service.dolphin.DolphinOpenApiClient;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import java.util.Base64;
import java.util.Map;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DolphinDatasourceSyncServiceTest {
    static {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, SpaceDatasource.class);
        TableInfoHelper.initTableInfo(assistant, SpaceDatasourceAccount.class);
    }

    private SpaceDatasourceMapper sources;
    private SpaceDatasourceAccountMapper accounts;
    private SpaceMapper spaces;
    private DorisClusterMapper clusters;
    private DolphinConfigService dolphinConfigService;
    private DolphinOpenApiClient openApiClient;
    private PermissionCredentialCipher cipher;
    private DolphinDatasourceSyncService service;

    @BeforeEach
    void setUp() {
        sources = mock(SpaceDatasourceMapper.class);
        accounts = mock(SpaceDatasourceAccountMapper.class);
        spaces = mock(SpaceMapper.class);
        clusters = mock(DorisClusterMapper.class);
        dolphinConfigService = mock(DolphinConfigService.class);
        openApiClient = mock(DolphinOpenApiClient.class);
        cipher = new PermissionCredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
        service = new DolphinDatasourceSyncService(
                sources, accounts, spaces, clusters, dolphinConfigService, openApiClient, cipher,
                mock(org.springframework.transaction.PlatformTransactionManager.class),
                mock(org.springframework.context.ApplicationEventPublisher.class));
    }

    @Test
    void formatsStableDolphinNameUsingSpaceAndDatasourceIds() {
        assertEquals("odw_s3_ds42", DolphinDatasourceSyncService.dolphinDatasourceName(3L, 42L));
    }

    @Test
    @SuppressWarnings("unchecked")
    void createsNewDolphinDatasourceWhenIdAndNameAreMissing() {
        SpaceDatasource sd = spaceDatasource(10L, 2L, 7L, "生产 Doris", null);
        setupCommonMocks(sd, "DORIS", "10.0.0.8", 9030, null, "sched_user", "sched_secret");
        when(openApiClient.findDatasourceByName(any(), eq("odw_s2_ds10"))).thenReturn(null);
        when(openApiClient.createDatasource(any(), any())).thenReturn(501L);

        assertTrue(service.sync(10L));

        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(openApiClient).createDatasource(any(), payloadCaptor.capture());
        Map<String, Object> payload = payloadCaptor.getValue();
        assertEquals("DORIS", payload.get("type"));
        assertEquals("odw_s2_ds10", payload.get("name"));
        assertEquals("10.0.0.8", payload.get("host"));
        assertEquals(9030, payload.get("port"));
        // Dolphin 3.2 rejects an empty database name (acceptance bug #1).
        assertEquals("information_schema", payload.get("database"));
        assertEquals("sched_user", payload.get("userName"));
        assertEquals("sched_secret", payload.get("password"));
        verify(sources).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void retriesOnceWhenWrappedResourceAccessExceptionOccursAfterDolphinRestart() {
        SpaceDatasource sd = spaceDatasource(10L, 2L, 7L, "生产 Doris", 501L);
        setupCommonMocks(sd, "DORIS", "10.0.0.8", 9030, null, "sched_user", "sched_secret");
        RuntimeException wrapped = new RuntimeException(
                "I/O error",
                new org.springframework.web.client.ResourceAccessException(
                        "I/O error: HTTP/1.1 header parser received no bytes"));
        org.mockito.Mockito.doThrow(wrapped)
                .doNothing()
                .when(openApiClient).updateDatasource(any(), eq(501L), any());

        assertTrue(service.sync(10L));
        verify(openApiClient, org.mockito.Mockito.times(2)).updateDatasource(any(), eq(501L), any());
    }

    @Test
    void retriesOnceWhenWrappedIoExceptionOccurs() {
        SpaceDatasource sd = spaceDatasource(10L, 2L, 7L, "生产 Doris", 501L);
        setupCommonMocks(sd, "DORIS", "10.0.0.8", 9030, null, "sched_user", "sched_secret");
        RuntimeException wrapped = new RuntimeException(
                "stream closed",
                new java.io.IOException("Connection reset by peer"));
        org.mockito.Mockito.doThrow(wrapped)
                .doNothing()
                .when(openApiClient).updateDatasource(any(), eq(501L), any());

        assertTrue(service.sync(10L));
        verify(openApiClient, org.mockito.Mockito.times(2)).updateDatasource(any(), eq(501L), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void payloadDatabasePrecedencePrefersSpaceDefaultDatabaseThenEndpointThenInformationSchema() {
        // 1. Space datasource default_database wins over endpoint databaseName and updates same Dolphin id in place.
        SpaceDatasource pg = spaceDatasource(10L, 2L, 7L, "pg_app", 88L);
        pg.setDefaultDatabase("  analytics_db  ");
        setupCommonMocks(pg, "POSTGRESQL", "10.0.0.9", 5432, "appdb", "pg_sched", "pwd");

        assertTrue(service.sync(10L));

        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(openApiClient).updateDatasource(any(), eq(88L), payloadCaptor.capture());
        assertEquals("analytics_db", payloadCaptor.getValue().get("database"));
        assertEquals(88L, payloadCaptor.getValue().get("id"));

        // 2. When default_database is cleared, falls back to endpoint databaseName (PostgreSQL).
        reset(openApiClient);
        pg.setDefaultDatabase("   ");
        assertTrue(service.sync(10L));
        verify(openApiClient).updateDatasource(any(), eq(88L), payloadCaptor.capture());
        assertEquals("appdb", payloadCaptor.getValue().get("database"));

        // 3. When both are blank, falls back to information_schema.
        reset(openApiClient);
        SpaceDatasource doris = spaceDatasource(11L, 2L, 8L, "prod_doris", 99L);
        doris.setDefaultDatabase(null);
        setupCommonMocks(doris, "DORIS", "10.0.0.8", 9030, null, "sched_user", "pwd");
        assertTrue(service.sync(11L));
        verify(openApiClient).updateDatasource(any(), eq(99L), payloadCaptor.capture());
        assertEquals("information_schema", payloadCaptor.getValue().get("database"));

        // 4. Setting default_database on Doris updates the same Dolphin datasource id in place.
        reset(openApiClient);
        doris.setDefaultDatabase("sales_dw");
        assertTrue(service.sync(11L));
        verify(openApiClient).updateDatasource(any(), eq(99L), payloadCaptor.capture());
        assertEquals("sales_dw", payloadCaptor.getValue().get("database"));
        assertEquals(99L, payloadCaptor.getValue().get("id"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void recreatesAndStoresNewIdWhenStoredDolphinIdReturns20004AndManagedNameIsAbsent() {
        SpaceDatasource sd = spaceDatasource(10L, 2L, 7L, "生产 Doris", 501L);
        sd.setDefaultDatabase("sales_dw");
        setupCommonMocks(sd, "DORIS", "10.0.0.8", 9030, null, "sched_user", "sched_secret");
        RuntimeException notExist = new RuntimeException(
                "API Error 20004: resource not exist",
                new RuntimeException("API Error 20004: resource not exist"));
        doThrow(notExist).when(openApiClient).updateDatasource(any(), eq(501L), any());
        when(openApiClient.findDatasourceByName(any(), eq("odw_s2_ds10"))).thenReturn(null);
        when(openApiClient.createDatasource(any(), any())).thenReturn(902L);

        assertTrue(service.sync(10L));

        verify(openApiClient).findDatasourceByName(any(), eq("odw_s2_ds10"));
        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(openApiClient).createDatasource(any(), payloadCaptor.capture());
        assertNull(payloadCaptor.getValue().get("id"));
        assertEquals("odw_s2_ds10", payloadCaptor.getValue().get("name"));
        assertEquals("sales_dw", payloadCaptor.getValue().get("database"));

        ArgumentCaptor<LambdaUpdateWrapper<SpaceDatasource>> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(sources).update(isNull(), updateCaptor.capture());
        assertTrue(updateCaptor.getValue().getParamNameValuePairs().values().contains(902L));
        assertTrue(updateCaptor.getValue().getParamNameValuePairs().values().contains(DolphinDatasourceSyncService.STATUS_SYNCED));
    }

    @Test
    @SuppressWarnings("unchecked")
    void adoptsExistingManagedNameAndStoresNewIdWhenStoredDolphinIdReturns20004() {
        SpaceDatasource sd = spaceDatasource(10L, 2L, 7L, "生产 Doris", 501L);
        setupCommonMocks(sd, "DORIS", "10.0.0.8", 9030, null, "sched_user", "sched_secret");
        doThrow(new RuntimeException("API Error 20004: resource not exist"))
                .when(openApiClient).updateDatasource(any(), eq(501L), any());
        DolphinDatasource found = new DolphinDatasource();
        found.setId(777L);
        found.setName("odw_s2_ds10");
        when(openApiClient.findDatasourceByName(any(), eq("odw_s2_ds10"))).thenReturn(found);

        assertTrue(service.sync(10L));

        verify(openApiClient).updateDatasource(any(), eq(777L), any());
        verify(openApiClient, never()).createDatasource(any(), any());
        ArgumentCaptor<LambdaUpdateWrapper<SpaceDatasource>> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(sources).update(isNull(), updateCaptor.capture());
        assertTrue(updateCaptor.getValue().getParamNameValuePairs().values().contains(777L));
        assertTrue(updateCaptor.getValue().getParamNameValuePairs().values().contains(DolphinDatasourceSyncService.STATUS_SYNCED));
    }

    @Test
    @SuppressWarnings("unchecked")
    void updatesExistingDolphinDatasourceInPlaceWhenIdIsPresent() {
        SpaceDatasource sd = spaceDatasource(10L, 2L, 7L, "pg_app", 88L);
        setupCommonMocks(sd, "POSTGRESQL", "10.0.0.9", 5432, "appdb", "pg_sched", "new_pwd");

        assertTrue(service.sync(10L));

        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(openApiClient).updateDatasource(any(), eq(88L), payloadCaptor.capture());
        verify(openApiClient, never()).findDatasourceByName(any(), any());
        verify(openApiClient, never()).createDatasource(any(), any());
        assertEquals(88L, payloadCaptor.getValue().get("id"));
        assertEquals("odw_s2_ds10", payloadCaptor.getValue().get("name"));
        assertEquals("POSTGRESQL", payloadCaptor.getValue().get("type"));
        assertEquals("appdb", payloadCaptor.getValue().get("database"));
        assertEquals("pg_sched", payloadCaptor.getValue().get("userName"));
        assertEquals("new_pwd", payloadCaptor.getValue().get("password"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void refusesToAdoptPreExistingUnmanagedDolphinDatasourceOnFirstSync() {
        SpaceDatasource sd = spaceDatasource(10L, 2L, 7L, "mysql_biz", null);
        setupCommonMocks(sd, "MYSQL", "10.0.0.10", 3306, "", "mysql_sched", "pwd123");
        DolphinDatasource found = new DolphinDatasource();
        found.setId(77L);
        found.setName("odw_s2_ds10");
        when(openApiClient.findDatasourceByName(any(), eq("odw_s2_ds10"))).thenReturn(found);

        assertFalse(service.sync(10L));

        verify(openApiClient, never()).updateDatasource(any(), anyLong(), any());
        verify(openApiClient, never()).createDatasource(any(), any());
        ArgumentCaptor<LambdaUpdateWrapper<SpaceDatasource>> captor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(sources).update(isNull(), captor.capture());
        assertTrue(captor.getValue().getParamNameValuePairs().values().contains(DolphinDatasourceSyncService.STATUS_FAILED));
        assertTrue(captor.getValue().getParamNameValuePairs().values().contains(DolphinDatasourceSyncService.MSG_NAME_CONFLICT));
    }

    @Test
    @SuppressWarnings("unchecked")
    void recordsUnboundStatusWhenSpaceHasNoDolphinConfig() {
        SpaceDatasource sd = spaceDatasource(10L, 1L, 7L, "default_doris", null);
        when(sources.selectById(10L)).thenReturn(sd);
        Space unboundSpace = new Space();
        unboundSpace.setId(1L);
        unboundSpace.setDolphinConfigId(null);
        when(spaces.selectById(1L)).thenReturn(unboundSpace);

        assertFalse(service.sync(10L));

        verifyNoInteractions(openApiClient);
        ArgumentCaptor<LambdaUpdateWrapper<SpaceDatasource>> captor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(sources).update(isNull(), captor.capture());
        assertTrue(captor.getValue().getParamNameValuePairs().values().contains(DolphinDatasourceSyncService.STATUS_UNBOUND));
        assertTrue(captor.getValue().getParamNameValuePairs().values().contains(DolphinDatasourceSyncService.MSG_UNBOUND));
    }

    @Test
    @SuppressWarnings("unchecked")
    void recordsFailedStatusWithoutThrowingOrLeakingPasswordWhenDolphinFails() {
        SpaceDatasource sd = spaceDatasource(10L, 2L, 7L, "prod_doris", null);
        setupCommonMocks(sd, "DORIS", "10.0.0.8", 9030, null, "sched_user", "top_secret_pwd");
        when(openApiClient.findDatasourceByName(any(), any()))
                .thenThrow(new RuntimeException("Dolphin unreachable with top_secret_pwd"));

        assertFalse(service.sync(10L));

        ArgumentCaptor<LambdaUpdateWrapper<SpaceDatasource>> captor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(sources).update(isNull(), captor.capture());
        String sqlSet = captor.getValue().getSqlSet();
        assertTrue(sqlSet.contains("dolphin_sync_status"));
        assertTrue(sqlSet.contains("dolphin_sync_error"));
        assertFalse(captor.getValue().getParamNameValuePairs().values().stream()
                .anyMatch(v -> String.valueOf(v).contains("top_secret_pwd")));
    }

    private SpaceDatasource spaceDatasource(Long id, Long spaceId, Long clusterId, String name, Long dolphinId) {
        SpaceDatasource sd = new SpaceDatasource();
        sd.setId(id);
        sd.setSpaceId(spaceId);
        sd.setClusterId(clusterId);
        sd.setName(name);
        sd.setDolphinDatasourceId(dolphinId);
        return sd;
    }

    private void setupCommonMocks(
            SpaceDatasource sd, String type, String host, int port, String db, String user, String pwd) {
        when(sources.selectById(sd.getId())).thenReturn(sd);
        Space space = new Space();
        space.setId(sd.getSpaceId());
        space.setDolphinConfigId(5L);
        when(spaces.selectById(sd.getSpaceId())).thenReturn(space);
        DolphinConfig cfg = new DolphinConfig();
        cfg.setId(5L);
        cfg.setUrl("http://dolphin:12345/dolphinscheduler");
        cfg.setToken("tok");
        when(dolphinConfigService.resolveActiveOrTargetConfig(5L)).thenReturn(cfg);
        DorisCluster endpoint = new DorisCluster();
        endpoint.setId(sd.getClusterId());
        endpoint.setSourceType(type);
        endpoint.setFeHost(host);
        endpoint.setFePort(port);
        endpoint.setDatabaseName(db);
        when(clusters.selectById(sd.getClusterId())).thenReturn(endpoint);
        SpaceDatasourceAccount acct = new SpaceDatasourceAccount();
        acct.setSpaceDatasourceId(sd.getId());
        acct.setRole("SCHEDULER");
        acct.setUsername(user);
        acct.setPasswordCipher(cipher.encrypt(pwd));
        when(accounts.selectOne(any())).thenReturn(acct);
    }

    @Test
    void publishesSyncFailedEventPreservesSinceOnRepeatedFailureAndIgnoresUnbound() {
        var published = new java.util.ArrayList<Object>();
        var svc = new DolphinDatasourceSyncService(
                sources, accounts, spaces, clusters, dolphinConfigService, openApiClient, cipher,
                mock(org.springframework.transaction.PlatformTransactionManager.class), published::add);

        SpaceDatasource sd = spaceDatasource(10L, 2L, 7L, "sales_mysql", null);
        setupCommonMocks(sd, "MYSQL", "10.0.0.8", 3306, "sales", "sched", "pwd");
        when(openApiClient.findDatasourceByName(any(), any())).thenThrow(new RuntimeException("boom"));

        // First failure publishes event
        assertFalse(svc.sync(10L));
        assertEquals(1, published.size());
        var ev1 = assertInstanceOf(com.onedata.portal.dto.portal.NotificationModels.SpaceDatasourceSyncFailedEvent.class, published.get(0));
        assertEquals(2L, ev1.spaceId());
        assertEquals(10L, ev1.spaceDatasourceId());

        // Second consecutive failure with existing syncFailedSince keeps original timestamp
        sd.setSyncFailedSince(ev1.since());
        assertFalse(svc.sync(10L));
        var ev2 = assertInstanceOf(com.onedata.portal.dto.portal.NotificationModels.SpaceDatasourceSyncFailedEvent.class, published.get(1));
        assertEquals(ev1.since(), ev2.since());

        // UNBOUND does not publish failure event
        published.clear();
        Space unbound = new Space();
        unbound.setId(2L); unbound.setDolphinConfigId(null);
        when(spaces.selectById(2L)).thenReturn(unbound);
        assertFalse(svc.sync(10L));
        assertTrue(published.isEmpty());
    }
}
