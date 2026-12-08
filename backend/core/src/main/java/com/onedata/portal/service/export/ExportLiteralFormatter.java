package com.onedata.portal.service.export;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.datasource.spi.DatasourceSqlDialect;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Data Studio 导出与字面量转义工具（与前端 task 3 的 {@code export-literal-cases.json} 保持同一规则）。
 */
public final class ExportLiteralFormatter {

    private static final DateTimeFormatter LOCAL_DATETIME_BASE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter LOCAL_TIME_BASE =
            DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Pattern NUMERIC_LITERAL_PATTERN =
            Pattern.compile("^[+-]?(?:\\d+(?:\\.\\d+)?|\\.\\d+)(?:[eE][+-]?\\d+)?$");

    private static final Set<String> NUMERIC_TYPES =
            Set.of(
                    "INT",
                    "INTEGER",
                    "BIGINT",
                    "SMALLINT",
                    "TINYINT",
                    "MEDIUMINT",
                    "LARGEINT",
                    "INT2",
                    "INT4",
                    "INT8",
                    "SERIAL",
                    "SMALLSERIAL",
                    "BIGSERIAL",
                    "SERIAL2",
                    "SERIAL4",
                    "SERIAL8",
                    "DECIMAL",
                    "NUMERIC",
                    "DEC",
                    "FIXED",
                    "FLOAT",
                    "DOUBLE",
                    "DOUBLE PRECISION",
                    "REAL",
                    "FLOAT4",
                    "FLOAT8",
                    "YEAR");

    private static final Set<String> BINARY_TYPES =
            Set.of(
                    "BINARY",
                    "VARBINARY",
                    "BLOB",
                    "TINYBLOB",
                    "MEDIUMBLOB",
                    "LONGBLOB",
                    "BYTEA",
                    "BITMAP",
                    "HLL",
                    "QUANTILE_STATE");

    private static final int MAX_FILENAME_LENGTH = 255;

    private ExportLiteralFormatter() {}

    /**
     * 格式化单个 CSV 字段（OWASP 公式注入防护 + RFC 4180 引号转义）：
     * 对非数值类型且以 {@code = + - @ \t \r} 开头的字符串前置单引号 {@code '}，再按需双引号包裹；
     * 数值（含负数）保持原样。
     */
    public static String formatCsvCell(Object value, ObjectMapper objectMapper) {
        return formatCsvCell(value, null, objectMapper);
    }

    public static String formatCsvCell(Object value, String typeName, ObjectMapper objectMapper) {
        if (value == null) {
            return "";
        }
        String str = formatDisplayText(value, objectMapper);
        if (str == null || str.isEmpty()) {
            return "";
        }
        if (!isNumericCsvValue(value, typeName) && startsWithSpreadsheetFormulaPrefix(str)) {
            str = "'" + str;
        }
        if (str.indexOf(',') >= 0
                || str.indexOf('"') >= 0
                || str.indexOf('\n') >= 0
                || str.indexOf('\r') >= 0) {
            return "\"" + str.replace("\"", "\"\"") + "\"";
        }
        return str;
    }

    public static boolean startsWithSpreadsheetFormulaPrefix(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        char first = value.charAt(0);
        return first == '='
                || first == '+'
                || first == '-'
                || first == '@'
                || first == '\t'
                || first == '\r';
    }

    private static boolean isNumericCsvValue(Object value, String typeName) {
        if (value instanceof Number) {
            return true;
        }
        if (value instanceof String s && isNumericType(typeName)) {
            return NUMERIC_LITERAL_PATTERN.matcher(s.trim()).matches();
        }
        return false;
    }

    /** 将单元格值格式化为可读文本（日期按文本、对象/数组按紧凑 JSON、BigDecimal 不使用科学计数法）。 */
    public static String formatDisplayText(Object value, ObjectMapper objectMapper) {
        if (value == null) {
            return null;
        }
        if (value instanceof String s) {
            return s;
        }
        if (value instanceof BigDecimal bd) {
            return bd.toPlainString();
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value.toString();
        }
        if (value instanceof LocalDateTime ldt) {
            return formatLocalDateTime(ldt);
        }
        if (value instanceof LocalDate ld) {
            return DateTimeFormatter.ISO_LOCAL_DATE.format(ld);
        }
        if (value instanceof LocalTime lt) {
            return formatLocalTime(lt);
        }
        if (value instanceof OffsetDateTime odt) {
            return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(odt);
        }
        if (value instanceof OffsetTime ot) {
            return DateTimeFormatter.ISO_OFFSET_TIME.format(ot);
        }
        if (value instanceof byte[] bytes) {
            return Base64.getEncoder().encodeToString(bytes);
        }
        if (value instanceof Map<?, ?> || value instanceof Collection<?>) {
            return writeCompactJson(value, objectMapper);
        }
        return String.valueOf(value);
    }

