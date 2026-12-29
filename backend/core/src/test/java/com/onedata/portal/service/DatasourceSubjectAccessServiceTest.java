package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.datasource.core.DatasourceConnectionFactory;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DatasourceSubjectAccessServiceTest {
    private final SpaceAccessService spaces = mock(SpaceAccessService.class);
    private final SpaceDatasourceMapper sources = mock(SpaceDatasourceMapper.class);
    private final SpaceDatasourceAccountMapper accounts = mock(SpaceDatasourceAccountMapper.class);
    private final DorisClusterMapper clusters = mock(DorisClusterMapper.class);
    private final DatasourceConnectionFactory factory = mock(DatasourceConnectionFactory.class);
    private final com.onedata.portal.service.permission.PermissionCredentialCipher cipher =
            new com.onedata.portal.service.permission.PermissionCredentialCipher(
                    java.util.Base64.getEncoder().encodeToString(new byte[32]));
    private final DatasourceSubjectAccessService service =
            new DatasourceSubjectAccessService(
                    spaces, sources, accounts, clusters, factory,
                    cipher,
                    DatasourceAdapterFixtures.registry(
                            new com.onedata.portal.config.DatasourceJdbcProperties()));

    @BeforeEach
    void metadata() {
        for (var type : java.util.List.of(SpaceDatasource.class, SpaceDatasourceAccount.class))
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), type);
        when(spaces.current()).thenReturn(7L);
        when(spaces.currentRole()).thenReturn("DEVELOPER");
        var row = new SpaceDatasource();
        row.setSpaceId(7L);
        row.setClusterId(1L);
        row.setId(44L);
        row.setStatus("active");
        when(sources.selectList(any())).thenReturn(java.util.List.of(row));
    }

    @AfterEach
    void clear() {
        PrincipalContextHolder.clear();
    }

    @Test
    void slotFollowsRoleEvenWhenJdbcReadOnlyAndJobsUseOnlyTheirOwnViewer() throws Exception {
        PrincipalContextHolder.setContext(CurrentPrincipal.service(19L, "agent", "admin"));
        var endpoint = new DorisCluster();
        endpoint.setSourceType("DORIS");
        when(clusters.selectById(1L)).thenReturn(endpoint);
        when(accounts.slot(any(), any())).thenAnswer(inv -> {
            SpaceDatasource selected = inv.getArgument(0);
            String role = inv.getArgument(1);
            assertEquals(selected.getSpaceId() == 7L ? 44L : 55L, selected.getId());
            var account = new SpaceDatasourceAccount();
            account.setUsername(role.equals("VIEWER") ? "ro" : role.equals("DEVELOPER") ? "rw" : "admin");
            account.setPasswordCipher(cipher.encrypt("secret"));
            return account;
        });
        service.openPrincipalConnection(1L, "sales", true);
        verify(factory).open(eq("DORIS"), any(), eq("sales"), eq("rw"), eq("secret"), eq(true));
        service.openFreshnessConnection(1L, "sales");
        verify(factory).open(eq("DORIS"), any(), eq("sales"), eq("ro"), eq("secret"), eq(true));
        assertThrows(com.onedata.auth.exception.ForbiddenException.class,
                () -> service.openPrincipalConnection(2L, "sales", false));
        var source = service.source(1L);
        var other = new SpaceDatasource();
        other.setSpaceId(8L);
        other.setClusterId(1L);
        other.setId(55L);
        when(sources.selectList(any())).thenReturn(java.util.List.of(other));
        when(spaces.current()).thenReturn(8L);
        when(spaces.currentRole()).thenReturn("VIEWER");
        service.openPrincipalConnection(1L, "sales", false);
        verify(factory).open(eq("DORIS"), any(), eq("sales"), eq("ro"), eq("secret"), eq(false));
        when(spaces.currentRole()).thenReturn("ADMIN");
        service.openPrincipalConnection(1L, "sales", true);
        verify(factory).open(eq("DORIS"), any(), eq("sales"), eq("admin"), eq("secret"), eq(true));
        PrincipalContextHolder.clear();
        DatasourceSubjectAccessService.collect(source, () ->
                org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> {
                    service.openSystemConnection(1L, null);
                }));
        verify(factory).open(eq("DORIS"), any(), eq(null), eq("ro"), eq("secret"), eq(true));
        org.junit.jupiter.api.Assertions.assertFalse(DatasourceSubjectAccessService.inPlatformScope());
    }

    @Test
    void userPrincipalOnDataRequestNeverResolvesPlatformAccount() throws Exception {
        // Compute source has encrypted platform credentials, but user's space has no datasource for cluster 9.
        var compute = new DorisCluster();
        compute.setId(9L);
        compute.setSourceType("DORIS");
        compute.setFeHost("doris.internal");
        compute.setFePort(9030);
        compute.setUsername("platform_root");
        compute.setPassword(cipher.encrypt("platform-secret"));
        when(clusters.selectById(9L)).thenReturn(compute);

        PrincipalContextHolder.setContext(new CurrentPrincipal("17", "alice", "admin", "local"));
        assertThrows(com.onedata.auth.exception.ForbiddenException.class,
                () -> service.openPrincipalConnection(9L, "sales", true));
        assertThrows(com.onedata.auth.exception.ForbiddenException.class,
                () -> service.openSystemConnection(9L, "sales"));
        assertThrows(com.onedata.auth.exception.ForbiddenException.class,
                () -> service.executeAsSystem(9L, "sales", "SELECT 1"));
        org.mockito.Mockito.verifyNoInteractions(factory);

        // Explicit platform scope resolves the decrypted platform credentials for that compute source only.
        DatasourceSubjectAccessService.platform(9L, () ->
                org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> service.openSystemConnection(9L, "sales")));
        verify(factory).open(eq("DORIS"), any(), eq("sales"), eq("platform_root"), eq("platform-secret"), eq(false));
        assertThrows(com.onedata.auth.exception.ForbiddenException.class,
                () -> DatasourceSubjectAccessService.platform(9L, () -> {
                    try {
                        service.openSystemConnection(1L, "sales");
                    } catch (java.sql.SQLException e) {
                        throw new RuntimeException(e);
                    }
                }));
        org.junit.jupiter.api.Assertions.assertFalse(DatasourceSubjectAccessService.inPlatformScope());
    }

    @Test
    void executeAsPrincipalCarriesDriverErrorAndPermissionMessage() throws Exception {
        DorisCluster doris = new DorisCluster();
        doris.setId(1L);
        doris.setSourceType("DORIS");
        when(clusters.selectById(1L)).thenReturn(doris);
        SpaceDatasourceAccount account = new SpaceDatasourceAccount();
        account.setUsername("odw_m_19");
        account.setPasswordCipher(cipher.encrypt("pwd"));
        when(accounts.slot(any(), any())).thenReturn(account);
        PrincipalContextHolder.setContext(
                CurrentPrincipal.service(19L, "agent_sales", "local:alice"));

        java.sql.Connection conn = mock(java.sql.Connection.class);
        java.sql.Statement stmt = mock(java.sql.Statement.class);
        when(factory.open(eq("DORIS"), any(), eq("demo"), eq("odw_m_19"), eq("pwd"), eq(false)))
                .thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);

        when(stmt.execute("CREATE TABLE t (id BADTYPE)"))
                .thenThrow(
                        new java.sql.SQLException(
                                "errCode = 2, detailMessage = Syntax error in line 1: BADTYPE",
                                "HY000",
                                1105));
        IllegalArgumentException syntaxEx =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> service.executeAsPrincipal(1L, "demo", "创建表", "CREATE TABLE t (id BADTYPE)"));
        assertEquals("主体数据库操作失败：Syntax error in line 1: BADTYPE", syntaxEx.getMessage());

        when(stmt.execute("CREATE TABLE t (id INT)"))
                .thenThrow(
                        new java.sql.SQLException(
                                "errCode = 2, detailMessage = CREATE command denied to user"
                                        + " 'odw_m_19'@'127.0.0.1' for table 't'",
                                "42000",
                                1142));
        IllegalArgumentException denyEx =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> service.executeAsPrincipal(1L, "demo", "创建表", "CREATE TABLE t (id INT)"));
        assertEquals("数据库拒绝创建表，请联系管理员调整表权限", denyEx.getMessage());
        when(stmt.execute("ALTER TABLE t COMMENT = 'x'"))
                .thenThrow(new java.sql.SQLException("ALTER denied", "42000", 1142));
        var comment = assertThrows(IllegalArgumentException.class,
                () -> service.executeAsPrincipal(1L, "demo", "修改表注释", "ALTER TABLE t COMMENT = 'x'"));
        assertEquals("数据库拒绝修改表注释，请联系管理员调整表权限", comment.getMessage());
    }

    @Test
    void fetchTableDdlCarriesDriverErrorAndPermissionMessage() throws Exception {
        DorisCluster doris = new DorisCluster();
        doris.setId(1L);
        doris.setSourceType("DORIS");
        when(clusters.selectById(1L)).thenReturn(doris);
        SpaceDatasourceAccount account = new SpaceDatasourceAccount();
        account.setUsername("odw_m_19");
        account.setPasswordCipher(cipher.encrypt("pwd"));
        when(accounts.slot(any(), any())).thenReturn(account);
        PrincipalContextHolder.setContext(
                CurrentPrincipal.service(19L, "agent_sales", "local:alice"));

        var ds = new com.onedata.portal.dto.DatasourceResolutionDto();
        ds.setClusterId(1L);
        ds.setDatabase("demo");
        ds.setSourceType("DORIS");

        when(factory.open(eq("DORIS"), any(), eq("demo"), eq("odw_m_19"), eq("pwd"), eq(true)))
                .thenThrow(
                        new java.sql.SQLException(
                                "errCode = 2, detailMessage = Unknown database 'demo'",
                                "42000",
                                1049));
        IllegalArgumentException missingDbEx =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> service.fetchTableDdl(ds, "demo", "orders", 20));
        assertEquals("读取表结构失败：Unknown database 'demo'", missingDbEx.getMessage());

        when(factory.open(eq("DORIS"), any(), eq("demo"), eq("odw_m_19"), eq("pwd"), eq(true)))
                .thenThrow(
                        new java.sql.SQLException(
                                "errCode = 2, detailMessage = Access denied for user"
                                        + " 'default_cluster:odw_m_19' to database"
                                        + " 'default_cluster:demo'",
                                "HY000",
                                1105));
        IllegalArgumentException denyEx =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> service.fetchTableDdl(ds, "demo", "orders", 20));
        assertEquals(
                "没有权限：Access denied for user 'default_cluster:odw_m_19' to database"
                        + " 'default_cluster:demo'（请联系数据源管理员授权）",
                denyEx.getMessage());
    }

    @Test
    void openViewerConnectionAlwaysUsesViewerSlotAndReadableColumnsFailsClosed() throws Exception {
        PrincipalContextHolder.setContext(new CurrentPrincipal("17", "alice", "admin", "local"));
        when(spaces.currentRole()).thenReturn("ADMIN");
        DorisCluster doris = new DorisCluster();
        doris.setId(1L);
        doris.setSourceType("DORIS");
        when(clusters.selectById(1L)).thenReturn(doris);
        when(accounts.slot(any(), eq("VIEWER"))).thenAnswer(inv -> {
            var account = new SpaceDatasourceAccount();
            account.setUsername("space_viewer");
            account.setPasswordCipher(cipher.encrypt("viewer-pwd"));
            return account;
        });

        service.openViewerConnection(1L, "sales");
        verify(factory).open(eq("DORIS"), any(), eq("sales"), eq("space_viewer"), eq("viewer-pwd"), eq(true));

        java.sql.Connection broken = mock(java.sql.Connection.class);
        when(broken.createStatement()).thenThrow(new java.sql.SQLException("connection reset"));
        assertThrows(com.onedata.auth.exception.ForbiddenException.class,
                () -> service.readableColumns(1L, broken, "sales", "orders"));
    }

}
