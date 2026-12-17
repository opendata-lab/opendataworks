package com.onedata.auth.user;

import com.onedata.auth.context.CurrentPrincipal;

import java.time.LocalDateTime;
import java.util.regex.Pattern;

/** Shared validation and initialization rules for auto-provisioned platform users (OAuth / MCP). */
public final class UserProvisioningSupport {

    public static final int MAX_NICKNAME_LENGTH = 128;

    private static final Pattern USERNAME_PATTERN =
            Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._@+-]{0,127}$");

    private UserProvisioningSupport() {}

    /** 用户名规则与 DataAgent 相同：1-128 位英文、数字或 . _ @ + -，以字母或数字开头 */
    public static boolean isValidUsername(String username) {
        return username != null && USERNAME_PATTERN.matcher(username).matches();
    }

    public static boolean isActive(SysUser user) {
        return user != null
                && !Integer.valueOf(1).equals(user.getDeleted())
                && Boolean.TRUE.equals(user.getEnabled());
    }

    public static boolean isUserAccount(SysUser user) {
        return user != null
                && !user.isServiceAccount()
                && (user.getAccountType() == null || "USER".equals(user.getAccountType()));
    }

    public static String normalizeNickname(String nickname, String fallback) {
        String candidate = nickname != null && !nickname.isBlank() ? nickname.trim() : fallback;
        return truncate(candidate, MAX_NICKNAME_LENGTH);
    }

    public static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        int end =
                Character.isHighSurrogate(value.charAt(maxLength - 1)) ? maxLength - 1 : maxLength;
        return value.substring(0, end);
    }

    public static SysUser newUser(
            String username,
            String nickname,
            String email,
            String authSource,
            LocalDateTime now,
            LocalDateTime lastLoginAt) {
        SysUser created = new SysUser();
        created.setUsername(username);
        created.setAccountType("USER");
        created.setPasswordHash(null);
        created.setNickname(nickname);
        created.setEmail(email);
        created.setRole(CurrentPrincipal.ROLE_USER);
        created.setEnabled(true);
        created.setAuthSource(authSource);
        created.setSessionVersion(0);
        created.setFailedAttempts(0);
        created.setLastLoginAt(lastLoginAt);
        created.setCreatedAt(now);
        created.setUpdatedAt(now);
        created.setDeleted(0);
        return created;
    }
}