    /**
     * 按设计文档 §4.3 格式化 SQL INSERT 字面量：
     * <ul>
     *   <li>{@code NULL} 与二进制列输出 {@code NULL}；</li>
     *   <li>数值类型（按 {@code typeName} 判定且值合法）不加引号；</li>
     *   <li>其余类型单引号包裹，内部 {@code '} 写成 {@code ''}；MySQL/Doris 额外将 {@code \} 转义为 {@code \\}，
     *       PostgreSQL 保持 {@code standard_conforming_strings=on} 不转义反斜杠。</li>
     * </ul>
     */
    public static String formatSqlLiteral(
            Object value, String typeName, String sourceType, ObjectMapper objectMapper) {
        if (value == null || value instanceof byte[] || isBinaryType(typeName)) {
            return "NULL";
        }
        if (isNumericType(typeName)) {
            String numeric = tryFormatNumericLiteral(value);
            if (numeric != null) {
                return numeric;
            }
        }
        String text = formatDisplayText(value, objectMapper);
        if (text == null) {
            return "NULL";
        }
        String escaped =
                escapesBackslash(sourceType)
                        ? text.replace("\\", "\\\\").replace("'", "''")
                        : text.replace("'", "''");
        return "'" + escaped + "'";
    }

    public static boolean escapesBackslash(String sourceType) {
        String normalized = DatasourceAdapterRegistry.normalize(sourceType);
        return !"POSTGRESQL".equals(normalized);
    }

    public static boolean isNumericType(String typeName) {
        String normalized = normalizeTypeName(typeName);
        if (normalized == null || normalized.startsWith("_") || normalized.endsWith("[]")) {
            return false;
        }
        String withoutModifiers = stripNumericModifiers(normalized);
        return NUMERIC_TYPES.contains(withoutModifiers);
    }

    public static boolean isBinaryType(String typeName) {
        String normalized = normalizeTypeName(typeName);
        if (normalized == null || normalized.startsWith("_") || normalized.endsWith("[]")) {
            return false;
        }
        return BINARY_TYPES.contains(normalized);
    }

    /**
     * 拆分并按数据源方言转义目标表名（支持 {@code table}、{@code db.table}、{@code catalog.db.table}，
     * 兼容带反引号或双引号的输入）。
     */
    public static String quoteTargetTable(String targetTable, DatasourceSqlDialect dialect) {
        if (targetTable == null || targetTable.trim().isEmpty()) {
            throw new IllegalArgumentException("SQL 导出必须指定目标表名");
        }
        List<String> parts = splitQualifiedIdentifier(targetTable.trim());
        if (parts.isEmpty() || parts.size() > 3) {
            throw new IllegalArgumentException("目标表名格式不正确: " + targetTable);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            String part = parts.get(i);
            if (part.isEmpty()) {
                throw new IllegalArgumentException("目标表名格式不正确: " + targetTable);
            }
            if (i > 0) {
                sb.append('.');
            }
            sb.append(dialect.quoteIdentifier(part));
        }
        return sb.toString();
    }

