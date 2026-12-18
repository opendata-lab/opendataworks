package com.onedata.portal.service.permission;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.portal.mapper.SpaceMemberMapper;
import com.onedata.portal.mapper.ServiceAccountTokenMapper;
import com.onedata.portal.service.PlatformUserManagementService;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class SubjectAccessService {
    private final PlatformUserManagementService userService;
    private final SpaceMemberMapper members;
    private final ServiceAccountTokenMapper tokens;
    private final SysUserMapper users;

    @Data
    @AllArgsConstructor
    public static class UserView {
        @JsonUnwrapped private SysUser user;
        private int activeTokenCount;

        // Stored as UTC (UTC_TIMESTAMP); same wire format as ServiceAccountToken.lastUsedAt.
        @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss'Z'")
        private LocalDateTime lastTokenUsedAt;

        private List<Membership> spaces;
        private long publicSpaceCount;
        private String source;
    }

    public List<UserView> listUsers(String keyword, Boolean enabled, String accountType, String spaceId) {
        Map<String, Map<String, Object>> tokenStats = new HashMap<>();
        for (Map<String, Object> row : tokens.tokenStats())
            tokenStats.put(String.valueOf(col(row, "user_id")), row);

        Long requested = spaceId == null || "none".equals(spaceId) ? null : Long.valueOf(spaceId);
        if (requested != null && requested < 1) throw new IllegalArgumentException("空间 ID 无效");
        List<UserView> result = new ArrayList<>();
        for (SysUser user : userService.list(keyword, enabled, accountType)) {
            String id = String.valueOf(user.getId());
            var all = memberships(user);
            var explicit = all.stream().filter(m -> "MEMBER".equals(m.via()))
                    .map(m -> new Membership(m.spaceId(), m.spaceName(), m.role())).toList();
            if ("none".equals(spaceId) && !explicit.isEmpty()) continue;
            if (requested != null && explicit.stream().noneMatch(m -> requested.equals(m.spaceId()))) continue;
            Map<String, Object> stats = tokenStats.get(id);
            Object lastUsed = stats == null ? null : col(stats, "last_used_at");
            result.add(
                    new UserView(
                            user,
                            stats == null ? 0 : ((Number) col(stats, "active_count")).intValue(),
                            lastUsed instanceof java.sql.Timestamp
                                    ? ((java.sql.Timestamp) lastUsed).toLocalDateTime()
                                    : (LocalDateTime) lastUsed,
                            explicit, all.size() - explicit.size(), source(user)));
        }
        return result;
    }

    private String source(SysUser user) {
        if ("mcp".equalsIgnoreCase(user.getAuthSource())) return "MCP";
        return user.isServiceAccount() || "local".equalsIgnoreCase(user.getAuthSource()) ? "LOCAL" : "SSO";
    }

    public record Membership(Long spaceId, String spaceName, String role) {}
    public record Access(Long spaceId, String spaceName, String role, String via, boolean publicReadOnly) {
        @org.apache.ibatis.annotations.AutomapConstructor
        public Access {}

        public Access(Long spaceId, String spaceName, String role, String via) {
            this(spaceId, spaceName, role, via, "ALL".equals(via));
        }
    }

    public List<Access> spaces(Long userId) {
        var user = users.selectById(userId);
        if (user == null) throw new IllegalArgumentException("用户不存在");
        return memberships(user);
    }

    private List<Access> memberships(SysUser user) {
        return members.memberships(user.getId(), user.isServiceAccount() ? "SERVICE" : "USER");
    }

    /** Platform column labels may come back as snake_case, UPPER_SNAKE or camelCase. */
    private static Object col(Map<String, Object> row, String snake) {
        String flat = snake.replace("_", "");
        for (Map.Entry<String, Object> e : row.entrySet())
            if (e.getKey().replace("_", "").equalsIgnoreCase(flat)) return e.getValue();
        return null;
    }
}
