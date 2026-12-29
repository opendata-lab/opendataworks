package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.SpaceDatasourceAccount;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.AlertChannelMapper;
import com.onedata.portal.mapper.SpaceDatasourceAccountMapper;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

class CredentialKeyRotationRunnerTest {
    private static final String OWN = Base64.getEncoder().encodeToString(new byte[32]);

    private static SpaceDatasourceAccount row(String cipherText) {
        SpaceDatasourceAccount a = new SpaceDatasourceAccount();
        a.setSpaceDatasourceId(1L);
        a.setRole("VIEWER");
        a.setPasswordCipher(cipherText);
        return a;
    }

    private static DorisCluster dorisCluster(Long id, String type, String username, String password) {
        DorisCluster c = new DorisCluster();
        c.setId(id);
        c.setSourceType(type);
        c.setUsername(username);
        c.setPassword(password);
        return c;
    }

    @Test
    void migrationAndRunnerClearDeletedCredentialsWithoutChangingEndpointIdentity() throws Exception {
        var clusters = mock(DorisClusterMapper.class);
        new CredentialKeyRotationRunner(mock(SpaceDatasourceAccountMapper.class), clusters,
                new PermissionCredentialCipher(""), mock(AlertChannelMapper.class)).run(null);
        verify(clusters).clearDeletedCredentials();
        var migration = java.nio.file.Files.readString(java.nio.file.Path.of(
                "../app/src/main/resources/db/migration/V75__space_credential_cleanup_and_query_identity.sql"));
        var cleanup = String.join(" ", DorisClusterMapper.class.getMethod("clearDeletedCredentials")
                .getAnnotation(org.apache.ibatis.annotations.Update.class).value());
        try (var db = java.sql.DriverManager.getConnection("jdbc:duckdb:"); var st = db.createStatement()) {
            st.execute("CREATE TABLE inspection_issue(id BIGINT)");
            st.execute("CREATE TABLE doris_cluster(fe_host VARCHAR, fe_port INTEGER, source_type VARCHAR, "
                    + "deleted INTEGER, password VARCHAR, connection_options VARCHAR)");
            st.execute("INSERT INTO doris_cluster VALUES ('live',9030,'DORIS',0,'keep','keep')");
            for (String sql : List.of(migration, cleanup)) {
                st.execute("INSERT INTO doris_cluster VALUES ('old',9031,'DORIS',1,'plain','secret')");
                st.execute(sql);
                var rows = st.executeQuery("SELECT * FROM doris_cluster ORDER BY deleted");
                assertTrue(rows.next());
                assertEquals("keep", rows.getString("password"));
                assertEquals("keep", rows.getString("connection_options"));
                assertTrue(rows.next());
                do {
                    assertEquals("old", rows.getString("fe_host"));
                    assertEquals(9031, rows.getInt("fe_port"));
                    assertEquals("DORIS", rows.getString("source_type"));
                    assertEquals("", rows.getString("password"));
                    assertNull(rows.getString("connection_options"));
                } while (rows.next());
            }
            st.execute("SELECT execution_user FROM inspection_issue");
        }
    }

    @Test
    void movingFromDefaultToOwnKeyReencryptsWithoutSettingPrevious() {
        String oldCipher = new PermissionCredentialCipher("").encrypt("pw");
        PermissionCredentialCipher own = new PermissionCredentialCipher(OWN);
        assertEquals("pw", own.decrypt(oldCipher));
        assertFalse(own.isCurrent(oldCipher));
        SpaceDatasourceAccountMapper mapper = mock(SpaceDatasourceAccountMapper.class);
        DorisClusterMapper clusterMapper = mock(DorisClusterMapper.class);
        when(mapper.selectList(null)).thenReturn(List.of(row(oldCipher)));
        when(clusterMapper.selectList(null)).thenReturn(List.of());
        new CredentialKeyRotationRunner(mapper, clusterMapper, own, mock(AlertChannelMapper.class)).run(null);
        verify(mapper).update(isNull(), any());
    }

    @Test
    void currentCiphertextIsLeftAlone() {
        PermissionCredentialCipher own = new PermissionCredentialCipher(OWN);
        SpaceDatasourceAccountMapper mapper = mock(SpaceDatasourceAccountMapper.class);
        DorisClusterMapper clusterMapper = mock(DorisClusterMapper.class);
        when(mapper.selectList(null)).thenReturn(List.of(row(own.encrypt("pw"))));
        when(clusterMapper.selectList(null)).thenReturn(List.of(
                dorisCluster(1L, "DORIS", "root", own.encrypt("pw"))));
        new CredentialKeyRotationRunner(mapper, clusterMapper, own, mock(AlertChannelMapper.class)).run(null);
        verify(mapper, never()).update(any(), any());
        verify(clusterMapper, never()).update(any(), any());
    }

    @Test
    void ownKeyToNewKeyNeedsPrevious() {
        byte[] other = new byte[32];
        other[0] = 1;
        String next = Base64.getEncoder().encodeToString(other);
        String oldCipher = new PermissionCredentialCipher(OWN).encrypt("pw");
        assertThrows(IllegalStateException.class, () -> new PermissionCredentialCipher(next).decrypt(oldCipher));
        assertEquals("pw", new PermissionCredentialCipher(next, OWN).decrypt(oldCipher));
        SpaceDatasourceAccountMapper mapper = mock(SpaceDatasourceAccountMapper.class);
        DorisClusterMapper clusterMapper = mock(DorisClusterMapper.class);
        when(mapper.selectList(null)).thenReturn(List.of(row(oldCipher)));
        when(clusterMapper.selectList(null)).thenReturn(List.of());
        new CredentialKeyRotationRunner(mapper, clusterMapper, new PermissionCredentialCipher(next), mock(AlertChannelMapper.class)).run(null);
        verify(mapper, never()).update(any(), any());
    }

    @Test
    void encryptsPlaintextAndReencryptsOldCiphertextOnDorisComputeSourcesOnly() {
        String oldCipher = new PermissionCredentialCipher("").encrypt("old-secret");
        PermissionCredentialCipher own = new PermissionCredentialCipher(OWN);
        SpaceDatasourceAccountMapper mapper = mock(SpaceDatasourceAccountMapper.class);
        DorisClusterMapper clusterMapper = mock(DorisClusterMapper.class);
        when(mapper.selectList(null)).thenReturn(List.of());
        when(clusterMapper.selectList(null)).thenReturn(List.of(
                dorisCluster(1L, "DORIS", "root", "plaintext-pwd"),
                dorisCluster(2L, "DORIS", "admin", oldCipher),
                dorisCluster(3L, "DORIS", "root", own.encrypt("current")),
                dorisCluster(4L, "MYSQL", "", "")));
        new CredentialKeyRotationRunner(mapper, clusterMapper, own, mock(AlertChannelMapper.class)).run(null);
        verify(clusterMapper, times(2)).update(isNull(), any());
    }
}
