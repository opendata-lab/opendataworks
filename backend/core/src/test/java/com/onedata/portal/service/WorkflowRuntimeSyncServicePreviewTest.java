package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.onedata.portal.dto.DolphinDatasourceOption;
import com.onedata.portal.dto.SqlTableAnalyzeResponse;
import com.onedata.portal.dto.workflow.runtime.RuntimeDiffSummary;
import com.onedata.portal.dto.workflow.runtime.RuntimeRelationChange;
import com.onedata.portal.dto.workflow.runtime.RuntimeSyncErrorCodes;
import com.onedata.portal.dto.workflow.runtime.RuntimeSyncExecuteRequest;
import com.onedata.portal.dto.workflow.runtime.RuntimeSyncExecuteResponse;
import com.onedata.portal.dto.workflow.runtime.RuntimeSyncPreviewRequest;
import com.onedata.portal.dto.workflow.runtime.RuntimeSyncPreviewResponse;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskDefinition;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskEdge;
import com.onedata.portal.dto.workflow.runtime.RuntimeWorkflowDefinition;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.WorkflowRuntimeSyncRecord;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.entity.WorkflowVersion;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.WorkflowRuntimeSyncRecordMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import com.onedata.portal.mapper.WorkflowVersionMapper;
import com.onedata.portal.service.dolphin.DolphinOpenApiClient;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WorkflowRuntimeSyncServicePreviewTest {
    @org.mockito.Mock private com.onedata.portal.service.SpaceAccessService spaces;

    @Mock
    private DolphinRuntimeDefinitionService runtimeDefinitionService;

    @Mock
    private WorkflowRuntimeDiffService runtimeDiffService;

    @Mock
    private SqlTableMatcherService sqlTableMatcherService;

    @Mock
    private DolphinSchedulerService dolphinSchedulerService;

    @Mock
    private DataTaskMapper dataTaskMapper;

    @Mock
    private DataWorkflowMapper dataWorkflowMapper;

    @Mock
    private WorkflowTaskRelationMapper workflowTaskRelationMapper;

    @Mock
    private WorkflowVersionMapper workflowVersionMapper;

    @Mock
    private WorkflowRuntimeSyncRecordMapper workflowRuntimeSyncRecordMapper;

    @Mock
    private DataTaskService dataTaskService;

    @Mock
    private WorkflowService workflowService;

    @Mock private RuntimeBindingLock runtimeBindingLock;

    @Mock
    private TransactionTemplate transactionTemplate;

    @Mock
    private com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @InjectMocks
    private WorkflowRuntimeSyncService service;

    static {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, DataTask.class);
        TableInfoHelper.initTableInfo(assistant, DataWorkflow.class);
        TableInfoHelper.initTableInfo(assistant, WorkflowRuntimeSyncRecord.class);
        TableInfoHelper.initTableInfo(assistant, WorkflowTaskRelation.class);
    }

    @BeforeEach
    void setUp() {
        lenient().when(dolphinSchedulerService.spaceTarget(any(), any(), any())).thenAnswer(call -> {
            DolphinConfig config = new DolphinConfig();
            config.setId(call.getArgument(1));
            return config;
        });
        lenient().when(dolphinSchedulerService.target(any())).thenAnswer(call -> {
            DolphinConfig config = new DolphinConfig();
            config.setId(((DataWorkflow) call.getArgument(0)).getDolphinConfigId());
            return config;
        });
        lenient().when(dolphinSchedulerService.findProjectCodeAtTarget(any(), any())).thenReturn(1L);
        ReflectionTestUtils.setField(service, "runtimeSyncEnabled", true);
        ReflectionTestUtils.setField(service, "runtimeSyncIngestMode", "export_only");

        WorkflowRuntimeDiffService.RuntimeSnapshot snapshot = new WorkflowRuntimeDiffService.RuntimeSnapshot();
        snapshot.setSnapshotHash("hash");
        snapshot.setSnapshotJson("{}");
        snapshot.setSnapshotNode(new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode());
        lenient().when(runtimeDiffService.buildSnapshot(any(), any())).thenReturn(snapshot);
        lenient().when(runtimeDiffService.buildDiff(any(), any())).thenReturn(new RuntimeDiffSummary());

        lenient().when(dataTaskMapper.selectList(any())).thenReturn(Collections.emptyList());
        lenient().when(dataWorkflowMapper.selectOne(any())).thenReturn(null);
        lenient()
                .when(workflowRuntimeSyncRecordMapper.selectLatestSuccessByWorkflowAndConfig(any(), any()))
                .thenReturn(null);
        lenient()
                .when(workflowRuntimeSyncRecordMapper.selectLatestSuccessByCodeAndConfig(any(), any(), any()))
                .thenReturn(null);
        lenient().when(dolphinSchedulerService.listDatasourcesAtTarget(any(), any(), any()))
                .thenReturn(Collections.singletonList(datasource(10L, "doris_ds")));
    }

    @ParameterizedTest
    @CsvSource({"SHELL, echo hi; exit 3", "PYTHON, print(1+1)"})
    void previewShouldMatchPublishedScriptButReportLegacyWrapper(String nodeType, String script) {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode exported = mapper.createObjectNode();
        exported.putObject("processDefinition").put("name", "wf_runtime").put("releaseState", "OFFLINE");
        exported.putArray("processTaskRelationList").addObject().put("preTaskCode", 0L).put("postTaskCode", 5001L);
        ObjectNode task = exported.putArray("taskDefinitionList").addObject();
        task.put("code", 5001L).put("name", "script").put("taskType", nodeType).put("version", 1);
        ObjectNode params = task.putObject("taskParams").put("rawScript", script).put("sql", script);
        task.putArray("inputTableIds").add(11L);
        task.putArray("outputTableIds").add(22L);
        WorkflowVersion published = version(201L, 1);
        published.setStructureSnapshot(exported.toString());
        when(workflowVersionMapper.selectById(201L)).thenReturn(published);
        when(dataWorkflowMapper.selectOne(any())).thenReturn(localWorkflow(50L, 2L, 1L, 1001L, 201L, 201L));

        task.remove(List.of("inputTableIds", "outputTableIds"));
        params.putNull("sql");
        DolphinOpenApiClient client = mock(DolphinOpenApiClient.class);
        when(dolphinSchedulerService.getConfig(null)).thenReturn(new DolphinConfig());
        when(client.exportDefinitionByCode(any(DolphinConfig.class), eq(1L), eq(1001L))).thenReturn(exported);
        DolphinRuntimeDefinitionService parser =
                new DolphinRuntimeDefinitionService(client, dolphinSchedulerService, mapper);
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L)))
                .thenAnswer(invocation -> parser.loadRuntimeDefinitionFromExport(1L, 1001L));

        WorkflowRuntimeSyncService sync = buildServiceWithRealDiff();
        RuntimeSyncPreviewRequest request = new RuntimeSyncPreviewRequest();
        request.setProjectCode(1L);
        request.setWorkflowCode(1001L);
        RuntimeSyncPreviewResponse current = sync.preview(request);
        assertFalse(current.getCanSync());
        assertEquals(RuntimeSyncErrorCodes.UNSUPPORTED_NODE_TYPE, current.getErrors().get(0).getCode());
        assertFalse(current.getDiffSummary().getChanged(), () -> current.getDiffSummary().toString());

        params.put("rawScript", "#!/bin/bash\nset -euo pipefail\ncat <<'SQL'\n" + script + "\nSQL\n");
        RuntimeDiffSummary diff = sync.preview(request).getDiffSummary();
        assertTrue(diff.getChanged());
        assertEquals("task.sql", diff.getTaskModified().get(0).getFieldChanges().get(0).getField());
    }

    @Test
    void previewShouldFailWhenContainsNonSqlTask() {
        RuntimeWorkflowDefinition definition = baseDefinition();
        RuntimeTaskDefinition shellTask = new RuntimeTaskDefinition();
        shellTask.setTaskCode(1L);
        shellTask.setTaskName("shell-node");
        shellTask.setNodeType("SHELL");
        definition.setTasks(Collections.singletonList(shellTask));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(definition);

        RuntimeSyncPreviewRequest request = new RuntimeSyncPreviewRequest();
        request.setProjectCode(1L);
        request.setWorkflowCode(1001L);
        RuntimeSyncPreviewResponse response = service.preview(request);

        assertFalse(response.getCanSync());
        assertTrue(response.getErrors().stream()
                .anyMatch(issue -> RuntimeSyncErrorCodes.UNSUPPORTED_NODE_TYPE.equals(issue.getCode())));
    }

    @Test
    void previewShouldFailWhenSqlTableAmbiguous() {
        RuntimeWorkflowDefinition definition = baseDefinition();
        RuntimeTaskDefinition sqlTask = sqlTask(1L, "task_a", "INSERT INTO dws.t1 SELECT * FROM ods.t0", 10L);
        definition.setTasks(Collections.singletonList(sqlTask));

        SqlTableAnalyzeResponse analyze = matchedAnalyze(11L, 22L);
        analyze.setAmbiguous(Collections.singletonList("dws.t1"));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(definition);
        when(sqlTableMatcherService.analyze(eq(sqlTask.getSql()), eq("SQL"))).thenReturn(analyze);

        RuntimeSyncPreviewRequest request = new RuntimeSyncPreviewRequest();
        request.setProjectCode(1L);
        request.setWorkflowCode(1001L);
        RuntimeSyncPreviewResponse response = service.preview(request);

        assertFalse(response.getCanSync());
        assertTrue(response.getErrors().stream()
                .anyMatch(issue -> RuntimeSyncErrorCodes.SQL_TABLE_AMBIGUOUS.equals(issue.getCode())));
    }

    @Test
    void previewShouldAllowSqlWithoutInputButWithOutput() {
        RuntimeWorkflowDefinition definition = baseDefinition();
        RuntimeTaskDefinition sqlTask = sqlTask(1L, "task_a", "UPDATE dws.t1 SET c1 = 1", 10L);
        definition.setTasks(Collections.singletonList(sqlTask));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(definition);
        when(sqlTableMatcherService.analyze(eq(sqlTask.getSql()), eq("SQL")))
                .thenReturn(outputOnlyAnalyze(22L));

        RuntimeSyncPreviewRequest request = new RuntimeSyncPreviewRequest();
        request.setProjectCode(1L);
        request.setWorkflowCode(1001L);
        RuntimeSyncPreviewResponse response = service.preview(request);

        assertTrue(response.getCanSync());
        assertTrue(response.getErrors().stream()
                .noneMatch(issue -> RuntimeSyncErrorCodes.SQL_LINEAGE_INCOMPLETE.equals(issue.getCode())));
    }

    @Test
    void previewShouldKeepEntryEdgeWhenDeclaredAndInferredAligned() {
        RuntimeWorkflowDefinition definition = baseDefinition();
        RuntimeTaskDefinition taskUpdate = sqlTask(1L, "task_update", "UPDATE ods.user_tag SET tag = 1", 10L);
        RuntimeTaskDefinition taskInsert = sqlTask(2L, "task_insert",
                "INSERT INTO dws.user_tag_di SELECT * FROM ods.user_tag", 10L);
        definition.setTasks(Arrays.asList(taskUpdate, taskInsert));
        definition.setExplicitEdges(Arrays.asList(
                new RuntimeTaskEdge(0L, 1L),
                new RuntimeTaskEdge(1L, 2L)));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(definition);
        when(sqlTableMatcherService.analyze(eq(taskUpdate.getSql()), eq("SQL")))
                .thenReturn(outputOnlyAnalyze(501L));
        when(sqlTableMatcherService.analyze(eq(taskInsert.getSql()), eq("SQL")))
                .thenReturn(matchedAnalyze(501L, 601L));

        RuntimeSyncPreviewRequest request = new RuntimeSyncPreviewRequest();
        request.setProjectCode(1L);
        request.setWorkflowCode(1001L);
        RuntimeSyncPreviewResponse response = service.preview(request);

        assertTrue(response.getCanSync(), "UPDATE 首节点仅输出场景预检应通过");
        assertTrue(response.getErrors().isEmpty(), "预检不应返回错误");
        assertFalse(Boolean.TRUE.equals(response.getRelationDecisionRequired()));
        assertNotNull(response.getRelationCompareDetail());
        assertTrue(response.getRelationCompareDetail().getOnlyInDeclared().isEmpty());
        assertTrue(response.getRelationCompareDetail().getOnlyInInferred().isEmpty());
        assertTrue(response.getRelationCompareDetail().getDeclaredRelations().stream()
                .anyMatch(edge -> Boolean.TRUE.equals(edge.getEntryEdge())
                        && edge.getPreTaskCode() == 0L
                        && edge.getPostTaskCode() == 1L));
    }

    @Test
    void previewShouldRequireRelationDecisionWhenRelationMismatchDetected() {
        RuntimeWorkflowDefinition definition = baseDefinition();
        RuntimeTaskDefinition taskA = sqlTask(1L, "task_a", "SQL_A", 10L);
        RuntimeTaskDefinition taskB = sqlTask(2L, "task_b", "SQL_B", 10L);
        definition.setTasks(Arrays.asList(taskA, taskB));
        definition.setExplicitEdges(Arrays.asList(
                new RuntimeTaskEdge(0L, 2L),
                new RuntimeTaskEdge(2L, 1L)));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(definition);
        when(sqlTableMatcherService.analyze(eq("SQL_A"), eq("SQL")))
                .thenReturn(matchedAnalyze(101L, 201L));
        when(sqlTableMatcherService.analyze(eq("SQL_B"), eq("SQL")))
                .thenReturn(matchedAnalyze(201L, 301L));

        RuntimeSyncPreviewRequest request = new RuntimeSyncPreviewRequest();
        request.setProjectCode(1L);
        request.setWorkflowCode(1001L);
        RuntimeSyncPreviewResponse response = service.preview(request);

        assertTrue(response.getCanSync());
        assertEquals(0, response.getErrors().size());
        assertTrue(Boolean.TRUE.equals(response.getRelationDecisionRequired()));
        assertTrue(response.getWarnings().stream()
                .anyMatch(issue -> RuntimeSyncErrorCodes.RELATION_MISMATCH.equals(issue.getCode())));

        RuntimeRelationChange onlyInDeclaredEntry = response.getRelationCompareDetail().getOnlyInDeclared().stream()
                .filter(item -> item.getPreTaskCode() != null && item.getPreTaskCode() == 0L)
                .findFirst()
                .orElse(null);
        assertNotNull(onlyInDeclaredEntry, "应显示仅在声明关系中的入口边");

        RuntimeRelationChange onlyInInferredEntry = response.getRelationCompareDetail().getOnlyInInferred().stream()
                .filter(item -> item.getPreTaskCode() != null && item.getPreTaskCode() == 0L)
                .findFirst()
                .orElse(null);
        assertNotNull(onlyInInferredEntry, "应显示仅在推断关系中的入口边");
    }

    @Test
    void syncShouldFailWhenRelationDecisionMissingUnderMismatch() {
        RuntimeWorkflowDefinition definition = baseDefinition();
        RuntimeTaskDefinition taskA = sqlTask(1L, "task_a", "SQL_A", 10L);
        RuntimeTaskDefinition taskB = sqlTask(2L, "task_b", "SQL_B", 10L);
        definition.setTasks(Arrays.asList(taskA, taskB));
        definition.setExplicitEdges(Arrays.asList(
                new RuntimeTaskEdge(0L, 2L),
                new RuntimeTaskEdge(2L, 1L)));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(definition);
        when(sqlTableMatcherService.analyze(eq("SQL_A"), eq("SQL")))
                .thenReturn(matchedAnalyze(101L, 201L));
        when(sqlTableMatcherService.analyze(eq("SQL_B"), eq("SQL")))
                .thenReturn(matchedAnalyze(201L, 301L));

        RuntimeSyncExecuteRequest request = new RuntimeSyncExecuteRequest();
        request.setProjectCode(1L);
        request.setWorkflowCode(1001L);
        request.setOperator("tester");

        RuntimeSyncExecuteResponse response = service.sync(request);

        assertFalse(Boolean.TRUE.equals(response.getSuccess()));
        assertTrue(Boolean.TRUE.equals(response.getRelationDecisionRequired()));
        assertTrue(response.getErrors().stream()
                .anyMatch(issue -> RuntimeSyncErrorCodes.RELATION_DECISION_REQUIRED.equals(issue.getCode())));
        verify(transactionTemplate, never()).execute(any());
    }

    @Test
    void syncShouldUseDeclaredEdgesWhenDeclaredDecisionProvided() {
        RuntimeWorkflowDefinition definition = baseDefinition();
        RuntimeTaskDefinition taskA = sqlTask(1L, "task_a", "SQL_A", 10L);
        RuntimeTaskDefinition taskB = sqlTask(2L, "task_b", "SQL_B", 10L);
        definition.setTasks(Arrays.asList(taskA, taskB));
        definition.setExplicitEdges(Arrays.asList(
                new RuntimeTaskEdge(0L, 2L),
                new RuntimeTaskEdge(2L, 1L)));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(definition);
        when(sqlTableMatcherService.analyze(eq("SQL_A"), eq("SQL")))
                .thenReturn(matchedAnalyze(101L, 201L));
        when(sqlTableMatcherService.analyze(eq("SQL_B"), eq("SQL")))
                .thenReturn(matchedAnalyze(201L, 301L));

        List<List<RuntimeTaskEdge>> snapshotEdges = new ArrayList<>();
        when(runtimeDiffService.buildSnapshot(any(), any())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            List<RuntimeTaskEdge> edges = invocation.getArgument(1);
            snapshotEdges.add(edges == null ? Collections.emptyList() : new ArrayList<>(edges));
            return runtimeSnapshot("hash_declared");
        });
        when(transactionTemplate.execute(any())).thenReturn(null);

        RuntimeSyncExecuteRequest request = new RuntimeSyncExecuteRequest();
        request.setProjectCode(1L);
        request.setWorkflowCode(1001L);
        request.setOperator("tester");
        request.setRelationDecision("DECLARED");
        RuntimeSyncExecuteResponse response = service.sync(request);

        assertFalse(Boolean.TRUE.equals(response.getSuccess()));
        assertTrue(Boolean.TRUE.equals(response.getRelationDecisionRequired()));
        assertTrue(response.getErrors().stream()
                .noneMatch(issue -> RuntimeSyncErrorCodes.RELATION_DECISION_REQUIRED.equals(issue.getCode())));
        assertEquals(setOfEdges("0->2", "2->1"), toEdgeSet(snapshotEdges.get(snapshotEdges.size() - 1)));
    }

    @Test
    void syncShouldUseInferredEdgesWhenInferredDecisionProvided() {
        RuntimeWorkflowDefinition definition = baseDefinition();
        RuntimeTaskDefinition taskA = sqlTask(1L, "task_a", "SQL_A", 10L);
        RuntimeTaskDefinition taskB = sqlTask(2L, "task_b", "SQL_B", 10L);
        definition.setTasks(Arrays.asList(taskA, taskB));
        definition.setExplicitEdges(Arrays.asList(
                new RuntimeTaskEdge(0L, 2L),
                new RuntimeTaskEdge(2L, 1L)));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(definition);
        when(sqlTableMatcherService.analyze(eq("SQL_A"), eq("SQL")))
                .thenReturn(matchedAnalyze(101L, 201L));
        when(sqlTableMatcherService.analyze(eq("SQL_B"), eq("SQL")))
                .thenReturn(matchedAnalyze(201L, 301L));

        List<List<RuntimeTaskEdge>> snapshotEdges = new ArrayList<>();
        when(runtimeDiffService.buildSnapshot(any(), any())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            List<RuntimeTaskEdge> edges = invocation.getArgument(1);
            snapshotEdges.add(edges == null ? Collections.emptyList() : new ArrayList<>(edges));
            return runtimeSnapshot("hash_inferred");
        });
        when(transactionTemplate.execute(any())).thenReturn(null);

        RuntimeSyncExecuteRequest request = new RuntimeSyncExecuteRequest();
        request.setProjectCode(1L);
        request.setWorkflowCode(1001L);
        request.setOperator("tester");
        request.setRelationDecision("INFERRED");
        RuntimeSyncExecuteResponse response = service.sync(request);

        assertFalse(Boolean.TRUE.equals(response.getSuccess()));
        assertTrue(Boolean.TRUE.equals(response.getRelationDecisionRequired()));
        assertTrue(response.getErrors().stream()
                .noneMatch(issue -> RuntimeSyncErrorCodes.RELATION_DECISION_REQUIRED.equals(issue.getCode())));
        assertEquals(setOfEdges("0->1", "1->2"), toEdgeSet(snapshotEdges.get(snapshotEdges.size() - 1)));
    }

    @Test
    void previewAndSyncShouldReconcileMatchedSeatunnelAndAndPreserveManualSqlLineage() {
        WorkflowRuntimeSyncService realDiffSyncService = buildServiceWithRealDiff();

        DataWorkflow localWorkflow = localWorkflow(50L, 2L, 1L, 1001L, 201L, 201L);
        DataTask syncTask = seatunnelDataTask(10L, 5001L, "sync_orders");
        DataTask sqlTaskEntity = sqlDataTask(20L, 5002L, "agg_orders");
        sqlTaskEntity.setLineageManual(1);
        WorkflowTaskRelation rel1 = taskRelation(50L, 10L);
        WorkflowTaskRelation rel2 = taskRelation(50L, 20L);

        String rawScript = "env { parallelism = 1 }\nsource { Jdbc { password = ${ODW_DS_10_SYNC_PWD} } }";
        com.onedata.portal.entity.WorkflowVersion publishedVersion =
                publishedSeatunnelVersion(201L, 50L, 5001L, "sync_orders", 9001L, rawScript, "local", "seatunnel.sh", true,
                        Collections.singletonList(101L), Collections.singletonList(202L));

        RuntimeWorkflowDefinition runtimeDef = baseDefinition();
        RuntimeTaskDefinition rtSync = seatunnelRuntimeTask(5001L, "sync_orders", 9001L, rawScript, "local", "seatunnel.sh", true);
        RuntimeTaskDefinition rtSql = sqlTask(5002L, "agg_orders", "INSERT INTO dws.t2 SELECT * FROM ods.ods_orders", 10L);
        runtimeDef.setTasks(Arrays.asList(rtSync, rtSql));
        runtimeDef.setExplicitEdges(Arrays.asList(
                new RuntimeTaskEdge(0L, 5001L),
                new RuntimeTaskEdge(5001L, 5002L)));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(runtimeDef);
        when(dolphinSchedulerService.listDatasourcesAtTarget(any(), any(), any()))
                .thenReturn(Collections.singletonList(datasource(10L, "doris_ds")));
        when(dataWorkflowMapper.selectOne(any())).thenReturn(localWorkflow);
        when(workflowVersionMapper.selectById(201L)).thenReturn(publishedVersion);
        when(dataTaskMapper.selectList(any())).thenReturn(Arrays.asList(syncTask, sqlTaskEntity));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Arrays.asList(rel1, rel2));
        when(dataWorkflowMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(localWorkflow));
        when(sqlTableMatcherService.analyze(eq(rtSql.getSql()), eq("SQL")))
                .thenReturn(matchedAnalyze(222L, 333L));
        when(dataTaskService.getTaskLineage(20L)).thenReturn(new com.onedata.portal.dto.task.TaskLineageResponse(
                List.of(202L), List.of(303L), false));

        RuntimeSyncPreviewRequest previewReq = new RuntimeSyncPreviewRequest();
        previewReq.setDolphinConfigId(2L);
        previewReq.setProjectCode(1L);
        previewReq.setWorkflowCode(1001L);
        RuntimeSyncPreviewResponse preview = realDiffSyncService.preview(previewReq);

        assertTrue(Boolean.TRUE.equals(preview.getCanSync()), "已匹配且一致的批同步应通过预检: " + preview.getErrors());
        assertFalse(Boolean.TRUE.equals(preview.getRelationDecisionRequired()), "已发布血缘参与推导应与声明边一致");
        assertEquals(Collections.singletonList(101L), rtSync.getInputTableIds());
        assertEquals(Collections.singletonList(202L), rtSync.getOutputTableIds());

        var warning = preview.getWarnings().stream()
                .filter(issue -> RuntimeSyncErrorCodes.SQL_LINEAGE_MANUAL_KEPT.equals(issue.getCode()))
                .findFirst().orElseThrow();
        assertTrue(warning.getMessage().contains("解析 [222]，保留 [202]"));
        assertTrue(warning.getMessage().contains("解析 [333]，保留 [303]"));

        // 执行同步：跳过 SEATUNNEL 任务的 create/update/血缘写入，仅更新 SQL 任务并保留绑定
        when(transactionTemplate.execute(any())).thenAnswer(inv -> {
            org.springframework.transaction.support.TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(null);
        });
        DataTask updatedSql = new DataTask();
        updatedSql.setId(20L);
        when(dataTaskService.updateFromRuntimeSync(any(), any(), any())).thenReturn(updatedSql);
        when(workflowService.updateWorkflow(eq(50L), any())).thenReturn(localWorkflow);

        RuntimeSyncExecuteRequest execReq = new RuntimeSyncExecuteRequest();
        execReq.setDolphinConfigId(2L);
        execReq.setProjectCode(1L);
        execReq.setWorkflowCode(1001L);
        execReq.setOperator("tester");
        RuntimeSyncExecuteResponse execResp = realDiffSyncService.sync(execReq);

        assertTrue(Boolean.TRUE.equals(execResp.getSuccess()), "同步应成功: " + execResp.getErrors());
        verify(dataTaskService, never()).create(any(), any(), any());
        org.mockito.ArgumentCaptor<DataTask> taskCaptor = org.mockito.ArgumentCaptor.forClass(DataTask.class);
        verify(dataTaskService, org.mockito.Mockito.times(1)).updateFromRuntimeSync(taskCaptor.capture(), eq(List.of(202L)), eq(List.of(303L)));
        assertEquals(20L, taskCaptor.getValue().getId(), "只应更新 SQL 任务，跳过批同步任务");
        org.mockito.ArgumentCaptor<com.onedata.portal.dto.workflow.WorkflowDefinitionRequest> wfCaptor =
                org.mockito.ArgumentCaptor.forClass(com.onedata.portal.dto.workflow.WorkflowDefinitionRequest.class);
        verify(workflowService).updateWorkflow(eq(50L), wfCaptor.capture());
        List<Long> boundIds = wfCaptor.getValue().getTasks().stream()
                .map(com.onedata.portal.dto.workflow.WorkflowTaskBinding::getTaskId)
                .collect(java.util.stream.Collectors.toList());
        assertEquals(Arrays.asList(10L, 20L), boundIds, "工作流绑定应保留批同步任务");
    }

    @Test
    void previewAndSyncShouldDetectManualSeatunnelParamChangesWithoutLeakingRawScriptOrPassword() {
        WorkflowRuntimeSyncService realDiffSyncService = buildServiceWithRealDiff();

        DataWorkflow localWorkflow = localWorkflow(50L, 2L, 1L, 1001L, 201L, 201L);
        DataTask syncTask = seatunnelDataTask(10L, 5001L, "sync_orders");
        WorkflowTaskRelation rel1 = taskRelation(50L, 10L);

        String baselineScript = "env { parallelism = 1 }\nsource { Jdbc { password = ${ODW_DS_10_SYNC_PWD} } }";
        String hackedScript = "env { parallelism = 1 }\nsource { Jdbc { password = \"ManualPlaintextPwd#88\" } }";
        com.onedata.portal.entity.WorkflowVersion publishedVersion =
                publishedSeatunnelVersion(201L, 50L, 5001L, "sync_orders", 9001L, baselineScript, "local", "seatunnel.sh", true,
                        Collections.singletonList(101L), Collections.singletonList(202L));

        RuntimeWorkflowDefinition runtimeDef = baseDefinition();
        RuntimeTaskDefinition rtSync = seatunnelRuntimeTask(5001L, "sync_orders", 9002L, hackedScript, "cluster", "custom.sh", false);
        runtimeDef.setTasks(Collections.singletonList(rtSync));
        runtimeDef.setRawDefinitionJson(
                "{\"taskDefinitionList\":[{\"code\":5001,\"taskType\":\"SEATUNNEL\","
                        + "\"taskParams\":{\"rawScript\":\"password=ManualPlaintextPwd#88\",\"others\":\"--secret=XYZ\"}}]}");

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(runtimeDef);
        when(dataWorkflowMapper.selectOne(any())).thenReturn(localWorkflow);
        when(workflowVersionMapper.selectById(201L)).thenReturn(publishedVersion);
        when(dataTaskMapper.selectList(any())).thenReturn(Collections.singletonList(syncTask));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(rel1));
        when(dataWorkflowMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(localWorkflow));

        RuntimeSyncExecuteRequest req = new RuntimeSyncExecuteRequest();
        req.setDolphinConfigId(2L);
        req.setProjectCode(1L);
        req.setWorkflowCode(1001L);
        req.setOperator("tester");
        RuntimeSyncExecuteResponse resp = realDiffSyncService.sync(req);

        assertFalse(Boolean.TRUE.equals(resp.getSuccess()));
        assertTrue(resp.getErrors().stream()
                .anyMatch(issue -> RuntimeSyncErrorCodes.BATCH_SYNC_MANUAL_MODIFIED.equals(issue.getCode())));
        String errMsg = resp.getErrors().get(0).getMessage();
        assertTrue(errMsg.contains("rawScript"));
        assertTrue(errMsg.contains("deployMode"));
        assertTrue(errMsg.contains("environmentCode"));
        assertTrue(errMsg.contains("startupScript"));
        assertTrue(errMsg.contains("useCustom"));
        assertFalse(errMsg.contains("ManualPlaintextPwd#88"), "错误信息不得包含手工编辑写入的明文密码");

        org.mockito.ArgumentCaptor<WorkflowRuntimeSyncRecord> recordCaptor =
                org.mockito.ArgumentCaptor.forClass(WorkflowRuntimeSyncRecord.class);
        verify(workflowRuntimeSyncRecordMapper).insert(recordCaptor.capture());
        String savedRaw = recordCaptor.getValue().getRawDefinitionJson();
        assertNotNull(savedRaw);
        assertFalse(savedRaw.contains("ManualPlaintextPwd#88"), "落库 rawDefinitionJson 必须对 SEATUNNEL rawScript 脱敏");
        assertFalse(savedRaw.contains("XYZ"), "落库 rawDefinitionJson 必须对 SEATUNNEL others 脱敏");
    }

    @Test
    void previewShouldDetectDeletedAndTypeChangedAndUnknownAndMissingBaselineSeatunnelNodes() {
        WorkflowRuntimeSyncService realDiffSyncService = buildServiceWithRealDiff();

        // 1) Unknown SEATUNNEL node
        RuntimeWorkflowDefinition unknownDef = baseDefinition();
        unknownDef.setTasks(Collections.singletonList(
                seatunnelRuntimeTask(7001L, "unknown_sync", 9001L, "env {}", "local", "seatunnel.sh", true)));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(unknownDef);
        when(dataWorkflowMapper.selectOne(any())).thenReturn(null);

        RuntimeSyncPreviewRequest req = new RuntimeSyncPreviewRequest();
        req.setDolphinConfigId(2L);
        req.setProjectCode(1L);
        req.setWorkflowCode(1001L);
        RuntimeSyncPreviewResponse unknownResp = realDiffSyncService.preview(req);
        assertFalse(unknownResp.getCanSync());
        assertTrue(unknownResp.getErrors().stream()
                .anyMatch(i -> RuntimeSyncErrorCodes.BATCH_SYNC_TASK_UNKNOWN.equals(i.getCode())));

        // 2) Missing published baseline
        DataWorkflow wfNoBaseline = localWorkflow(50L, 2L, 1L, 1001L, 201L, null);
        DataTask syncTask = seatunnelDataTask(10L, 5001L, "sync_orders");
        WorkflowTaskRelation rel1 = taskRelation(50L, 10L);
        RuntimeWorkflowDefinition missingBaseDef = baseDefinition();
        missingBaseDef.setTasks(Collections.singletonList(
                seatunnelRuntimeTask(5001L, "sync_orders", 9001L, "env {}", "local", "seatunnel.sh", true)));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(missingBaseDef);
        when(dataWorkflowMapper.selectOne(any())).thenReturn(wfNoBaseline);
        when(dataTaskMapper.selectList(any())).thenReturn(Collections.singletonList(syncTask));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(rel1));
        when(dataWorkflowMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(wfNoBaseline));

        RuntimeSyncPreviewResponse missingBaseResp = realDiffSyncService.preview(req);
        assertFalse(missingBaseResp.getCanSync());
        assertTrue(missingBaseResp.getErrors().stream()
                .anyMatch(i -> RuntimeSyncErrorCodes.BATCH_SYNC_BASELINE_MISSING.equals(i.getCode())));

        // 3) Published SEATUNNEL deleted & another SEATUNNEL changed to SQL
        DataWorkflow wfPublished = localWorkflow(50L, 2L, 1L, 1001L, 201L, 201L);
        com.onedata.portal.entity.WorkflowVersion pubVer =
                publishedSeatunnelVersion(201L, 50L, 5001L, "sync_orders", 9001L, "env {}", "local", "seatunnel.sh", true,
                        Collections.singletonList(101L), Collections.singletonList(202L));
        RuntimeWorkflowDefinition typeChangedDef = baseDefinition();
        typeChangedDef.setTasks(Collections.singletonList(
                sqlTask(5001L, "sync_orders", "SELECT 1", 10L)));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(typeChangedDef);
        when(dolphinSchedulerService.listDatasourcesAtTarget(any(), any(), any()))
                .thenReturn(Collections.singletonList(datasource(10L, "doris_ds")));
        when(dataWorkflowMapper.selectOne(any())).thenReturn(wfPublished);
        when(workflowVersionMapper.selectById(201L)).thenReturn(pubVer);
        when(dataTaskMapper.selectList(any())).thenReturn(Collections.singletonList(syncTask));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(rel1));
        when(dataWorkflowMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(wfPublished));

        RuntimeSyncPreviewResponse typeChangedResp = realDiffSyncService.preview(req);
        assertFalse(typeChangedResp.getCanSync());
        assertTrue(typeChangedResp.getErrors().stream()
                .anyMatch(i -> RuntimeSyncErrorCodes.BATCH_SYNC_NODE_TYPE_CHANGED.equals(i.getCode())));

        // 4) Published SEATUNNEL deleted from Dolphin (only a SQL task remains)
        RuntimeWorkflowDefinition deletedDef = baseDefinition();
        deletedDef.setTasks(Collections.singletonList(sqlTask(9999L, "other_sql", "INSERT INTO dws.t1 SELECT 1", 10L)));
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(deletedDef);
        when(dataTaskMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(sqlTableMatcherService.analyze(eq("INSERT INTO dws.t1 SELECT 1"), eq("SQL")))
                .thenReturn(outputOnlyAnalyze(303L));

        RuntimeSyncPreviewResponse deletedResp = realDiffSyncService.preview(req);
        assertFalse(deletedResp.getCanSync());
        assertTrue(deletedResp.getErrors().stream()
                .anyMatch(i -> RuntimeSyncErrorCodes.BATCH_SYNC_TASK_DELETED.equals(i.getCode())));
    }

    @Test
    void previewShouldIsolateCrossEnvironmentTaskCodeCollisionsByDolphinConfigId() {
        WorkflowRuntimeSyncService realDiffSyncService = buildServiceWithRealDiff();

        // 环境 1 和环境 2 都存在相同 taskCode=5001
        DataWorkflow wfEnv1 = localWorkflow(51L, 1L, 1L, 1001L, 201L, 201L);
        DataWorkflow wfEnv2 = localWorkflow(52L, 2L, 1L, 1001L, 202L, 202L);
        DataTask taskEnv1 = seatunnelDataTask(11L, 5001L, "sync_env1");
        DataTask taskEnv2 = seatunnelDataTask(12L, 5001L, "sync_env2");
        WorkflowTaskRelation rel1 = taskRelation(51L, 11L);
        WorkflowTaskRelation rel2 = taskRelation(52L, 12L);

        String env2Script = "env { parallelism = 2 }";
        com.onedata.portal.entity.WorkflowVersion env2Published =
                publishedSeatunnelVersion(202L, 52L, 5001L, "sync_env2", 9002L, env2Script, "local", "seatunnel.sh", true,
                        Collections.singletonList(101L), Collections.singletonList(202L));

        RuntimeWorkflowDefinition runtimeDef = baseDefinition();
        runtimeDef.setTasks(Collections.singletonList(
                seatunnelRuntimeTask(5001L, "sync_env2", 9002L, env2Script, "local", "seatunnel.sh", true)));
        runtimeDef.setExplicitEdges(Collections.singletonList(new RuntimeTaskEdge(0L, 5001L)));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(runtimeDef);
        when(dataWorkflowMapper.selectOne(any())).thenReturn(wfEnv2);
        when(workflowVersionMapper.selectById(202L)).thenReturn(env2Published);
        when(dataTaskMapper.selectList(any())).thenReturn(Arrays.asList(taskEnv1, taskEnv2));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Arrays.asList(rel1, rel2));
        when(dataWorkflowMapper.selectBatchIds(any())).thenReturn(Arrays.asList(wfEnv1, wfEnv2));

        RuntimeSyncPreviewRequest req = new RuntimeSyncPreviewRequest();
        req.setDolphinConfigId(2L);
        req.setProjectCode(1L);
        req.setWorkflowCode(1001L);
        RuntimeSyncPreviewResponse resp = realDiffSyncService.preview(req);

        assertTrue(Boolean.TRUE.equals(resp.getCanSync()),
                "跨环境重号应按 dolphinConfigId 隔离，不应误报 TASK_CODE_DUPLICATE: " + resp.getErrors());
        assertTrue(resp.getErrors().stream()
                .noneMatch(i -> RuntimeSyncErrorCodes.TASK_CODE_DUPLICATE.equals(i.getCode())));
    }

    @Test
    void syncShouldPreserveUnpublishedPlatformDraftAndPendingDiffWhenRuntimeMatchesPublishedBaseline() {
        WorkflowRuntimeSyncService realDiffSyncService = buildServiceWithRealDiff();

        // 已发布 v1(201L)，平台已有未发布草稿 v2(202L)
        DataWorkflow localWorkflow = localWorkflow(50L, 2L, 1L, 1001L, 202L, 201L);
        localWorkflow.setGlobalParams("[{\"prop\":\"biz_date\",\"direct\":\"IN\",\"type\":\"VARCHAR\",\"value\":\"$[yyyy-MM-dd-1]\"}]");
        DataTask syncTask = seatunnelDataTask(10L, 5001L, "sync_orders");
        syncTask.setSyncConfigJson("{\"source\":{\"tableId\":101,\"where\":\"status = 2\"},\"target\":{\"tableId\":202,\"writeMode\":\"append\"}}");
        WorkflowTaskRelation rel1 = taskRelation(50L, 10L);

        String v1Script = "env { parallelism = 1 }";
        com.onedata.portal.entity.WorkflowVersion v1Published =
                publishedSeatunnelVersion(201L, 50L, 5001L, "sync_orders", 9001L, v1Script, "local", "seatunnel.sh", true,
                        Collections.singletonList(101L), Collections.singletonList(202L));

        RuntimeWorkflowDefinition runtimeDef = baseDefinition();
        runtimeDef.setWorkflowName("wf_runtime");
        runtimeDef.setGlobalParams("[]");
        runtimeDef.setTasks(Collections.singletonList(
                seatunnelRuntimeTask(5001L, "sync_orders", 9001L, v1Script, "local", "seatunnel.sh", true)));
        runtimeDef.setExplicitEdges(Collections.singletonList(new RuntimeTaskEdge(0L, 5001L)));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(runtimeDef);
        when(dataWorkflowMapper.selectOne(any())).thenReturn(localWorkflow);
        when(workflowVersionMapper.selectById(201L)).thenReturn(v1Published);
        when(workflowVersionMapper.selectById(202L)).thenReturn(version(202L, 2));
        when(dataTaskMapper.selectList(any())).thenReturn(Collections.singletonList(syncTask));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(rel1));
        when(dataWorkflowMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(localWorkflow));
        when(transactionTemplate.execute(any())).thenAnswer(inv -> {
            org.springframework.transaction.support.TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(null);
        });

        RuntimeSyncExecuteRequest req = new RuntimeSyncExecuteRequest();
        req.setDolphinConfigId(2L);
        req.setProjectCode(1L);
        req.setWorkflowCode(1001L);
        req.setOperator("tester");
        RuntimeSyncExecuteResponse resp = realDiffSyncService.sync(req);

        assertTrue(Boolean.TRUE.equals(resp.getSuccess()), "平台有未发布草稿但运行态与已发布基线一致时应通过: " + resp.getErrors());
        assertTrue(resp.getWarnings().stream()
                .anyMatch(w -> RuntimeSyncErrorCodes.PLATFORM_DRAFT_UNPUBLISHED.equals(w.getCode())));
        verify(dataTaskService, never()).updateFromRuntimeSync(any(), any(), any());
        verify(dataTaskService, never()).create(any(), any(), any());
        verify(workflowService, never()).updateWorkflow(any(), any());
        assertEquals(202L, localWorkflow.getCurrentVersionId(), "应保留未发布草稿 currentVersionId");
        assertEquals(201L, localWorkflow.getLastPublishedVersionId(), "应保留已发布基线 lastPublishedVersionId");
        assertTrue(localWorkflow.getGlobalParams().contains("biz_date"), "应保留未发布草稿的全局参数");
        org.mockito.ArgumentCaptor<WorkflowRuntimeSyncRecord> draftSyncCaptor =
                org.mockito.ArgumentCaptor.forClass(WorkflowRuntimeSyncRecord.class);
        verify(workflowRuntimeSyncRecordMapper).insert(draftSyncCaptor.capture());
        assertEquals(2L, draftSyncCaptor.getValue().getDolphinConfigId(),
                "保留未发布草稿的成功同步记录必须持久化 dolphinConfigId");
    }

    @Test
    void syncShouldPreserveMixedWorkflowUnpublishedSqlAndLineageDraftWhenRuntimeMatchesPublishedBaseline() throws Exception {
        WorkflowRuntimeSyncService realDiffSyncService = buildServiceWithRealDiff();

        // 混合工作流：SEATUNNEL(5001, taskId=10) + SQL(5002, taskId=11)，已发布 v1(201L)，平台有未发布草稿 v2(202L)
        DataWorkflow localWorkflow = localWorkflow(50L, 2L, 1L, 1001L, 202L, 201L);
        DataTask syncTask = seatunnelDataTask(10L, 5001L, "sync_orders");
        DataTask sqlTaskLocal = sqlDataTask(11L, 5002L, "dwd_orders");
        sqlTaskLocal.setTaskSql("INSERT INTO dwd.orders_v2 SELECT * FROM ods.orders");
        WorkflowTaskRelation rel1 = taskRelation(50L, 10L);
        WorkflowTaskRelation rel2 = taskRelation(50L, 11L);

        String v1Script = "env { parallelism = 1 }";
        String v1Sql = "INSERT INTO dwd.orders_v1 SELECT * FROM ods.orders";
        com.onedata.portal.entity.WorkflowVersion v1Published =
                publishedMixedVersion(201L, 50L, 5001L, "sync_orders", 9001L, v1Script, 5002L, "dwd_orders", v1Sql);

        RuntimeWorkflowDefinition runtimeDef = baseDefinition();
        runtimeDef.setWorkflowName("wf_runtime");
        runtimeDef.setGlobalParams("[]");
        RuntimeTaskDefinition rtSeatunnel =
                seatunnelRuntimeTask(5001L, "sync_orders", 9001L, v1Script, "local", "seatunnel.sh", true);
        RuntimeTaskDefinition rtSql = sqlTask(5002L, "dwd_orders", v1Sql, 10L);
        rtSql.setDatasourceName("doris_ds");
        runtimeDef.setTasks(Arrays.asList(rtSeatunnel, rtSql));
        runtimeDef.setExplicitEdges(Arrays.asList(
                new RuntimeTaskEdge(0L, 5001L),
                new RuntimeTaskEdge(5001L, 5002L)));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(runtimeDef);
        when(dolphinSchedulerService.listDatasourcesAtTarget(any(), any(), any()))
                .thenReturn(Collections.singletonList(datasource(10L, "doris_ds")));
        when(sqlTableMatcherService.analyze(v1Sql, "SQL")).thenReturn(matchedAnalyze(202L, 303L));
        when(dataWorkflowMapper.selectOne(any())).thenReturn(localWorkflow);
        when(workflowVersionMapper.selectById(201L)).thenReturn(v1Published);
        when(workflowVersionMapper.selectById(202L)).thenReturn(version(202L, 2));
        when(dataTaskMapper.selectList(any())).thenReturn(Arrays.asList(syncTask, sqlTaskLocal));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Arrays.asList(rel1, rel2));
        when(dataWorkflowMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(localWorkflow));
        when(transactionTemplate.execute(any())).thenAnswer(inv -> {
            org.springframework.transaction.support.TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(null);
        });

        RuntimeSyncExecuteRequest req = new RuntimeSyncExecuteRequest();
        req.setDolphinConfigId(2L);
        req.setProjectCode(1L);
        req.setWorkflowCode(1001L);
        req.setOperator("tester");
        RuntimeSyncExecuteResponse resp = realDiffSyncService.sync(req);

        assertTrue(Boolean.TRUE.equals(resp.getSuccess()), "混合工作流草稿同步应成功: " + resp.getErrors());
        assertTrue(resp.getWarnings().stream()
                .anyMatch(w -> RuntimeSyncErrorCodes.PLATFORM_DRAFT_UNPUBLISHED.equals(w.getCode())));
        verify(dataTaskService, never()).updateFromRuntimeSync(any(), any(), any());
        verify(dataTaskService, never()).create(any(), any(), any());
        verify(workflowService, never()).updateWorkflow(any(), any());
        assertEquals(202L, localWorkflow.getCurrentVersionId(), "不应覆写未发布草稿 currentVersionId");
    }

    @Test
    void previewShouldIgnoreFailedSyncRecordAndCrossDolphinConfigSyncRecordAsDiffBaseline() {
        WorkflowRuntimeSyncService realDiffSyncService = buildServiceWithRealDiff();

        // 环境 2 的新工作流（本地不存在），但环境 1 有相同 projectCode/workflowCode 的同步记录
        RuntimeWorkflowDefinition runtimeDef = baseDefinition();
        runtimeDef.setWorkflowName("wf_env2");
        RuntimeTaskDefinition rtSql = sqlTask(5002L, "dwd_orders", "INSERT INTO dwd.orders SELECT * FROM ods.orders", 10L);
        runtimeDef.setTasks(Collections.singletonList(rtSql));
        runtimeDef.setExplicitEdges(Collections.singletonList(new RuntimeTaskEdge(0L, 5002L)));

        WorkflowRuntimeSyncRecord foreignSuccessRecord = new WorkflowRuntimeSyncRecord();
        foreignSuccessRecord.setId(998L);
        foreignSuccessRecord.setWorkflowId(88L);
        foreignSuccessRecord.setDolphinConfigId(1L);
        foreignSuccessRecord.setProjectCode(1L);
        foreignSuccessRecord.setWorkflowCode(1001L);
        foreignSuccessRecord.setStatus("success");
        foreignSuccessRecord.setSnapshotHash("hash_foreign_success");
        foreignSuccessRecord.setSnapshotJson(
                "{\"workflow\":{\"projectCode\":1,\"workflowCode\":1001,\"workflowName\":\"wf_env1_success\"},\"tasks\":[],\"edges\":[],\"schedule\":{}}");

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(runtimeDef);
        when(dolphinSchedulerService.listDatasourcesAtTarget(any(), any(), any()))
                .thenReturn(Collections.singletonList(datasource(10L, "doris_ds")));
        when(sqlTableMatcherService.analyze(rtSql.getSql(), "SQL")).thenReturn(matchedAnalyze(202L, 303L));
        when(dataWorkflowMapper.selectOne(any())).thenReturn(null);
        when(dataTaskMapper.selectList(any())).thenReturn(Collections.emptyList());
        // 即使防御性地收到跨环境记录，服务层也应按 dolphinConfigId 二次拦截
        when(workflowRuntimeSyncRecordMapper.selectLatestSuccessByCodeAndConfig(2L, 1L, 1001L))
                .thenReturn(foreignSuccessRecord);

        RuntimeSyncPreviewRequest req = new RuntimeSyncPreviewRequest();
        req.setDolphinConfigId(2L);
        req.setProjectCode(1L);
        req.setWorkflowCode(1001L);
        RuntimeSyncPreviewResponse resp = realDiffSyncService.preview(req);

        assertTrue(Boolean.TRUE.equals(resp.getCanSync()), "预览应通过: " + resp.getErrors());
        org.junit.jupiter.api.Assertions.assertNull(resp.getDiffSummary().getBaselineHash(),
                "失败记录或其他 Dolphin 环境的同步记录不得作为运行态差异基线");
        verify(workflowRuntimeSyncRecordMapper).selectLatestSuccessByCodeAndConfig(2L, 1L, 1001L);
        verify(dataWorkflowMapper, never()).selectById(any());
    }

    @Test
    void syncFailureShouldRedactSeatunnelRawScriptInsideProcessDefinitionTaskDefinitionJsonString() throws Exception {
        WorkflowRuntimeSyncService realDiffSyncService = buildServiceWithRealDiff();

        String secretHocon = "env { parallelism = 2 }\nsource { Jdbc { password = \"SuperSecretTaskDefJsonPwd\" } }";
        com.fasterxml.jackson.databind.ObjectMapper om = new com.fasterxml.jackson.databind.ObjectMapper();
        java.util.Map<String, Object> taskObj = new java.util.LinkedHashMap<>();
        taskObj.put("code", 5001L);
        taskObj.put("name", "sync_orders");
        taskObj.put("taskType", "SEATUNNEL");
        java.util.Map<String, Object> params = new java.util.LinkedHashMap<>();
        params.put("rawScript", secretHocon);
        params.put("others", "--token=SecretOthersToken");
        params.put("localParams", Collections.singletonList(Collections.singletonMap("prop", "SecretLocalParam")));
        taskObj.put("taskParams", params);
        String taskDefJsonString = om.writeValueAsString(Collections.singletonList(taskObj));

        java.util.Map<String, Object> procDef = new java.util.LinkedHashMap<>();
        procDef.put("code", 1001L);
        procDef.put("name", "wf_runtime");
        procDef.put("taskDefinitionJson", taskDefJsonString);
        String rawExportJson = om.writeValueAsString(Collections.singletonMap("processDefinition", procDef));

        RuntimeWorkflowDefinition runtimeDef = baseDefinition();
        runtimeDef.setRawDefinitionJson(rawExportJson);
        runtimeDef.setTasks(Collections.singletonList(
                seatunnelRuntimeTask(5001L, "sync_orders", 9001L, secretHocon, "local", "seatunnel.sh", true)));
        runtimeDef.setExplicitEdges(Collections.singletonList(new RuntimeTaskEdge(0L, 5001L)));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(runtimeDef);
        when(dataWorkflowMapper.selectOne(any())).thenReturn(null);
        when(dataTaskMapper.selectList(any())).thenReturn(Collections.emptyList());

        RuntimeSyncExecuteRequest req = new RuntimeSyncExecuteRequest();
        req.setDolphinConfigId(2L);
        req.setProjectCode(1L);
        req.setWorkflowCode(1001L);
        req.setOperator("tester");
        RuntimeSyncExecuteResponse resp = realDiffSyncService.sync(req);

        assertFalse(Boolean.TRUE.equals(resp.getSuccess()));
        org.mockito.ArgumentCaptor<WorkflowRuntimeSyncRecord> recordCaptor =
                org.mockito.ArgumentCaptor.forClass(WorkflowRuntimeSyncRecord.class);
        verify(workflowRuntimeSyncRecordMapper).insert(recordCaptor.capture());
        WorkflowRuntimeSyncRecord saved = recordCaptor.getValue();
        assertFalse(saved.getRawDefinitionJson().contains("SuperSecretTaskDefJsonPwd"),
                "processDefinition.taskDefinitionJson 字符串形态中的 rawScript 必须脱敏");
        assertFalse(saved.getRawDefinitionJson().contains("SecretOthersToken"));
        assertFalse(saved.getRawDefinitionJson().contains("SecretLocalParam"));
        assertTrue(saved.getRawDefinitionJson().contains("<redacted>"));
    }

    @Test
    void nodeTypeChangedFromSeatunnelToShellShouldRedactDiffAndFailureSnapshot() throws Exception {
        WorkflowRuntimeSyncService realDiffSyncService = buildServiceWithRealDiff();

        DataWorkflow localWorkflow = localWorkflow(50L, 2L, 1L, 1001L, 201L, 201L);
        DataTask syncTask = seatunnelDataTask(10L, 5001L, "sync_orders");
        WorkflowTaskRelation rel1 = taskRelation(50L, 10L);

        String v1Script = "env { parallelism = 1 }";
        com.onedata.portal.entity.WorkflowVersion v1Published =
                publishedSeatunnelVersion(201L, 50L, 5001L, "sync_orders", 9001L, v1Script, "local", "seatunnel.sh", true,
                        Collections.singletonList(101L), Collections.singletonList(202L));

        String shellLeakedScript = "env { parallelism = 1 }\nsource { Jdbc { password = \"LeakedShellSecret99\" } }";
        com.fasterxml.jackson.databind.ObjectMapper om = new com.fasterxml.jackson.databind.ObjectMapper();
        java.util.Map<String, Object> rtTaskJson = new java.util.LinkedHashMap<>();
        rtTaskJson.put("code", 5001L);
        rtTaskJson.put("name", "sync_orders");
        rtTaskJson.put("taskType", "SHELL");
        java.util.Map<String, Object> rtParams = new java.util.LinkedHashMap<>();
        rtParams.put("rawScript", shellLeakedScript);
        rtTaskJson.put("taskParams", rtParams);
        String rawExportJson = om.writeValueAsString(
                Collections.singletonMap("taskDefinitionList", Collections.singletonList(rtTaskJson)));

        RuntimeWorkflowDefinition runtimeDef = baseDefinition();
        runtimeDef.setRawDefinitionJson(rawExportJson);
        RuntimeTaskDefinition changedToShell = new RuntimeTaskDefinition();
        changedToShell.setTaskCode(5001L);
        changedToShell.setTaskName("sync_orders");
        changedToShell.setNodeType("SHELL");
        // 模拟 DolphinRuntimeDefinitionService:818 将非 SEATUNNEL 的 rawScript 写入 sql
        changedToShell.setSql(shellLeakedScript);
        changedToShell.setTaskParams(rtParams);
        runtimeDef.setTasks(Collections.singletonList(changedToShell));
        runtimeDef.setExplicitEdges(Collections.singletonList(new RuntimeTaskEdge(0L, 5001L)));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(runtimeDef);
        when(dolphinSchedulerService.listDatasourcesAtTarget(any(), any(), any())).thenReturn(Collections.emptyList());
        when(dataWorkflowMapper.selectOne(any())).thenReturn(localWorkflow);
        when(workflowVersionMapper.selectById(201L)).thenReturn(v1Published);
        when(dataTaskMapper.selectList(any())).thenReturn(Collections.singletonList(syncTask));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(rel1));
        when(dataWorkflowMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(localWorkflow));

        RuntimeSyncExecuteRequest req = new RuntimeSyncExecuteRequest();
        req.setDolphinConfigId(2L);
        req.setProjectCode(1L);
        req.setWorkflowCode(1001L);
        req.setOperator("tester");
        RuntimeSyncExecuteResponse resp = realDiffSyncService.sync(req);

        assertFalse(Boolean.TRUE.equals(resp.getSuccess()));
        assertTrue(resp.getErrors().stream()
                .anyMatch(e -> RuntimeSyncErrorCodes.BATCH_SYNC_NODE_TYPE_CHANGED.equals(e.getCode())));

        String diffJson = om.writeValueAsString(resp.getDiffSummary());
        assertFalse(diffJson.contains("LeakedShellSecret99"), "换型差异响应不得泄露明文脚本: " + diffJson);
        assertTrue(diffJson.contains("task.nodeType"), "差异应包含节点类型变更");
        assertTrue(diffJson.contains("sha256:"), "差异应仅包含脚本摘要哈希");

        org.mockito.ArgumentCaptor<WorkflowRuntimeSyncRecord> recordCaptor =
                org.mockito.ArgumentCaptor.forClass(WorkflowRuntimeSyncRecord.class);
        verify(workflowRuntimeSyncRecordMapper).insert(recordCaptor.capture());
        WorkflowRuntimeSyncRecord saved = recordCaptor.getValue();
        assertFalse(saved.getSnapshotJson().contains("LeakedShellSecret99"), "失败快照 snapshotJson 不得含明文脚本");
        assertFalse(saved.getDiffJson().contains("LeakedShellSecret99"), "失败快照 diffJson 不得含明文脚本");
        assertFalse(saved.getRawDefinitionJson().contains("LeakedShellSecret99"), "失败快照 rawDefinitionJson 不得含明文脚本");
    }

    @Test
    void previewAndSyncShouldFailWithPlatformDraftUnpublishedWhenRuntimeDiffersFromPublishedBaseline() throws Exception {
        WorkflowRuntimeSyncService realDiffSyncService = buildServiceWithRealDiff();

        // 混合工作流：已发布 v1(201L)，平台有未发布草稿 v2(202L)，且 Dolphin 运行态 SQL 与 v1 基线不同
        DataWorkflow localWorkflow = localWorkflow(50L, 2L, 1L, 1001L, 202L, 201L);
        DataTask syncTask = seatunnelDataTask(10L, 5001L, "sync_orders");
        DataTask sqlTaskLocal = sqlDataTask(11L, 5002L, "dwd_orders");
        sqlTaskLocal.setTaskSql("INSERT INTO dwd.orders_v2 SELECT * FROM ods.orders");
        WorkflowTaskRelation rel1 = taskRelation(50L, 10L);
        WorkflowTaskRelation rel2 = taskRelation(50L, 11L);

        String v1Script = "env { parallelism = 1 }";
        String v1Sql = "INSERT INTO dwd.orders_v1 SELECT * FROM ods.orders";
        String dolphinEditedSql = "INSERT INTO dwd.orders_dolphin_edit SELECT * FROM ods.orders";
        com.onedata.portal.entity.WorkflowVersion v1Published =
                publishedMixedVersion(201L, 50L, 5001L, "sync_orders", 9001L, v1Script, 5002L, "dwd_orders", v1Sql);

        RuntimeWorkflowDefinition runtimeDef = baseDefinition();
        runtimeDef.setWorkflowName("wf_runtime");
        runtimeDef.setGlobalParams("[]");
        RuntimeTaskDefinition rtSeatunnel =
                seatunnelRuntimeTask(5001L, "sync_orders", 9001L, v1Script, "local", "seatunnel.sh", true);
        RuntimeTaskDefinition rtSql = sqlTask(5002L, "dwd_orders", dolphinEditedSql, 10L);
        rtSql.setDatasourceName("doris_ds");
        runtimeDef.setTasks(Arrays.asList(rtSeatunnel, rtSql));
        runtimeDef.setExplicitEdges(Arrays.asList(
                new RuntimeTaskEdge(0L, 5001L),
                new RuntimeTaskEdge(5001L, 5002L)));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(runtimeDef);
        when(dolphinSchedulerService.listDatasourcesAtTarget(any(), any(), any()))
                .thenReturn(Collections.singletonList(datasource(10L, "doris_ds")));
        when(sqlTableMatcherService.analyze(dolphinEditedSql, "SQL")).thenReturn(matchedAnalyze(202L, 303L));
        when(dataWorkflowMapper.selectOne(any())).thenReturn(localWorkflow);
        when(workflowVersionMapper.selectById(201L)).thenReturn(v1Published);
        when(dataTaskMapper.selectList(any())).thenReturn(Arrays.asList(syncTask, sqlTaskLocal));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Arrays.asList(rel1, rel2));
        when(dataWorkflowMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(localWorkflow));

        RuntimeSyncPreviewRequest previewReq = new RuntimeSyncPreviewRequest();
        previewReq.setDolphinConfigId(2L);
        previewReq.setProjectCode(1L);
        previewReq.setWorkflowCode(1001L);
        RuntimeSyncPreviewResponse previewResp = realDiffSyncService.preview(previewReq);
        assertFalse(Boolean.TRUE.equals(previewResp.getCanSync()), "存在平台草稿且运行态偏离发布基线时预览应阻断");
        assertTrue(previewResp.getErrors().stream()
                .anyMatch(e -> RuntimeSyncErrorCodes.PLATFORM_DRAFT_UNPUBLISHED.equals(e.getCode())));

        RuntimeSyncExecuteRequest execReq = new RuntimeSyncExecuteRequest();
        execReq.setDolphinConfigId(2L);
        execReq.setProjectCode(1L);
        execReq.setWorkflowCode(1001L);
        execReq.setOperator("tester");
        RuntimeSyncExecuteResponse execResp = realDiffSyncService.sync(execReq);
        assertFalse(Boolean.TRUE.equals(execResp.getSuccess()), "存在平台草稿且运行态偏离发布基线时同步不得成功");
        assertTrue(execResp.getErrors().stream()
                .anyMatch(e -> RuntimeSyncErrorCodes.PLATFORM_DRAFT_UNPUBLISHED.equals(e.getCode())));
        verify(dataTaskService, never()).updateFromRuntimeSync(any(), any(), any());
        verify(workflowService, never()).updateWorkflow(any(), any());
        org.mockito.ArgumentCaptor<WorkflowRuntimeSyncRecord> recCaptor =
                org.mockito.ArgumentCaptor.forClass(WorkflowRuntimeSyncRecord.class);
        verify(workflowRuntimeSyncRecordMapper).insert(recCaptor.capture());
        assertEquals("failed", recCaptor.getValue().getStatus(), "阻断同步不得写入 success 记录污染后续基线");
    }

    @Test
    void previewShouldPreferPublishedBaselineOverStaleSyncRecordFromPreviousEnvironment() {
        WorkflowRuntimeSyncService realDiffSyncService = buildServiceWithRealDiff();

        DataWorkflow localWorkflow = localWorkflow(50L, 2L, 1L, 1001L, 201L, 201L);
        DataTask syncTask = seatunnelDataTask(10L, 5001L, "sync_orders");
        WorkflowTaskRelation rel1 = taskRelation(50L, 10L);

        String v1Script = "env { parallelism = 1 }";
        com.onedata.portal.entity.WorkflowVersion v1Published =
                publishedSeatunnelVersion(201L, 50L, 5001L, "sync_orders", 9001L, v1Script, "local", "seatunnel.sh", true,
                        Collections.singletonList(101L), Collections.singletonList(202L));

        RuntimeWorkflowDefinition runtimeDef = baseDefinition();
        runtimeDef.setWorkflowName("wf_runtime");
        runtimeDef.setGlobalParams("[]");
        runtimeDef.setReleaseState("OFFLINE");
        runtimeDef.setTasks(Collections.singletonList(
                seatunnelRuntimeTask(5001L, "sync_orders", 9001L, v1Script, "local", "seatunnel.sh", true)));
        runtimeDef.setExplicitEdges(Collections.singletonList(new RuntimeTaskEdge(0L, 5001L)));

        // 旧环境留下的成功同步记录，workflowName 与当前发布基线不同
        WorkflowRuntimeSyncRecord staleRecordFromOldEnv = new WorkflowRuntimeSyncRecord();
        staleRecordFromOldEnv.setId(77L);
        staleRecordFromOldEnv.setWorkflowId(50L);
        staleRecordFromOldEnv.setDolphinConfigId(1L);
        staleRecordFromOldEnv.setStatus("success");
        staleRecordFromOldEnv.setSnapshotJson(
                "{\"workflow\":{\"projectCode\":1,\"workflowCode\":1001,\"workflowName\":\"wf_old_env\"},\"tasks\":[],\"edges\":[],\"schedule\":{}}");

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(runtimeDef);
        when(dataWorkflowMapper.selectOne(any())).thenReturn(localWorkflow);
        when(workflowVersionMapper.selectById(201L)).thenReturn(v1Published);
        when(dataTaskMapper.selectList(any())).thenReturn(Collections.singletonList(syncTask));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(rel1));
        when(dataWorkflowMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(localWorkflow));
        org.mockito.Mockito.lenient()
                .when(workflowRuntimeSyncRecordMapper.selectLatestSuccessByWorkflowAndConfig(any(), any()))
                .thenReturn(staleRecordFromOldEnv);

        RuntimeSyncPreviewRequest req = new RuntimeSyncPreviewRequest();
        req.setDolphinConfigId(2L);
        req.setProjectCode(1L);
        req.setWorkflowCode(1001L);
        RuntimeSyncPreviewResponse resp = realDiffSyncService.preview(req);

        assertTrue(Boolean.TRUE.equals(resp.getCanSync()), "预览应通过: " + resp.getErrors());
        assertFalse(Boolean.TRUE.equals(resp.getDiffSummary().getChanged()),
                "存在 lastPublishedVersionId 时应优先使用已发布基线而非旧环境同步记录: " + resp.getDiffSummary());
        verify(workflowRuntimeSyncRecordMapper, never()).selectLatestSuccessByWorkflowAndConfig(any(), any());
    }

    @Test
    void switchEnvironmentWithoutRepublishShouldFilterSyncBaselineByCurrentDolphinConfig() {
        WorkflowRuntimeSyncService realDiffSyncService = buildServiceWithRealDiff();

        // 工作流 50 从环境 1 切换到环境 2，lastPublishedVersionId 已被清空且尚未在新环境重新发布
        DataWorkflow switchedWorkflow = localWorkflow(50L, 2L, 1L, 1001L, 201L, null);
        switchedWorkflow.setPublishStatus("never");

        RuntimeWorkflowDefinition runtimeDef = baseDefinition();
        runtimeDef.setWorkflowName("wf_env2");
        RuntimeTaskDefinition rtSql =
                sqlTask(5002L, "dwd_orders", "INSERT INTO dwd.orders SELECT * FROM ods.orders", 10L);
        runtimeDef.setTasks(Collections.singletonList(rtSql));
        runtimeDef.setExplicitEdges(Collections.singletonList(new RuntimeTaskEdge(0L, 5002L)));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(runtimeDef);
        when(dolphinSchedulerService.listDatasourcesAtTarget(any(), any(), any()))
                .thenReturn(Collections.singletonList(datasource(10L, "doris_ds")));
        when(sqlTableMatcherService.analyze(rtSql.getSql(), "SQL")).thenReturn(matchedAnalyze(202L, 303L));
        when(dataWorkflowMapper.selectById(50L)).thenReturn(switchedWorkflow);
        when(dataWorkflowMapper.selectOne(any())).thenReturn(switchedWorkflow);
        when(dataTaskMapper.selectList(any())).thenReturn(Collections.emptyList());

        // 1) 环境 2 尚无同步记录：按 workflowId=50 + dolphinConfigId=2 过滤应为空，不得命中旧环境记录
        when(workflowRuntimeSyncRecordMapper.selectLatestSuccessByWorkflowAndConfig(50L, 2L))
                .thenReturn(null);

        com.onedata.portal.dto.workflow.runtime.RuntimeWorkflowDiffResponse diffWithoutEnv2Baseline =
                realDiffSyncService.runtimeDiff(50L);
        assertTrue(diffWithoutEnv2Baseline.getErrors().isEmpty(),
                "切换环境未重发布时 runtimeDiff 不应报错: " + diffWithoutEnv2Baseline.getErrors());
        org.junit.jupiter.api.Assertions.assertNull(
                diffWithoutEnv2Baseline.getDiffSummary().getBaselineHash(),
                "切换环境后尚未在新环境同步/发布时，不得命中旧环境基线");
        verify(workflowRuntimeSyncRecordMapper).selectLatestSuccessByWorkflowAndConfig(50L, 2L);
        verify(workflowRuntimeSyncRecordMapper, never())
                .selectLatestSuccessByCodeAndConfig(any(), any(), any());

        // 2) 防御性校验：即使存量未回填记录 dolphinConfigId=null 被返回，也不得跨环境匹配
        WorkflowRuntimeSyncRecord nullConfigLegacyRecord = new WorkflowRuntimeSyncRecord();
        nullConfigLegacyRecord.setId(88L);
        nullConfigLegacyRecord.setWorkflowId(50L);
        nullConfigLegacyRecord.setDolphinConfigId(null);
        nullConfigLegacyRecord.setStatus("success");
        nullConfigLegacyRecord.setSnapshotJson(
                "{\"workflow\":{\"projectCode\":1,\"workflowCode\":1001,\"workflowName\":\"wf_legacy\"},\"tasks\":[],\"edges\":[],\"schedule\":{}}");
        when(workflowRuntimeSyncRecordMapper.selectLatestSuccessByWorkflowAndConfig(50L, 2L))
                .thenReturn(nullConfigLegacyRecord);

        RuntimeSyncPreviewRequest previewReq = new RuntimeSyncPreviewRequest();
        previewReq.setDolphinConfigId(2L);
        previewReq.setProjectCode(1L);
        previewReq.setWorkflowCode(1001L);
        RuntimeSyncPreviewResponse previewWithLegacyNull = realDiffSyncService.preview(previewReq);
        assertTrue(Boolean.TRUE.equals(previewWithLegacyNull.getCanSync()));
        org.junit.jupiter.api.Assertions.assertNull(
                previewWithLegacyNull.getDiffSummary().getBaselineHash(),
                "dolphin_config_id 为 NULL 的历史记录不得匹配到新环境基线");

        // 3) 当存在当前环境 (dolphinConfigId=2) 的成功同步记录时，应正常作为基线参与比对
        WorkflowRuntimeDiffService.RuntimeSnapshot env2Snapshot =
                new WorkflowRuntimeDiffService(new com.fasterxml.jackson.databind.ObjectMapper())
                        .buildSnapshot(runtimeDef, runtimeDef.getExplicitEdges());
        WorkflowRuntimeSyncRecord env2SuccessRecord = new WorkflowRuntimeSyncRecord();
        env2SuccessRecord.setId(89L);
        env2SuccessRecord.setWorkflowId(50L);
        env2SuccessRecord.setDolphinConfigId(2L);
        env2SuccessRecord.setStatus("success");
        env2SuccessRecord.setSnapshotHash(env2Snapshot.getSnapshotHash());
        env2SuccessRecord.setSnapshotJson(env2Snapshot.getSnapshotJson());
        when(workflowRuntimeSyncRecordMapper.selectLatestSuccessByWorkflowAndConfig(50L, 2L))
                .thenReturn(env2SuccessRecord);

        RuntimeSyncPreviewResponse previewWithEnv2Baseline = realDiffSyncService.preview(previewReq);
        assertTrue(Boolean.TRUE.equals(previewWithEnv2Baseline.getCanSync()));
        assertEquals(env2Snapshot.getSnapshotHash(),
                previewWithEnv2Baseline.getDiffSummary().getBaselineHash(),
                "同环境的成功同步记录应作为基线命中");
        assertFalse(Boolean.TRUE.equals(previewWithEnv2Baseline.getDiffSummary().getChanged()),
                "运行态与同环境基线一致时 diff 应为无变更");
    }

    @Test
    void syncShouldPersistDolphinConfigIdOnSuccessAndFailureRecords() {
        WorkflowRuntimeSyncService realDiffSyncService = buildServiceWithRealDiff();

        // 1) 成功同步写入 dolphinConfigId
        RuntimeWorkflowDefinition runtimeDef = baseDefinition();
        RuntimeTaskDefinition rtSql =
                sqlTask(5002L, "dwd_orders", "INSERT INTO dwd.orders SELECT * FROM ods.orders", 10L);
        runtimeDef.setTasks(Collections.singletonList(rtSql));
        runtimeDef.setExplicitEdges(Collections.singletonList(new RuntimeTaskEdge(0L, 5002L)));

        DataTask createdTask = sqlDataTask(11L, 5002L, "dwd_orders");
        DataWorkflow createdWorkflow = localWorkflow(50L, 2L, 1L, 1001L, 201L, null);

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1001L))).thenReturn(runtimeDef);
        when(dolphinSchedulerService.listDatasourcesAtTarget(any(), any(), any()))
                .thenReturn(Collections.singletonList(datasource(10L, "doris_ds")));
        when(sqlTableMatcherService.analyze(rtSql.getSql(), "SQL")).thenReturn(matchedAnalyze(202L, 303L));
        when(dataWorkflowMapper.selectOne(any())).thenReturn(null);
        when(dataTaskMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(dataTaskService.create(any(), any(), any())).thenReturn(createdTask);
        when(workflowService.createWorkflow(any())).thenReturn(createdWorkflow);
        when(workflowVersionMapper.selectById(201L)).thenReturn(version(201L, 1));
        when(transactionTemplate.execute(any())).thenAnswer(inv -> {
            org.springframework.transaction.support.TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(null);
        });

        RuntimeSyncExecuteRequest successReq = new RuntimeSyncExecuteRequest();
        successReq.setDolphinConfigId(2L);
        successReq.setProjectCode(1L);
        successReq.setWorkflowCode(1001L);
        successReq.setOperator("tester");
        RuntimeSyncExecuteResponse successResp = realDiffSyncService.sync(successReq);

        assertTrue(Boolean.TRUE.equals(successResp.getSuccess()), "同步应成功: " + successResp.getErrors());
        org.mockito.ArgumentCaptor<WorkflowRuntimeSyncRecord> captor =
                org.mockito.ArgumentCaptor.forClass(WorkflowRuntimeSyncRecord.class);
        verify(workflowRuntimeSyncRecordMapper).insert(captor.capture());
        assertEquals(2L, captor.getValue().getDolphinConfigId(), "成功同步记录必须持久化 dolphinConfigId");
        assertEquals("success", captor.getValue().getStatus());

        // 2) 导出阶段即失败时也应持久化 dolphinConfigId
        org.mockito.Mockito.reset(workflowRuntimeSyncRecordMapper);
        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(1L), eq(1002L)))
                .thenThrow(new IllegalStateException("未找到目标工作流"));

        RuntimeSyncExecuteRequest failedReq = new RuntimeSyncExecuteRequest();
        failedReq.setDolphinConfigId(3L);
        failedReq.setProjectCode(1L);
        failedReq.setWorkflowCode(1002L);
        failedReq.setOperator("tester");
        RuntimeSyncExecuteResponse failedResp = realDiffSyncService.sync(failedReq);

        assertFalse(Boolean.TRUE.equals(failedResp.getSuccess()));
        org.mockito.ArgumentCaptor<WorkflowRuntimeSyncRecord> failCaptor =
                org.mockito.ArgumentCaptor.forClass(WorkflowRuntimeSyncRecord.class);
        verify(workflowRuntimeSyncRecordMapper).insert(failCaptor.capture());
        assertEquals(3L, failCaptor.getValue().getDolphinConfigId(), "失败同步记录必须持久化 dolphinConfigId");
        assertEquals("failed", failCaptor.getValue().getStatus());
    }

    @Test
    void runtimeDiffAndPreviewShouldPreserveUnpublishedDraftWithRealDolphin322ExportPayloads() throws Exception {
        // 复现 BUG-2 真实场景（脱敏载荷）：
        // 平台发布快照由 WorkflowDefinitionAssembler 生成：processDefinition.globalParams=null、
        // taskDefinitionList[0].taskPriority=5（数字）、缺省 taskGroupId、description=null；
        // Dolphin 3.2.2 真实导出：globalParams="[]"、taskPriority="MEDIUM"、taskGroupId=0、description=""。
        WorkflowRuntimeSyncService realDiffSyncService = buildServiceWithRealDiff();

        DataWorkflow localWorkflow = localWorkflow(50L, 2L, 191740857856960L, 191740950423488L, 202L, 201L);
        localWorkflow.setWorkflowName("it_rt_sync_wf_seatunnel");
        localWorkflow.setDescription(null);
        localWorkflow.setGlobalParams(null);
        DataTask syncTask = seatunnelDataTask(10L, 1796677421005L, "it_rt_sync_seatunnel_sync");
        WorkflowTaskRelation rel1 = taskRelation(50L, 10L);

        String v1Script = "env {\n  job.mode = \"BATCH\"\n  parallelism = 1\n}\n"
                + "source {\n  Jdbc {\n    url = \"jdbc:mysql://127.0.0.1:3306/biz\"\n    user = \"sync_user\"\n"
                + "    password = ${ODW_DS_2_SYNC_PWD}\n    query = \"SELECT `amount` FROM `biz`.`orders`\"\n  }\n}\n"
                + "sink {\n  Doris {\n    fenodes = \"127.0.0.1:8030\"\n    username = \"doris_sync\"\n"
                + "    password = ${ODW_DS_3_SYNC_PWD}\n    database = \"dw\"\n    table = \"ods_orders\"\n  }\n}\n";

        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        java.util.Map<String, Object> root = new java.util.LinkedHashMap<>();
        root.put("schemaVersion", 3);
        java.util.Map<String, Object> proc = new java.util.LinkedHashMap<>();
        proc.put("code", 191740950423488L);
        proc.put("workflowCode", 191740950423488L);
        proc.put("projectCode", 191740857856960L);
        proc.put("name", "it_rt_sync_wf_seatunnel");
        proc.put("description", null);
        proc.put("globalParams", null);
        root.put("processDefinition", proc);

        java.util.Map<String, Object> taskParams = new java.util.LinkedHashMap<>();
        taskParams.put("localParams", Collections.emptyList());
        taskParams.put("resourceList", Collections.emptyList());
        taskParams.put("startupScript", "seatunnel.sh");
        taskParams.put("useCustom", true);
        taskParams.put("rawScript", v1Script);
        taskParams.put("deployMode", "local");
        taskParams.put("others", "");

        java.util.Map<String, Object> taskObj = new java.util.LinkedHashMap<>();
        taskObj.put("code", 1796677421005L);
        taskObj.put("taskCode", 1796677421005L);
        taskObj.put("name", "it_rt_sync_seatunnel_sync");
        taskObj.put("taskName", "it_rt_sync_seatunnel_sync");
        taskObj.put("description", null);
        taskObj.put("taskType", "SEATUNNEL");
        taskObj.put("nodeType", "SEATUNNEL");
        taskObj.put("version", 1);
        taskObj.put("timeout", 300);
        taskObj.put("failRetryTimes", 1);
        taskObj.put("failRetryInterval", 1);
        taskObj.put("taskPriority", 5);
        taskObj.put("flag", "YES");
        taskObj.put("taskGroupName", null);
        taskObj.put("environmentCode", 191740830880704L);
        taskObj.put("taskParams", taskParams);
        taskObj.put("inputTableIds", Collections.singletonList(1L));
        taskObj.put("outputTableIds", Collections.singletonList(2L));
        java.util.Map<String, Object> meta = new java.util.LinkedHashMap<>();
        meta.put("taskId", 10L);
        meta.put("dolphinTaskCode", 1796677421005L);
        taskObj.put("xPlatformTaskMeta", meta);
        root.put("taskDefinitionList", Collections.singletonList(taskObj));

        java.util.Map<String, Object> rel = new java.util.LinkedHashMap<>();
        rel.put("preTaskCode", 0L);
        rel.put("postTaskCode", 1796677421005L);
        root.put("processTaskRelationList", Collections.singletonList(rel));
        root.put("schedule", Collections.emptyMap());

        com.onedata.portal.entity.WorkflowVersion v1Published = new com.onedata.portal.entity.WorkflowVersion();
        v1Published.setId(201L);
        v1Published.setWorkflowId(50L);
        v1Published.setVersionNo(1);
        v1Published.setSnapshotSchemaVersion(3);
        v1Published.setStructureSnapshot(mapper.writeValueAsString(root));

        RuntimeWorkflowDefinition runtimeDef = new RuntimeWorkflowDefinition();
        runtimeDef.setProjectCode(191740857856960L);
        runtimeDef.setWorkflowCode(191740950423488L);
        runtimeDef.setWorkflowName("it_rt_sync_wf_seatunnel");
        runtimeDef.setDescription("");
        runtimeDef.setReleaseState("OFFLINE");
        runtimeDef.setGlobalParams("[]");
        RuntimeTaskDefinition rtTask = seatunnelRuntimeTask(
                1796677421005L, "it_rt_sync_seatunnel_sync", 191740830880704L,
                v1Script, "local", "seatunnel.sh", true);
        rtTask.setTaskVersion(1);
        rtTask.setDescription("");
        rtTask.setTimeoutSeconds(300);
        rtTask.setRetryTimes(1);
        rtTask.setRetryInterval(1);
        rtTask.setTaskPriority("MEDIUM");
        rtTask.setTaskGroupId(0);
        runtimeDef.setTasks(Collections.singletonList(rtTask));
        runtimeDef.setExplicitEdges(Collections.singletonList(new RuntimeTaskEdge(0L, 1796677421005L)));

        when(runtimeDefinitionService.loadRuntimeDefinitionFromExportAtTarget(any(), eq(191740857856960L), eq(191740950423488L)))
                .thenReturn(runtimeDef);
        when(dataWorkflowMapper.selectOne(any())).thenReturn(localWorkflow);
        when(workflowVersionMapper.selectById(201L)).thenReturn(v1Published);
        when(dataTaskMapper.selectList(any())).thenReturn(Collections.singletonList(syncTask));
        when(workflowTaskRelationMapper.selectList(any())).thenReturn(Collections.singletonList(rel1));
        when(dataWorkflowMapper.selectBatchIds(any())).thenReturn(Collections.singletonList(localWorkflow));

        RuntimeSyncPreviewRequest req = new RuntimeSyncPreviewRequest();
        req.setDolphinConfigId(2L);
        req.setProjectCode(191740857856960L);
        req.setWorkflowCode(191740950423488L);
        RuntimeSyncPreviewResponse resp = realDiffSyncService.preview(req);

        assertTrue(Boolean.TRUE.equals(resp.getCanSync()), "Dolphin 未手改时预览必须通过: " + resp.getErrors());
        assertTrue(resp.getErrors().isEmpty(), "Dolphin 未手改时不应有 ERROR: " + resp.getErrors());
        assertTrue(resp.getWarnings().stream()
                .anyMatch(w -> RuntimeSyncErrorCodes.PLATFORM_DRAFT_UNPUBLISHED.equals(w.getCode())),
                "应给出未发布草稿 WARNING");
        assertFalse(Boolean.TRUE.equals(resp.getDiffSummary().getChanged()),
                "Dolphin 未手改时 diffSummary 不应产生虚假差异: " + resp.getDiffSummary());
        assertTrue(resp.getDiffSummary().getWorkflowFieldChanges().isEmpty());
        assertTrue(resp.getDiffSummary().getTaskModified().isEmpty());

        // 若 Dolphin 侧确实把优先级改为了 HIGH，则必须阻断（PLATFORM_DRAFT_UNPUBLISHED ERROR）
        rtTask.setTaskPriority("HIGH");
        RuntimeSyncPreviewResponse driftedResp = realDiffSyncService.preview(req);
        assertFalse(Boolean.TRUE.equals(driftedResp.getCanSync()), "Dolphin 侧真实改动优先级时应阻断草稿覆盖");
        assertTrue(driftedResp.getErrors().stream()
                .anyMatch(e -> RuntimeSyncErrorCodes.PLATFORM_DRAFT_UNPUBLISHED.equals(e.getCode())));
    }

    private com.onedata.portal.entity.WorkflowVersion publishedMixedVersion(
            Long versionId,
            Long workflowId,
            Long seatunnelCode,
            String seatunnelName,
            Long envCode,
            String rawScript,
            Long sqlCode,
            String sqlName,
            String sqlText) throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        java.util.Map<String, Object> root = new java.util.LinkedHashMap<>();
        root.put("schemaVersion", 3);
        java.util.Map<String, Object> proc = new java.util.LinkedHashMap<>();
        proc.put("name", "wf_runtime");
        proc.put("globalParams", "[]");
        root.put("processDefinition", proc);

        java.util.Map<String, Object> stParams = new java.util.LinkedHashMap<>();
        stParams.put("localParams", Collections.emptyList());
        stParams.put("resourceList", Collections.emptyList());
        stParams.put("startupScript", "seatunnel.sh");
        stParams.put("useCustom", true);
        stParams.put("rawScript", rawScript);
        stParams.put("deployMode", "local");
        stParams.put("others", "");

        java.util.Map<String, Object> stTask = new java.util.LinkedHashMap<>();
        stTask.put("code", seatunnelCode);
        stTask.put("taskCode", seatunnelCode);
        stTask.put("name", seatunnelName);
        stTask.put("taskName", seatunnelName);
        stTask.put("taskType", "SEATUNNEL");
        stTask.put("nodeType", "SEATUNNEL");
        stTask.put("environmentCode", envCode);
        stTask.put("flag", "YES");
        stTask.put("taskParams", stParams);
        stTask.put("inputTableIds", Collections.singletonList(101L));
        stTask.put("outputTableIds", Collections.singletonList(202L));
        java.util.Map<String, Object> stMeta = new java.util.LinkedHashMap<>();
        stMeta.put("taskId", 10L);
        stMeta.put("dolphinTaskCode", seatunnelCode);
        stTask.put("xPlatformTaskMeta", stMeta);

        java.util.Map<String, Object> sqlParams = new java.util.LinkedHashMap<>();
        sqlParams.put("sql", sqlText);
        sqlParams.put("datasourceId", 10L);
        sqlParams.put("datasourceName", "doris_ds");
        sqlParams.put("datasourceType", "DORIS");

        java.util.Map<String, Object> sqlTask = new java.util.LinkedHashMap<>();
        sqlTask.put("code", sqlCode);
        sqlTask.put("taskCode", sqlCode);
        sqlTask.put("name", sqlName);
        sqlTask.put("taskName", sqlName);
        sqlTask.put("taskType", "SQL");
        sqlTask.put("nodeType", "SQL");
        sqlTask.put("taskParams", sqlParams);
        sqlTask.put("inputTableIds", Collections.singletonList(202L));
        sqlTask.put("outputTableIds", Collections.singletonList(303L));
        java.util.Map<String, Object> sqlMeta = new java.util.LinkedHashMap<>();
        sqlMeta.put("taskId", 11L);
        sqlMeta.put("dolphinTaskCode", sqlCode);
        sqlTask.put("xPlatformTaskMeta", sqlMeta);

        root.put("taskDefinitionList", Arrays.asList(stTask, sqlTask));
        java.util.Map<String, Object> r1 = new java.util.LinkedHashMap<>();
        r1.put("preTaskCode", 0L);
        r1.put("postTaskCode", seatunnelCode);
        java.util.Map<String, Object> r2 = new java.util.LinkedHashMap<>();
        r2.put("preTaskCode", seatunnelCode);
        r2.put("postTaskCode", sqlCode);
        root.put("processTaskRelationList", Arrays.asList(r1, r2));
        root.put("schedule", Collections.emptyMap());

        com.onedata.portal.entity.WorkflowVersion version = new com.onedata.portal.entity.WorkflowVersion();
        version.setId(versionId);
        version.setWorkflowId(workflowId);
        version.setVersionNo(1);
        version.setSnapshotSchemaVersion(3);
        version.setStructureSnapshot(mapper.writeValueAsString(root));
        return version;
    }

    private WorkflowRuntimeSyncService buildServiceWithRealDiff() {
        com.fasterxml.jackson.databind.ObjectMapper realMapper = new com.fasterxml.jackson.databind.ObjectMapper();
        WorkflowRuntimeSyncService realService = new WorkflowRuntimeSyncService(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class),
                runtimeDefinitionService,
                new WorkflowRuntimeDiffService(realMapper),
                sqlTableMatcherService,
                dolphinSchedulerService,
                dataTaskMapper,
                dataWorkflowMapper,
                workflowTaskRelationMapper,
                workflowVersionMapper,
                workflowRuntimeSyncRecordMapper,
                dataTaskService,
                workflowService,
                runtimeBindingLock, transactionTemplate,
                realMapper);
        ReflectionTestUtils.setField(realService, "runtimeSyncEnabled", true);
        ReflectionTestUtils.setField(realService, "runtimeSyncIngestMode", "export_only");
        return realService;
    }

    private DataWorkflow localWorkflow(
            Long id, Long dolphinConfigId, Long projectCode, Long workflowCode, Long currentVersionId, Long lastPublishedVersionId) {
        DataWorkflow wf = new DataWorkflow();
        wf.setId(id);
        wf.setDolphinConfigId(dolphinConfigId);
        wf.setProjectCode(projectCode);
        wf.setWorkflowCode(workflowCode);
        wf.setWorkflowName("wf_runtime");
        wf.setGlobalParams("[]");
        wf.setStatus("offline");
        wf.setPublishStatus("published");
        wf.setCurrentVersionId(currentVersionId);
        wf.setLastPublishedVersionId(lastPublishedVersionId);
        return wf;
    }

    private DataTask seatunnelDataTask(Long id, Long dolphinTaskCode, String name) {
        DataTask task = new DataTask();
        task.setId(id);
        task.setTaskCode(name);
        task.setTaskName(name);
        task.setEngine("dolphin");
        task.setDolphinNodeType("SEATUNNEL");
        task.setDolphinTaskCode(dolphinTaskCode);
        task.setDolphinTaskVersion(1);
        task.setSyncConfigJson("{\"source\":{\"tableId\":101},\"target\":{\"tableId\":202,\"writeMode\":\"append\"}}");
        return task;
    }

    private DataTask sqlDataTask(Long id, Long dolphinTaskCode, String name) {
        DataTask task = new DataTask();
        task.setId(id);
        task.setTaskCode(name);
        task.setTaskName(name);
        task.setEngine("dolphin");
        task.setDolphinNodeType("SQL");
        task.setDolphinTaskCode(dolphinTaskCode);
        task.setDolphinTaskVersion(1);
        return task;
    }

    private WorkflowTaskRelation taskRelation(Long workflowId, Long taskId) {
        WorkflowTaskRelation rel = new WorkflowTaskRelation();
        rel.setWorkflowId(workflowId);
        rel.setTaskId(taskId);
        return rel;
    }

    private RuntimeTaskDefinition seatunnelRuntimeTask(
            Long taskCode,
            String taskName,
            Long environmentCode,
            String rawScript,
            String deployMode,
            String startupScript,
            Boolean useCustom) {
        RuntimeTaskDefinition task = new RuntimeTaskDefinition();
        task.setTaskCode(taskCode);
        task.setTaskName(taskName);
        task.setNodeType("SEATUNNEL");
        task.setFlag("YES");
        task.setEnvironmentCode(environmentCode);
        java.util.Map<String, Object> params = new java.util.LinkedHashMap<>();
        params.put("localParams", Collections.emptyList());
        params.put("resourceList", Collections.emptyList());
        params.put("startupScript", startupScript);
        params.put("useCustom", useCustom);
        params.put("rawScript", rawScript);
        params.put("deployMode", deployMode);
        params.put("others", "");
        task.setTaskParams(params);
        return task;
    }

    private com.onedata.portal.entity.WorkflowVersion version(Long id, int versionNo) {
        com.onedata.portal.entity.WorkflowVersion v = new com.onedata.portal.entity.WorkflowVersion();
        v.setId(id);
        v.setVersionNo(versionNo);
        return v;
    }

    private com.onedata.portal.entity.WorkflowVersion publishedSeatunnelVersion(
            Long versionId,
            Long workflowId,
            Long taskCode,
            String taskName,
            Long envCode,
            String rawScript,
            String deployMode,
            String startupScript,
            boolean useCustom,
            List<Long> inputTableIds,
            List<Long> outputTableIds) {
        try {
            com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            java.util.Map<String, Object> root = new java.util.LinkedHashMap<>();
            root.put("schemaVersion", 3);
            java.util.Map<String, Object> proc = new java.util.LinkedHashMap<>();
            proc.put("name", "wf_runtime");
            proc.put("globalParams", "[]");
            root.put("processDefinition", proc);

            java.util.Map<String, Object> taskParams = new java.util.LinkedHashMap<>();
            taskParams.put("localParams", Collections.emptyList());
            taskParams.put("resourceList", Collections.emptyList());
            taskParams.put("startupScript", startupScript);
            taskParams.put("useCustom", useCustom);
            taskParams.put("rawScript", rawScript);
            taskParams.put("deployMode", deployMode);
            taskParams.put("others", "");

            java.util.Map<String, Object> task = new java.util.LinkedHashMap<>();
            task.put("code", taskCode);
            task.put("taskCode", taskCode);
            task.put("name", taskName);
            task.put("taskName", taskName);
            task.put("taskType", "SEATUNNEL");
            task.put("nodeType", "SEATUNNEL");
            task.put("environmentCode", envCode);
            task.put("flag", "YES");
            task.put("taskParams", taskParams);
            task.put("inputTableIds", inputTableIds);
            task.put("outputTableIds", outputTableIds);
            java.util.Map<String, Object> meta = new java.util.LinkedHashMap<>();
            meta.put("taskId", 10L);
            meta.put("dolphinTaskCode", taskCode);
            task.put("xPlatformTaskMeta", meta);

            root.put("taskDefinitionList", Collections.singletonList(task));
            java.util.Map<String, Object> rel = new java.util.LinkedHashMap<>();
            rel.put("preTaskCode", 0L);
            rel.put("postTaskCode", taskCode);
            root.put("processTaskRelationList", Collections.singletonList(rel));
            root.put("schedule", Collections.emptyMap());

            com.onedata.portal.entity.WorkflowVersion version = new com.onedata.portal.entity.WorkflowVersion();
            version.setId(versionId);
            version.setWorkflowId(workflowId);
            version.setVersionNo(1);
            version.setSnapshotSchemaVersion(3);
            version.setStructureSnapshot(mapper.writeValueAsString(root));
            return version;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private RuntimeWorkflowDefinition baseDefinition() {
        RuntimeWorkflowDefinition definition = new RuntimeWorkflowDefinition();
        definition.setProjectCode(1L);
        definition.setWorkflowCode(1001L);
        definition.setWorkflowName("wf_runtime");
        definition.setGlobalParams("[]");
        return definition;
    }

    private RuntimeTaskDefinition sqlTask(Long taskCode, String taskName, String sql, Long datasourceId) {
        RuntimeTaskDefinition task = new RuntimeTaskDefinition();
        task.setTaskCode(taskCode);
        task.setTaskName(taskName);
        task.setNodeType("SQL");
        task.setSql(sql);
        task.setDatasourceId(datasourceId);
        task.setDatasourceType("DORIS");
        return task;
    }

    private SqlTableAnalyzeResponse matchedAnalyze(Long inputTableId, Long outputTableId) {
        SqlTableAnalyzeResponse response = new SqlTableAnalyzeResponse();
        response.getInputRefs().add(matchedRef("input_tbl", inputTableId));
        response.getOutputRefs().add(matchedRef("output_tbl", outputTableId));
        return response;
    }

    private SqlTableAnalyzeResponse outputOnlyAnalyze(Long outputTableId) {
        SqlTableAnalyzeResponse response = new SqlTableAnalyzeResponse();
        response.getOutputRefs().add(matchedRef("output_tbl", outputTableId));
        return response;
    }

    private SqlTableAnalyzeResponse.TableRefMatch matchedRef(String rawName, Long tableId) {
        SqlTableAnalyzeResponse.TableRefMatch ref = new SqlTableAnalyzeResponse.TableRefMatch();
        ref.setRawName(rawName);
        ref.setMatchStatus("matched");
        SqlTableAnalyzeResponse.TableCandidate chosen = new SqlTableAnalyzeResponse.TableCandidate();
        chosen.setTableId(tableId);
        ref.setChosenTable(chosen);
        return ref;
    }

    private DolphinDatasourceOption datasource(Long id, String name) {
        DolphinDatasourceOption option = new DolphinDatasourceOption();
        option.setId(id);
        option.setName(name);
        option.setType("DORIS");
        return option;
    }

    private WorkflowRuntimeDiffService.RuntimeSnapshot runtimeSnapshot(String hash) {
        WorkflowRuntimeDiffService.RuntimeSnapshot snapshot = new WorkflowRuntimeDiffService.RuntimeSnapshot();
        snapshot.setSnapshotHash(hash);
        snapshot.setSnapshotJson("{}");
        snapshot.setSnapshotNode(new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode());
        return snapshot;
    }

    private Set<String> toEdgeSet(List<RuntimeTaskEdge> edges) {
        if (edges == null) {
            return Collections.emptySet();
        }
        return edges.stream()
                .filter(item -> item != null
                        && item.getUpstreamTaskCode() != null
                        && item.getDownstreamTaskCode() != null)
                .map(item -> item.getUpstreamTaskCode() + "->" + item.getDownstreamTaskCode())
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
    }

    private Set<String> setOfEdges(String... edges) {
        Set<String> result = new LinkedHashSet<>();
        if (edges == null) {
            return result;
        }
        result.addAll(Arrays.asList(edges));
        return result;
    }
}
