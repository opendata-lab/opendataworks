package com.onedata.portal.service.quality;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.PageResult;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.TableQualityResult;
import com.onedata.portal.entity.TableQualityRule;
import com.onedata.portal.entity.WorkflowRun;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.WorkflowRunMapper;
import com.onedata.portal.mapper.TableQualityResultMapper;
import com.onedata.portal.mapper.TableQualityResultMapper.Counts;
import com.onedata.portal.mapper.TableQualityRuleMapper;
import com.onedata.portal.mapper.TableQualityRuleMapper.Producer;
import com.onedata.portal.service.DataTableService;
import com.onedata.portal.service.SpaceAccessService;
import com.onedata.portal.service.freshness.TableFreshnessService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
public class TableQualityService {
    /** checkAfterRun / checkDailyAt 只对弱规则有效；不传时保持原来的行为（产出后检查、不定时）。 */
    public record Form(String ruleType, String strength, JsonNode params, Boolean enabled,
                       Boolean checkAfterRun, String checkDailyAt) {
        public Form(String ruleType, String strength, JsonNode params, Boolean enabled) {
            this(ruleType, strength, params, enabled, null, null);
        }
    }
    public record Check(String bizDate, Form draft) {}
    public record TableRef(Long id, String name, String database, String owner) {
        static TableRef of(DataTable table) {
            return new TableRef(table.getId(), table.getTableName(), table.getDbName(), table.getOwner());
        }
    }
    public record Rule(Long id, String ruleType, String strength, JsonNode params, boolean enabled,
                       boolean checkAfterRun, String checkDailyAt,
                       TableRef table, String sourceType, List<Producer> producers, List<TableQualityResult> recent) {}
    public record Run(TableRef table, TableQualityResult result, Long runId) {}
    public record TableSummary(long ruleCount, TableQualityResult latest) {}
    public record Problem(TableRef table, long failures, LocalDateTime latest, String ruleType, String strength, String actualValue) {}
    public record Dashboard(Counts counts, long coveredTables, long totalTables, List<Problem> problems) {}

    private final DataTableMapper tableMapper;
    private final DorisClusterMapper clusters;
    private final WorkflowRunMapper runs;
    private final DataTableService tables;
    private final SpaceAccessService spaces;
    private final TableQualityRuleMapper rules;
    private final TableQualityResultMapper results;
    private final QualityMeasurement measurement;
    private final QualityChecks checks;
    private final ObjectMapper json;

    public List<Rule> tableRules(Long tableId) {
        var table = tables.requireVisible(tableId, null);
        return describe(rules.selectList(ruleQuery(Set.of(tableId))), Map.of(tableId, table));
    }

    public List<Producer> producers(Long tableId) {
        tables.requireVisible(tableId, null);
        return rules.producers(tableId, spaces.current());
    }

    @Transactional
    public Rule save(Long tableId, Long ruleId, Form form) {
        DataTable table = writableTable(tableId);
        TableQualityRule rule = ruleId == null ? new TableQualityRule() : requireRule(tableId, rules.lock(ruleId));
        applyForm(table, rule, form);
        if (ruleId == null) {
            rule.setCreatedBy(rule.getUpdatedBy());
            rules.insert(rule);
        } else {
            rules.updateById(rule);
        }
        return describe(List.of(rule), Map.of(tableId, table)).get(0);
    }

    @Transactional
    public List<Producer> delete(Long tableId, Long ruleId) {
        writableTable(tableId);
        requireRule(tableId, rules.lock(ruleId));
        rules.deleteById(ruleId);
        return rules.producers(tableId, spaces.current());
    }

    public TableQualityResult check(Long tableId, Long ruleId, Check request) {
        DataTable table = writableTable(tableId);
        String date = request == null ? null : request.bizDate();
        Form draft = request == null ? null : request.draft();
        TableQualityRule rule;
        if (draft != null) {
            if (ruleId != null) requireRule(tableId, rules.selectById(ruleId));
            rule = new TableQualityRule();
            applyForm(table, rule, draft);
        } else {
            if (ruleId == null) throw new IllegalArgumentException("缺少试运行规则");
            rule = requireRule(tableId, rules.selectById(ruleId));
            if (!Boolean.TRUE.equals(rule.getEnabled())) throw new IllegalArgumentException("请先启用规则");
        }
        JsonNode params = params(rule);
        if (QualityMeasurement.needsDate(rule.getRuleType(), rule.getStrength(), params)) QualityMeasurement.parseDate(date);
        return checks.check(table, rule, params, date, spaces.current(), null, null, TableFreshnessService.currentOperator());
    }

