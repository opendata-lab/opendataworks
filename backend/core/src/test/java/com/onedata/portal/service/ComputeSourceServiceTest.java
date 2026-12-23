package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.config.DatasourceJdbcProperties;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.DataFieldMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.service.datasource.core.DatasourceConnectionFactory;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ComputeSourceServiceTest {
    private final DorisClusterMapper clusters = mock(DorisClusterMapper.class);
    private final DataTableMapper tables = mock(DataTableMapper.class);
    private final DataFieldMapper fields = mock(DataFieldMapper.class);
    private final DatasourceConnectionFactory connections = mock(DatasourceConnectionFactory.class);
    private final PermissionCredentialCipher cipher = new PermissionCredentialCipher(
            Base64.getEncoder().encodeToString(new byte[32]));
    private final DorisClusterService clusterService = mock(DorisClusterService.class);
    private final DorisConnectionService connectionService = mock(DorisConnectionService.class);
    private final DatasourceSubjectAccessService access = mock(DatasourceSubjectAccessService.class);
    private final SpaceAccessService spaces = mock(SpaceAccessService.class);
    private final ComputeSourceService service = new ComputeSourceService(
            clusters, tables, fields,
            DatasourceAdapterFixtures.registry(new DatasourceJdbcProperties()),
            connections, cipher, clusterService, connectionService, access, spaces, event -> {});

    @AfterEach
    void clear() {
        PrincipalContextHolder.clear();
    }

    private DorisCluster dorisRequest(String password) {
        var c = new DorisCluster();
        c.setClusterName("prod-doris");
        c.setSourceType("DORIS");
        c.setFeHost("10.0.0.1");
        c.setFePort(9030);
        c.setUsername("platform_root");
        c.setPassword(password);
        c.setStatus("active");
        return c;
    }

    @Test
    void createEncryptsPlatformPasswordAndNeverSerializesItAndRejectsNonDorisOrUnreachable() throws Exception {
        // Non-Doris rejected
        var mysql = dorisRequest("secret");
        mysql.setSourceType("MYSQL");
        assertThrows(IllegalArgumentException.class, () -> service.create(mysql));

        // Unreachable rejected before insert
        when(connections.open(eq("DORIS"), any(), isNull(), eq("platform_root"), eq("bad"), eq(false)))
                .thenThrow(new SQLException("denied"));
        assertThrows(IllegalArgumentException.class, () -> service.create(dorisRequest("bad")));
        verify(clusters, never()).insert(any(DorisCluster.class));

        // Reachable succeeds with encrypted password
        when(connections.open(eq("DORIS"), any(), isNull(), eq("platform_root"), eq("secret"), eq(false)))
                .thenReturn(mock(Connection.class));
        DorisCluster[] inserted = new DorisCluster[1];
        when(clusters.insert(any(DorisCluster.class))).thenAnswer(inv -> {
            DorisCluster c = inv.getArgument(0, DorisCluster.class);
            c.setId(11L);
            inserted[0] = c;
            return 1;
        });
        when(clusters.selectById(11L)).thenAnswer(inv -> inserted[0]);

        var req = dorisRequest("secret");
        service.create(req);
        assertNotNull(inserted[0]);
        String storedPwd = inserted[0].getPassword();
        assertTrue(storedPwd.startsWith("v1:"));
        assertEquals("secret", cipher.decrypt(storedPwd));

        String json = new ObjectMapper().findAndRegisterModules().writeValueAsString(service.get(11L));
        assertFalse(json.contains("secret") || json.contains("v1:") || json.contains("\"password\":"));
    }

    @Test
    void draftTestUsesFormValuesAndFallsBackToStoredPasswordAndListsBoundSpaces() throws Exception {
        var existing = dorisRequest("v1:x");
        existing.setId(5L);
        when(clusters.selectById(5L)).thenReturn(existing);
        when(access.decryptPlatformPassword("v1:x")).thenReturn("stored");
        when(connections.open(eq("DORIS"), any(), isNull(), eq("platform_root"), eq("stored"), eq(false)))
                .thenReturn(mock(Connection.class));
        // 地址没变：密码留空就用已保存的密码
        when(clusterService.sameEndpoint(any(), any())).thenReturn(true);
        assertTrue(service.testDraft(5L, dorisRequest("")));
        verify(connections).open(eq("DORIS"), any(), isNull(), eq("platform_root"), eq("stored"), eq(false));

        // 改了地址：已保存的密码不发给新地址；有空间绑定时直接拒绝改地址
        var draft = dorisRequest("");
        draft.setFeHost("10.0.0.2");
        when(clusterService.sameEndpoint(any(), any())).thenReturn(false);
        assertThrows(BusinessException.class, () -> service.testDraft(5L, draft));
        when(clusters.countSpaceBindings(5L)).thenReturn(1);
        var bound = dorisRequest("typed");
        bound.setFeHost("10.0.0.2");
        assertThrows(BusinessException.class, () -> service.testDraft(5L, bound));
        when(clusters.countSpaceBindings(5L)).thenReturn(0);
        verify(connections, never()).open(eq("DORIS"), argThat(config -> config != null && "10.0.0.2".equals(config.getHost())),
                any(), any(), any(), anyBoolean());

        when(connections.open(eq("DORIS"), any(), isNull(), eq("platform_root"), eq("typed"), eq(false)))
                .thenThrow(new SQLException("denied"));
        assertThrows(IllegalArgumentException.class, () -> service.testDraft(null, dorisRequest("typed")));
        var missing = dorisRequest("x");
        missing.setFeHost(" ");
        assertThrows(IllegalArgumentException.class, () -> service.testDraft(null, missing));

        when(clusters.countBoundSpaces(5L)).thenReturn(2);
        assertEquals(2, service.get(5L).getBoundSpaceCount());
    }

    @Test
    void deleteRejectsWhileSpaceDatasourceReferencesComputeSource() {
        var existing = dorisRequest("v1:x");
        existing.setId(5L);
        when(clusters.selectById(5L)).thenReturn(existing);
        when(clusters.countSpaceBindings(5L)).thenReturn(2);

        assertThrows(BusinessException.class, () -> service.delete(5L));
        verify(clusters, never()).deleteById(anyLong());

        // Backup repository reference blocks delete, disable, and endpoint change
        when(clusters.countSpaceBindings(5L)).thenReturn(0);
        when(clusters.countBackupRepositories(5L)).thenReturn(1);
        assertThrows(BusinessException.class, () -> service.delete(5L));
        when(access.decryptPlatformPassword(existing.getPassword())).thenReturn("plain");
        var disabled = dorisRequest("");
        disabled.setStatus("inactive");
        when(clusterService.sameEndpoint(any(), any())).thenReturn(true);
        assertThrows(BusinessException.class, () -> service.update(5L, disabled));
        var repointed = dorisRequest("");
        repointed.setFeHost("10.0.0.99");
        when(clusterService.sameEndpoint(any(), any())).thenReturn(false);
        assertThrows(BusinessException.class, () -> service.update(5L, repointed));
    }

    @Test
    void optionsAllowedForSpaceAdminsAndPlatformAdminsOnly() {
        var existing = dorisRequest("v1:x");
        existing.setId(5L);
        when(clusters.selectList(any())).thenReturn(List.of(existing));

        // Ordinary user with no manageable spaces -> 403
        PrincipalContextHolder.setContext(new CurrentPrincipal("20", "bob", "user", "local"));
        when(spaces.manageable()).thenReturn(List.of());
        assertThrows(ForbiddenException.class, () -> service.options());

        // Space admin -> gets [{id, name}]
        when(spaces.manageable()).thenReturn(List.of(new SpaceAccessService.Manageable(1L, "研发")));
        var opts = service.options();
        assertEquals(1, opts.size());
        assertEquals(new ComputeSourceService.Option(5L, "prod-doris"), opts.get(0));

        // Platform admin without space membership -> gets [{id, name}]
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "admin", "admin", "local"));
        when(spaces.manageable()).thenReturn(List.of());
        assertEquals(1, service.options().size());
    }
}
