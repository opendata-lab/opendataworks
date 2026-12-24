package com.onedata.portal.service.quality;

import com.fasterxml.jackson.databind.JsonNode;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.TableQualityResult;
import com.onedata.portal.entity.TableQualityRule;
import com.onedata.portal.mapper.TableQualityResultMapper;
import com.onedata.portal.mapper.TableQualityRuleMapper;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.service.freshness.FreshnessCheckService;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class QualityChecks {
    public record Failed(Long spaceId, Long resultId) {}

    private final QualityMeasurement measurement;
    private final TableQualityRuleMapper rules;
    private final TableQualityResultMapper results;
    private final FreshnessCheckService freshness;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transaction;

    public QualityChecks(QualityMeasurement measurement, TableQualityRuleMapper rules, TableQualityResultMapper results,
                         FreshnessCheckService freshness, ApplicationEventPublisher events, TransactionTemplate transaction) {
        this.measurement = measurement;
        this.rules = rules;
        this.results = results;
        this.freshness = freshness;
        this.events = events;
        this.transaction = transaction;
    }

    TableQualityResult check(DataTable table, TableQualityRule rule, JsonNode params, String date, Long spaceId,
                             Long workflowId, Long instanceId, String operator) {
        return check(table, rule, params, date, spaceId, workflowId, instanceId, operator, instanceId == null ? "MANUAL" : "AFTER_RUN");
    }

    /** trigger：MANUAL 手动、AFTER_RUN 产出后、SCHEDULE 每天定时。 */
    TableQualityResult check(DataTable table, TableQualityRule rule, JsonNode params, String date, Long spaceId,
                             Long workflowId, Long instanceId, String operator, String trigger) {
        boolean preview = rule.getId() == null;
        TableQualityResult result = new TableQualityResult();
        result.setRuleId(rule.getId());
        result.setTableId(table.getId());
        result.setRuleType(rule.getRuleType());
        result.setStrength(rule.getStrength());
        result.setTrigger(trigger);
        result.setWorkflowId(workflowId);
        result.setWorkflowInstanceId(instanceId);
        var outcome = DatasourceSubjectAccessService.inFreshnessSpace(spaceId, () -> measure(table, rule, params, date));
        result.setStatus(outcome.status());
        result.setActualValue(outcome.value());
        result.setMessage(outcome.message());
        result.setCreatedAt(now());
        if (preview) return result;
        return transaction.execute(status -> {
            TableQualityRule current = rules.lock(rule.getId());
            if (current == null || !Boolean.TRUE.equals(current.getEnabled())
                    || !Objects.equals(current.getUpdatedAt(), rule.getUpdatedAt())
                    || !Objects.equals(current.getParams(), rule.getParams())
                    || !Objects.equals(current.getStrength(), rule.getStrength())
                    || !Objects.equals(current.getRuleType(), rule.getRuleType())) {
                result.setStatus("ERROR");
                result.setMessage("规则已变更，请重新检查");
                return result;
            }
            result.setCreatedAt(now());
            results.insert(result);
            if ("PASS".equals(result.getStatus())) results.resolveEarlier(result);
            if (outcome.freshness() != null) {
                freshness.record(table, outcome.freshness(), "SCHEDULE".equals(trigger) ? "schedule" : instanceId == null ? "manual" : "workflow",
                        operator, workflowId, instanceId);
            }
            if ("FAIL".equals(result.getStatus())) events.publishEvent(new Failed(spaceId, result.getId()));
            return result;
        });
    }

    void recordNode(DataTable table, StrongRuleSql.Rule rule, String date, Long spaceId,
                    Long workflowId, Long instanceId, Long taskInstanceId, boolean nodeFailed) {
        var outcome = DatasourceSubjectAccessService.inFreshnessSpace(spaceId,
                () -> measureNode(table, rule, date));
        // 节点已在 Dolphin 里拦下了工作流，平台复测出错也要按未通过记录并通知，不能只留一条 ERROR。
        if (nodeFailed && "ERROR".equals(outcome.status())) {
            outcome = new QualityMeasurement.Outcome("FAIL", null, "检查节点未通过；平台复测出错：" + outcome.message(), null);
        }
        var result = new TableQualityResult();
        result.setRuleId(rule.id());
        result.setTableId(table.getId());
        result.setRuleType(rule.type());
        result.setRuleLabel(rule.label());
        result.setStrength("STRONG");
        result.setTrigger("NODE");
        result.setWorkflowId(workflowId);
        result.setWorkflowInstanceId(instanceId);
        result.setTaskInstanceId(taskInstanceId);
        result.setStatus(outcome.status());
        result.setActualValue(outcome.value());
        result.setMessage(outcome.message());
        result.setCreatedAt(now());
        results.insert(result);
        if ("PASS".equals(result.getStatus())) results.resolveEarlier(result);
        if ("FAIL".equals(result.getStatus())) events.publishEvent(new Failed(spaceId, result.getId()));
    }

    private QualityMeasurement.Outcome measureNode(DataTable table, StrongRuleSql.Rule rule, String date) {
        try {
            if (rule.needsDate()) QualityMeasurement.parseDate(date);
            return measurement.measureNode(table, rule, date);
        } catch (Exception e) {
            return measurementError(e);
        }
    }

    private QualityMeasurement.Outcome measure(DataTable table, TableQualityRule rule, JsonNode params, String date) {
        try {
            if (QualityMeasurement.needsDate(rule.getRuleType(), rule.getStrength(), params)) QualityMeasurement.parseDate(date);
            return measurement.measure(table, rule.getRuleType(), rule.getStrength(), params, date);
        } catch (Exception e) {
            return measurementError(e);
        }
    }

    private static QualityMeasurement.Outcome measurementError(Exception e) {
        String message = Objects.requireNonNullElse(e.getMessage(), "质量检查执行失败");
        return new QualityMeasurement.Outcome("ERROR", null, message.substring(0, Math.min(message.length(), 500)), null);
    }

    private static LocalDateTime now() {
        return LocalDateTime.now().truncatedTo(ChronoUnit.MICROS);
    }
}
