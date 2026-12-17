package com.onedata.auth.user;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.exception.ForbiddenException;

import lombok.RequiredArgsConstructor;

import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;

/**
 * Resolves or auto-provisions the reported user for authenticated MCP service-token calls.
 *
 * <p>Disabled users, soft-deleted users, and service accounts are rejected with 403 and never
 * recreated or downgraded to the calling service account. Auto-created users are enabled USER
 * accounts with platform role {@code user}, empty password, {@code auth_source = "mcp"}, no OAuth
 * identity binding, and no space memberships.
 */
@RequiredArgsConstructor
public class McpUserProvisioner {

    private final SysUserMapper sysUserMapper;

    public SysUser resolveOrCreate(String rawUsername, String rawDisplayName) {
        String username = rawUsername == null ? "" : rawUsername.trim();
        if (!UserProvisioningSupport.isValidUsername(username)) {
            throw new IllegalArgumentException("X-Agent-User-Id 格式不合法");
        }
        SysUser existing = sysUserMapper.findAllByUsername(username);
        if (existing != null) {
            return validateExisting(existing, username);
        }

        LocalDateTime now = LocalDateTime.now();
        String nickname = UserProvisioningSupport.normalizeNickname(rawDisplayName, username);
        SysUser created =
                UserProvisioningSupport.newUser(
                        username, nickname, null, CurrentPrincipal.AUTH_SOURCE_MCP, now, null);
        try {
            sysUserMapper.insert(created);
            if (created.getId() == null) {
                throw new IllegalStateException("自动建号未生成用户ID");
            }
            return created;
        } catch (DuplicateKeyException e) {
            // Concurrent first call won the uk_username constraint: re-read once and re-validate.
            SysUser raced = sysUserMapper.findAllByUsername(username);
            if (raced == null) {
                throw new IllegalStateException("自动建号冲突后未能重读用户", e);
            }
            return validateExisting(raced, username);
        }
    }

    private static SysUser validateExisting(SysUser existing, String expectedUsername) {
        if (!UserProvisioningSupport.isUserAccount(existing)
                || !UserProvisioningSupport.isActive(existing)) {
            throw new ForbiddenException("指定用户已停用、已删除或为服务账号");
        }
        if (!expectedUsername.equals(existing.getUsername())) {
            throw new IllegalArgumentException("X-Agent-User-Id 与已有账号用户名不完全一致");
        }
        return existing;
    }
}
