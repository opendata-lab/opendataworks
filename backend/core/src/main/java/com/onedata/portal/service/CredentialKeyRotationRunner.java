package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.AlertChannel;
import com.onedata.portal.mapper.AlertChannelMapper;
import com.onedata.portal.entity.SpaceDatasourceAccount;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.SpaceDatasourceAccountMapper;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * On startup, encrypt legacy plaintext platform passwords on Doris compute sources and re-encrypt
 * stored credentials (space accounts, Doris platform passwords and alert channel targets)
 * encrypted with a previous key using the current key.
 */
@Slf4j
@Component
@Order(10)
@RequiredArgsConstructor
public class CredentialKeyRotationRunner implements ApplicationRunner {
    private final SpaceDatasourceAccountMapper accounts;
    private final DorisClusterMapper clusters;
    private final PermissionCredentialCipher cipher;
    private final AlertChannelMapper channels;

    @Override
    public void run(ApplicationArguments args) {
        clusters.clearDeletedCredentials();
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
        int clusterRotated = 0, clusterFailed = 0;
        for (DorisCluster c : clusters.selectList(null)) {
            if (!"DORIS".equalsIgnoreCase(DatasourceAdapterRegistry.normalize(c.getSourceType()))) continue;
            String stored = c.getPassword();
            if (stored == null) continue;
            if (!stored.startsWith("v1:") && !StringUtils.hasText(c.getUsername()) && stored.isEmpty()) continue;
            try {
                String fresh;
                if (!stored.startsWith("v1:")) {
                    fresh = cipher.encrypt(stored);
                } else if (cipher.isCurrent(stored)) {
                    continue;
                } else {
                    fresh = cipher.encrypt(cipher.decrypt(stored));
                }
                clusters.update(null, Wrappers.<DorisCluster>update()
                        .eq("id", c.getId())
                        .set("password", fresh));
                clusterRotated++;
            } catch (IllegalStateException e) {
                clusterFailed++;
            }
        }
        int channelRotated = 0, channelFailed = 0;
        for (AlertChannel channel : channels.selectList(null)) {
            String stored = channel.getTargetCipher();
            try {
                if (!cipher.isCurrent(stored)) {
                    channelRotated += channels.update(null, Wrappers.<AlertChannel>update()
                            .eq("id", channel.getId()).eq("target_cipher", stored)
                            .set("target_cipher", cipher.encrypt(cipher.decrypt(stored))));
                }
            } catch (IllegalStateException e) { channelFailed++; }
        }
        if (channelRotated > 0) log.info("已用当前 ODW_CREDENTIAL_KEY 重新加密 {} 个告警通道", channelRotated);
        if (channelFailed > 0) log.error("{} 个告警通道无法解密，请核对 ODW_CREDENTIAL_KEY_PREVIOUS", channelFailed);
        if (rotated > 0) log.info("已用当前 ODW_CREDENTIAL_KEY 重新加密 {} 个数据源账号密码", rotated);
        if (clusterRotated > 0) log.info("已用当前 ODW_CREDENTIAL_KEY 加密或重新加密 {} 个计算源平台账号密码", clusterRotated);
        if (failed + clusterFailed > 0)
            log.error("{} 个数据库凭据无法用当前或旧密钥解密；请在 ODW_CREDENTIAL_KEY_PREVIOUS 配置原密钥后重启",
                    failed + clusterFailed);
    }
}
