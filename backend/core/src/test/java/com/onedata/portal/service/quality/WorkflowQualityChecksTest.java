package com.onedata.portal.service.quality;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.workflow.runtime.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import com.onedata.portal.mapper.WorkflowQualityCheckMapper.Node;
import com.onedata.portal.mapper.WorkflowQualityCheckMapper.Output;
import com.onedata.portal.service.DolphinSchedulerService;
import com.onedata.portal.service.DolphinSchedulerService.TaskLocationPayload;
import com.onedata.portal.service.DolphinSchedulerService.TaskRelationPayload;
import java.util.*;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WorkflowQualityChecksTest {
    private final ObjectMapper json = new ObjectMapper();
    private final WorkflowQualityCheckMapper registry = mock(WorkflowQualityCheckMapper.class);
    private final TableQualityRuleMapper rules = mock(TableQualityRuleMapper.class);
    private final DataTableMapper tables = mock(DataTableMapper.class);
    private final DorisClusterMapper clusters = mock(DorisClusterMapper.class);
    private final SpaceDatasourceMapper sources = mock(SpaceDatasourceMapper.class);
    private final DolphinSchedulerService dolphin = mock(DolphinSchedulerService.class, CALLS_REAL_METHODS);
    private final SpaceMapper spaces = mock(SpaceMapper.class);
    private final WorkflowQualityChecks checks = new WorkflowQualityChecks(registry, rules, tables,
            mock(DataTaskMapper.class), clusters, sources, dolphin, json, spaces);
    private final DataWorkflow workflow = new DataWorkflow();
    private final DataTable orders = new DataTable();
    private final DataTable totals = new DataTable();
    private final DataTask producer = new DataTask();
    private final DolphinConfig target = new DolphinConfig();

    @BeforeEach
    void setup() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "test");
        TableInfoHelper.initTableInfo(assistant, TableQualityRule.class);
        TableInfoHelper.initTableInfo(assistant, SpaceDatasource.class);
        workflow.setId(10L);
        workflow.setSpaceId(11L);
        producer.setId(12L);
        producer.setDolphinTaskCode(101L);
        producer.setDolphinTaskVersion(3);
        orders.setId(20L);
        orders.setClusterId(30L);
        orders.setDbName("sales");
        orders.setTableName("sales.orders");
        totals.setId(21L);
        totals.setClusterId(31L);
        totals.setDbName("sales");
        totals.setTableName("totals");
        when(tables.selectBatchIds(any())).thenReturn(List.of(orders, totals));
        when(registry.outputs(List.of(10L))).thenReturn(List.of(new Output(10L, 20L, 12L), new Output(10L, 21L, 12L)));
        var doris = new DorisCluster();
        doris.setSourceType("DORIS");
        var mysql = new DorisCluster();
        mysql.setSourceType("MYSQL");
        when(clusters.selectById(30L)).thenReturn(doris);
        when(clusters.selectById(31L)).thenReturn(mysql);
        var source = new SpaceDatasource();
        source.setDolphinDatasourceId(8L);
        source.setDolphinSyncStatus("SYNCED");
        source.setStatus("active");
        source.setSpaceId(11L);
        when(sources.selectOne(any())).thenReturn(source);
        target.setId(1L);
        doReturn(901L, 902L).when(dolphin).nextTaskCode();
    }

    @Test
    void addsOneCheckPerOutputAndMakesAllDownstreamTasksWaitForBoth() throws Exception {
        var rowCount = rule(1L, 20L, "ROW_COUNT",
                """
                {"scope":"BIZ_DATE_PARTITION","partitionColumn":"dt","minRows":100}
                """);
        var custom = rule(2L, 20L, "CUSTOM_SQL",
                """
                {"sql":"SELECT 0; -- value","op":"=","expected":0}
                """);
        var mysqlCount = rule(3L, 21L, "ROW_COUNT", """
                {"scope":"TABLE","minRows":5}
                """);
        when(rules.selectList(any())).thenReturn(List.of(rowCount, custom, mysqlCount));

        var definitions = new ArrayList<Map<String, Object>>();
        var relations = new ArrayList<>(List.of(dolphin.buildRelation(0, 0, 101, 3),
                dolphin.buildRelation(101, 3, 102, 1), dolphin.buildRelation(101, 3, 103, 2),
                dolphin.buildRelation(104, 2, 103, 2)));
        var locations = new ArrayList<TaskLocationPayload>();
        assertThrows(BusinessException.class,
                () -> checks.append(workflow, target, false, Map.of(12L, producer), definitions, relations, locations));

        var published = checks.append(workflow, target, true, Map.of(12L, producer), definitions, relations, locations);
        assertEquals(List.of(901L, 902L), published.stream().map(Node::dolphinTaskCode).toList());
        assertEquals(Set.of("0→101", "101→901", "101→902", "901→102", "902→102", "901→103",
                "902→103", "104→103"), edgeKeys(relations));
        var doris = (DolphinSchedulerService.TaskParams) definitions.get(0).get("taskParams");
        assertEquals("0", doris.getSqlType());
        assertEquals("DORIS", doris.getType());
        assertEquals(8L, doris.getDatasource());
        assertTrue(doris.getSql().startsWith("SELECT 'odw_quality_check' AS odw_check, non_nullable"));
        assertFalse(doris.getSql().contains("/*"), "Dolphin 3.2.2 的 Doris 数据源会截坏块注释");
        assertTrue(doris.getSql().contains("FROM `sales`.`orders` WHERE `dt` = '${biz_date}'"));
        // 自定义 SQL 放进 FROM 子查询，唯一一列改名为 v（Doris 2.0 不支持 SELECT 列表里的子查询）
        assertTrue(doris.getSql().contains("AS r1, non_nullable(IF(q2.v = 0, 1, NULL)) AS r2"), doris.getSql());
        assertTrue(doris.getSql().contains("(SELECT CASE WHEN COUNT(*) = 1 THEN MAX(x.`v`) END AS v FROM (SELECT 0 AS v\n) x) q2"), doris.getSql());
        // 规则集标记在 FROM 之前，SQL 仍以取值子查询结尾
        assertTrue(doris.getSql().matches("(?s).*AS r2, 'odw_quality_rule_set:[a-f0-9]{64}' AS odw_rule_set FROM .*"), doris.getSql());
        assertTrue(doris.getSql().contains("AS r2"));
        assertTrue(doris.getPostStatements().isEmpty());
        var mysql = (DolphinSchedulerService.TaskParams) definitions.get(1).get("taskParams");
        assertEquals("MYSQL", mysql.getType());
        assertTrue(mysql.getSql().contains("SELECT 1 UNION ALL SELECT 1"));
        assertTrue(mysql.getSql().contains("WHERE NOT COALESCE"));

        checks.recordPublished(10L, published);
        verify(registry).publish(10L, published.get(0));
        verify(registry).saveRuleSet(published.get(0));
        when(registry.nodes(List.of(10L))).thenReturn(published);
        assertFalse(checks.status(10L).needsRepublish());

        var changed = rule(1L, 20L, "ROW_COUNT", """
                {"scope":"TABLE","minRows":200}
                """);
        when(rules.selectList(any())).thenReturn(List.of(changed, custom));
        assertTrue(checks.status(10L).needsRepublish());
        assertEquals(List.of("CHANGE", "REMOVE"), checks.status(10L).checks().stream().map(c -> c.change()).toList());
        var next = checks.append(workflow, target, false, Map.of(12L, producer),
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        assertEquals(901L, next.get(0).dolphinTaskCode());
        assertNotEquals(published.get(0).publishedRuleHash(), next.get(0).publishedRuleHash());
        checks.recordPublished(10L, next);
        verify(registry).retire(10L, 902L);
    }

    @Test
    void customSqlTablesUseTheRuleTableDatabaseAndChecksStayInTheDatasourceEnvironment() throws Exception {
        assertEquals("SELECT COUNT(*) FROM `sales`.orders o JOIN dim.region r ON o.r = r.id WHERE amount < 0",
                StrongRuleSql.qualify("SELECT COUNT(*) FROM orders o JOIN dim.region r ON o.r = r.id WHERE amount < 0", "sales"));
        assertEquals("WITH t AS (SELECT * FROM `sales`.orders) SELECT COUNT(*) FROM t",
                StrongRuleSql.qualify("WITH t AS (SELECT * FROM orders) SELECT COUNT(*) FROM t", "sales"));

        when(rules.selectList(any())).thenReturn(List.of(rule(1L, 20L, "ROW_COUNT", """
                {"scope":"TABLE","minRows":1}
                """)));
        var space = new Space();
        space.setDolphinConfigId(2L);
        when(spaces.selectById(11L)).thenReturn(space);
        var error = assertThrows(BusinessException.class, () -> checks.append(workflow, target, true,
                Map.of(12L, producer), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        assertTrue(error.getMessage().contains("另一个调度环境"));
    }

    @Test
    void stripsRegisteredChecksAndReconstructsTheProducerEdge() {
        var definition = new RuntimeWorkflowDefinition();
        definition.setTasks(List.of(task(101), task(102), task(901), task(902)));
        definition.setExplicitEdges(List.of(new RuntimeTaskEdge(0L, 101L), new RuntimeTaskEdge(101L, 901L),
                new RuntimeTaskEdge(101L, 902L), new RuntimeTaskEdge(901L, 102L), new RuntimeTaskEdge(902L, 102L)));
        when(registry.registeredCodes(any())).thenReturn(List.of(901L, 902L));
        checks.stripNodes(definition);
        assertEquals(List.of(101L, 102L), definition.getTasks().stream().map(RuntimeTaskDefinition::getTaskCode).toList());
        assertEquals(List.of(new RuntimeTaskEdge(0L, 101L), new RuntimeTaskEdge(101L, 102L)), definition.getExplicitEdges());
    }

    private TableQualityRule rule(long id, long tableId, String type, String params) throws Exception {
        var rule = new TableQualityRule();
        rule.setId(id);
        rule.setTableId(tableId);
        rule.setRuleType(type);
        rule.setParams(params);
        return rule;
    }

    private RuntimeTaskDefinition task(long code) {
        var task = new RuntimeTaskDefinition();
        task.setTaskCode(code);
        return task;
    }

    private Set<String> edgeKeys(List<TaskRelationPayload> relations) {
        var keys = new HashSet<String>();
        for (var edge : relations) keys.add(edge.getPreTaskCode() + "→" + edge.getPostTaskCode());
        return keys;
    }
}
