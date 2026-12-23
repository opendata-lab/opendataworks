package com.onedata.portal.service.quality;

import com.onedata.portal.service.DolphinExecutionMapper;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.regex.Pattern;

/**
 * Dolphin 3.2.2 的实例接口返回的全局参数是原文（如 {@code $[yyyy-MM-dd-1]}），只在 Worker 执行时展开。
 * 平台按 Dolphin 的规则自己展开：基准时间取实例调度时间，没有调度时间（手动运行）取实例开始时间
 * （Dolphin {@code BusinessTimeUtils}：有 runTime 用 runTime，否则用当前时间）。
 * 只支持「日期格式 ± 天数」和 {@code ${system.biz.date}}；其他表达式返回 null，检查记为执行失败并提示业务日期无效。
 */
final class DolphinDateParam {
    private static final Pattern TIME = Pattern.compile("^\\$\\[(.+?)([+-]\\d+)?]$");

    private DolphinDateParam() {}

    static String resolve(String value, String scheduleTime, String startTime) {
        if (value == null) return null;
        String raw = value.strip();
        boolean expression = raw.startsWith("$[") || raw.startsWith("${");
        if (!expression) return raw;
        LocalDateTime base = DolphinExecutionMapper.parseDateTime(scheduleTime);
        if (base == null) base = DolphinExecutionMapper.parseDateTime(startTime);
        if (base == null) return null;
        if ("${system.biz.date}".equals(raw)) return base.minusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE);
        if ("${system.biz.curdate}".equals(raw)) return base.format(DateTimeFormatter.BASIC_ISO_DATE);
        var matcher = TIME.matcher(raw);
        if (!matcher.matches() || matcher.group(1).contains("(")) return null;
        long days = matcher.group(2) == null ? 0 : Long.parseLong(matcher.group(2));
        try {
            return base.plusDays(days).format(DateTimeFormatter.ofPattern(matcher.group(1)));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
