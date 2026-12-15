package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.portal.entity.DatasourceSubjectAccount;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.mapper.DatasourceSubjectAccountMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.service.datasource.core.DatasourceConnectionFactory;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DatasourceSubjectAccessServiceTest {
    private final com.onedata.portal.mapper.DataTableMapper tables =
            mock(com.onedata.portal.mapper.DataTableMapper.class);
    private final DatasourceSubjectAccountMapper accounts =
            mock(DatasourceSubjectAccountMapper.class);
    private final DorisClusterMapper clusters = mock(DorisClusterMapper.class);
    private final SysUserMapper users = mock(SysUserMapper.class);
    private final DatasourceConnectionFactory factory = mock(DatasourceConnectionFactory.class);
    private final com.onedata.portal.mapper.DatasourceAccessPermissionMapper permissions =
            mock(com.onedata.portal.mapper.DatasourceAccessPermissionMapper.class);
    private final com.onedata.portal.service.permission.PermissionCredentialCipher cipher =
            new com.onedata.portal.service.permission.PermissionCredentialCipher(
                    java.util.Base64.getEncoder().encodeToString(new byte[32]));
    private final DatasourceSubjectAccessService service =
            new DatasourceSubjectAccessService(
                    tables,
                    accounts,
                    clusters,
                    users,
                    factory,
                    permissions,
                    cipher,
                    DatasourceAdapterFixtures.registry(
                            new com.onedata.portal.config.DatasourceJdbcProperties()));

    @BeforeEach
    void metadata() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), SysUser.class);
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                DatasourceSubjectAccount.class);
        SysUser serviceUser = user();
        serviceUser.setId(19L);
        serviceUser.setAccountType("SERVICE");
        when(users.selectById(19L)).thenReturn(serviceUser);
    }

    @AfterEach
    void clear() {
        PrincipalContextHolder.clear();
    }

    @Test
    void studioUsesPlatformIdAndRejectsAnonymous() {
        when(users.selectById("17")).thenReturn(user());
        PrincipalContextHolder.setContext(new CurrentPrincipal("17", "alice", "admin", "local"));
        assertEquals("17", service.currentUserId());
        PrincipalContextHolder.setContext(
                new CurrentPrincipal("17", "alice", "admin", "anonymous"));
        assertThrows(IllegalArgumentException.class, service::currentUserId);
    }

    @Test
    void missingMappingDoesNotOpenAnyConnection() throws Exception {
        DorisCluster cluster = new DorisCluster();
        when(clusters.selectById(1L)).thenReturn(cluster);
        assertThrows(
                IllegalArgumentException.class,
                () -> service.open(1L, "SERVICE", "19", "sales", true));
        verify(factory, never()).open(any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void managedConnectionDecryptsOnlyAtTheConnectionBoundary() throws Exception {
        DorisCluster cluster = new DorisCluster();
        cluster.setSourceType("MYSQL");
        when(clusters.selectById(1L)).thenReturn(cluster);
        DatasourceSubjectAccount account = new DatasourceSubjectAccount();
        account.setUsername("odw_managed");
        account.setManaged(true);
        account.setPassword(cipher.encrypt("private-native-password"));
        when(accounts.selectOne(any())).thenReturn(account);
        service.open(1L, "SERVICE", "19", "sales", true);
        verify(factory)
                .open(
                        eq("MYSQL"),
                        any(),
                        eq("sales"),
                        eq("odw_managed"),
                        eq("private-native-password"),
                        eq(true));
        assertFalse(
                new com.fasterxml.jackson.databind.ObjectMapper()
                        .writeValueAsString(account)
                        .contains("password"));
    }

    @Test
    void invalidManagedCiphertextNeverOpensAConnection() throws Exception {
        when(clusters.selectById(1L)).thenReturn(new DorisCluster());
        DatasourceSubjectAccount account = new DatasourceSubjectAccount();
        account.setManaged(true);
        account.setPassword("not-an-envelope");
        when(accounts.selectOne(any())).thenReturn(account);
        assertThrows(
                IllegalStateException.class,
                () -> service.open(1L, "SERVICE", "19", "sales", true));
        verifyNoInteractions(factory);
    }

    @Test
    void existingExternalPasswordIsNeverInterpretedAsCiphertext() throws Exception {
        DorisCluster cluster = new DorisCluster();
        cluster.setSourceType("MYSQL");
        when(clusters.selectById(1L)).thenReturn(cluster);
        DatasourceSubjectAccount account = new DatasourceSubjectAccount();
        account.setUsername("legacy");
        account.setPassword("v1:external-plaintext-password");
        when(accounts.selectOne(any())).thenReturn(account);
        service.open(1L, "SERVICE", "19", "sales", true);
        verify(factory)
                .open(
                        eq("MYSQL"),
                        any(),
                        eq("sales"),
                        eq("legacy"),
                        eq("v1:external-plaintext-password"),
                        eq(true));
    }

    private SysUser user() {
        SysUser user = new SysUser();
        user.setId(17L);
        user.setEnabled(true);
        return user;
    }

    @Test
    void reportedUserNeverAffectsServiceTokenAccess() {
        DorisCluster source = new DorisCluster();
        source.setId(1L);
        source.setSourceType("MYSQL");
        when(clusters.selectById(1L)).thenReturn(source);
        when(accounts.selectOne(any()))
                .thenAnswer(
                        call -> {
                            LambdaQueryWrapper<?> query = call.getArgument(0);
                            query.getSqlSegment();
                            return query.getParamNameValuePairs().containsValue("19")
                                    ? new DatasourceSubjectAccount()
                                    : null;
                        });
        for (String reported : new String[] {null, "local:alice", "local:admin", "oa:unknown"}) {
            PrincipalContextHolder.setContext(CurrentPrincipal.service(19L, "agent_x", reported));
            assertEquals(1L, service.resolveClusterDatasource(1L, "demo", null, "test").getClusterId());
        }
        verify(users, org.mockito.Mockito.never()).selectOne(any());
        verifyNoInteractions(factory);
    }

    @Test
    void executeAsPrincipalCarriesDriverErrorAndPermissionMessage() throws Exception {
        DorisCluster doris = new DorisCluster();
        doris.setId(1L);
        doris.setSourceType("DORIS");
        when(clusters.selectById(1L)).thenReturn(doris);
        DatasourceSubjectAccount account = new DatasourceSubjectAccount();
        account.setUsername("odw_m_19");
        account.setPassword("pwd");
        account.setManaged(false);
        when(accounts.selectOne(any())).thenReturn(account);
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
        DatasourceSubjectAccount account = new DatasourceSubjectAccount();
        account.setUsername("odw_m_19");
        account.setPassword("pwd");
        account.setManaged(false);
        when(accounts.selectOne(any())).thenReturn(account);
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
    void resolveDatasourceIgnoresDeletedClusterSharingSameDatabase() {
        DorisCluster active = new DorisCluster();
        active.setId(2L);
        active.setClusterName("active-mysql");
        active.setSourceType("MYSQL");
        when(tables.selectActiveClusterIdsByDbName("sales")).thenReturn(java.util.List.of(1L, 2L));
        when(clusters.selectById(1L)).thenReturn(null);
        when(clusters.selectById(2L)).thenReturn(active);
        when(accounts.selectOne(any())).thenReturn(new DatasourceSubjectAccount());

        CurrentPrincipal p = CurrentPrincipal.service(19L, "agent_sales", null);
        PrincipalContextHolder.setContext(p);
        PrincipalContextHolder.cached(
                java.util.List.of(1L, p.getSubjectId(), p.getAccountType()),
                () -> java.util.Map.of("sales\u0000orders", java.util.Set.of("id")));
        PrincipalContextHolder.cached(
                java.util.List.of(2L, p.getSubjectId(), p.getAccountType()),
                () -> java.util.Map.of("sales\u0000orders", java.util.Set.of("id")));

        var resolved = service.resolveDatasource("sales", null);
        assertEquals(2L, resolved.getClusterId());
        assertEquals("active-mysql", resolved.getClusterName());
    }
}
