package com.onedata.portal.service.export;

import java.util.Locale;

/** 支持的数据导出格式 */
public enum ExportFormat {
    CSV("text/csv; charset=UTF-8", ".csv"),
    XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", ".xlsx"),
    SQL("application/sql; charset=UTF-8", ".sql");

    private final String contentType;
    private final String extension;

    ExportFormat(String contentType, String extension) {
        this.contentType = contentType;
        this.extension = extension;
    }

    public String getContentType() {
        return contentType;
    }

    public String getExtension() {
        return extension;
    }

    public static ExportFormat parse(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new IllegalArgumentException("导出格式不能为空，仅支持 CSV、XLSX 或 SQL");
        }
        try {
            return ExportFormat.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("不支持的导出格式: " + raw + "，仅支持 CSV、XLSX 或 SQL");
        }
    }
}
