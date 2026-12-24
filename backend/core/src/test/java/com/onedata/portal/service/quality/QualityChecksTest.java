package com.onedata.portal.service.quality;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.config.FreshnessCheckProperties;
import com.onedata.portal.dto.dolphin.DolphinTaskInstance;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.DolphinSchedulerService;
import com.onedata.portal.service.DorisConnectionService;
import com.onedata.portal.service.DorisConnectionService.FreshnessProbe;
import com.onedata.portal.service.freshness.*;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class QualityChecksTest {
    private final ObjectMapper json = new ObjectMapper();
    private final DorisConnectionService source = mock(DorisConnectionService.class);
    private final TableFreshnessService legacy = mock(TableFreshnessService.class);
    private final FreshnessContractResolver resolver = new FreshnessContractResolver();
    private final FreshnessCheckProperties properties = new FreshnessCheckProperties();
    private final DataTableMapper tables = mock(DataTableMapper.class);
    private final TableFreshnessResultMapper legacyResults = mock(TableFreshnessResultMapper.class);
    private final FreshnessCheckService freshness = new FreshnessCheckService(source,
            mock(TableFreshnessConfigMapper.class), legacyResults, tables, resolver, properties, mock(DataWorkflowMapper.class));
    private final QualityMeasurement measurement = new QualityMeasurement(
            mock(DorisClusterMapper.class), mock(com.onedata.portal.mapper.DataFieldMapper.class), source, freshness, legacy, resolver, properties, json);
    private final TableQualityRuleMapper rules = mock(TableQualityRuleMapper.class);
    private final TableQualityResultMapper results = mock(TableQualityResultMapper.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final QualityChecks checks = new QualityChecks(measurement, rules, results, freshness, events,
            new TransactionTemplate(transactions));

    @Test
    void terminalCheckUsesExecutedRuleSetOnceAndRecordsEachRule() throws Exception {
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        var table = new DataTable();
        table.setId(1L);
        table.setClusterId(2L);
        var flow = new DataWorkflow();
        flow.setId(3L);
        flow.setSpaceId(4L);
        flow.setWorkflowCode(7L);
        var registry = mock(WorkflowQualityCheckMapper.class);
        var current = new WorkflowQualityCheckMapper.Node(3L, 1L, 8L, 80L, "current", null);
        var definitions = new WorkflowQualityChecks(registry, rules, tables, null, null, null, null, json, null);
        var dolphin = mock(DolphinSchedulerService.class);
        var runs = new QualityNodeRunService(registry, tables, results, definitions, checks, dolphin, json,
                new TransactionTemplate(transactions));
        String hash = "a".repeat(64);
        when(registry.ruleSet(80L, hash)).thenReturn("""
                [{"id":10,"type":"ROW_COUNT","params":{"scope":"BIZ_DATE_PARTITION","partitionColumn":"dt","minRows":100}},
                 {"id":11,"type":"CUSTOM_SQL","params":{"sql":"SELECT 0","op":"=","expected":0}}]
                """);
        when(registry.lockNode(80L)).thenReturn(80L);
        when(tables.selectById(1L)).thenReturn(table);
        var target = new DolphinConfig();
        when(dolphin.instanceAtTarget(target, 7L, 9L)).thenReturn(instance("2026-12-22"));
        when(source.qualityNumber(eq(table), isNull(), eq("dt"), eq("2026-12-22"), anyInt()))
                .thenReturn(50L, 150L);
        when(source.qualityNumber(eq(table), eq("SELECT 0"), isNull(), eq("2026-12-22"), anyInt()))
                .thenReturn(0L);
        var saved = new java.util.ArrayList<TableQualityResult>();
        when(results.nodeResults(3L, 9L)).thenAnswer(call -> List.copyOf(saved));
        when(results.insert(any(TableQualityResult.class))).thenAnswer(call -> {
            TableQualityResult result = call.getArgument(0);
            result.setId(100L + saved.size());
            saved.add(result);
            return 1;
        });
        var first = new DolphinTaskInstance();
        first.setId(81L);
        first.setTaskCode(80L);
        first.setState("FAILURE");
        first.setEndTime("2026-12-23 02:05:00");
        first.setTaskParams(json.writeValueAsString(java.util.Map.of("sql",
                "SELECT 'odw_quality_check' AS odw_check, 1 AS r1, 'odw_quality_rule_set:" + hash + "' AS odw_rule_set")));
        var nodes = java.util.Map.of(80L, current);
        runs.record(flow, target, 9L, List.of(first), nodes);
        runs.record(flow, target, 9L, List.of(first), nodes);

        assertEquals(List.of("FAIL", "PASS"), saved.stream().map(TableQualityResult::getStatus).toList());
        var fail = saved.get(0);
        assertEquals("NODE", fail.getTrigger());
        assertEquals(9L, fail.getWorkflowInstanceId());
        assertEquals(81L, fail.getTaskInstanceId());
        assertEquals("50", fail.getActualValue());
        verify(events).publishEvent(new QualityChecks.Failed(4L, 100L));

        first.setId(82L);
        first.setState("SUCCESS");
        runs.record(flow, target, 9L, List.of(first), nodes);
        assertEquals(4, saved.size());
        assertEquals("150", saved.get(2).getActualValue());
        verify(results).resolveEarlier(saved.get(2));

        // 节点在 Dolphin 里失败、平台复测又连不上：按未通过记录并通知，而不是只留一条 ERROR
        first.setId(83L);
        first.setState("FAILURE");
        when(source.qualityNumber(eq(table), isNull(), eq("dt"), eq("2026-12-22"), anyInt()))
                .thenThrow(new java.sql.SQLException("connection refused"));
        runs.record(flow, target, 9L, List.of(first), nodes);
        var lost = saved.get(4);
        assertEquals("FAIL", lost.getStatus());
        assertTrue(lost.getMessage().startsWith("检查节点未通过；平台复测出错："), lost.getMessage());
        verify(events).publishEvent(new QualityChecks.Failed(4L, lost.getId()));
    }

    @Test
    void manualStrongFreshnessUsesTheSameValueAsTheCheckNode() throws Exception {
        var table = new DataTable();
        table.setId(1L);
        table.setClusterId(2L);
        table.setDbName("sales");
        table.setTableName("orders");
        table.setPartitionColumn("dt");
        var params = json.readTree("""
                {"mode":"partition","partitionFormat":"yyyy-MM-dd"}
                """);
        // 最新有数据的分区是 22 日；23 日分区即使已预建也不算到达
        when(source.qualityNumber(eq(table), argThat(sql -> sql != null && sql.contains("MAX(") && sql.contains("`dt`")),
                isNull(), isNull(), anyInt())).thenReturn(20261222);
        var outcome = measurement.measure(table, "FRESHNESS", "STRONG", params, "2026-12-23");
        assertEquals("FAIL", outcome.status());
        assertEquals("2026-12-22", outcome.value());
    }

    @Test
    void workflowSuccessRecordsStaleAndLaterPassingFreshnessForWrittenTables() {
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        var table = new DataTable();
        table.setId(1L); table.setStatus("active"); table.setClusterId(2L);
        table.setDbName("db"); table.setTableName("orders");

        var rule = new TableQualityRule();
        rule.setId(5L); rule.setTableId(1L); rule.setEnabled(true);
        rule.setRuleType("FRESHNESS"); rule.setStrength("WEAK");
        rule.setParams("""
                {"mode":"column","loadedAtField":"updated_at","errorAfterCount":1,"errorAfterPeriod":"day"}
                """);
        when(rules.selectList(any())).thenReturn(List.of(rule));
        when(rules.lock(5L)).thenReturn(rule);
        when(results.insert(any(TableQualityResult.class))).thenAnswer(invocation -> {
            TableQualityResult result = invocation.getArgument(0);
            result.setId("FAIL".equals(result.getStatus()) ? 101L : 102L);
            return 1;
        });
        var relations = mock(TableTaskRelationMapper.class);
        when(relations.selectWriteTableIdsByWorkflow(3L)).thenReturn(List.of(1L));
        when(tables.selectBatchIds(List.of(1L))).thenReturn(List.of(table));
        var quality = mock(TableQualityService.class);
        when(quality.params(rule)).thenReturn(json.valueToTree(java.util.Map.of("mode", "column",
                "loadedAtField", "updated_at", "errorAfterCount", 1, "errorAfterPeriod", "day")));
        var now = LocalDateTime.parse("2026-12-23T03:00:00");
        when(source.probeMaxLoadedAt(eq(2L), eq("db"), eq("orders"), eq("updated_at"), isNull(), anyInt()))
                .thenReturn(new FreshnessProbe(now.minusDays(2), now), new FreshnessProbe(now.minusHours(1), now));
        var trigger = new QualityAfterRunTrigger(relations, tables, rules, quality, checks,
                mock(DolphinSchedulerService.class), json, properties, results);
        var workflow = new DataWorkflow();
        workflow.setId(3L); workflow.setSpaceId(4L);

        trigger.onWorkflowSucceeded(workflow, new DolphinConfig(), 101L);
        trigger.onWorkflowSucceeded(workflow, new DolphinConfig(), 102L);

        var written = ArgumentCaptor.forClass(TableQualityResult.class);
        verify(results, times(2)).insert(written.capture());
        var fail = written.getAllValues().get(0);
        assertEquals("FAIL", fail.getStatus());
        assertEquals("AFTER_RUN", fail.getTrigger());
        assertEquals(101L, fail.getWorkflowInstanceId());
        assertEquals("172800", fail.getActualValue());
        assertEquals("PASS", written.getValue().getStatus());
        verify(events).publishEvent(new QualityChecks.Failed(4L, 101L));
        verify(results).resolveEarlier(written.getValue());
        verify(legacyResults, times(2)).insert(any(TableFreshnessResult.class));

        // 同一实例再次被同步到：结果表里已有该规则的记录，不重复检查；补数实例不跑新鲜度
        when(results.countForInstance(5L, 102L)).thenReturn(1L);
        trigger.onWorkflowSucceeded(workflow, new DolphinConfig(), 102L);
        trigger.onWorkflowSucceeded(workflow, new DolphinConfig(), 103L, true);
        verify(results, times(2)).insert(any(TableQualityResult.class));
    }

    @Test
    void usesTheResolvedBusinessDateFromTheSuccessfulInstance() throws Exception {
        var table = new DataTable();
        table.setId(1L); table.setClusterId(2L); table.setStatus("active");
        var workflow = new DataWorkflow();
        workflow.setId(3L); workflow.setSpaceId(4L); workflow.setWorkflowCode(700L);
        var rule = new TableQualityRule();
        rule.setId(5L); rule.setTableId(1L); rule.setEnabled(true);
        rule.setRuleType("ROW_COUNT"); rule.setStrength("WEAK");
        rule.setParams("""
                {"scope":"BIZ_DATE_PARTITION","partitionColumn":"dt","minRows":10}
                """);
        var target = new DolphinConfig();
        var relations = mock(TableTaskRelationMapper.class);
        var quality = mock(TableQualityService.class);
        var scheduler = mock(DolphinSchedulerService.class);
        when(relations.selectWriteTableIdsByWorkflow(3L)).thenReturn(List.of(1L));
        when(tables.selectBatchIds(List.of(1L))).thenReturn(List.of(table));
        when(rules.selectList(any())).thenReturn(List.of(rule));
        when(rules.lock(5L)).thenReturn(rule);
        when(quality.params(rule)).thenReturn(json.readTree(rule.getParams()));
        // Dolphin 返回原文宏，平台按实例调度时间展开
        when(scheduler.instanceAtTarget(target, 700L, 99L)).thenReturn(instance("$[yyyy-MM-dd-1]"));
        when(source.qualityNumber(eq(table), isNull(), eq("dt"), eq("2026-12-22"), anyInt())).thenReturn(15L);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        new QualityAfterRunTrigger(relations, tables, rules, quality, checks, scheduler, json, properties, results)
                .onWorkflowSucceeded(workflow, target, 99L);
        verify(source).qualityNumber(eq(table), isNull(), eq("dt"), eq("2026-12-22"), anyInt());
        verify(results).insert(argThat((TableQualityResult result) -> "PASS".equals(result.getStatus())));
    }

    @Test
    void customSqlTrialReturnsActualNumberWithoutPersistingAndSaveRejectsOtherStatements() throws Exception {
        var table = new DataTable();
        table.setId(1L);
        var params = json.readTree("""
                {"sql":"SELECT COUNT(*) FROM orders WHERE amount < 0", "op":"=", "expected":0}
                """);
        measurement.validate(table, "CUSTOM_SQL", "WEAK", params);
        when(source.qualityNumber(eq(table), eq(params.path("sql").asText()), isNull(), isNull(), anyInt()))
                .thenReturn(2L);
        var rule = new TableQualityRule();
        rule.setRuleType("CUSTOM_SQL"); rule.setStrength("WEAK");
        var result = checks.check(table, rule, params, null, 4L, null, null, "alice");
        assertEquals("FAIL", result.getStatus());
        assertEquals("2", result.getActualValue());
        verifyNoInteractions(results, events);

        // 业务日期必须带引号；REPLACE() 这类只读函数照常可用
        var quoted = params.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) quoted).put("sql",
                "SELECT COUNT(*) FROM orders WHERE dt = '${biz_date}' AND REPLACE(code, '-', '') = ''");
        measurement.validate(table, "CUSTOM_SQL", "WEAK", quoted);
        for (String sql : List.of("UPDATE orders SET amount = 0", "SELECT 0; SELECT 1", "SHOW TABLES",
                "SELECT COUNT(*) FROM orders WHERE dt = ${biz_date}")) {
            var invalid = params.deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode) invalid).put("sql", sql);
            assertThrows(IllegalArgumentException.class, () -> measurement.validate(table, "CUSTOM_SQL", "WEAK", invalid));
        }
    }

    private static com.onedata.portal.dto.dolphin.DolphinProcessInstance instance(String bizDate) {
        var instance = new com.onedata.portal.dto.dolphin.DolphinProcessInstance();
        instance.setScheduleTime("2026-12-23 00:00:00");
        instance.setStartTime("2026-12-23 00:00:05");
        instance.setGlobalParams("[{\"prop\":\"biz_date\",\"value\":\"" + bizDate + "\"}]");
        return instance;
    }
}