    public TableSummary tableSummary(Long tableId) {
        tables.requireVisible(tableId, null);
        var count = rules.selectCount(ruleQuery(Set.of(tableId)));
        var latest = results.selectOne(Wrappers.<TableQualityResult>lambdaQuery()
                .eq(TableQualityResult::getTableId, tableId)
                .orderByDesc(TableQualityResult::getCreatedAt, TableQualityResult::getId).last("LIMIT 1"));
        if (latest != null) hideRun(latest, spaces.current());
        return new TableSummary(count, latest);
    }

    public PageResult<Rule> listRules(String keyword, String strength, int page, int size) {
        var visible = visibleTables(keyword);
        if (visible.isEmpty()) return PageResult.of(0L, List.of());
        var rows = rules.selectPage(page(page, size), ruleQuery(visible.keySet())
                .eq(StringUtils.hasText(strength), TableQualityRule::getStrength, strength));
        return PageResult.of(rows.getTotal(), describe(rows.getRecords(), visible));
    }

    public PageResult<Run> listResults(String keyword, Long tableId, String status, int days, int page, int size) {
        var visible = visibleTables(keyword);
        if (tableId != null) visible.keySet().retainAll(Set.of(tableId));
        if (visible.isEmpty()) return PageResult.of(0L, List.of());
        var from = LocalDateTime.now().minusDays(Math.min(Math.max(days, 1), 365));
        var rows = results.selectPage(page(page, size), Wrappers.<TableQualityResult>lambdaQuery()
                .in(TableQualityResult::getTableId, visible.keySet())
                .eq(StringUtils.hasText(status), TableQualityResult::getStatus, status)
                .ge(TableQualityResult::getCreatedAt, from)
                .orderByDesc(TableQualityResult::getCreatedAt, TableQualityResult::getId));
        Long spaceId = spaces.current();
        return PageResult.of(rows.getTotal(), rows.getRecords().stream().map(result -> {
            hideRun(result, spaceId);
            return new Run(TableRef.of(visible.get(result.getTableId())), result, runId(result, spaceId));
        }).toList());
    }

    public Dashboard dashboard() {
        var visible = visibleTables(null);
        if (visible.isEmpty()) return new Dashboard(new Counts(0, 0, 0, 0, 0), 0, 0, List.of());
        var today = LocalDate.now().atStartOfDay();
        var week = today.minusDays(6);
        var covered = rules.selectObjs(Wrappers.<TableQualityRule>lambdaQuery()
                .select(TableQualityRule::getTableId).in(TableQualityRule::getTableId, visible.keySet())
                .groupBy(TableQualityRule::getTableId)).size();
        return new Dashboard(results.counts(visible.keySet(), today, week), covered, visible.size(),
                results.problems(visible.keySet(), week).stream()
                        .map(p -> new Problem(TableRef.of(visible.get(p.tableId())), p.failures(), p.latest(),
                                p.ruleType(), p.strength(), p.actualValue())).toList());
    }

    private Map<Long, DataTable> visibleTables(String keyword) {
        return tableMapper.selectList(Wrappers.<DataTable>lambdaQuery()
                        .select(DataTable::getId, DataTable::getTableName, DataTable::getDbName, DataTable::getClusterId, DataTable::getOwner)
                        .like(StringUtils.hasText(keyword), DataTable::getTableName, keyword))
                .stream().filter(tables::isVisible).collect(Collectors.toMap(DataTable::getId, Function.identity()));
    }

