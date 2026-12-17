package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.portal.entity.SpaceDatasourceAccount;
import com.onedata.portal.mapper.SpaceDatasourceAccountMapper;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * On startup, re-encrypt stored account slot passwords that were encrypted with a previous key
 * (ODW_CREDENTIAL_KEY_PREVIOUS or the built-in default) using the current key, so changing the key
 * never requires re-entering passwords.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CredentialKeyRotationRunner implements ApplicationRunner {
    private final SpaceDatasourceAccountMapper accounts;
    private final PermissionCredentialCipher cipher;

    @Override
    public void run(ApplicationArguments args) {
        int rotated = 0, failed = 0;
        for (SpaceDatasourceAccount a : accounts.selectList(null)) {
            try {
                if (cipher.isCurrent(a.getPasswordCipher())) continue;
                String fresh = cipher.encrypt(cipher.decrypt(a.getPasswordCipher()));
                accounts.update(null, Wrappers.<SpaceDatasourceAccount>update()
                        .eq("space_datasource_id", a.getSpaceDatasourceId())
                        .eq("role", a.getRole())
                        .set("password_cipher", fresh));
                rotated++;
            } catch (IllegalStateException e) {
                failed++;
            }
        }
        if (rotated > 0) log.info("已用当前 ODW_CREDENTIAL_KEY 重新加密 {} 个数据源账号密码", rotated);
        if (failed > 0)
            log.error("{} 个数据源账号密码无法用当前或旧密钥解密；请在 ODW_CREDENTIAL_KEY_PREVIOUS 配置原密钥后重启", failed);
    }
}