    /** 清理文件名并补齐扩展名，避免响应头注入和超长文件名。 */
    public static String sanitizeFileName(
            String requestedName, String fallbackBase, ExportFormat format) {
        String raw = requestedName == null ? "" : requestedName.trim();
        StringBuilder cleaned = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch < 0x20 || ch == 0x7F || ch == '/' || ch == '\\' || ch == '"' || ch == ';') {
                continue;
            }
            cleaned.append(ch);
        }
        String base = cleaned.toString().trim();
        if (base.isEmpty() || ".".equals(base) || "..".equals(base)) {
            base = fallbackBase;
        }
        String ext = format.getExtension();
        String lower = base.toLowerCase(Locale.ROOT);
        String full = lower.endsWith(ext) ? base : base + ext;
        if (full.length() > MAX_FILENAME_LENGTH) {
            int maxBaseLen = MAX_FILENAME_LENGTH - ext.length();
            String stem = full.substring(0, full.length() - ext.length());
            full = stem.substring(0, Math.max(1, maxBaseLen)) + ext;
        }
        return full;
    }

    private static List<String> splitQualifiedIdentifier(String raw) {
        List<String> segments = new ArrayList<>(3);
        int i = 0;
        int len = raw.length();
        while (i < len) {
            while (i < len && Character.isWhitespace(raw.charAt(i))) {
                i++;
            }
            if (i >= len) {
                throw new IllegalArgumentException("目标表名格式不正确: " + raw);
            }
            char ch = raw.charAt(i);
            String segment;
            if (ch == '`' || ch == '"') {
                char quote = ch;
                i++;
                StringBuilder buf = new StringBuilder();
                boolean closed = false;
                while (i < len) {
                    char c = raw.charAt(i);
                    if (c == quote) {
                        if (i + 1 < len && raw.charAt(i + 1) == quote) {
                            buf.append(quote);
                            i += 2;
                            continue;
                        }
                        closed = true;
                        i++;
                        break;
                    }
                    buf.append(c);
                    i++;
                }
                if (!closed) {
                    throw new IllegalArgumentException("目标表名引号未闭合: " + raw);
                }
                segment = buf.toString();
                while (i < len && Character.isWhitespace(raw.charAt(i))) {
                    i++;
                }
                if (i < len) {
                    if (raw.charAt(i) != '.') {
                        throw new IllegalArgumentException("目标表名格式不正确: " + raw);
                    }
                    i++;
                    if (i >= len) {
                        throw new IllegalArgumentException("目标表名格式不正确: " + raw);
                    }
                }
            } else {
                int dot = raw.indexOf('.', i);
                if (dot < 0) {
                    segment = raw.substring(i).trim();
                    i = len;
                } else {
                    segment = raw.substring(i, dot).trim();
                    i = dot + 1;
                    if (i >= len) {
                        throw new IllegalArgumentException("目标表名格式不正确: " + raw);
                    }
                }
                if (segment.indexOf('`') >= 0 || segment.indexOf('"') >= 0) {
                    throw new IllegalArgumentException("目标表名格式不正确: " + raw);
                }
            }
            if (segment.isEmpty()) {
                throw new IllegalArgumentException("目标表名格式不正确: " + raw);
            }
            segments.add(segment);
        }
        return segments;
    }

    private static String normalizeTypeName(String typeName) {
        if (typeName == null) {
            return null;
        }
        String trimmed = typeName.trim().toUpperCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return null;
        }
        int paren = trimmed.indexOf('(');
        if (paren >= 0) {
            String suffix = "";
            int close = trimmed.indexOf(')', paren);
            if (close >= 0 && close + 1 < trimmed.length()) {
                suffix = trimmed.substring(close + 1);
            }
            trimmed = (trimmed.substring(0, paren) + suffix).trim();
        }
        return trimmed.replaceAll("\\s+", " ");
    }

    private static String stripNumericModifiers(String normalized) {
        String current = normalized;
        boolean changed = true;
        while (changed) {
            changed = false;
            if (current.endsWith(" UNSIGNED")) {
                current = current.substring(0, current.length() - " UNSIGNED".length()).trim();
                changed = true;
            } else if (current.endsWith(" SIGNED")) {
                current = current.substring(0, current.length() - " SIGNED".length()).trim();
                changed = true;
            } else if (current.endsWith(" ZEROFILL")) {
                current = current.substring(0, current.length() - " ZEROFILL".length()).trim();
                changed = true;
            }
        }
        return current;
    }

    private static String tryFormatNumericLiteral(Object value) {
        if (value instanceof BigDecimal bd) {
            return bd.toPlainString();
        }
        if (value instanceof Double d) {
            return Double.isFinite(d) ? d.toString() : null;
        }
        if (value instanceof Float f) {
            return Float.isFinite(f) ? f.toString() : null;
        }
        if (value instanceof Number n) {
            return n.toString();
        }
        if (value instanceof String s) {
            String trimmed = s.trim();
            if (NUMERIC_LITERAL_PATTERN.matcher(trimmed).matches()) {
                return trimmed;
            }
        }
        return null;
    }

    private static String formatLocalDateTime(LocalDateTime ldt) {
        String base = LOCAL_DATETIME_BASE.format(ldt);
        int nano = ldt.getNano();
        if (nano == 0) {
            return base;
        }
        return base + "." + formatFraction(nano);
    }

    private static String formatLocalTime(LocalTime lt) {
        String base = LOCAL_TIME_BASE.format(lt);
        int nano = lt.getNano();
        if (nano == 0) {
            return base;
        }
        return base + "." + formatFraction(nano);
    }

    private static String formatFraction(int nano) {
        String padded = String.format(Locale.ROOT, "%09d", nano);
        int end = padded.length();
        while (end > 1 && padded.charAt(end - 1) == '0') {
            end--;
        }
        return padded.substring(0, end);
    }

    private static String writeCompactJson(Object value, ObjectMapper objectMapper) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            return String.valueOf(value);
        }
    }
}
