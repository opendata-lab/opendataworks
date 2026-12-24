package com.onedata.portal.service.quality;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.config.FreshnessCheckProperties;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.TableQualityRule;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.TableQualityResultMapper;
import com.onedata.portal.mapper.TableQualityRuleMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.service.DolphinSchedulerService;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class QualityAfterRunTrigger {
    private final TableTaskRelationMapper relations;
    private final DataTableMapper tables;
    private final TableQualityRuleMapper rules;
    private final TableQualityService quality;
    private final QualityChecks checks;
    private final DolphinSchedulerService scheduler;
    private final ObjectMapper json;
    private final FreshnessCheckProperties freshness;

    private final java.util.Set<String> running = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final TableQualityResultMapper results;

    public void onWorkflowSucceeded(DataWorkflow workflow, DolphinConfig target, Long instanceId) {
        onWorkflowSucceeded(workflow, target, instanceId, false);
    }

    /**
     * 每个成功实例的每条弱规则只检查一次（按结果表里的实例号去重，不依赖运行记录缓存）。
     * 补数实例只跑与业务日期相关的规则，不跑新鲜度：补数写的是过去的日期，不代表「最新数据多旧」。
     */
    @Async
    public void onWorkflowSucceeded(DataWorkflow workflow, DolphinConfig target, Long instanceId, boolean backfill) {
        String key = workflow.getId() + ":" + instanceId;
        if (!running.add(key)) return;
        try {
            run(workflow, target, instanceId, backfill);
        } finally {
            running.remove(key);
        }
    }

    private void run(DataWorkflow workflow, DolphinConfig target, Long instanceId, boolean backfill) {
        var ids = relations.selectWriteTableIdsByWorkflow(workflow.getId());
        if (ids.isEmpty()) return;
        var activeTables = tables.selectBatchIds(ids).stream()
                .filter(t -> t.getClusterId() != null && "active".equals(t.getStatus()))
                .collect(Collectors.toMap(DataTable::getId, Function.identity()));
        if (activeTables.isEmpty()) return;
        var enabled = rules.selectList(Wrappers.<TableQualityRule>lambdaQuery()
                .in(TableQualityRule::getTableId, activeTables.keySet())
                .eq(TableQualityRule::getStrength, "WEAK").eq(TableQualityRule::getEnabled, true)
                .eq(TableQualityRule::getCheckAfterRun, true));
        String date = null;
        boolean lookedUpDate = false;
        for (var rule : enabled) {
            try {
                if (backfill && "FRESHNESS".equals(rule.getRuleType())) continue;
                if (results.countForInstance(rule.getId(), instanceId) > 0) continue;
                var params = quality.params(rule);
                if ("FRESHNESS".equals(rule.getRuleType())
                        && (!freshness.isEnabled() || !QualityMeasurement.hasFreshnessThreshold(params))) continue;
                if (!lookedUpDate && QualityMeasurement.needsDate(rule.getRuleType(), rule.getStrength(), params)) {
                    lookedUpDate = true;
                    date = businessDate(scheduler, json, workflow, target, instanceId);
                }
                checks.check(activeTables.get(rule.getTableId()), rule, params, date, workflow.getSpaceId(),
                        workflow.getId(), instanceId, "system");
            } catch (Exception e) {
                log.warn("Workflow {} instance {} quality rule {} failed to run", workflow.getId(), instanceId, rule.getId(), e);
            }
        }
    }

    static String businessDate(DolphinSchedulerService scheduler, ObjectMapper json,
                               DataWorkflow workflow, DolphinConfig target, Long instanceId) {
        try {
            var instance = scheduler.instanceAtTarget(target, workflow.getWorkflowCode(), instanceId);
            String params = instance == null ? null : instance.getGlobalParams();
            if (params != null) {
                for (var param : json.readTree(params)) {
                    if ("biz_date".equals(param.path("prop").asText())) {
                        return DolphinDateParam.resolve(param.path("value").asText(null),
                                instance.getScheduleTime(), instance.getStartTime());
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Could not read biz_date for workflow {} instance {}", workflow.getId(), instanceId, e);
        }
        return null;
    }
}
