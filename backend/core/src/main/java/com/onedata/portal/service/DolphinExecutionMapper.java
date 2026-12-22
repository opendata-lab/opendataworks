package com.onedata.portal.service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


/**
 * Shared mapping helpers for DolphinScheduler workflow and task instances.
 */
public final class DolphinExecutionMapper {

    private static final List<DateTimeFormatter> LOCAL_DATE_TIME_FORMATTERS = Arrays.asList(
            DateTimeFormatter.ISO_LOCAL_DATE_TIME,
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS"));

    private static final Pattern PLAIN_NON_NEGATIVE_LONG = Pattern.compile("^\\d+$");
    private static final Pattern COLON_DURATION = Pattern.compile("^(\\d+):(\\d{1,2}):(\\d{1,2})(?:\\.(\\d{1,3}))?$");
    private static final Pattern HUMAN_DURATION_FULL = Pattern.compile("^(?:\\d+\\s*(?:ms|d|h|m|s)\\s*)+$", Pattern.CASE_INSENSITIVE);
    private static final Pattern HUMAN_DURATION_TOKEN = Pattern.compile("(\\d+)\\s*(ms|d|h|m|s)", Pattern.CASE_INSENSITIVE);

    private DolphinExecutionMapper() {
    }

    public static String mapStatus(String dolphinStatus) {
        if (dolphinStatus == null) {
            return "pending";
        }
        switch (dolphinStatus.toUpperCase(Locale.ROOT)) {
            case "SUCCESS":
            case "FORCED_SUCCESS":
                return "success";
            case "FAILURE":
            case "FAILED":
                return "failed";
            case "RUNNING_EXECUTION":
            case "RUNNING":
            case "SUBMITTED_SUCCESS":
            case "DELAY_EXECUTION":
                return "running";
            case "STOP":
            case "KILL":
            case "KILLED":
                return "killed";
            case "READY_PAUSE":
            case "PAUSE":
                return "paused";
            default:
                return "pending";
        }
    }

    public static boolean isWorkflowActive(String dolphinStatus) {
        String status = mapStatus(dolphinStatus);
        return "running".equals(status) || "pending".equals(status);
    }

    public static String mapTriggerType(String commandType) {
        if (commandType == null) {
            return "api";
        }
        String normalized = commandType.trim().toUpperCase(Locale.ROOT);
        if (normalized.contains("COMPLEMENT") || "BACKFILL".equals(normalized)) {
            return "backfill";
        }
        if (normalized.contains("SCHEDULER") || normalized.contains("SCHEDULE")) {
            return "schedule";
        }
        if ("START_PROCESS".equals(normalized) || "MANUAL".equals(normalized)) {
            return "manual";
        }
        if ("API".equals(normalized)) {
            return "api";
        }
        return "api";
    }

    /**
     * Build the DolphinScheduler 3.x Web UI deep link for one workflow instance.
     * Returns {@code null} when any part is missing so callers can degrade to
     * plain text instead of rendering a broken link.
     */
    public static String workflowInstanceUrl(String baseUrl,
            Long projectCode,
            Long workflowCode,
            Long instanceId) {
        if (baseUrl == null || baseUrl.trim().isEmpty()
                || projectCode == null || workflowCode == null || instanceId == null) {
            return null;
        }
        return String.format("%s/ui/projects/%d/workflow/instances/%d?code=%d",
                baseUrl.replaceAll("/+$", ""), projectCode, instanceId, workflowCode);
    }

    public static LocalDateTime parseDateTime(String value) {
        if (value == null || value.trim().isEmpty() || "null".equalsIgnoreCase(value.trim())) {
            return null;
        }
        String normalized = value.trim();
        try {
            return OffsetDateTime.parse(normalized, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toLocalDateTime();
        } catch (Exception ignored) {
            // Try the local DolphinScheduler formats below.
        }
        for (DateTimeFormatter formatter : LOCAL_DATE_TIME_FORMATTERS) {
            try {
                return LocalDateTime.parse(normalized, formatter);
            } catch (Exception ignored) {
                // Continue to the next known format.
            }
        }
        return null;
    }

    public static Integer durationSeconds(LocalDateTime startTime,
            LocalDateTime endTime,
            String rawDuration) {
        if (startTime != null && endTime != null) {
            long seconds = Math.max(0, Duration.between(startTime, endTime).getSeconds());
            return seconds > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) seconds;
        }
        if (rawDuration == null || rawDuration.trim().isEmpty()) {
            return null;
        }
        String value = rawDuration.trim();
        try {
            long seconds = Long.parseLong(value);
            return seconds > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(seconds, 0);
        } catch (NumberFormatException ignored) {
            // Dolphin commonly formats this field as HH:mm:ss.
        }
        String[] parts = value.split(":");
        if (parts.length == 3) {
            try {
                long seconds = Long.parseLong(parts[0]) * 3600
                        + Long.parseLong(parts[1]) * 60
                        + Long.parseLong(parts[2]);
                return seconds > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(seconds, 0);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * Parse DolphinScheduler duration text into milliseconds.
     * Supports plain integer milliseconds, {@code HH:mm:ss[.SSS]}, and unit strings like {@code 10s} / {@code 1h 2m 3s}.
     * Returns {@code null} (never {@code 0L}) when blank or unparseable.
     */
    public static Long parseDurationMs(String rawDuration) {
        if (rawDuration == null || rawDuration.trim().isEmpty()) {
            return null;
        }
        String value = rawDuration.trim();
        if (PLAIN_NON_NEGATIVE_LONG.matcher(value).matches()) {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        Matcher colon = COLON_DURATION.matcher(value);
        if (colon.matches()) {
            try {
                long hours = Long.parseLong(colon.group(1));
                long minutes = Long.parseLong(colon.group(2));
                long seconds = Long.parseLong(colon.group(3));
                if (minutes >= 60 || seconds >= 60) {
                    return null;
                }
                long millis = 0L;
                if (colon.group(4) != null) {
                    String frac = colon.group(4);
                    while (frac.length() < 3) {
                        frac = frac + "0";
                    }
                    millis = Long.parseLong(frac);
                }
                long total = Math.multiplyExact(hours, 3_600_000L);
                total = Math.addExact(total, Math.multiplyExact(minutes, 60_000L));
                total = Math.addExact(total, Math.multiplyExact(seconds, 1_000L));
                return Math.addExact(total, millis);
            } catch (NumberFormatException | ArithmeticException ignored) {
                return null;
            }
        }
        if (HUMAN_DURATION_FULL.matcher(value).matches()) {
            try {
                long total = 0L;
                Matcher token = HUMAN_DURATION_TOKEN.matcher(value);
                while (token.find()) {
                    long amount = Long.parseLong(token.group(1));
                    String unit = token.group(2).toLowerCase(Locale.ROOT);
                    long factor = switch (unit) {
                        case "d" -> 86_400_000L;
                        case "h" -> 3_600_000L;
                        case "m" -> 60_000L;
                        case "s" -> 1_000L;
                        case "ms" -> 1L;
                        default -> 0L;
                    };
                    total = Math.addExact(total, Math.multiplyExact(amount, factor));
                }
                return total;
            } catch (NumberFormatException | ArithmeticException ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * Resolve workflow run duration in milliseconds from start/end time and raw Dolphin duration text.
     * Prefers positive elapsed time from start/end timestamps, falling back to parsed duration text.
     */
    public static Long durationMs(LocalDateTime startTime, LocalDateTime endTime, String rawDuration) {
        Long parsed = parseDurationMs(rawDuration);
        if (startTime != null && endTime != null && !endTime.isBefore(startTime)) {
            long betweenMs = Duration.between(startTime, endTime).toMillis();
            if (betweenMs > 0) {
                return betweenMs;
            }
            return parsed != null && parsed > 0 ? parsed : 0L;
        }
        return parsed;
    }

    /**
     * Resolve workflow run duration in milliseconds from an existing reported value and start/end timestamps.
     */
    public static Long durationMs(LocalDateTime startTime, LocalDateTime endTime, Long reportedDurationMs) {
        if (reportedDurationMs != null && reportedDurationMs > 0) {
            return reportedDurationMs;
        }
        if (startTime != null && endTime != null && !endTime.isBefore(startTime)) {
            return Duration.between(startTime, endTime).toMillis();
        }
        return null;
    }
}
