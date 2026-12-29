package com.onedata.portal.service;

import com.onedata.portal.dto.TableProfileDtos.*;
import com.onedata.portal.entity.DataField;
import org.springframework.util.StringUtils;

import java.math.*;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;

/**
 * 表字段剖析列类型分类与流式累加器。
 * 仅保留聚合所需状态，全请求共享累计读取字节预算（默认 16 MiB），超限时直接失败，不截断值伪造去重数。
 */
final class TableProfileStats {
    /** 单次剖析累计读取字节上限（16 MiB），经宽文本夹具核定。 */
    static final long DEFAULT_MAX_READ_BYTES = 16L * 1024 * 1024;
    static final int TOP_VALUES_LIMIT = 10;

    private static final Set<String> TEXT_TYPES = Set.of("CHAR", "VARCHAR", "STRING", "TEXT");
    private static final Set<String> NUMERIC_TYPES = Set.of("TINYINT", "SMALLINT", "INT", "INTEGER",
            "BIGINT", "LARGEINT", "FLOAT", "DOUBLE", "DECIMAL", "DECIMALV2", "DECIMALV3", "NUMERIC");
    private static final Set<String> DATE_ONLY_TYPES = Set.of("DATE", "DATEV2");
    private static final Set<String> DATETIME_TYPES = Set.of("DATE", "DATEV2", "DATETIME", "DATETIMEV2", "TIMESTAMP");
    private static final Pattern PRECISION_PATTERN = Pattern.compile("\\((\\d+)\\)");
    private static final DateTimeFormatter DATETIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private TableProfileStats() {}

    static ColumnCategory classify(String rawType) {
        String base = baseType(rawType);
        if (base == null) return ColumnCategory.UNSUPPORTED;
        if (TEXT_TYPES.contains(base)) return ColumnCategory.TEXT;
        if (NUMERIC_TYPES.contains(base)) return ColumnCategory.NUMERIC;
        return DATETIME_TYPES.contains(base) ? ColumnCategory.DATETIME : ColumnCategory.UNSUPPORTED;
    }

    static String baseType(String rawType) {
        if (!StringUtils.hasText(rawType)) return null;
        String upper = rawType.trim().toUpperCase(Locale.ROOT);
        int end = upper.length();
        for (int i = 0; i < upper.length(); i++) {
            char ch = upper.charAt(i);
            if (ch == '(' || Character.isWhitespace(ch)) { end = i; break; }
        }
        return end == 0 ? null : upper.substring(0, end);
    }

    static final class ReadBudget {
        private final long maxBytes;
        private long usedBytes;

        ReadBudget(long maxBytes) { this.maxBytes = maxBytes; }

        void consume(long bytes) {
            usedBytes += bytes;
            if (usedBytes > maxBytes) {
                String label = maxBytes >= 1024L * 1024L && maxBytes % (1024L * 1024L) == 0
                        ? (maxBytes / (1024L * 1024L)) + " MiB" : maxBytes + " B";
                throw new IllegalArgumentException("剖析数据量超过单次读取上限（" + label + "），请减少宽文本字段或选择单个分区后重试");
            }
        }

        long usedBytes() { return usedBytes; }
    }

    static final class ColumnAccumulator {
        private final DataField field;
        private final ColumnCategory category;
        private final boolean dateOnly;
        private final Integer datetimeScale;
        private final ReadBudget budget;
        private long totalRows, nullCount, emptyCount, zeroCount;
        private final Map<String, Long> textCounts;
        private BigDecimal minNumber, maxNumber, sumNumber;
        private int maxNumericScale;
        private final Set<BigDecimal> distinctNumbers;
        private LocalDate minDate, maxDate;
        private final Set<LocalDate> distinctDates;
        private LocalDateTime minDateTime, maxDateTime;
        private final Set<LocalDateTime> distinctDateTimes;

