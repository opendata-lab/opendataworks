package com.onedata.portal.service.quality;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.dolphin.DolphinTaskInstance;
import com.onedata.portal.dto.execution.WorkflowTaskInstanceExecution;
import com.onedata.portal.dto.execution.WorkflowTaskInstanceExecution.RuleResult;
import com.onedata.portal.dto.workflow.WorkflowInstanceSummary;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.TableQualityResult;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.TableQualityResultMapper;
import com.onedata.portal.mapper.WorkflowQualityCheckMapper;
import com.onedata.portal.mapper.WorkflowQualityCheckMapper.Node;
import com.onedata.portal.service.DolphinExecutionMapper;
import com.onedata.portal.service.DolphinSchedulerService;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Slf4j
@Service
@RequiredArgsConstructor
public class QualityNodeRunService {
    /** 旧版本发布的检查 SQL 把标记放在末尾，新版 Doris 放在 FROM 之前：两种都认。 */
    private static final Pattern RULE_SET = Pattern.compile("'odw_quality_rule_set:([a-f0-9]{64})' AS odw_rule_set");

    private final WorkflowQualityCheckMapper registry;
    private final DataTableMapper tables;
    private final TableQualityResultMapper results;
    private final WorkflowQualityChecks definitions;
    private final QualityChecks checks;
    private final DolphinSchedulerService scheduler;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;

    public void sync(DataWorkflow workflow, DolphinConfig target, List<WorkflowInstanceSummary> instances, LocalDateTime now) {
        if (instances == null || instances.isEmpty()) return;
        var nodes = nodes(workflow.getId());
        if (nodes.isEmpty()) return;
        // 按完成时间处理：后完成的结果后写入，才能正确决定哪次通过消掉哪次失败
        for (var instance : instances.stream().filter(i -> i != null && i.getInstanceId() != null)
                .sorted(Comparator.comparing((WorkflowInstanceSummary i) -> DolphinExecutionMapper.parseDateTime(i.getEndTime()),
                        Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(WorkflowInstanceSummary::getInstanceId)).toList()) {
            var end = DolphinExecutionMapper.parseDateTime(instance.getEndTime());
            if (end != null && end.isBefore(now.minusHours(24))) continue;
            try {
                var tasks = scheduler.verifiedTasks(target, workflow.getWorkflowCode(), instance.getInstanceId());
                record(workflow, target, instance.getInstanceId(), tasks, nodes);
            } catch (Exception e) {
                log.warn("Could not sync quality results for workflow {} instance {}", workflow.getId(), instance.getInstanceId(), e);
            }
        }
    }

    Map<Long, Node> nodes(Long workflowId) {
        return registry.nodes(List.of(workflowId)).stream().collect(Collectors.toMap(Node::dolphinTaskCode, Function.identity()));
    }

    void record(DataWorkflow workflow, DolphinConfig target, Long instanceId, List<DolphinTaskInstance> tasks,
                Map<Long, Node> nodes) {
        var observed = nodeResults(workflow.getId(), instanceId);
        String date = null;
        boolean lookedUp = false;
        for (var task : tasks.stream().filter(Objects::nonNull)
                .filter(t -> t.getId() != null && t.getEndTime() != null)
                .sorted(Comparator.comparing(DolphinTaskInstance::getEndTime).thenComparing(DolphinTaskInstance::getId)).toList()) {
            String state = DolphinExecutionMapper.mapStatus(task.getState());
            var node = nodes.get(task.getTaskCode());
            if (node == null || observed.containsKey(task.getId()) || !Set.of("success", "failed").contains(state)) {
                continue;
            }
            var published = executedRules(task);
            if (published.isEmpty()) {
                log.warn("Missing quality rule set for task instance {} (code {})", task.getId(), task.getTaskCode());
                continue;
            }
            if (!lookedUp && published.stream().anyMatch(StrongRuleSql.Rule::needsDate)) {
                date = QualityAfterRunTrigger.businessDate(scheduler, json, workflow, target, instanceId);
                lookedUp = true;
            }
            String bizDate = date;
            transaction.executeWithoutResult(tx -> {
                // This lock also serializes scheduled observations with concurrent monitor readers or redeployment.
                if (registry.lockNode(node.dolphinTaskCode()) == null
                        || nodeResults(workflow.getId(), instanceId).containsKey(task.getId())) return;
                var table = tables.selectById(node.tableId());
                if (table == null) return;
                for (var rule : published) {
                    checks.recordNode(table, rule, bizDate, workflow.getSpaceId(), workflow.getId(), instanceId, task.getId(),
                            "failed".equals(state));
                }
            });
        }
    }

    private List<StrongRuleSql.Rule> executedRules(DolphinTaskInstance task) {
        try {
            if (task.getTaskParams() == null) return List.of();
            var matcher = RULE_SET.matcher(json.readTree(task.getTaskParams()).path("sql").asText().stripTrailing());
            return matcher.find() ? definitions.readRules(registry.ruleSet(task.getTaskCode(), matcher.group(1))) : List.of();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取质量检查实例的任务参数", e);
        }
    }

    public void decorate(Long workflowId, Long instanceId, List<WorkflowTaskInstanceExecution> rows, Map<Long, DataTask> tasks) {
        var nodes = nodes(workflowId);
        if (nodes.isEmpty()) return;
        var observed = nodeResults(workflowId, instanceId);
        var byId = tasks.values().stream().collect(Collectors.toMap(DataTask::getId, Function.identity()));
        for (var row : rows) {
            var node = nodes.get(row.getDolphinTaskCode());
            if (node == null) continue;
            var producer = byId.get(node.producerTaskId());
            row.setQualityProducerTaskId(node.producerTaskId());
            row.setQualityProducerTaskCode(producer == null ? null : producer.getDolphinTaskCode());
            row.setQualityNodeActive(node.publishedRuleHash() != null);
            row.setQualityResults(observed.getOrDefault(row.getTaskInstanceId(), List.of()).stream()
                    .map(r -> new RuleResult(r.getRuleLabel(), r.getStatus(), r.getActualValue(), r.getMessage())).toList());
        }
    }

    private Map<Long, List<TableQualityResult>> nodeResults(Long workflowId, Long instanceId) {
        return results.nodeResults(workflowId, instanceId).stream()
                .collect(Collectors.groupingBy(TableQualityResult::getTaskInstanceId));
    }
}
