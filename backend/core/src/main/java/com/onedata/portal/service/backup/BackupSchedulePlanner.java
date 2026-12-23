package com.onedata.portal.service.backup;

import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRun;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.Optional;
import org.springframework.util.StringUtils;

/**
 * 纯调度决策器：备份窗口（含跨零点）、业务日与全量/增量/等待判定。
 */
public final class BackupSchedulePlanner {

    public static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    public enum Decision {
        SKIP,
        WAIT_FOR_FULL_TIME,
        FULL,
        DELTA
    }

    public record WindowMatch(LocalDate bizDate, LocalDateTime startAt, LocalDateTime endAt) {}

    private BackupSchedulePlanner() {}

    public static LocalTime parseTime(String text, String fieldName) {
        if (!StringUtils.hasText(text)) {
            throw new IllegalArgumentException(fieldName + " 不能为空");
        }
        try {
            return LocalTime.parse(text.trim(), HH_MM);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(fieldName + " 格式必须为 HH:mm");
        }
    }

    public static boolean isTimeInWindow(LocalTime target, LocalTime start, LocalTime end) {
        if (start.equals(end)) {
            return false;
        }
        if (start.isBefore(end)) {
            return !target.isBefore(start) && target.isBefore(end);
        }
        // Crosses midnight, e.g., 22:00 - 04:00
        return !target.isBefore(start) || target.isBefore(end);
    }

    public static Optional<WindowMatch> resolveWindow(BackupPolicy policy, LocalDateTime now) {
        if (policy == null || now == null) {
            return Optional.empty();
        }
        LocalTime start = parseTime(policy.getWindowStart(), "windowStart");
        LocalTime end = parseTime(policy.getWindowEnd(), "windowEnd");
        LocalTime current = now.toLocalTime();
        if (!isTimeInWindow(current, start, end)) {
            return Optional.empty();
        }
        if (start.isBefore(end)) {
            LocalDate bizDate = now.toLocalDate();
            return Optional.of(new WindowMatch(
                    bizDate, LocalDateTime.of(bizDate, start), LocalDateTime.of(bizDate, end)));
        }
        LocalDate bizDate = !current.isBefore(start) ? now.toLocalDate() : now.toLocalDate().minusDays(1);
        return Optional.of(new WindowMatch(
                bizDate,
                LocalDateTime.of(bizDate, start),
                LocalDateTime.of(bizDate.plusDays(1), end)));
    }

    public static LocalDate nextWindowBizDate(BackupPolicy policy, LocalDateTime now) {
        Optional<WindowMatch> current = resolveWindow(policy, now);
        if (current.isPresent()) {
            return current.get().bizDate();
        }
        LocalTime start = parseTime(policy.getWindowStart(), "windowStart");
        LocalDate today = now.toLocalDate();
        return now.toLocalTime().isBefore(start) ? today : today.plusDays(1);
    }

    public static LocalDateTime fullStartAt(BackupPolicy policy, LocalDate bizDate) {
        LocalTime start = parseTime(policy.getWindowStart(), "windowStart");
        LocalTime end = parseTime(policy.getWindowEnd(), "windowEnd");
        LocalTime fullTime = parseTime(policy.getFullTime(), "fullTime");
        if (start.isBefore(end) || !fullTime.isBefore(start)) {
            return LocalDateTime.of(bizDate, fullTime);
        }
        return LocalDateTime.of(bizDate.plusDays(1), fullTime);
    }

    /**
     * 决定当前窗口内的自动备份动作：
     * 1. 当天已有自动记录 → SKIP；
     * 2. 首次、换仓（活跃仓尚无成功全量）→ 窗口开始即 FULL；
     * 3. 上次应做全量未成功（最近一个全量日早于 bizDate 且最后成功全量早于该日）→ 窗口开始即 FULL；
     * 4. 当天是全量日 → 等到 fullTime 再 FULL；
     * 5. 其余日 → 窗口开始即 DELTA。
     */
    public static Decision decide(
            BackupPolicy policy,
            LocalDate bizDate,
            LocalDateTime now,
            BackupRun latestSuccessFullOnActiveRepo,
            boolean hasAutoRunForBizDate) {
        if (hasAutoRunForBizDate) {
            return Decision.SKIP;
        }
        if (latestSuccessFullOnActiveRepo == null) {
            return Decision.FULL;
        }
        DayOfWeek fullDay = DayOfWeek.of(policy.getFullWeekday());
        if (bizDate.getDayOfWeek() == fullDay) {
            LocalDateTime fullAt = fullStartAt(policy, bizDate);
            return now.isBefore(fullAt) ? Decision.WAIT_FOR_FULL_TIME : Decision.FULL;
        }
        LocalDate lastScheduledFullDay = bizDate.with(TemporalAdjusters.previous(fullDay));
        LocalDate lastFullBizDate = latestSuccessFullOnActiveRepo.getBizDate();
        if (lastFullBizDate == null || lastFullBizDate.isBefore(lastScheduledFullDay)) {
            return Decision.FULL;
        }
        return Decision.DELTA;
    }
}
