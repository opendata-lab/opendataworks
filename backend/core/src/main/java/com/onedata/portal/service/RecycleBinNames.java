package com.onedata.portal.service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 门户回收站里的表在 Doris 中的名字：统一前缀 odw_del_ + 表 ID + 删除时间，最长约 40 个字符，
 * 不会因为原表名太长超过 Doris 64 个字符的表名上限（旧规则「原名_deprecated_时间」多出 26 个字符）。
 * 原表名保存在门户的 origin_table_name，恢复和回收站列表都用它。元数据同步、备份按门户的表记录（status=deprecated）跳过，不按名字判断。
 */
public final class RecycleBinNames {
    public static final String PREFIX = "odw_del_";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private RecycleBinNames() {}

    public static String name(Long tableId, LocalDateTime deletedAt) {
        return PREFIX + tableId + "_" + deletedAt.format(TIME);
    }

    /** 2.3 及以前的旧规则：原名_deprecated_14 位时间。已经进了回收站的表仍能恢复和到期清理。 */
    static String legacyName(String original, LocalDateTime deletedAt) {
        return original + "_deprecated_" + deletedAt.format(TIME);
    }

    /** 到期清理前核对：当前名字必须正好是删除时改出来的名字（新规则或旧规则），否则不删。 */
    static boolean matches(String current, Long tableId, String original, LocalDateTime deletedAt) {
        if (current == null || deletedAt == null) return false;
        return current.equals(name(tableId, deletedAt)) || (original != null && current.equals(legacyName(original, deletedAt)));
    }
}
