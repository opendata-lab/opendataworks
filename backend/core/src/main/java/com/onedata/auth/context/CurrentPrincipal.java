package com.onedata.auth.context;

import lombok.Getter;

/**
 * Immutable authenticated subject. Service-token requests either run as the service account itself
 * or on behalf of a resolved USER while keeping {@link #callerServiceAccountId} and reported caller
 * headers for audit.
 */
@Getter
public final class CurrentPrincipal {
    public static final String ROLE_ADMIN = "admin",
            ROLE_USER = "user",
            AUTH_SOURCE_LOCAL = "local",
            AUTH_SOURCE_MCP = "mcp",
            AUTH_SOURCE_ANONYMOUS = "anonymous";

    public enum AccountType {
        USER,
        SERVICE
    }

    public enum AuthenticationMethod {
        SESSION,
        SERVICE_TOKEN
    }

    private final Long subjectId;
    private final AccountType accountType;
    private final AuthenticationMethod authenticationMethod;
    private final String username, role, authSource, reportedAgentId, reportedUserId;
    private final Integer sessionVersion;
    private final Long callerServiceAccountId;

    public CurrentPrincipal(String id, String username, String role, String source) {
        this(id, username, role, source, 0);
    }

    public CurrentPrincipal(
            String id, String username, String role, String source, Integer version) {
        this(
                Long.valueOf(id),
                AccountType.USER,
                AuthenticationMethod.SESSION,
                username,
                role,
                source,
                version,
                null,
                null,
                null);
    }

    public CurrentPrincipal(
            Long id,
            AccountType type,
            AuthenticationMethod method,
            String username,
            String role,
            String source,
            Integer version,
            String reportedAgentId,
            String reportedUserId) {
        this(
                id,
                type,
                method,
                username,
                role,
                source,
                version,
                reportedAgentId,
                reportedUserId,
                method == AuthenticationMethod.SERVICE_TOKEN && type == AccountType.SERVICE
                        ? id
                        : null);
    }

    public CurrentPrincipal(
            Long id,
            AccountType type,
            AuthenticationMethod method,
            String username,
            String role,
            String source,
            Integer version,
            String reportedAgentId,
            String reportedUserId,
            Long callerServiceAccountId) {
        this.subjectId = java.util.Objects.requireNonNull(id);
        this.accountType = java.util.Objects.requireNonNull(type);
        this.authenticationMethod = java.util.Objects.requireNonNull(method);
        this.username = username;
        this.role = type == AccountType.USER ? role : null;
        this.authSource = source;
        this.sessionVersion = version;
        this.reportedAgentId = reportedAgentId;
        this.reportedUserId = reportedUserId;
        this.callerServiceAccountId = callerServiceAccountId;
    }

    public static CurrentPrincipal service(Long id) {
        return service(id, null, null);
    }

    /** Service-account principal when no delegated user header is supplied. */
    public static CurrentPrincipal service(Long id, String reportedAgentId, String reportedUserId) {
        return new CurrentPrincipal(
                id,
                AccountType.SERVICE,
                AuthenticationMethod.SERVICE_TOKEN,
                String.valueOf(id),
                null,
                "service",
                null,
                reportedAgentId,
                reportedUserId,
                id);
    }

    /**
     * USER principal authenticated through an MCP service token on behalf of a resolved user,
     * preserving the authenticated service account id and reported audit fields.
     */
    public static CurrentPrincipal serviceUser(
            Long userId,
            String username,
            String role,
            String authSource,
            Long callerServiceAccountId,
            String reportedAgentId,
            String reportedUserId) {
        return new CurrentPrincipal(
                userId,
                AccountType.USER,
                AuthenticationMethod.SERVICE_TOKEN,
                username,
                role,
                authSource,
                null,
                reportedAgentId,
                reportedUserId,
                java.util.Objects.requireNonNull(callerServiceAccountId));
    }

    public String getUserId() {
        return String.valueOf(subjectId);
    }

    public boolean isAdmin() {
        return accountType == AccountType.USER && ROLE_ADMIN.equals(role);
    }
}
