package com.onedata.portal.service.quality;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.workflow.WorkflowQualityCheckView;
import com.onedata.portal.dto.workflow.WorkflowQualityCheckView.Check;
import com.onedata.portal.dto.workflow.WorkflowQualityCheckView.RuleLabel;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskDefinition;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskEdge;
import com.onedata.portal.dto.workflow.runtime.RuntimeWorkflowDefinition;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import com.onedata.portal.mapper.WorkflowQualityCheckMapper.Node;
import com.onedata.portal.mapper.WorkflowQualityCheckMapper.Output;
import com.onedata.portal.service.DolphinDatasourceSyncService;
import com.onedata.portal.service.DolphinSchedulerService;
import com.onedata.portal.service.DolphinSchedulerService.TaskLocationPayload;
import com.onedata.portal.service.DolphinSchedulerService.TaskRelationPayload;
import com.onedata.portal.service.TableVisibility;
import com.onedata.portal.service.quality.StrongRuleSql.Rule;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class WorkflowQualityChecks {
    private final WorkflowQualityCheckMapper registry;
    private final TableQualityRuleMapper rules;
    private final DataTableMapper tables;
    private final DataTaskMapper tasks;
    private final DorisClusterMapper clusters;
    private final SpaceDatasourceMapper datasources;
    private final DolphinSchedulerService scheduler;
    private final ObjectMapper json;
    private final SpaceMapper spaces;

    private record Change(Output output, DataTable table, List<Rule> rules, String snapshot, String hash, Node previous) {
        String action() {
            if (hash == null) return "REMOVE";
            if (previous == null || previous.publishedRuleHash() == null) return "ADD";
            return hash.equals(previous.publishedRuleHash()) ? null : "CHANGE";
        }
    }

    public WorkflowQualityCheckView status(Long workflowId) {
        var changes = changes(List.of(workflowId));
        var taskById = lookup(changes.stream().map(c -> c.output().producerTaskId()).toList(),
                tasks::selectBatchIds, DataTask::getId);
        var checks = changes.stream().map(c -> {
            var task = taskById.get(c.output().producerTaskId());
            var oldRules = new HashSet<>(publishedRules(c.previous()));
            var labels = (c.hash() == null ? publishedRules(c.previous()) : c.rules()).stream()
                    .map(r -> new RuleLabel(r.id(), r.label(), oldRules.contains(r) && !"ADD".equals(c.action())))
                    .toList();
            return new Check(c.output().tableId(), c.table() == null ? String.valueOf(c.output().tableId())
                    : name(c.table()), c.output().producerTaskId(), task == null ? null : task.getTaskName(),
                    c.action(), labels);
        }).toList();
        return new WorkflowQualityCheckView(checks.stream().anyMatch(c -> c.change() != null), checks);
    }

    public Set<Long> needsRepublish(List<Long> workflowIds) {
        return changes(workflowIds).stream().filter(c -> c.action() != null).map(c -> c.output().workflowId())
                .collect(Collectors.toSet());
    }

    private List<Change> changes(List<Long> workflowIds) {
        if (workflowIds.isEmpty()) return List.of();
        var outputs = registry.outputs(workflowIds);
        var previous = registry.nodes(workflowIds).stream()
                .collect(Collectors.toMap(Node::output, Function.identity()));
        var tableIds = new LinkedHashSet<Long>();
        outputs.forEach(o -> tableIds.add(o.tableId()));
        var byTable = tableIds.isEmpty() ? Map.<Long, List<Rule>>of() :
                rules.selectList(Wrappers.<TableQualityRule>lambdaQuery().in(TableQualityRule::getTableId, tableIds)
                                .eq(TableQualityRule::getEnabled, true).eq(TableQualityRule::getStrength, "STRONG")
                                .orderByAsc(TableQualityRule::getId)).stream()
                        .collect(Collectors.groupingBy(TableQualityRule::getTableId,
                                Collectors.mapping(r -> new Rule(r.getId(), r.getRuleType(), params(r)), Collectors.toList())));
        var affected = new LinkedHashSet<Output>();
        outputs.stream().filter(o -> byTable.containsKey(o.tableId())).forEach(affected::add);
        previous.values().stream().filter(n -> n.publishedRuleHash() != null).map(Node::output).forEach(affected::add);
        var tableById = lookup(affected.stream().map(Output::tableId).toList(), tables::selectBatchIds, DataTable::getId);
        var current = Set.copyOf(outputs);
        var result = new ArrayList<Change>();
        for (var output : affected) {
            var table = tableById.get(output.tableId());
            var enabled = current.contains(output) && table != null
                    ? byTable.getOrDefault(output.tableId(), List.of()) : List.<Rule>of();
            var snapshot = enabled.isEmpty() ? null : writeRules(enabled);
            result.add(new Change(output, table, enabled, snapshot, snapshot == null ? null : hash(snapshot),
                    previous.get(output)));
        }
        return result;
    }

    public List<Node> append(DataWorkflow workflow, DolphinConfig target, boolean hasBizDate,
                             Map<Long, DataTask> producers, List<Map<String, Object>> definitions,
                             List<TaskRelationPayload> relations, List<TaskLocationPayload> locations) {
        var checks = changes(List.of(workflow.getId()));
        if (checks.isEmpty()) return List.of();
        var originalEdges = List.copyOf(relations);
        var byProducer = new HashMap<Long, List<Long>>();
        var usedNames = definitions.stream().map(d -> (String) d.get("name")).collect(Collectors.toSet());
        var producerDefinitions = definitions.stream().collect(Collectors.toMap(d -> d.get("code"), Function.identity()));
        var published = new ArrayList<Node>();
        for (var check : checks) {
            if (check.hash() == null) {
                var old = check.previous();
                published.add(new Node(workflow.getId(), old.tableId(), old.producerTaskId(), old.dolphinTaskCode(), null, old.publishedRules()));
                continue;
            }
            var producer = producers.get(check.output().producerTaskId());
            if (!hasBizDate && check.rules().stream().anyMatch(Rule::needsDate)) {
                throw new BusinessException("质量检查：" + name(check.table()) + " 需要工作流全局参数 biz_date");
            }
            var endpoint = clusters.selectById(check.table().getClusterId());
            var source = datasources.selectOne(Wrappers.<SpaceDatasource>lambdaQuery()
                    .eq(SpaceDatasource::getSpaceId, workflow.getSpaceId())
                    .eq(SpaceDatasource::getClusterId, check.table().getClusterId()));
            if (source == null || !DolphinDatasourceSyncService.STATUS_SYNCED.equals(source.getDolphinSyncStatus())
                    || source.getDolphinDatasourceId() == null || source.getDolphinDatasourceId() <= 0 || endpoint == null) {
                throw new BusinessException("质量检查：" + name(check.table()) + " 的空间数据源未同步到 Dolphin");
            }
            if (!"active".equalsIgnoreCase(source.getStatus())) {
                throw new BusinessException("质量检查：" + name(check.table()) + " 的空间数据源已停用");
            }
            // 数据源 id 只在它同步到的那个 Dolphin 里有效（与普通 SQL 任务的环境检查一致）
            var space = spaces.selectById(source.getSpaceId());
            if (space != null && space.getDolphinConfigId() != null && !space.getDolphinConfigId().equals(target.getId())) {
                throw new BusinessException("质量检查：" + name(check.table()) + " 的空间数据源同步在另一个调度环境");
            }
            boolean doris = "DORIS".equalsIgnoreCase(endpoint.getSourceType());
            if (!doris && !"MYSQL".equalsIgnoreCase(endpoint.getSourceType())) {
                throw new BusinessException("质量检查只支持 Doris / MySQL 数据源");
            }
            long code = check.previous() == null ? scheduler.nextTaskCode() : check.previous().dolphinTaskCode();
            String baseName = "质量检查：" + name(check.table());
            String taskName = baseName;
            for (int suffix = 2; !usedNames.add(taskName); suffix++) taskName = baseName + " (" + suffix + ")";
            // 规则集标记作为 SELECT 列表的最后一列：Doris 的检查 SQL 以 FROM 结尾，不能再往末尾追加列
            String sql = StrongRuleSql.guard(check.table(), check.rules(), doris,
                    "'odw_quality_rule_set:" + check.hash() + "' AS odw_rule_set");
            String datasourceType = DolphinDatasourceSyncService.dolphinDatasourceType(endpoint.getSourceType());
            var producerDefinition = producerDefinitions.get(producer.getDolphinTaskCode());
            if (producerDefinition != null && "SQL".equals(producerDefinition.get("taskType"))
                    && producerDefinition.get("taskParams") instanceof DolphinSchedulerService.TaskParams params
                    && source.getDolphinDatasourceId().equals(params.getDatasource()) && params.getType() != null) {
                datasourceType = params.getType();
            }
            definitions.add(scheduler.buildTaskDefinitionAtTarget(target, code, 1, taskName, taskName, sql,
                    "MEDIUM", 0, 1, 0, "SQL", source.getDolphinDatasourceId(), datasourceType,
                    producer.getDolphinFlag(), null, null));
            relations.add(scheduler.buildRelation(producer.getDolphinTaskCode(), producer.getDolphinTaskVersion(), code, 1));
            locations.add(scheduler.buildLocation(code, 1, locations.size()));
            byProducer.computeIfAbsent(producer.getDolphinTaskCode(), k -> new ArrayList<>()).add(code);
            published.add(new Node(workflow.getId(), check.output().tableId(), producer.getId(), code, check.hash(), check.snapshot()));
        }
        for (var edge : originalEdges) {
            var predecessors = byProducer.get(edge.getPreTaskCode());
            if (predecessors == null) continue;
            relations.remove(edge);
            for (long code : predecessors) {
                relations.add(scheduler.buildRelation(code, 1, edge.getPostTaskCode(), edge.getPostTaskVersion()));
            }
        }
        return published;
    }

    public void recordPublished(Long workflowId, List<Node> nodes) {
        for (var node : nodes) {
            if (node.publishedRuleHash() == null) registry.retire(workflowId, node.dolphinTaskCode());
            else {
                registry.publish(workflowId, node);
                registry.saveRuleSet(node);
            }
        }
    }

    public void stripNodes(RuntimeWorkflowDefinition definition) {
        if (definition.getTasks() == null || definition.getTasks().isEmpty()) return;
        var codes = definition.getTasks().stream().map(RuntimeTaskDefinition::getTaskCode).filter(Objects::nonNull).toList();
        if (codes.isEmpty()) return;
        Set<Long> registered = new HashSet<>(registry.registeredCodes(codes));
        if (registered.isEmpty()) return;
        var parents = new HashMap<Long, Long>();
        for (var edge : definition.getExplicitEdges()) {
            if (registered.contains(edge.getDownstreamTaskCode())) {
                parents.put(edge.getDownstreamTaskCode(), edge.getUpstreamTaskCode());
            }
        }
        var collapsed = new LinkedHashSet<RuntimeTaskEdge>();
        for (var edge : definition.getExplicitEdges()) {
            if (registered.contains(edge.getDownstreamTaskCode())) continue;
            Long parent = edge.getUpstreamTaskCode();
            if (registered.contains(parent)) parent = parents.get(parent);
            if (parent != null) collapsed.add(new RuntimeTaskEdge(parent, edge.getDownstreamTaskCode()));
        }
        definition.setExplicitEdges(new ArrayList<>(collapsed));
        definition.setTasks(definition.getTasks().stream().filter(t -> !registered.contains(t.getTaskCode())).toList());
    }

    // 不依赖 TableQualityService：它经 DataTableService → WorkflowService → WorkflowQueryService 绕回这里，形成启动期循环依赖
    private com.fasterxml.jackson.databind.JsonNode params(TableQualityRule rule) {
        try {
            return json.readTree(rule.getParams());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取质量规则参数", e);
        }
    }

    static String name(DataTable table) {
        return table.getDbName() + "." + TableVisibility.name(table.getDbName(), table.getTableName());
    }

    List<Rule> publishedRules(Node node) {
        return readRules(node == null ? null : node.publishedRules());
    }

    List<Rule> readRules(String snapshot) {
        try {
            return snapshot == null ? List.of() : json.readValue(snapshot, new TypeReference<List<Rule>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取已发布质量规则", e);
        }
    }

    private String writeRules(List<Rule> enabled) {
        try {
            return json.writeValueAsString(enabled);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法保存已发布质量规则", e);
        }
    }

    private static String hash(String snapshot) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(snapshot.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static <T> Map<Long, T> lookup(Collection<Long> ids, Function<Collection<Long>, List<T>> load,
                                          Function<T, Long> key) {
        return ids.isEmpty() ? Map.of() : load.apply(new LinkedHashSet<>(ids)).stream()
                .collect(Collectors.toMap(key, Function.identity()));
    }
}
