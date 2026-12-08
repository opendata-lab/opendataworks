package com.onedata.portal.service.export;

import java.util.Locale;

/** 数据导出模式 */
public enum ExportMode {
    ROWS,
    RERUN;

    public static ExportMode parse(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new IllegalArgumentException("导出模式不能为空，仅支持 ROWS 或 RERUN");
        }
        try {
            return ExportMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("不支持的导出模式: " + raw + "，仅支持 ROWS 或 RERUN");
        }
    }
}
