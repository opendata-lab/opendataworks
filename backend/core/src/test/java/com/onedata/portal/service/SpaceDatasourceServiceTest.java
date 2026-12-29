package com.onedata.portal.service;

import static com.onedata.portal.service.permission.PermissionInspectionJdbc.result;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.config.DatasourceJdbcProperties;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.SpaceDatasourceService.*;
import com.onedata.portal.service.datasource.core.DatasourceConnectionFactory;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import com.onedata.portal.service.permission.PermissionInspectionJdbc;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class SpaceDatasourceServiceTest {
    private final SpaceAccessService access = mock(SpaceAccessService.class);
    private final SpaceDatasourceMapper sources = mock(SpaceDatasourceMapper.class);
    private final SpaceDatasourceAccountMapper accounts = mock(SpaceDatasourceAccountMapper.class);
    private final DorisClusterService clusters = mock(DorisClusterService.class);
    private final DatasourceConnectionFactory connections = mock(DatasourceConnectionFactory.class);
    private final PermissionCredentialCipher cipher = new PermissionCredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
    private final java.util.List<Object> published = new java.util.ArrayList<>();
    private final SpaceDatasourceService service = new SpaceDatasourceService(access, sources, accounts, clusters,
            DatasourceAdapterFixtures.registry(new DatasourceJdbcProperties()), connections, cipher, published::add);

    private Request request(String type, String password, boolean shared) {
        return request(type, password, shared, null);
    }

    private Request request(String type, String password, boolean shared, String defaultDatabase) {
        var logins = new LinkedHashMap<String, Login>();
        for (String role : List.of("ADMIN", "DEVELOPER", "VIEWER", "SCHEDULER"))
            logins.put(role, new Login(shared ? "one" : role, password));
        if ("DORIS".equals(type)) {
            return new Request(7L, "sales", type, null, null, null, Map.of(), 1, "active", logins, defaultDatabase);
        }
        return new Request(null, "sales", type, "db", 9030, "warehouse", Map.of(), 1, "active", logins, defaultDatabase);
    }

    private DorisCluster dorisComputeSource(Long id) {
        var compute = new DorisCluster();
        compute.setId(id);
        compute.setClusterName("prod-doris");
        compute.setSourceType("DORIS");
        compute.setFeHost("db");
        compute.setFePort(9030);
        compute.setUsername("platform_root");
        compute.setPassword("global-secret");
        compute.setStatus("active");
        return compute;
    }

    private void sessions(String engine, String viewerGrants) throws SQLException {
        when(connections.open(eq(engine), any(), isNull(), anyString(), anyString(), eq(false))).thenAnswer(call -> {
            String user = call.getArgument(3);
            return new PermissionInspectionJdbc(sql -> {
                if ("POSTGRESQL".equals(engine)) {
                    assertEquals("SELECT current_user AS identity", sql);
                    return result(new String[]{"identity"}, new Object[]{user});
                }
                if (sql.startsWith("SELECT CURRENT_USER()"))
                    return result(new String[]{"identity"}, new Object[]{"'" + user + "'@'%'"});
                boolean doris = "DORIS".equals(engine);
                assertEquals(doris ? "SHOW GRANTS" : "SHOW GRANTS FOR CURRENT_USER", sql);
                if (viewerGrants == null) throw new IllegalStateException("denied");
                if (doris) return result(new String[]{"Password", "DatabasePrivs", "TablePrivs"},
                        new Object[]{"LOAD_PRIV", "VIEWER".equals(user) ? viewerGrants : "internal.sales: Select_priv",
                                "internal.sales.load_priv: Select_priv"});
                return result(new String[]{"Grants for reader"},
                        new Object[]{"VIEWER".equals(user) ? viewerGrants : "GRANT ALL PRIVILEGES ON *.* TO 'a'@'%'"});
            }).connection;
        });
    }

    @Test void savesVerifiedCiphertextsWithStructuredWarningsAndReusesOnlyUnchangedSlots() throws Exception {
        sessions("DORIS", "internal.default_cluster:sales.*: Select_priv Load_priv ; internal.dim: Select_priv");
        var endpoint = dorisComputeSource(7L);
        when(clusters.endpoint(7L)).thenReturn(endpoint);
        when(sources.insert(any(SpaceDatasource.class))).thenAnswer(call -> {
            call.getArgument(0, SpaceDatasource.class).setId(42L);
            return 1;
        });
        var saved = service.save(1L, null, request("DORIS", "secret", false));
        assertFalse(saved.roIsolated());
        assertTrue(saved.warnings().stream().anyMatch(s -> s.contains("sales") && s.contains("LOAD_PRIV")));
        assertTrue(saved.warnings().stream().anyMatch(s -> s.contains("开发") && s.contains("未见")));
        assertTrue(saved.warnings().stream().anyMatch(s -> s.contains("调度账号") && s.contains("未见")));
        assertTrue(published.stream().anyMatch(e -> e instanceof SpaceDatasourceSavedEvent se && Long.valueOf(42L).equals(se.spaceDatasourceId())));
        var row = ArgumentCaptor.forClass(SpaceDatasource.class);
        verify(sources).insert(row.capture());
        verify(sources).clearDefault(1L);
        assertEquals(1L, row.getValue().getSpaceId());
        assertEquals(7L, row.getValue().getClusterId());
        var slots = ArgumentCaptor.forClass(SpaceDatasourceAccount.class);
        verify(accounts, times(4)).insert(slots.capture());
        for (var slot : slots.getAllValues()) {
            assertEquals(slot.getRole(), slot.getUsername());
            assertEquals(42L, slot.getSpaceDatasourceId());
            assertEquals("%", slot.getHost());
            assertEquals("secret", cipher.decrypt(slot.getPasswordCipher()));
        }
        when(sources.selectById(42L)).thenReturn(row.getValue());
        when(accounts.selectList(any())).thenReturn(slots.getAllValues());
        var view = service.get(1L, 42L);
        assertEquals("prod-doris", view.computeSourceName());
        assertNull(view.feHost());
        assertNull(view.fePort());
        String json = new ObjectMapper().writeValueAsString(view);
        assertTrue(json.contains("VIEWER"));
        assertTrue(json.contains("SCHEDULER"));
        assertFalse(json.contains("secret") || json.contains("password") || json.contains("v1:"));

        clearInvocations(connections);
        var otherCompute = dorisComputeSource(8L);
        when(clusters.endpoint(8L)).thenReturn(otherCompute);
        var logins = new LinkedHashMap<String, Login>();
        for (String role : List.of("ADMIN", "DEVELOPER", "VIEWER", "SCHEDULER")) logins.put(role, new Login(role, ""));
        assertThrows(IllegalArgumentException.class, () -> service.save(1L, 42L,
                new Request(8L, "sales", "DORIS", null, null, null, Map.of(), 1, "active", logins, null)));
        verifyNoInteractions(connections);
        verify(clusters).ensureNoTaskReferences(1L, 7L, "sales", 42L);
        when(access.spaceNames()).thenReturn(Map.of(1L, "交易"));
        var audit = new OperationAuditService(null, null, null, null, null, null)
                .openSystem("DATASOURCE", "DATASOURCE_UPDATE", "SPACE_DATASOURCE");
        try {
            service.save(1L, 42L, request("DORIS", "", false));
            verify(connections, times(4)).open(anyString(), any(), isNull(), anyString(), eq("secret"), eq(false));
            verify(sources).updateById(any(SpaceDatasource.class));
            assertTrue(audit.changes().isEmpty());
            service.save(1L, 42L, request("DORIS", "SENTINEL", false));
            assertEquals("交易", audit.spaceName());
            assertEquals("sales", audit.objectName());
            assertEquals("42", audit.objectId());
            assertEquals(List.of(new OperationAuditContext.Change("credentials", null, "凭据已变更")), audit.changes());
            assertTrue(audit.summary().isEmpty());
        } finally { OperationAuditContext.clear(); }
    }

    @Test void savesTrimsAndClearsDefaultDatabaseAndExposesItInView() throws Exception {
        sessions("DORIS", "internal.sales: Select_priv");
        when(clusters.endpoint(7L)).thenReturn(dorisComputeSource(7L));
        when(sources.insert(any(SpaceDatasource.class))).thenAnswer(call -> {
            call.getArgument(0, SpaceDatasource.class).setId(42L);
            return 1;
        });

        service.save(1L, null, request("DORIS", "secret", false, "  sales_dw  "));
        var insertCaptor = ArgumentCaptor.forClass(SpaceDatasource.class);
        verify(sources).insert(insertCaptor.capture());
        assertEquals("sales_dw", insertCaptor.getValue().getDefaultDatabase());

        when(sources.selectById(42L)).thenReturn(insertCaptor.getValue());
        var view = service.get(1L, 42L);
        assertEquals("sales_dw", view.defaultDatabase());

        service.save(1L, 42L, request("DORIS", "secret", false, "   "));
        var updateCaptor = ArgumentCaptor.forClass(SpaceDatasource.class);
        verify(sources).updateById(updateCaptor.capture());
        assertNull(updateCaptor.getValue().getDefaultDatabase());
    }

    @Test void schedulerAccountIsRequiredAndMissingSlotIsRejected() {
        var logins = new LinkedHashMap<String, Login>();
        for (String role : List.of("ADMIN", "DEVELOPER", "VIEWER")) logins.put(role, new Login(role, "pwd"));
        var ex = assertThrows(IllegalArgumentException.class, () -> service.save(1L, null,
                new Request(7L, "sales", "DORIS", null, null, null, Map.of(), 0, "active", logins, null)));
        assertTrue(ex.getMessage().contains("调度"));
        verifyNoInteractions(connections, accounts);
    }

    @Test void dorisRequiresComputeSourceClusterIdAndRejectsAddressFields() {
        var logins = new LinkedHashMap<String, Login>();
        for (String role : List.of("ADMIN", "DEVELOPER", "VIEWER", "SCHEDULER")) logins.put(role, new Login(role, "pwd"));
        // Rejects host/port on Doris
        assertThrows(IllegalArgumentException.class, () -> service.save(1L, null,
                new Request(7L, "sales", "DORIS", "10.0.0.1", 9030, null, Map.of(), 0, "active", logins, null)));
        // Rejects missing clusterId on Doris
        assertThrows(IllegalArgumentException.class, () -> service.save(1L, null,
                new Request(null, "sales", "DORIS", null, null, null, Map.of(), 0, "active", logins, null)));
        // Rejects non-Doris endpoint ID
        var mysql = new DorisCluster();
        mysql.setId(9L);
        mysql.setSourceType("MYSQL");
        when(clusters.endpoint(9L)).thenReturn(mysql);
        assertThrows(IllegalArgumentException.class, () -> service.save(1L, null,
                new Request(9L, "sales", "DORIS", null, null, null, Map.of(), 0, "active", logins, null)));
        verifyNoInteractions(connections, accounts);
    }

    @Test void mysqlParsesPrivilegeListsNotTableNamesAndUnreadableGrantsAreOnlyWarnings() throws Exception {
        sessions("MYSQL", "GRANT SELECT ON `drop`.`insert` TO 'delete'@'%'");
        var read = service.save(1L, null, request("MYSQL", "pwd", false));
        assertTrue(read.roIsolated());
        assertTrue(read.warnings().isEmpty());
        sessions("MYSQL", "GRANT SELECT, INSERT (`x`, `y`), UPDATE ON `sales`.`orders` TO 'v'@'%'");
        var write = service.save(1L, null, request("MYSQL", "pwd", false));
        assertFalse(write.roIsolated());
        assertTrue(write.warnings().get(0).contains("INSERT"));
        sessions("MYSQL", null);
        var unknown = service.save(1L, null, request("MYSQL", "pwd", false));
        assertTrue(unknown.warnings().stream().allMatch(s -> s.contains("无法判断")));
        assertEquals(4, unknown.warnings().size());
    }

    @Test void newMysqlSourceIsCollectedNowAndDaily() throws Exception {
        sessions("MYSQL", "GRANT SELECT ON `sales`.* TO 'v'@'%'");
        service.save(1L, null, request("MYSQL", "pwd", false));
        var row = org.mockito.ArgumentCaptor.forClass(com.onedata.portal.entity.SpaceDatasource.class);
        verify(sources).insert(row.capture());
        assertEquals(1, row.getValue().getAutoSync());
        assertEquals("0 0 2 * * ?", row.getValue().getSyncCron());
        assertEquals(1, published.stream().filter(e -> e instanceof MetadataRefresh).count());
    }

    @Test void threeIdenticalLoginsWarnEvenWithoutWriteGrantsAndDropOnlyOnce() throws Exception {
        sessions("DORIS", "internal.sales: Select_priv");
        var endpoint = dorisComputeSource(7L);
        when(clusters.endpoint(7L)).thenReturn(endpoint);
        var saved = service.save(1L, null, request("DORIS", "pwd", true));
        assertFalse(saved.roIsolated());
        assertTrue(saved.warnings().stream().anyMatch(s -> s.contains("同") || s.contains("均为")));
        var slots = ArgumentCaptor.forClass(SpaceDatasourceAccount.class);
        verify(accounts, times(4)).insert(slots.capture());
        when(accounts.selectList(any())).thenReturn(slots.getAllValues());
        var row = new SpaceDatasource();
        row.setSpaceId(1L);
        row.setClusterId(7L);
        row.setName("sales");
        when(sources.selectById(42L)).thenReturn(row);
        assertEquals("DROP USER 'one'@'%';", service.delete(1L, 42L));
        verify(sources).deleteById(42L);
        sessions("POSTGRESQL", null);
        assertTrue(service.save(1L, null, request("POSTGRESQL", "pwd", false)).warnings().isEmpty());
    }

    @Test void lastPasswordFailureAndUnexpectedIdentityRejectBeforeAnyWrites() throws Exception {
        sessions("DORIS", "internal.sales: Select_priv");
        when(clusters.endpoint(7L)).thenReturn(dorisComputeSource(7L));
        var prior = new SpaceDatasource();
        prior.setSpaceId(1L);
        prior.setClusterId(7L);
        when(sources.selectById(42L)).thenReturn(prior);
        doThrow(new SQLException("secret")).when(connections)
                .open(anyString(), any(), isNull(), eq("VIEWER"), anyString(), eq(false));
        var error = assertThrows(IllegalArgumentException.class,
                () -> service.save(1L, 42L, request("DORIS", "secret", false)));
        assertTrue(error.getMessage().contains("只读账号"));
        assertFalse(error.getMessage().contains("secret"));
        var wrong = new PermissionInspectionJdbc(sql -> result(new String[]{"identity"}, new Object[]{"other@%"}));
        doReturn(wrong.connection).when(connections).open(anyString(), any(), isNull(), anyString(), anyString(), eq(false));
        assertThrows(IllegalArgumentException.class, () -> service.save(1L, null, request("DORIS", "pwd", false)));
        verify(accounts, never()).insert(any(SpaceDatasourceAccount.class));
        verify(accounts, never()).delete(any());
        verify(sources, never()).updateById(any(SpaceDatasource.class));
        verify(sources, never()).clearDefault(anyLong());
        verify(clusters, never()).reuseOrInsertEndpoint(any());
    }

    @Test void accountScriptGrantsEachValidatedDatabaseAndKeepsDrawerPasswords() {
        var request = new SpaceDatasourceService.AccountSqlRequest(List.of(" sales_dw ", "ads_sales", "sales_dw"), "odw_sales", null);
        var template = service.accountSql(1L, "DORIS", request);
        assertEquals(4, template.accounts().size());
        assertEquals("odw_sales_sched", template.accounts().get("SCHEDULER").username());
        assertEquals("odw_sales_ro", template.accounts().get("VIEWER").username());
        assertTrue(template.sql().contains("GRANT SELECT_PRIV, LOAD_PRIV, CREATE_PRIV, ALTER_PRIV, DROP_PRIV ON `internal`.`sales_dw`.* TO"));
        assertTrue(template.sql().contains("GRANT SELECT_PRIV ON `internal`.`ads_sales`.* TO"));
        assertEquals(4, template.sql().split("CREATE USER", -1).length - 1);
        assertEquals(8, template.sql().split("\nGRANT ", -1).length - 1);
        assertFalse(template.sql().contains("<库>"));
        assertFalse(template.sql().contains("GRANT_PRIV"));
        assertFalse(template.toString().contains(template.accounts().get("ADMIN").password()));

        // 同一次抽屉里改库名或前缀时，带回已生成的密码就不会换密码
        var passwords = new LinkedHashMap<String, String>();
        template.accounts().forEach((role, login) -> passwords.put(role, login.password()));
        var again = service.accountSql(1L, "DORIS", new SpaceDatasourceService.AccountSqlRequest(List.of("sales_dw"), "odw_sales", passwords));
        assertEquals(template.accounts(), again.accounts());
        var fresh = service.accountSql(1L, "DORIS", request);
        assertNotEquals(template.accounts().get("ADMIN").password(), fresh.accounts().get("ADMIN").password());
        verifyNoInteractions(sources, accounts, connections);
    }

    @Test void accountScriptRejectsNonIdentifierNamesAndOtherTypes() {
        assertThrows(IllegalArgumentException.class, () -> service.accountSql(1L, "DORIS",
                new SpaceDatasourceService.AccountSqlRequest(List.of("sales`; DROP DATABASE x; --"), "odw_sales", null)));
        assertThrows(IllegalArgumentException.class, () -> service.accountSql(1L, "DORIS",
                new SpaceDatasourceService.AccountSqlRequest(List.of(), "odw_sales", null)));
        assertThrows(IllegalArgumentException.class, () -> service.accountSql(1L, "DORIS",
                new SpaceDatasourceService.AccountSqlRequest(List.of("sales_dw"), "9bad", null)));
        assertThrows(IllegalArgumentException.class, () -> service.accountSql(1L, "MYSQL",
                new SpaceDatasourceService.AccountSqlRequest(List.of("sales_dw"), "odw_sales", null)));
    }

    @Test void blankSyncUsernameIsNotSavedWhenBatchSyncIsOff() throws Exception {
        sessions("DORIS", "internal.sales: Select_priv");
        when(clusters.endpoint(7L)).thenReturn(dorisComputeSource(7L));
        when(sources.insert(any(SpaceDatasource.class))).thenAnswer(call -> {
            call.getArgument(0, SpaceDatasource.class).setId(43L);
            return 1;
        });
        var base = request("DORIS", "secret", false);
        var off = new Request(base.clusterId(), base.clusterName(), base.sourceType(), null, null, null,
                Map.of("syncUsername", "  "), 1, "active", base.accounts(), null);
        service.save(1L, null, off);
        var captor = ArgumentCaptor.forClass(SpaceDatasource.class);
        verify(sources).insert(captor.capture());
        assertFalse(captor.getValue().getConnectionOptions().containsKey("syncUsername"));

        var on = new Request(base.clusterId(), base.clusterName(), base.sourceType(), null, null, null,
                Map.of("syncUsername", " odw_sync "), 1, "active", base.accounts(), null);
        when(sources.selectById(43L)).thenReturn(captor.getValue());
        service.save(1L, 43L, on);
        var update = ArgumentCaptor.forClass(SpaceDatasource.class);
        verify(sources).updateById(update.capture());
        assertEquals("odw_sync", update.getValue().getConnectionOptions().get("syncUsername"));
    }

    @Test
    void roIsolationEventsEmitOnCreateAndReBreakButNotOnRepeatedUnisolatedSave() throws SQLException {
        when(clusters.endpoint(7L)).thenReturn(dorisComputeSource(7L));
        sessions("DORIS", "GRANT SELECT_PRIV, LOAD_PRIV ON `internal`.`db`.* TO 'VIEWER'@'%'");
        doAnswer(inv -> {
            ((SpaceDatasource) inv.getArgument(0)).setId(42L);
            return 1;
        }).when(sources).insert(any(SpaceDatasource.class));

        // 1. Create unisolated -> publishes SpaceDatasourceRoUnisolatedEvent
        published.clear();
        var created = service.save(1L, null, request("DORIS", "pwd", true));
        assertFalse(created.roIsolated());
        var roEvents = published.stream()
                .filter(e -> e instanceof com.onedata.portal.dto.portal.NotificationModels.SpaceDatasourceRoUnisolatedEvent)
                .map(e -> (com.onedata.portal.dto.portal.NotificationModels.SpaceDatasourceRoUnisolatedEvent) e)
                .toList();
        assertEquals(1, roEvents.size());
        java.time.LocalDateTime firstSince = roEvents.get(0).since();

        // 2. Repeated save while still unisolated -> preserves since, does NOT publish new RO event
        SpaceDatasource existing = new SpaceDatasource();
        existing.setId(42L); existing.setSpaceId(1L); existing.setClusterId(7L);
        existing.setRoIsolated(false); existing.setRoUnisolatedSince(firstSince);
        when(sources.selectById(42L)).thenReturn(existing);
        published.clear();
        service.save(1L, 42L, request("DORIS", "pwd", true));
        assertTrue(published.stream().noneMatch(e -> e instanceof com.onedata.portal.dto.portal.NotificationModels.SpaceDatasourceRoUnisolatedEvent));
        verify(sources).updateRoIsolationState(eq(42L), eq(0), eq(firstSince));

        // 3. Re-break from true -> false -> emits new event
        existing.setRoIsolated(true); existing.setRoUnisolatedSince(null);
        published.clear();
        service.save(1L, 42L, request("DORIS", "pwd", true));
        assertEquals(1, published.stream()
                .filter(e -> e instanceof com.onedata.portal.dto.portal.NotificationModels.SpaceDatasourceRoUnisolatedEvent).count());

        // 4. Publish failure on RO event never fails save
        var failing = new SpaceDatasourceService(access, sources, accounts, clusters,
                DatasourceAdapterFixtures.registry(new DatasourceJdbcProperties()), connections, cipher, e -> {
            if (e instanceof com.onedata.portal.dto.portal.NotificationModels.SpaceDatasourceRoUnisolatedEvent) {
                throw new RuntimeException("bus down");
            }
        });
        assertDoesNotThrow(() -> failing.save(1L, 42L, request("DORIS", "pwd", true)));
    }
}