        ColumnAccumulator(DataField field, ColumnCategory category, ReadBudget budget) {
            this.field = field;
            this.category = category;
            this.budget = budget;
            String base = baseType(field.getFieldType());
            this.dateOnly = category == ColumnCategory.DATETIME && DATE_ONLY_TYPES.contains(base);
            this.datetimeScale = category == ColumnCategory.DATETIME && !dateOnly ? parsePrecision(field.getFieldType()) : null;
            this.textCounts = category == ColumnCategory.TEXT ? new HashMap<>() : null;
            this.sumNumber = category == ColumnCategory.NUMERIC ? BigDecimal.ZERO : null;
            this.distinctNumbers = category == ColumnCategory.NUMERIC ? new HashSet<>() : null;
            this.distinctDates = category == ColumnCategory.DATETIME && dateOnly ? new HashSet<>() : null;
            this.distinctDateTimes = category == ColumnCategory.DATETIME && !dateOnly ? new HashSet<>() : null;
        }

        ColumnCategory category() { return category; }

        void add(Object rawValue) {
            totalRows++;
            if (rawValue == null) { nullCount++; return; }
            switch (category) {
                case TEXT -> {
                    String text = rawValue instanceof String s ? s : rawValue.toString();
                    budget.consume(utf8ByteLength(text));
                    if (text.isEmpty()) emptyCount++;
                    textCounts.merge(text, 1L, Long::sum);
                }
                case NUMERIC -> {
                    BigDecimal v = toBigDecimal(rawValue, field.getFieldName());
                    budget.consume(Math.max(16L, v.precision() + 8L));
                    if (minNumber == null || v.compareTo(minNumber) < 0) minNumber = v;
                    if (maxNumber == null || v.compareTo(maxNumber) > 0) maxNumber = v;
                    sumNumber = sumNumber.add(v);
                    if (v.scale() > maxNumericScale) maxNumericScale = v.scale();
                    if (v.compareTo(BigDecimal.ZERO) == 0) zeroCount++;
                    distinctNumbers.add(canonicalDecimal(v));
                }
                case DATETIME -> {
                    budget.consume(16L);
                    if (dateOnly) {
                        LocalDate d = toLocalDate(rawValue);
                        if (minDate == null || d.isBefore(minDate)) minDate = d;
                        if (maxDate == null || d.isAfter(maxDate)) maxDate = d;
                        distinctDates.add(d);
                    } else {
                        LocalDateTime dt = toLocalDateTime(rawValue);
                        if (minDateTime == null || dt.isBefore(minDateTime)) minDateTime = dt;
                        if (maxDateTime == null || dt.isAfter(maxDateTime)) maxDateTime = dt;
                        distinctDateTimes.add(dt);
                    }
                }
                case UNSUPPORTED -> throw new IllegalArgumentException("暂不支持剖析字段类型：" + field.getFieldType());
            }
        }