    private List<Rule> describe(List<TableQualityRule> rows, Map<Long, DataTable> visible) {
        if (rows.isEmpty()) return List.of();
        Long spaceId = spaces.current();
        var history = results.recent(rows.stream().map(TableQualityRule::getId).toList());
        history.forEach(r -> hideRun(r, spaceId));
        Map<Long, String> sourceTypes = new HashMap<>();
        var byRule = history.stream().collect(Collectors.groupingBy(TableQualityResult::getRuleId));
        Map<Long, List<Producer>> producers = new HashMap<>();
        // 规则参数里有列名、过滤条件和 SQL；只能看部分字段的人只看到规则类型和结果，和新鲜度接口一致
        Map<Long, Boolean> fullSchema = new HashMap<>();
        return rows.stream().map(r -> new Rule(r.getId(), r.getRuleType(), r.getStrength(),
                fullSchema.computeIfAbsent(r.getTableId(), id -> schemaVisible(visible.get(id))) ? params(r) : null,
                Boolean.TRUE.equals(r.getEnabled()), !Boolean.FALSE.equals(r.getCheckAfterRun()), r.getCheckDailyAt(),
                TableRef.of(visible.get(r.getTableId())),
                sourceTypes.computeIfAbsent(visible.get(r.getTableId()).getClusterId(), id -> {
                    var source = clusters.selectById(id);
                    return source == null ? "" : source.getSourceType();
                }),
                producers.computeIfAbsent(r.getTableId(), id -> rules.producers(id, spaceId)),
                byRule.getOrDefault(r.getId(), List.of()))).toList();
    }

    private boolean schemaVisible(DataTable table) {
        try {
            tables.requireVisibleColumns(table);
            return true;
        } catch (com.onedata.auth.exception.ForbiddenException e) {
            return false;
        }
    }

    private void hideRun(TableQualityResult result, Long spaceId) {
        if (result.getWorkflowId() == null || !spaces.workflowInSpace(result.getWorkflowId(), spaceId)) {
            result.setWorkflowId(null);
            result.setWorkflowInstanceId(null);
            result.setTaskInstanceId(null);
        }
    }

    private Long runId(TableQualityResult result, Long spaceId) {
        if (result.getWorkflowId() == null || result.getWorkflowInstanceId() == null) return null;
        var matches = runs.selectList(Wrappers.<WorkflowRun>lambdaQuery().select(WorkflowRun::getId)
                .eq(WorkflowRun::getSpaceId, spaceId)
                .eq(WorkflowRun::getWorkflowId, result.getWorkflowId())
                .eq(WorkflowRun::getInstanceId, result.getWorkflowInstanceId()).last("LIMIT 2"));
        return matches.size() == 1 ? matches.get(0).getId() : null;
    }

    JsonNode params(TableQualityRule rule) {
        try {
            return json.readTree(rule.getParams());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取质量规则参数", e);
        }
    }

    private DataTable writableTable(Long tableId) {
        spaces.requireTableWriter();
        return tables.requireVisibleSchema(tableId, null);
    }

    private void applyForm(DataTable table, TableQualityRule rule, Form form) {
        measurement.validate(table, form.ruleType(), form.strength(), form.params());
        rule.setTableId(table.getId());
        rule.setRuleType(form.ruleType());
        rule.setStrength(form.strength());
        rule.setParams(form.params().toString());
        rule.setEnabled(!Boolean.FALSE.equals(form.enabled()));
        // 检查时机只对弱规则有意义：强规则是调度里的检查节点，随产出任务运行
        boolean weak = "WEAK".equals(form.strength());
        String dailyAt = weak && StringUtils.hasText(form.checkDailyAt()) ? form.checkDailyAt().trim() : null;
        if (dailyAt != null && !dailyAt.matches("([01][0-9]|2[0-3]):[0-5][0-9]")) throw new IllegalArgumentException("定时检查的时间格式为 HH:mm");
        boolean afterRun = !weak || !Boolean.FALSE.equals(form.checkAfterRun());
        if (!afterRun && dailyAt == null) throw new IllegalArgumentException("请至少选择一种检查时机");
        rule.setCheckAfterRun(afterRun);
        rule.setCheckDailyAt(dailyAt);
        rule.setSpaceId(spaces.current());
        rule.setUpdatedBy(TableFreshnessService.currentOperator());
    }

    private static TableQualityRule requireRule(Long tableId, TableQualityRule rule) {
        if (rule == null || !tableId.equals(rule.getTableId())) throw new IllegalArgumentException("该表没有此质量规则");
        return rule;
    }

    private static com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<TableQualityRule> ruleQuery(Collection<Long> ids) {
        return Wrappers.<TableQualityRule>lambdaQuery().in(TableQualityRule::getTableId, ids).orderByAsc(TableQualityRule::getId);
    }

    private static <T> Page<T> page(int page, int size) {
        return new Page<>(Math.max(1, page), Math.min(Math.max(1, size), 100));
    }
}
