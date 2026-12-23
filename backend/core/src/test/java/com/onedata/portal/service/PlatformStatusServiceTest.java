package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.config.DatasourceJdbcProperties;
import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupScope;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.MetadataSyncHistory;
import com.onedata.portal.mapper.BackupPolicyMapper;
import com.onedata.portal.mapper.BackupRunMapper;
import com.onedata.portal.mapper.BackupScopeMapper;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DolphinConfigMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.MetadataSyncHistoryMapper;
import com.onedata.portal.service.datasource.core.DatasourceConnectionFactory;
import com.onedata.portal.service.dolphin.DolphinOpenApiClient;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PlatformStatusServiceTest {

    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-17T10:00:00Z"), ZoneOffset.UTC);

    private final DorisClusterMapper dorisClusterMapper = mock(DorisClusterMapper.class);
    private final DolphinConfigMapper dolphinConfigMapper = mock(DolphinConfigMapper.class);
    private final MetadataSyncHistoryMapper metadataSyncHistoryMapper = mock(MetadataSyncHistoryMapper.class);
    private final BackupPolicyMapper backupPolicyMapper = mock(BackupPolicyMapper.class);
    private final BackupScopeMapper backupScopeMapper = mock(BackupScopeMapper.class);
    private final BackupRunMapper backupRunMapper = mock(BackupRunMapper.class);
    private final PlatformStatusService service = new PlatformStatusService(
            dorisClusterMapper, dolphinConfigMapper, metadataSyncHistoryMapper,
            backupPolicyMapper, backupScopeMapper, backupRunMapper, FIXED_CLOCK);

    @AfterEach
    void clearPrincipal() {
        PrincipalContextHolder.clear();
    }

    private void loginAdmin() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "admin", "admin", "local"));
    }

    private DorisCluster cluster(Long id, Boolean testOk, LocalDateTime testedAt, boolean isDefault) {
        DorisCluster c = new DorisCluster();
        c.setId(id);
        c.setClusterName("doris-" + id);
        c.setSourceType("DORIS");
        c.setFeHost("10.0.0." + id);
        c.setFePort(9030);
        c.setUsername("root");
        c.setPassword("v1:secret");
        c.setStatus("active");
        c.setIsDefault(isDefault ? 1 : 0);
        c.setTestOk(testOk);
        c.setTestedAt(testedAt);
        return c;
    }

    private DolphinConfig scheduler(Long id, Boolean testOk, LocalDateTime testedAt) {
        DolphinConfig cfg = new DolphinConfig();
        cfg.setId(id);
        cfg.setConfigName("ds-" + id);
        cfg.setUrl("http://dolphin:12345/dolphinscheduler");
        cfg.setToken("secret-token");
        cfg.setProjectName("proj");
        cfg.setIsActive(true);
        cfg.setIsDefault(0);
        cfg.setTestOk(testOk);
        cfg.setTestedAt(testedAt);
        return cfg;
    }

    private MetadataSyncHistory history(Long id, Long clusterId, String scopeType, String scopeTarget,
                                        String status, LocalDateTime finishedAt) {
        MetadataSyncHistory h = new MetadataSyncHistory();
        h.setId(id);
        h.setClusterId(clusterId);
        h.setSourceType("DORIS");
        h.setScopeType(scopeType);
        h.setScopeTarget(scopeTarget);
        h.setStatus(status);
        h.setFinishedAt(finishedAt);
        h.setErrorSummary("sensitive stack trace");
        return h;
    }

    @Test
    void rejectsNonPlatformAdmin() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("20", "alice", "user", "local"));
        assertThrows(ForbiddenException.class, service::getPlatformStatus);
        verifyNoInteractions(dorisClusterMapper, dolphinConfigMapper, metadataSyncHistoryMapper,
                backupPolicyMapper, backupScopeMapper, backupRunMapper);
    }

    @Test
    void reportsUnconfiguredWhenNothingConfigured() {
        loginAdmin();
        when(dorisClusterMapper.selectList(any())).thenReturn(List.of());
        when(dolphinConfigMapper.selectList(any())).thenReturn(List.of());

        PlatformStatusService.PlatformStatus status = service.getPlatformStatus();
        assertEquals(PlatformStatusService.STATE_UNCONFIGURED, status.compute().state());
        assertEquals(PlatformStatusService.STATE_UNCONFIGURED, status.metadata().state());
        assertEquals(PlatformStatusService.STATE_UNCONFIGURED, status.scheduler().state());
        assertEquals(PlatformStatusService.STATE_UNCONFIGURED, status.backup().state());
        assertNull(status.backup().primaryClusterId());
        verifyNoInteractions(metadataSyncHistoryMapper, backupPolicyMapper, backupScopeMapper, backupRunMapper);
    }

    @Test
    void distinguishesUntestedOkAndFailedStatesAndSanitizesOutput() throws Exception {
        loginAdmin();
        LocalDateTime t1 = LocalDateTime.of(2026, 12, 17, 9, 0);
        LocalDateTime t2 = LocalDateTime.of(2026, 12, 17, 9, 30);

        when(dorisClusterMapper.selectList(any())).thenReturn(List.of(
                cluster(1L, true, t1, true),
                cluster(2L, null, null, false)));
        when(dolphinConfigMapper.selectList(any())).thenReturn(List.of(
                scheduler(10L, false, t2)));
        when(metadataSyncHistoryMapper.selectList(any())).thenReturn(List.of(
                history(100L, 1L, "all", "", "FAILED", t1),
                history(101L, 1L, "all", "", "SUCCESS", t2),
                history(102L, 2L, "database", "ods", "PARTIAL", t2)));

        BackupPolicy policy = new BackupPolicy();
        policy.setId(BackupPolicy.SINGLETON_ID);
        policy.setMinioConfigId(3L);
        policy.setBucket("odw-backup");
        policy.setUsedBytes(1024L * 1024 * 1024 * 500);
        policy.setCapBytes(1024L * 1024 * 1024 * 2000);
        when(backupPolicyMapper.selectById(BackupPolicy.SINGLETON_ID)).thenReturn(policy);
        BackupScope scope = new BackupScope();
        scope.setId(5L);
        scope.setClusterId(1L);
        scope.setEnabled(true);
        when(backupScopeMapper.selectList(any())).thenReturn(List.of(scope));
        when(backupRunMapper.findLatestSuccessTime()).thenReturn(t1);
        when(backupRunMapper.findLatestFailedRunsForEnabledScopes()).thenReturn(List.of());

        PlatformStatusService.PlatformStatus status = service.getPlatformStatus();

        // Compute: 1 ok + 1 untested -> UNTESTED
        assertEquals(PlatformStatusService.STATE_UNTESTED, status.compute().state());
        assertEquals(2, status.compute().totalCount());
        assertEquals(1, status.compute().okCount());
        assertEquals(0, status.compute().failedCount());
        assertEquals(1, status.compute().untestedCount());
        assertEquals(t1, status.compute().asOf());

        // Scheduler: 1 failed -> FAILED
        assertEquals(PlatformStatusService.STATE_FAILED, status.scheduler().state());
        assertEquals(1, status.scheduler().failedCount());
        assertEquals(t2, status.scheduler().asOf());

        // Metadata: cluster 1 resolved by later SUCCESS, cluster 2 still has unresolved PARTIAL
        assertEquals(PlatformStatusService.STATE_FAILED, status.metadata().state());
        assertEquals(1, status.metadata().okCount());
        assertEquals(1, status.metadata().failedCount());
        assertEquals(0, status.metadata().untestedCount());
        assertEquals(t2, status.metadata().asOf());

        // Backup: reads new policy/scope/run tables (last success time + usage/cap)
        assertEquals(PlatformStatusService.STATE_CONFIGURED, status.backup().state());
        assertEquals(1, status.backup().configuredCount());
        assertEquals(1, status.backup().enabledCount());
        assertEquals(t1, status.backup().asOf());
        assertEquals(policy.getUsedBytes(), status.backup().usedBytes());
        assertEquals(policy.getCapBytes(), status.backup().capBytes());
        assertEquals(0, status.backup().failedCount());
        assertEquals("1", status.backup().primaryClusterId());

        String json = new ObjectMapper().findAndRegisterModules().writeValueAsString(status);
        assertFalse(json.contains("10.0.0.") || json.contains("secret") || json.contains("sensitive stack trace"));
    }

    @Test
    void reportsAllOkWhenAllChecksPassedAndMetadataRecovered() {
        loginAdmin();
        LocalDateTime t = LocalDateTime.of(2026, 12, 17, 9, 45);
        when(dorisClusterMapper.selectList(any())).thenReturn(List.of(cluster(1L, true, t, true)));
        when(dolphinConfigMapper.selectList(any())).thenReturn(List.of(scheduler(10L, true, t)));
        when(metadataSyncHistoryMapper.selectList(any())).thenReturn(List.of(
                history(200L, 1L, "all", "", "SUCCESS", t)));
        when(backupPolicyMapper.selectById(BackupPolicy.SINGLETON_ID)).thenReturn(null);

        PlatformStatusService.PlatformStatus status = service.getPlatformStatus();
        assertEquals(PlatformStatusService.STATE_OK, status.compute().state());
        assertEquals(PlatformStatusService.STATE_OK, status.metadata().state());
        assertEquals(PlatformStatusService.STATE_OK, status.scheduler().state());
        assertEquals(PlatformStatusService.STATE_UNCONFIGURED, status.backup().state());
        assertNull(status.backup().asOf());
    }

    @Test
    void computeSourceRecordsTestResultAndClearsWhenConnectionConfigChanges() throws Exception {
        DorisClusterMapper clusters = mock(DorisClusterMapper.class);
        DatasourceConnectionFactory connections = mock(DatasourceConnectionFactory.class);
        DorisConnectionService dorisConn = mock(DorisConnectionService.class);
        DatasourceSubjectAccessService access = mock(DatasourceSubjectAccessService.class);
        PermissionCredentialCipher cipher = new PermissionCredentialCipher(
                Base64.getEncoder().encodeToString(new byte[32]));
        DorisClusterService endpoints = mock(DorisClusterService.class);
        when(endpoints.sameEndpoint(any(), any())).thenAnswer(call -> java.util.Objects.equals(
                call.<DorisCluster>getArgument(0).getFePort(), call.<DorisCluster>getArgument(1).getFePort()));
        ComputeSourceService computeService = new ComputeSourceService(
                clusters, mock(DataTableMapper.class), mock(DataFieldMapper.class),
                DatasourceAdapterFixtures.registry(new DatasourceJdbcProperties()),
                connections, cipher, endpoints, dorisConn, access,
                mock(SpaceAccessService.class), event -> {});

        DorisCluster existing = cluster(7L, true, LocalDateTime.of(2026, 12, 17, 8, 0), true);
        when(clusters.selectById(7L)).thenReturn(existing);
        when(dorisConn.testConnection(7L)).thenReturn(true, false);

        assertTrue(computeService.testConnection(7L));
        assertFalse(computeService.testConnection(7L));
        verify(clusters, times(2)).update(isNull(), any(UpdateWrapper.class));

        // Updating non-connection fields keeps prior test check (no extra clear update)
        clearInvocations(clusters);
        when(access.decryptPlatformPassword(existing.getPassword())).thenReturn("plain");
        when(connections.open(any(), any(), isNull(), any(), any(), eq(false))).thenReturn(mock(Connection.class));

        DorisCluster renameOnly = new DorisCluster();
        renameOnly.setClusterName("doris-renamed");
        renameOnly.setFeHost(existing.getFeHost());
        renameOnly.setFePort(existing.getFePort());
        renameOnly.setUsername(existing.getUsername());
        renameOnly.setStatus("active");
        computeService.update(7L, renameOnly);
        verify(clusters, never()).update(isNull(), any(UpdateWrapper.class));

        // Updating connection field (port) clears stored test_ok/tested_at
        clearInvocations(clusters);
        DorisCluster portChange = new DorisCluster();
        portChange.setClusterName("doris-renamed");
        portChange.setFeHost(existing.getFeHost());
        portChange.setFePort(9031);
        portChange.setUsername(existing.getUsername());
        portChange.setPassword("plain"); // 改了地址要重新填密码
        portChange.setStatus("active");
        computeService.update(7L, portChange);
        verify(clusters, times(1)).update(isNull(), any(UpdateWrapper.class));
    }

    @Test
    void dolphinSchedulerRecordsSavedTestAndConfigUpdateClearsOnTargetChange() {
        DolphinConfigMapper mapper = mock(DolphinConfigMapper.class);
        RuntimeBindingLock lock = mock(RuntimeBindingLock.class);
        DolphinConfigService configService = new DolphinConfigService(mapper, lock);
        DolphinOpenApiClient openApi = mock(DolphinOpenApiClient.class);
        DolphinSchedulerService schedulerService = new DolphinSchedulerService(configService, new ObjectMapper(), openApi);

        DolphinConfig saved = scheduler(3L, null, null);
        saved.setTenantCode("default");
        saved.setWorkerGroup("default");
        saved.setExecutionType("PARALLEL");
        when(mapper.selectById(3L)).thenReturn(saved);
        when(openApi.testConnection(any())).thenReturn(true);

        assertTrue(schedulerService.testConnection(3L));
        verify(mapper, times(1)).update(isNull(), any(UpdateWrapper.class));

        // Changing description only does NOT clear test check
        clearInvocations(mapper);
        when(mapper.countRuntimeBoundWorkflows(3L)).thenReturn(0L);
        when(mapper.countSpaces(3L)).thenReturn(0L);
        DolphinConfig descOnly = new DolphinConfig();
        descOnly.setConfigName("ds-3-renamed");
        descOnly.setUrl(saved.getUrl());
        descOnly.setProjectName(saved.getProjectName());
        descOnly.setDescription("updated desc");
        configService.update(3L, descOnly);
        verify(mapper, never()).update(isNull(), any(UpdateWrapper.class));

        // Changing token clears stored test check
        clearInvocations(mapper);
        DolphinConfig tokenChanged = new DolphinConfig();
        tokenChanged.setConfigName("ds-3");
        tokenChanged.setUrl(saved.getUrl());
        tokenChanged.setToken("new-token");
        tokenChanged.setProjectName(saved.getProjectName());
        configService.update(3L, tokenChanged);
        verify(mapper, times(1)).update(isNull(), any(UpdateWrapper.class));
    }
}
