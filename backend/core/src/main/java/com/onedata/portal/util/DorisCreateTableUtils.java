package com.onedata.portal.util;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.util.StringUtils;



/**
 * Doris SHOW CREATE TABLE SQL 解析工具
 */
public final class DorisCreateTableUtils {

    private static final Pattern PROPERTY_PATTERN = Pattern.compile("\"([^\"]+)\"\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern ALLOCATION_REPLICA_PATTERN = Pattern.compile(":\\s*(\\d+)");
    private static final Pattern PARTITION_BY_PATTERN = Pattern.compile("(?is)PARTITION\\s+BY\\b");
    private static final Pattern ESCAPED_BACKTICK_PATTERN = Pattern.compile("\\\\+`");

    private DorisCreateTableUtils() {
    }

    /**
     * 从 SHOW CREATE TABLE 的 SQL 文本中提取 PROPERTIES 键值对。
     * <p>
     * Doris 的建表语句中通常使用双引号表示属性项，如：
     * {@code "replication_allocation" = "tag.location.default: 3"}
     */
    public static Map<String, String> extractProperties(String createTableSql) {
        Map<String, String> properties = new HashMap<>();
        if (!StringUtils.hasText(createTableSql)) {
            return properties;
        }
        Matcher matcher = PROPERTY_PATTERN.matcher(createTableSql);
        while (matcher.find()) {
            properties.put(matcher.group(1), matcher.group(2));
        }
        return properties;
    }

    /**
     * 解析表的副本数。
     * <ul>
     *   <li>动态分区：优先解析 {@code dynamic_partition.replication_allocation}</li>
     *   <li>非动态分区：优先解析 {@code replication_allocation}</li>
     *   <li>兜底：{@code replication_num}（以及旧版本的 {@code dynamic_partition.replication_num}）</li>
     * </ul>
     */
    public static Integer parseReplicationNum(String createTableSql) {
        if (!StringUtils.hasText(createTableSql)) {
            return null;
        }

        Map<String, String> properties = extractProperties(createTableSql);
        if (properties.isEmpty()) {
            return null;
        }

        if (isDynamicPartitionEnabled(properties)) {
            Integer dynamicAllocation = parseReplicationFromAllocation(
                    properties.get("dynamic_partition.replication_allocation"));
            if (dynamicAllocation != null) {
                return dynamicAllocation;
            }
            Integer dynamicReplicationNum = parsePositiveInt(properties.get("dynamic_partition.replication_num"));
            if (dynamicReplicationNum != null) {
                return dynamicReplicationNum;
            }
        }

        Integer allocation = parseReplicationFromAllocation(properties.get("replication_allocation"));
        if (allocation != null) {
            return allocation;
        }

        return parsePositiveInt(properties.get("replication_num"));
    }

    /**
     * 解析 PARTITION BY 中的分区字段（或分区表达式）。
     */
    public static String parsePartitionColumn(String createTableSql) {
        if (!StringUtils.hasText(createTableSql)) {
            return null;
        }

        Matcher matcher = PARTITION_BY_PATTERN.matcher(createTableSql);
        if (!matcher.find()) {
            return null;
        }

        int openIndex = createTableSql.indexOf('(', matcher.end());
        if (openIndex < 0 || openIndex >= createTableSql.length() - 1) {
            return null;
        }

        String raw = extractBracketContent(createTableSql, openIndex);
        if (!StringUtils.hasText(raw)) {
            return null;
        }

        String normalized = normalizePartitionExpression(raw);
        if (normalized.startsWith("`") && normalized.endsWith("`")
                && normalized.indexOf('`', 1) == normalized.length() - 1) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return normalized;
    }

    /**
     * 规范化 Doris {@code SHOW CREATE TABLE} DDL：剥离 {@code PARTITION BY RANGE/LIST(...)} 后展开的
     * 具体物理分区实例体，保留为模板写法 {@code PARTITION BY RANGE(...) ()}。
     * <p>
     * 完整保留列定义、Key、分区声明（含 {@code AUTO PARTITION} 与分区表达式）、分桶与 {@code PROPERTIES(...)}；
     * 视图与非分区表保持原样返回。
     */
    public static String normalizeCreateTableDdl(String createTableSql) {
        if (!StringUtils.hasText(createTableSql)) {
            return createTableSql;
        }
        int len = createTableSql.length();
        SqlToken first = nextToken(createTableSql, 0);
        if (first == null || !first.isWord("CREATE")) {
            return createTableSql;
        }

        boolean sawTable = false;
        int pos = first.end;
        SqlToken colOpen = null;
        while (pos < len) {
            SqlToken tok = nextToken(createTableSql, pos);
            if (tok == null) {
                return createTableSql;
            }
            if (tok.isSymbol('(')) {
                colOpen = tok;
                break;
            }
            if (tok.isWord("VIEW")) {
                return createTableSql;
            }
            if (tok.isWord("TABLE")) {
                sawTable = true;
            }
            pos = tok.end;
        }
        if (!sawTable || colOpen == null) {
            return createTableSql;
        }

        int colClose = findMatchingParen(createTableSql, colOpen.start, false);
        if (colClose < 0) {
            return createTableSql;
        }

        pos = colClose + 1;
        while (pos < len) {
            SqlToken tok = nextToken(createTableSql, pos);
            if (tok == null) {
                return createTableSql;
            }
            if (tok.isSymbol('(')) {
                int close = findMatchingParen(createTableSql, tok.start, false);
                if (close < 0) {
                    return createTableSql;
                }
                pos = close + 1;
                continue;
            }
            if (!tok.isWord("PARTITION")) {
                pos = tok.end;
                continue;
            }
            SqlToken byTok = nextToken(createTableSql, tok.end);
            if (byTok == null || !byTok.isWord("BY")) {
                pos = tok.end;
                continue;
            }
            SqlToken kindTok = nextToken(createTableSql, byTok.end);
            if (kindTok == null || (!kindTok.isWord("RANGE") && !kindTok.isWord("LIST"))) {
                pos = byTok.end;
                continue;
            }
            SqlToken exprOpen = nextToken(createTableSql, kindTok.end);
            if (exprOpen == null || !exprOpen.isSymbol('(')) {
                pos = kindTok.end;
                continue;
            }
            int exprClose = findMatchingParen(createTableSql, exprOpen.start, false);
            if (exprClose < 0) {
                return createTableSql;
            }
            SqlToken bodyOpen = nextToken(createTableSql, exprClose + 1);
            if (bodyOpen == null || !bodyOpen.isSymbol('(')) {
                return createTableSql;
            }
            int bodyClose = findMatchingParen(createTableSql, bodyOpen.start, true);
            if (bodyClose < 0) {
                return createTableSql;
            }
            String between = createTableSql.substring(exprClose + 1, bodyOpen.start);
            if (between.trim().isEmpty()) {
                return createTableSql.substring(0, exprClose + 1)
                        + " ()"
                        + createTableSql.substring(bodyClose + 1);
            }
            return createTableSql.substring(0, bodyOpen.start)
                    + "()"
                    + createTableSql.substring(bodyClose + 1);
        }
        return createTableSql;
    }

    private record SqlToken(int start, int end, String text, boolean word) {
        boolean isWord(String expected) {
            return word && expected.equalsIgnoreCase(text);
        }

        boolean isSymbol(char ch) {
            return !word && text.length() == 1 && text.charAt(0) == ch;
        }
    }

    private static SqlToken nextToken(String sql, int from) {
        int len = sql.length();
        int i = skipIgnored(sql, from);
        if (i >= len) {
            return null;
        }
        char ch = sql.charAt(i);
        if (ch == '\'' || ch == '"' || ch == '`') {
            int end = skipQuoted(sql, i, ch);
            return new SqlToken(i, end, sql.substring(i, end), false);
        }
        if (isWordChar(ch)) {
            int end = i + 1;
            while (end < len && isWordChar(sql.charAt(end))) {
                end++;
            }
            return new SqlToken(i, end, sql.substring(i, end).toUpperCase(Locale.ROOT), true);
        }
        return new SqlToken(i, i + 1, String.valueOf(ch), false);
    }

    /**
     * Find matching {@code )} for the {@code (} at {@code openIndex}, skipping SQL strings, identifiers, and comments.
     * When {@code allowHalfOpenIntervals} is true, Doris fixed-range syntax {@code [lower, upper)} is tracked so
     * the interval's closing {@code )} closes {@code [} rather than prematurely closing the outer {@code (}.
     */
    private static int findMatchingParen(String sql, int openIndex, boolean allowHalfOpenIntervals) {
        int len = sql.length();
        if (openIndex < 0 || openIndex >= len || sql.charAt(openIndex) != '(') {
            return -1;
        }
        Deque<Character> stack = new ArrayDeque<>();
        stack.push('(');
        int i = openIndex + 1;
        while (i < len) {
            int skipped = skipIgnored(sql, i);
            if (skipped != i) {
                i = skipped;
                continue;
            }
            char ch = sql.charAt(i);
            if (ch == '\'' || ch == '"' || ch == '`') {
                i = skipQuoted(sql, i, ch);
                continue;
            }
            if (ch == '(') {
                stack.push('(');
            } else if (allowHalfOpenIntervals && ch == '[') {
                stack.push('[');
            } else if (allowHalfOpenIntervals && ch == ']') {
                if (!stack.isEmpty() && stack.peek() == '[') {
                    stack.pop();
                }
            } else if (ch == ')') {
                if (stack.isEmpty()) {
                    return -1;
                }
                stack.pop();
                if (stack.isEmpty()) {
                    return i;
                }
            }
            i++;
        }
        return -1;
    }

    private static int skipIgnored(String sql, int from) {
        int len = sql.length();
        int i = from;
        while (i < len) {
            char ch = sql.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
                continue;
            }
            if (ch == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < len && sql.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (ch == '#') {
                i++;
                while (i < len && sql.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (ch == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2);
                i = end < 0 ? len : end + 2;
                continue;
            }
            break;
        }
        return i;
    }

    private static int skipQuoted(String sql, int start, char quote) {
        int len = sql.length();
        int i = start + 1;
        while (i < len) {
            char ch = sql.charAt(i);
            if (ch == '\\' && i + 1 < len) {
                i += 2;
                continue;
            }
            if (ch == quote) {
                if (i + 1 < len && sql.charAt(i + 1) == quote) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return len;
    }

    private static boolean isWordChar(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_';
    }

    private static String extractBracketContent(String sql, int openIndex) {
        int depth = 1;
        int cursor = openIndex + 1;
        while (cursor < sql.length()) {
            char ch = sql.charAt(cursor);
            if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth--;
                if (depth == 0) {
                    return sql.substring(openIndex + 1, cursor);
                }
            }
            cursor++;
        }
        return null;
    }

    private static String normalizePartitionExpression(String expression) {
        String normalized = expression == null ? "" : expression.trim();
        if (!StringUtils.hasText(normalized)) {
            return normalized;
        }
        // Some JDBC / SQL transport chains return escaped backticks such as \`dt\`.
        return ESCAPED_BACKTICK_PATTERN.matcher(normalized).replaceAll("`");
    }

    private static boolean isDynamicPartitionEnabled(Map<String, String> properties) {
        String enabled = properties.get("dynamic_partition.enable");
        return "true".equalsIgnoreCase(enabled);
    }

    private static Integer parseReplicationFromAllocation(String allocation) {
        if (!StringUtils.hasText(allocation)) {
            return null;
        }

        int total = 0;
        boolean found = false;
        for (String part : allocation.split(",")) {
            if (!StringUtils.hasText(part)) {
                continue;
            }
            Matcher matcher = ALLOCATION_REPLICA_PATTERN.matcher(part);
            if (matcher.find()) {
                Integer replica = parsePositiveInt(matcher.group(1));
                if (replica != null) {
                    total += replica;
                    found = true;
                }
            }
        }
        return found ? total : null;
    }

    private static Integer parsePositiveInt(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            int parsed = Integer.parseInt(trimmed);
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
