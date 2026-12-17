package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.SpaceDatasourceAccount;
import com.onedata.portal.mapper.DorisClusterMapper;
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
    void movingFromDefaultToOwnKeyReencryptsWithoutSettingPrevious() {
        String oldCipher = new PermissionCredentialCipher("").encrypt("pw");
        PermissionCredentialCipher own = new PermissionCredentialCipher(OWN);
        assertEquals("pw", own.decrypt(oldCipher));
        assertFalse(own.isCurrent(oldCipher));
        SpaceDatasourceAccountMapper mapper = mock(SpaceDatasourceAccountMapper.class);
        DorisClusterMapper clusterMapper = mock(DorisClusterMapper.class);
        when(mapper.selectList(null)).thenReturn(List.of(row(oldCipher)));
        when(clusterMapper.selectList(null)).thenReturn(List.of());
        new CredentialKeyRotationRunner(mapper, clusterMapper, own).run(null);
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
        new CredentialKeyRotationRunner(mapper, clusterMapper, own).run(null);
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
        new CredentialKeyRotationRunner(mapper, clusterMapper, new PermissionCredentialCipher(next)).run(null);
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
        new CredentialKeyRotationRunner(mapper, clusterMapper, own).run(null);
        verify(clusterMapper, times(2)).update(isNull(), any());
    }
}
