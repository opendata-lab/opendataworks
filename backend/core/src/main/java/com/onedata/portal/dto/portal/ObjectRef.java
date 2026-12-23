package com.onedata.portal.dto.portal;

import java.util.Set;
import java.util.regex.Pattern;

/** 门户统一对象引用；API 中所有 ID 使用十进制字符串。 */
public record ObjectRef(String type, String id, String spaceId) {
    public static final String TABLE = "TABLE", WORKFLOW = "WORKFLOW", TASK = "TASK",
            QUALITY_TABLE = "QUALITY_TABLE", QUALITY_RESULT = "QUALITY_RESULT",
            QUERY_HISTORY = "QUERY_HISTORY", RUN = "RUN", ISSUE = "ISSUE",
            SPACE_SOURCE = "SPACE_SOURCE", COMPUTE_SOURCE = "COMPUTE_SOURCE", SPACE = "SPACE",
            BACKUP_RUN = "BACKUP_RUN", BACKUP_CAPACITY = "BACKUP_CAPACITY";
    public static final Set<String> FAVORITABLE_TYPES = Set.of(TABLE, WORKFLOW, TASK);
    public static final Set<String> VISITABLE_TYPES = Set.of(TABLE, WORKFLOW, TASK, QUERY_HISTORY);
    private static final Pattern POSITIVE_DECIMAL = Pattern.compile("[1-9][0-9]*");

    public static ObjectRef of(String type, Long id, Long spaceId) {
        return new ObjectRef(type, id == null ? null : String.valueOf(id), spaceId == null ? null : String.valueOf(spaceId));
    }

    public static Long parsePositiveId(String raw, String field) {
        if (raw == null || !POSITIVE_DECIMAL.matcher(raw.trim()).matches()) {
            throw new IllegalArgumentException("请提供正整数 " + field);
        }
        try { return Long.valueOf(raw.trim()); } catch (NumberFormatException ex) { throw new IllegalArgumentException("非法的 " + field); }
    }

    public static Long parseOptionalPositiveId(String raw, String field) {
        return (raw == null || raw.isBlank()) ? null : parsePositiveId(raw, field);
    }

    public Long requireId() { return parsePositiveId(id, "id"); }
    public Long requireSpaceId() { return parsePositiveId(spaceId, "spaceId"); }
}
