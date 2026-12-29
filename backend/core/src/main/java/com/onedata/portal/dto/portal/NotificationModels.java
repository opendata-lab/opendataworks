package com.onedata.portal.dto.portal;

import com.onedata.portal.entity.MetadataSyncHistory;
import com.onedata.portal.service.ComputeSourceService;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.util.StringUtils;

public final class NotificationModels {
    private NotificationModels() {}

    public static final String CAT_RUN_FAILED = "RUN_FAILED", CAT_QUALITY = "QUALITY",
            CAT_SOURCE_SYNC = "SOURCE_SYNC", CAT_METADATA = "METADATA",
            CAT_RO_ISOLATION = "RO_ISOLATION", CAT_MEMBERSHIP = "MEMBERSHIP", CAT_BACKUP = "BACKUP",
            CAT_SCHEMA_CHANGED = "SCHEMA_CHANGED";

    public record CategorySpec(String category, String label, String description, boolean comingSoon, boolean adminOnly) {}

    public static final List<CategorySpec> CATEGORIES = List.of(
            new CategorySpec(CAT_RUN_FAILED, "工作流运行失败", "负责或管理空间内的工作流运行失败与恢复通知", false, false),
            new CategorySpec(CAT_QUALITY, "数据质量异常", "表质量规则未通过与恢复提醒", false, false),
            new CategorySpec(CAT_SOURCE_SYNC, "数据源调度同步失败", "空间数据源调度账号同步到 Dolphin 失败提醒", false, false),
            new CategorySpec(CAT_METADATA, "元数据采集失败", "空间数据源或计算源元数据采集异常提醒", false, false),
            new CategorySpec(CAT_SCHEMA_CHANGED, "上游表结构变化", "直接上游表删列或改类型时提醒下游表负责人", false, false),
            new CategorySpec(CAT_RO_ISOLATION, "只读账号未隔离", "空间数据源未配置独立只读账号时的安全提醒", false, false),
            new CategorySpec(CAT_MEMBERSHIP, "空间成员与角色变更", "被加入/移出空间或角色调整时的个人通知", false, false),
            new CategorySpec(CAT_BACKUP, "数据备份异常", "可见库的备份失败（空间管理员与平台管理员），备份空间超过 80%（仅平台管理员）", false, false));

    public static final Set<String> VALID_CATEGORIES = Set.of(
            CAT_RUN_FAILED, CAT_QUALITY, CAT_SOURCE_SYNC, CAT_METADATA, CAT_SCHEMA_CHANGED, CAT_RO_ISOLATION, CAT_MEMBERSHIP, CAT_BACKUP);

    public record NotificationItem(String eventId, String category, LocalDateTime occurredAt, ObjectRef ref, String spaceName,
            String title, String summary, LocalDateTime readAt, boolean recovered, String status, boolean hasPending,
            String historyId) {}
    public record NotificationPage(List<NotificationItem> items, long total, long unreadCount, int page, int size) {}
    public record ReadResult(String eventId, LocalDateTime readAt, long unreadCount) {}
    public record ReadAllResult(int updatedCount, long unreadCount) {}
    public record NotificationSettingItem(String category, String label, String description, boolean enabled,
            boolean comingSoon, boolean adminOnly) {}
    public record PendingItem(String key, String category, ObjectRef ref, String spaceName, String title, String summary,
            LocalDateTime openedAt, String actionLabel) {}
    public record PendingPage(List<PendingItem> items, long total, Map<String, Long> bySpace, int page, int size) {}

    public record MetadataSyncRecordedEvent(Long historyId) {}
    public record SpaceDatasourceRoUnisolatedEvent(Long spaceId, Long spaceDatasourceId, LocalDateTime since) {}
    public record SpaceDatasourceSyncFailedEvent(Long spaceId, Long spaceDatasourceId, LocalDateTime since) {}
    public record MembershipChangedEvent(String changeId, Long spaceId, Long userId, String detailCode) {}
    public record BackupRunFailedEvent(Long runId) {}
    public record BackupCapacityWarningEvent(LocalDateTime since) {}
    public record RestoreFinishedEvent(Long runId) {}
    /** 仍处于「需要人工处理」的恢复，每天提醒一次发起人和平台管理员。 */
    public record RestoreAttentionReminderEvent(Long runId, java.time.LocalDate day) {}

    public record MetadataSyncKey(String sourceKind, Long sourceId, String syncKind, String scopeType, String scopeTarget) {
        public static MetadataSyncKey from(MetadataSyncHistory h) {
            return h == null ? null : of(h.getSpaceDatasourceId(), h.getClusterId(), h.getSourceType(), h.getScopeType(), h.getScopeTarget());
        }
        public static MetadataSyncKey of(Long spaceDatasourceId, Long clusterId, String sourceType, String scopeType, String scopeTarget) {
            String kind;
            Long id;
            if (spaceDatasourceId != null && spaceDatasourceId > 0) {
                kind = ObjectRef.SPACE_SOURCE;
                id = spaceDatasourceId;
            } else if (clusterId != null && clusterId > 0 && ComputeSourceService.isDoris(sourceType)) {
                kind = ObjectRef.COMPUTE_SOURCE;
                id = clusterId;
            } else {
                return null;
            }
            String normScopeType = StringUtils.hasText(scopeType) ? scopeType.trim().toLowerCase(Locale.ROOT) : "all";
            String rawTarget = StringUtils.hasText(scopeTarget) ? scopeTarget.trim() : "";
            boolean inventory = "inventory".equalsIgnoreCase(rawTarget);
            return new MetadataSyncKey(kind, id, inventory ? "inventory" : "metadata", normScopeType,
                    inventory ? "inventory" : ("all".equals(normScopeType) ? "" : rawTarget));
        }
        public String keyPart() { return sourceKind + ":" + sourceId + ":" + syncKind + ":" + scopeType + ":" + scopeTarget; }
    }

    public static boolean isAbnormalSyncStatus(String status) {
        if (!StringUtils.hasText(status)) return false;
        String u = status.trim().toUpperCase(Locale.ROOT);
        return "FAILED".equals(u) || "PARTIAL".equals(u);
    }

    public static boolean isSuccessSyncStatus(String status) {
        return StringUtils.hasText(status) && "SUCCESS".equals(status.trim().toUpperCase(Locale.ROOT));
    }

    public static String roleLabel(String role) {
        return role == null ? "" : switch (role.trim().toUpperCase(Locale.ROOT)) {
            case "ADMIN" -> "空间管理员";
            case "DEVELOPER" -> "开发";
            case "VIEWER" -> "只读";
            default -> role;
        };
    }
}
