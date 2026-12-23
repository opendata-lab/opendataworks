package com.onedata.portal.service.backup;

import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRun;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.Optional;
import org.springframework.util.StringUtils;

/** 纯调度决策器：备份窗口（含跨零点）、业务日与全量/增量/等待判定。 */
public final class BackupSchedulePlanner {

    public static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    public enum Decision { SKIP, WAIT_FOR_FULL_TIME, FULL, DELTA }

    public record WindowMatch(LocalDate bizDate, LocalDateTime startAt, LocalDateTime endAt) {}

    private BackupSchedulePlanner() {}

    public static LocalTime parseTime(String text, String fieldName) {
        if (!StringUtils.hasText(text)) throw new IllegalArgumentException(fieldName + " 不能为空");
        try {
            return LocalTime.parse(text.trim(), HH_MM);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(fieldName + " 格式必须为 HH:mm");
        }
    }

    public static boolean isTimeInWindow(LocalTime target, LocalTime start, LocalTime end) {
        if (start.equals(end)) return false;
        return start.isBefore(end)
                ? (!target.isBefore(start) && target.isBefore(end))
                : (!target.isBefore(start) || target.isBefore(end));
    }

    public static Optional<WindowMatch> resolveWindow(BackupPolicy policy, LocalDateTime now) {
        if (policy == null || now == null) return Optional.empty();
        LocalTime start = parseTime(policy.getWindowStart(), "windowStart");
        LocalTime end = parseTime(policy.getWindowEnd(), "windowEnd");
        LocalTime cur = now.toLocalTime();
        if (!isTimeInWindow(cur, start, end)) return Optional.empty();
        if (start.isBefore(end)) {
            LocalDate d = now.toLocalDate();
            return Optional.of(new WindowMatch(d, LocalDateTime.of(d, start), LocalDateTime.of(d, end)));
        }
        LocalDate d = !cur.isBefore(start) ? now.toLocalDate() : now.toLocalDate().minusDays(1);
        return Optional.of(new WindowMatch(d, LocalDateTime.of(d, start), LocalDateTime.of(d.plusDays(1), end)));
    }

    public static LocalDateTime fullStartAt(BackupPolicy policy, LocalDate bizDate) {
        LocalTime start = parseTime(policy.getWindowStart(), "windowStart");
        LocalTime end = parseTime(policy.getWindowEnd(), "windowEnd");
        LocalTime fullTime = parseTime(policy.getFullTime(), "fullTime");
        LocalDate day = (start.isBefore(end) || !fullTime.isBefore(start)) ? bizDate : bizDate.plusDays(1);
        return LocalDateTime.of(day, fullTime);
    }

    public static Decision decide(
            BackupPolicy policy,
            LocalDate bizDate,
            LocalDateTime now,
            BackupRun latestSuccessFull,
            boolean hasAutoRunForBizDate) {
        if (hasAutoRunForBizDate) return Decision.SKIP;
        if (latestSuccessFull == null) return Decision.FULL;
        DayOfWeek fullDay = DayOfWeek.of(policy.getFullWeekday());
        if (bizDate.getDayOfWeek() == fullDay) {
            return now.isBefore(fullStartAt(policy, bizDate)) ? Decision.WAIT_FOR_FULL_TIME : Decision.FULL;
        }
        LocalDate lastScheduledFull = bizDate.with(TemporalAdjusters.previous(fullDay));
        if (latestSuccessFull.getBizDate() == null || latestSuccessFull.getBizDate().isBefore(lastScheduledFull)) {
            return Decision.FULL;
        }
        return Decision.DELTA;
    }
}