        ColumnProfile finish() {
            long nonNull = totalRows - nullCount;
            Double nullRate = totalRows == 0 ? null : (double) nullCount / totalRows;
            return switch (category) {
                case TEXT -> {
                    long distinct = textCounts.size();
                    boolean allUnique = nonNull > 1 && distinct == nonNull;
                    List<ValueCount> top = (totalRows == 0 || allUnique) ? List.of() : textCounts.entrySet().stream()
                            .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder())
                                    .thenComparing(Map.Entry.comparingByKey()))
                            .limit(TOP_VALUES_LIMIT).map(e -> new ValueCount(e.getKey(), e.getValue())).toList();
                    yield new ColumnProfile(field.getId(), field.getFieldName(), field.getFieldComment(),
                            field.getFieldType(), category, nullCount, nullRate, distinct, allUnique,
                            emptyCount, totalRows == 0 ? null : (double) emptyCount / totalRows,
                            top, null, null, null, null, null);
                }
                case NUMERIC -> {
                    long distinct = distinctNumbers.size();
                    yield new ColumnProfile(field.getId(), field.getFieldName(), field.getFieldComment(),
                            field.getFieldType(), category, nullCount, nullRate, distinct, nonNull > 1 && distinct == nonNull,
                            null, null, List.of(),
                            minNumber == null ? null : minNumber.toPlainString(),
                            maxNumber == null ? null : maxNumber.toPlainString(),
                            nonNull == 0 ? null : formatAverage(sumNumber, nonNull, maxNumericScale),
                            zeroCount, totalRows == 0 ? null : (double) zeroCount / totalRows);
                }
                case DATETIME -> {
                    long distinct = dateOnly ? distinctDates.size() : distinctDateTimes.size();
                    String min = dateOnly ? (minDate == null ? null : minDate.toString()) : formatDateTime(minDateTime, datetimeScale);
                    String max = dateOnly ? (maxDate == null ? null : maxDate.toString()) : formatDateTime(maxDateTime, datetimeScale);
                    yield new ColumnProfile(field.getId(), field.getFieldName(), field.getFieldComment(),
                            field.getFieldType(), category, nullCount, nullRate, distinct, nonNull > 1 && distinct == nonNull,
                            null, null, List.of(), min, max, null, null, null);
                }
                case UNSUPPORTED -> throw new IllegalStateException("Unsupported column");
            };
        }
    }

    static BigDecimal canonicalDecimal(BigDecimal value) {
        return value.compareTo(BigDecimal.ZERO) == 0 ? BigDecimal.ZERO : value.stripTrailingZeros();
    }

    static String formatAverage(BigDecimal sum, long nonNullCount, int maxScale) {
        BigDecimal avg = sum.divide(BigDecimal.valueOf(nonNullCount), Math.max(maxScale + 2, 4), RoundingMode.HALF_UP);
        return avg.compareTo(BigDecimal.ZERO) == 0 ? "0" : avg.stripTrailingZeros().toPlainString();
    }

    static String formatDateTime(LocalDateTime dt, Integer declaredScale) {
        if (dt == null) return null;
        String base = DATETIME_FORMAT.format(dt);
        int nano = dt.getNano();
        if (declaredScale != null) {
            return declaredScale <= 0 ? base
                    : base + "." + String.format(Locale.ROOT, "%09d", nano).substring(0, Math.min(declaredScale, 9));
        }
        if (nano == 0) return base;
        String nanos = String.format(Locale.ROOT, "%09d", nano);
        int end = nanos.length();
        while (end > 0 && nanos.charAt(end - 1) == '0') end--;
        return base + "." + nanos.substring(0, end);
    }

    private static Integer parsePrecision(String rawType) {
        if (!StringUtils.hasText(rawType)) return null;
        Matcher m = PRECISION_PATTERN.matcher(rawType);
        return m.find() ? Integer.parseInt(m.group(1)) : null;
    }

    private static BigDecimal toBigDecimal(Object v, String fieldName) {
        if (v instanceof BigDecimal bd) return bd;
        if (v instanceof BigInteger bi) return new BigDecimal(bi);
        if (v instanceof Byte || v instanceof Short || v instanceof Integer || v instanceof Long)
            return BigDecimal.valueOf(((Number) v).longValue());
        if (v instanceof Float f) {
            if (!Float.isFinite(f)) throw new IllegalArgumentException("字段 " + fieldName + " 包含非有限浮点值");
            return new BigDecimal(Float.toString(f));
        }
        if (v instanceof Double d) {
            if (!Double.isFinite(d)) throw new IllegalArgumentException("字段 " + fieldName + " 包含非有限浮点值");
            return BigDecimal.valueOf(d);
        }
        if (v instanceof String s) return new BigDecimal(s.trim());
        throw new IllegalArgumentException("字段 " + fieldName + " 返回无法解析的数值类型：" + v.getClass().getSimpleName());
    }

    private static LocalDate toLocalDate(Object v) {
        if (v instanceof LocalDate ld) return ld;
        if (v instanceof Date d) return d.toLocalDate();
        return toLocalDateTime(v).toLocalDate();
    }

    private static LocalDateTime toLocalDateTime(Object v) {
        if (v instanceof LocalDateTime ldt) return ldt;
        if (v instanceof Timestamp ts) return ts.toLocalDateTime();
        if (v instanceof OffsetDateTime odt) return odt.toLocalDateTime();
        if (v instanceof LocalDate ld) return ld.atStartOfDay();
        if (v instanceof Date d) return d.toLocalDate().atStartOfDay();
        String text = v.toString().trim();
        if (text.length() == 10) return LocalDate.parse(text).atStartOfDay();
        return LocalDateTime.parse(text.indexOf(' ') == 10 ? text.substring(0, 10) + "T" + text.substring(11) : text);
    }

    static long utf8ByteLength(String text) {
        long bytes = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x80) bytes += 1;
            else if (c < 0x800) bytes += 2;
            else if (Character.isHighSurrogate(c) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
                bytes += 4; i++;
            } else bytes += 3;
        }
        return bytes;
    }
}
