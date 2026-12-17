package com.onedata.portal.service.permission;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;


/**
 * Encrypt stored database credentials (space datasource account slots).
 * Without ODW_CREDENTIAL_KEY a built-in default key is used so upgrades work out of the box;
 * it is the same for every installation, so deployments should set their own key.
 */
@Slf4j
@Component
public class PermissionCredentialCipher {
    /** Built-in fallback (32 bytes, Base64). Changing it would make existing ciphertexts unreadable. */
    static final String DEFAULT_KEY = "b2R3LWRlZmF1bHQtY3JlZGVudGlhbC1rZXktdjEhISE=";
    private final String configuredKey;
    private final List<String> previousKeys = new ArrayList<>();

    public PermissionCredentialCipher(String configuredKey) {
        this(configuredKey, "");
    }

    /**
     * @param configuredKey current key; blank means the built-in default key
     * @param previous comma-separated older keys still accepted for decryption; the built-in default key is
     *     always accepted too, so moving from the default to an own key needs no extra setting
     */
    @Autowired
    public PermissionCredentialCipher(
            @Value("${odw.credentials.key:${ODW_CREDENTIAL_KEY:}}") String configuredKey,
            @Value("${odw.credentials.previous-keys:${ODW_CREDENTIAL_KEY_PREVIOUS:}}") String previous) {
        if (configuredKey == null || configuredKey.isBlank()) {
            log.warn("ODW_CREDENTIAL_KEY 未配置，数据库凭据使用内置默认密钥加密；建议配置自有密钥，配置后重启会自动改用新密钥重新加密");
            this.configuredKey = DEFAULT_KEY;
        } else {
            this.configuredKey = configuredKey.trim();
        }
        if (previous != null)
            for (String k : previous.split(","))
                if (!k.isBlank() && !k.trim().equals(this.configuredKey)) previousKeys.add(k.trim());
        if (!DEFAULT_KEY.equals(this.configuredKey) && !previousKeys.contains(DEFAULT_KEY)) previousKeys.add(DEFAULT_KEY);
    }

    private static SecretKeySpec key(String encoded) {
        try {
            byte[] key = Base64.getDecoder().decode(encoded);
            if (key.length != 32) throw new IllegalArgumentException();
            return new SecretKeySpec(key, "AES");
        } catch (RuntimeException e) {
            throw new IllegalStateException("ODW_CREDENTIAL_KEY 无效（须为32字节随机密钥的Base64），不能保存或读取数据库凭据");
        }
    }

    public String encrypt(String value) {
        SecretKeySpec key = key(configuredKey);
        try {
            byte[] iv = new byte[12]; new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            return "v1:" + Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted).array());
        } catch (Exception e) { throw new IllegalStateException("数据库凭据加密失败"); }
    }

    /** Decrypt with the current key, then each previous key. GCM authentication rejects a wrong key. */
    public String decrypt(String value) {
        SecretKeySpec current = key(configuredKey);
        String plain = tryDecrypt(current, value);
        if (plain != null) return plain;
        for (String k : previousKeys) {
            plain = tryDecrypt(key(k), value);
            if (plain != null) return plain;
        }
        throw new IllegalStateException("数据库凭据解密失败，请核对密钥；不会改用其他账号");
    }

    /** True when the ciphertext is already encrypted with the current key. */
    public boolean isCurrent(String value) {
        return tryDecrypt(key(configuredKey), value) != null;
    }

    private static String tryDecrypt(SecretKeySpec key, String value) {
        try {
            if (value == null || !value.startsWith("v1:")) return null;
            ByteBuffer bytes = ByteBuffer.wrap(Base64.getDecoder().decode(value.substring(3)));
            byte[] iv = new byte[12]; bytes.get(iv);
            byte[] encrypted = new byte[bytes.remaining()]; bytes.get(encrypted);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }
}
