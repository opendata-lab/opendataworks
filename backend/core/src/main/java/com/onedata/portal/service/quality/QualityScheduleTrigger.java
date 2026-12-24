package com.onedata.portal.service.quality;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.portal.config.FreshnessCheckProperties;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.TableQualityResult;
import com.onedata.portal.entity.TableQualityRule;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.TableQualityResultMapper;
import com.onedata.portal.mapper.TableQualityRuleMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 弱规则的每天定时检查：到了规则设的时刻，当天还没有定时检查记录就检查一次（重启后按记录判断，不会重复）。
 * 和产出后检查互不影响，适合没有产出任务的表，或者想在固定时间确认一次的表。
 * 需要业务日期的规则（业务日期分区、行数波动）按「昨天」检查，和常见的 T+1 日批一致。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class QualityScheduleTrigger {
    static final String TRIGGER = "SCHEDULE";

    private final TableQualityRuleMapper rules;
    private final com.onedata.portal.mapper.SpaceMapper spaces;
    private final TableQualityResultMapper results;
    private final DataTableMapper tables;
    private final TableQualityService quality;
    private final QualityChecks checks;
    private final FreshnessCheckProperties freshness;
    private final Clock clock;
    private final Set<Long> running = ConcurrentHashMap.newKeySet();

    @Scheduled(fixedDelay = 60_000, initialDelay = 90_000)
    public void scan() {
        try {
            tick();
        } catch (Exception e) {
            log.warn("Scheduled quality checks failed: {}", e.getMessage());
        }
    }

    void tick() {
        LocalDateTime now = LocalDateTime.now(clock);
        var due = rules.selectList(Wrappers.<TableQualityRule>lambdaQuery()
                .eq(TableQualityRule::getStrength, "WEAK").eq(TableQualityRule::getEnabled, true)
                .isNotNull(TableQualityRule::getCheckDailyAt));
        for (TableQualityRule rule : due) {
            LocalDateTime at = now.toLocalDate().atTime(LocalTime.parse(rule.getCheckDailyAt()));
            if (now.isBefore(at) || !running.add(rule.getId())) continue;
            try {
                // 按自然日去重：当天把时刻往后改，也不会再跑一次
                Long done = results.selectCount(Wrappers.<TableQualityResult>lambdaQuery()
                        .eq(TableQualityResult::getRuleId, rule.getId()).eq(TableQualityResult::getTrigger, TRIGGER)
                        .ge(TableQualityResult::getCreatedAt, now.toLocalDate().atStartOfDay()));
                if (done != null && done > 0) continue;
                run(rule, now);
            } catch (Exception e) {
                log.warn("Scheduled quality check of rule {} failed", rule.getId(), e);
            } finally {
                running.remove(rule.getId());
            }
        }
    }

    private void run(TableQualityRule rule, LocalDateTime now) {
        DataTable table = tables.selectById(rule.getTableId());
        if (table == null || table.getClusterId() == null || !"active".equals(table.getStatus())) return;
        var params = quality.params(rule);
        if ("FRESHNESS".equals(rule.getRuleType())
                && (!freshness.isEnabled() || !QualityMeasurement.hasFreshnessThreshold(params))) return;
        // 旧规则没有记录保存时的空间：用产出这张表的工作流所在的空间
        Long spaceId = rule.getSpaceId() != null && active(rule.getSpaceId()) ? rule.getSpaceId() : rules.producerSpace(table.getId());
        if (spaceId != null && !active(spaceId)) spaceId = null; // 空间已删除：不用它的账号查、也不往那里发通知
        if (spaceId == null) {
            log.warn("Scheduled quality check of rule {} skipped: no space recorded and no producing workflow; save the rule again", rule.getId());
            return;
        }
        String date = QualityMeasurement.needsDate(rule.getRuleType(), rule.getStrength(), params)
                ? now.toLocalDate().minusDays(1).toString() : null;
        checks.check(table, rule, params, date, spaceId, null, null, "system", TRIGGER);
    }

    private boolean active(Long spaceId) {
        var space = spaces.selectById(spaceId);
        return space != null && space.getDeletedAt() == null;
    }
}
