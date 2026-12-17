package com.onedata.portal.service.permission;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class PermissionCredentialCipherTest {
    @Test void invalidConfigurationPreventsSpringStartup() {
        try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                    "test", Map.of("ODW_CREDENTIAL_KEY", "malformed")));
            context.register(PermissionCredentialCipher.class);
            var error = assertThrows(org.springframework.beans.factory.BeanCreationException.class, context::refresh);
            assertTrue(error.getMostSpecificCause().getMessage().contains("ODW_CREDENTIAL_KEY"));
        }
    }

    @Test void authenticatedEncryptionUsesDifferentNoncesAndRejectsTampering() {
        PermissionCredentialCipher cipher=new PermissionCredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
        String first=cipher.encrypt("secret"),second=cipher.encrypt("secret");
        assertNotEquals(first,second);assertEquals("secret",cipher.decrypt(first));
        byte[] bytes=Base64.getDecoder().decode(first.substring(3));bytes[bytes.length-1]^=1;
        assertThrows(IllegalStateException.class,()->cipher.decrypt("v1:"+Base64.getEncoder().encodeToString(bytes)));
    }
    @Test void missingOrWrongKeyNeverFallsBackToPlaintext() {
        PermissionCredentialCipher fallback=new PermissionCredentialCipher("");
        assertEquals("secret", fallback.decrypt(fallback.encrypt("secret")));
        assertEquals("secret", new PermissionCredentialCipher(PermissionCredentialCipher.DEFAULT_KEY).decrypt(fallback.encrypt("secret")));
        for (String invalid : List.of("not-a-key", "YQ==", "   ")) {
            var failure = assertThrows(IllegalStateException.class, () -> new PermissionCredentialCipher(invalid));
            assertTrue(failure.getMessage().contains("ODW_CREDENTIAL_KEY"));
        }
        PermissionCredentialCipher a=new PermissionCredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
        byte[] other=new byte[32];other[0]=1;
        assertThrows(IllegalStateException.class,()->new PermissionCredentialCipher(Base64.getEncoder().encodeToString(other)).decrypt(a.encrypt("secret")));
    }
}
