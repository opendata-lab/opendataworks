package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

import com.onedata.portal.entity.SpaceDatasourceAccount;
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

    @Test
    void movingFromDefaultToOwnKeyReencryptsWithoutSettingPrevious() {
        String oldCipher = new PermissionCredentialCipher("").encrypt("pw");
        PermissionCredentialCipher own = new PermissionCredentialCipher(OWN);
        assertEquals("pw", own.decrypt(oldCipher));
        assertFalse(own.isCurrent(oldCipher));
        SpaceDatasourceAccountMapper mapper = mock(SpaceDatasourceAccountMapper.class);
        when(mapper.selectList(null)).thenReturn(List.of(row(oldCipher)));
        new CredentialKeyRotationRunner(mapper, own).run(null);
        verify(mapper).update(isNull(), any());
    }

    @Test
    void currentCiphertextIsLeftAlone() {
        PermissionCredentialCipher own = new PermissionCredentialCipher(OWN);
        SpaceDatasourceAccountMapper mapper = mock(SpaceDatasourceAccountMapper.class);
        when(mapper.selectList(null)).thenReturn(List.of(row(own.encrypt("pw"))));
        new CredentialKeyRotationRunner(mapper, own).run(null);
        verify(mapper, never()).update(any(), any());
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
        when(mapper.selectList(null)).thenReturn(List.of(row(oldCipher)));
        new CredentialKeyRotationRunner(mapper, new PermissionCredentialCipher(next)).run(null);
        verify(mapper, never()).update(any(), any());
    }
}
