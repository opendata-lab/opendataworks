package com.onedata.portal.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.workflow.runtime.RuntimeDiffSummary;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskDefinition;
import com.onedata.portal.dto.workflow.runtime.RuntimeTaskEdge;
import com.onedata.portal.dto.workflow.runtime.RuntimeWorkflowDefinition;
import com.onedata.portal.dto.workflow.runtime.RuntimeWorkflowSchedule;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkflowRuntimeDiffServiceTest {

    private final WorkflowRuntimeDiffService diffService = new WorkflowRuntimeDiffService(new ObjectMapper());

    @Test
    void buildDiffShouldDetectWorkflowFieldChanges() {
        RuntimeWorkflowDefinition baselineDef = definition("wf_a");
        baselineDef.setDescription("desc-a");
        baselineDef.setGlobalParams("[{\"prop\":\"k\",\"value\":\"v1\"}]");
        baselineDef.setTasks(Collections.singletonList(task(1L, "task_1", "SELECT 1", 11L, 21L)));

        RuntimeWorkflowDefinition currentDef = definition("wf_b");
        currentDef.setDescription("desc-b");
        currentDef.setGlobalParams("[{\"prop\":\"k\",\"value\":\"v2\"}]");
        currentDef.setTasks(Collections.singletonList(task(1L, "task_1", "SELECT 1", 11L, 21L)));

        RuntimeDiffSummary summary = buildDiff(baselineDef, currentDef,
                Collections.<RuntimeTaskEdge>emptyList(),
                Collections.<RuntimeTaskEdge>emptyList());

        assertTrue(Boolean.TRUE.equals(summary.getChanged()));
        assertTrue(summary.getWorkflowFieldChanges().stream()
                .anyMatch(item -> item.contains("workflow.workflowName")
                        && item.contains("wf_a")
                        && item.contains("wf_b")));
        assertTrue(summary.getWorkflowFieldChanges().stream()
                .anyMatch(item -> item.contains("workflow.description")
                        && item.contains("desc-a")
                        && item.contains("desc-b")));
        assertTrue(summary.getWorkflowFieldChanges().stream()
                .anyMatch(item -> item.contains("workflow.globalParams")
                        && item.contains("v1")
                        && item.contains("v2")));
        assertTrue(summary.getTaskAdded().isEmpty());
        assertTrue(summary.getTaskRemoved().isEmpty());
        assertTrue(summary.getTaskModified().isEmpty());
        assertTrue(summary.getEdgeAdded().isEmpty());
        assertTrue(summary.getEdgeRemoved().isEmpty());
        assertTrue(summary.getScheduleChanges().isEmpty());
    }

    @Test
    void buildDiffShouldDetectScheduleChanges() {
        RuntimeWorkflowDefinition baselineDef = definition("wf_a");
        baselineDef.setSchedule(schedule("0 0 1 * * ? *", "Asia/Shanghai"));
        baselineDef.setTasks(Collections.singletonList(task(1L, "task_1", "SELECT 1", 11L, 21L)));

        RuntimeWorkflowDefinition currentDef = definition("wf_a");
        RuntimeWorkflowSchedule schedule = schedule("0 30 2 * * ? *", "UTC");
        schedule.setWorkerGroup("wg_rt");
        currentDef.setSchedule(schedule);
        currentDef.setTasks(Collections.singletonList(task(1L, "task_1", "SELECT 1", 11L, 21L)));

        RuntimeDiffSummary summary = buildDiff(baselineDef, currentDef,
                Collections.<RuntimeTaskEdge>emptyList(),
                Collections.<RuntimeTaskEdge>emptyList());

        assertTrue(Boolean.TRUE.equals(summary.getChanged()));
        assertTrue(summary.getScheduleChanges().stream()
                .anyMatch(item -> item.contains("schedule.crontab")
                        && item.contains("0 0 1 * * ? *")
                        && item.contains("0 30 2 * * ? *")));
        assertTrue(summary.getScheduleChanges().stream()
                .anyMatch(item -> item.contains("schedule.timezoneId")
                        && item.contains("Asia/Shanghai")
                        && item.contains("UTC")));
        assertTrue(summary.getScheduleChanges().stream()
                .anyMatch(item -> item.contains("schedule.workerGroup")));
        assertTrue(summary.getWorkflowFieldChanges().isEmpty());
        assertTrue(summary.getTaskAdded().isEmpty());
        assertTrue(summary.getTaskRemoved().isEmpty());
        assertTrue(summary.getTaskModified().isEmpty());
        assertTrue(summary.getEdgeAdded().isEmpty());
        assertTrue(summary.getEdgeRemoved().isEmpty());
    }

    @Test
    void buildDiffShouldDetectTaskSqlChanges() {
        RuntimeWorkflowDefinition baselineDef = definition("wf_a");
        baselineDef.setTasks(Collections.singletonList(task(1L, "task_1", "SELECT * FROM ods.t1", 11L, 21L)));

        RuntimeWorkflowDefinition currentDef = definition("wf_a");
        currentDef.setTasks(Collections.singletonList(task(1L, "task_1", "SELECT * FROM ods.t1 WHERE dt='2026-02-24'", 11L, 21L)));

        RuntimeDiffSummary summary = buildDiff(baselineDef, currentDef,
                Collections.<RuntimeTaskEdge>emptyList(),
                Collections.<RuntimeTaskEdge>emptyList());

        assertTrue(Boolean.TRUE.equals(summary.getChanged()));
        assertTrue(summary.getTaskModified().stream()
                .anyMatch(item -> item.contains("task_1") && item.contains("sql")));
        assertTrue(summary.getTaskAdded().isEmpty());
        assertTrue(summary.getTaskRemoved().isEmpty());
        assertTrue(summary.getEdgeAdded().isEmpty());
        assertTrue(summary.getEdgeRemoved().isEmpty());
        assertTrue(summary.getWorkflowFieldChanges().isEmpty());
        assertTrue(summary.getScheduleChanges().isEmpty());
    }

    @Test
    void buildDiffShouldDetectTaskGroupNameChangesWhenTaskGroupIdMatches() {
        RuntimeWorkflowDefinition baselineDef = definition("wf_a");
        RuntimeTaskDefinition baselineTask = task(1L, "task_1", "SELECT 1", 11L, 21L);
        baselineTask.setTaskGroupId(77);
        baselineTask.setTaskGroupName("tg_alpha");
        baselineDef.setTasks(Collections.singletonList(baselineTask));

        RuntimeWorkflowDefinition currentDef = definition("wf_a");
        RuntimeTaskDefinition currentTask = task(1L, "task_1", "SELECT 1", 11L, 21L);
        currentTask.setTaskGroupId(77);
        currentTask.setTaskGroupName("tg_beta");
        currentDef.setTasks(Collections.singletonList(currentTask));

        RuntimeDiffSummary summary = buildDiff(baselineDef, currentDef,
                Collections.<RuntimeTaskEdge>emptyList(),
                Collections.<RuntimeTaskEdge>emptyList());

        assertTrue(Boolean.TRUE.equals(summary.getChanged()));
        assertTrue(summary.getTaskModified().stream()
                .anyMatch(item -> item.contains("task.taskGroupName")),
                "taskGroupId 一致时仍应比对 taskGroupName");
    }

    @Test
    void buildDiffShouldDetectTaskFlagChanges() {
        RuntimeWorkflowDefinition baselineDef = definition("wf_a");
        RuntimeTaskDefinition baselineTask = task(1L, "task_1", "SELECT 1", 11L, 21L);
        baselineTask.setFlag("YES");
        baselineDef.setTasks(Collections.singletonList(baselineTask));

        RuntimeWorkflowDefinition currentDef = definition("wf_a");
        RuntimeTaskDefinition currentTask = task(1L, "task_1", "SELECT 1", 11L, 21L);
        currentTask.setFlag("NO");
        currentDef.setTasks(Collections.singletonList(currentTask));

        RuntimeDiffSummary summary = buildDiff(baselineDef, currentDef,
                Collections.<RuntimeTaskEdge>emptyList(),
                Collections.<RuntimeTaskEdge>emptyList());

        assertTrue(Boolean.TRUE.equals(summary.getChanged()));
        assertTrue(summary.getTaskModified().stream()
                .anyMatch(item -> item.contains("task.flag") && item.contains("YES") && item.contains("NO")));
    }

    @Test
    void buildDiffShouldDetectTaskRelationChanges() {
        RuntimeWorkflowDefinition baselineDef = definition("wf_a");
        baselineDef.setTasks(Arrays.asList(
                task(1L, "task_1", "SELECT 1", 11L, 21L),
                task(2L, "task_2", "SELECT 2", 21L, 31L),
                task(3L, "task_3", "SELECT 3", 31L, 41L)));

        RuntimeWorkflowDefinition currentDef = definition("wf_a");
        currentDef.setTasks(Arrays.asList(
                task(1L, "task_1", "SELECT 1", 11L, 21L),
                task(2L, "task_2", "SELECT 2", 21L, 31L),
                task(3L, "task_3", "SELECT 3", 31L, 41L)));

        RuntimeDiffSummary summary = buildDiff(
                baselineDef,
                currentDef,
                Collections.singletonList(new RuntimeTaskEdge(1L, 2L)),
                Collections.singletonList(new RuntimeTaskEdge(2L, 3L)));

        assertTrue(Boolean.TRUE.equals(summary.getChanged()));
        assertTrue(summary.getEdgeAdded().stream()
                .anyMatch(item -> item.contains("task_2")
                        && item.contains("task_3")
                        && item.contains("2->3")));
        assertTrue(summary.getEdgeRemoved().stream()
                .anyMatch(item -> item.contains("task_1")
                        && item.contains("task_2")
                        && item.contains("1->2")));
        assertTrue(summary.getTaskAdded().isEmpty());
        assertTrue(summary.getTaskRemoved().isEmpty());
        assertTrue(summary.getTaskModified().isEmpty());
        assertTrue(summary.getWorkflowFieldChanges().isEmpty());
        assertTrue(summary.getScheduleChanges().isEmpty());
    }

    @Test
    void buildDiffShouldDetectEntryEdgeChanges() {
        RuntimeWorkflowDefinition baselineDef = definition("wf_a");
        baselineDef.setTasks(Arrays.asList(
                task(1L, "task_1", "SELECT 1", 11L, 21L),
                task(2L, "task_2", "SELECT 2", 21L, 31L)));

        RuntimeWorkflowDefinition currentDef = definition("wf_a");
        currentDef.setTasks(Arrays.asList(
                task(1L, "task_1", "SELECT 1", 11L, 21L),
                task(2L, "task_2", "SELECT 2", 21L, 31L)));

        RuntimeDiffSummary summary = buildDiff(
                baselineDef,
                currentDef,
                Collections.singletonList(new RuntimeTaskEdge(0L, 1L)),
                Collections.singletonList(new RuntimeTaskEdge(0L, 2L)));

        assertTrue(Boolean.TRUE.equals(summary.getChanged()));
        assertTrue(summary.getEdgeRemoved().stream()
                .anyMatch(item -> Boolean.TRUE.equals(item.getEntryEdge())
                        && item.getPreTaskCode() == 0L
                        && item.getPostTaskCode() == 1L));
        assertTrue(summary.getEdgeAdded().stream()
                .anyMatch(item -> Boolean.TRUE.equals(item.getEntryEdge())
                        && item.getPreTaskCode() == 0L
                        && item.getPostTaskCode() == 2L));
    }

    @Test
    void buildDiffShouldDetectTaskAdded() {
        RuntimeWorkflowDefinition baselineDef = definition("wf_a");
        baselineDef.setTasks(Collections.singletonList(task(1L, "task_1", "SELECT 1", 11L, 21L)));

        RuntimeWorkflowDefinition currentDef = definition("wf_a");
        currentDef.setTasks(Arrays.asList(
                task(1L, "task_1", "SELECT 1", 11L, 21L),
                task(2L, "task_2_new", "SELECT 2", 21L, 31L)));

        RuntimeDiffSummary summary = buildDiff(baselineDef, currentDef,
                Collections.<RuntimeTaskEdge>emptyList(),
                Collections.<RuntimeTaskEdge>emptyList());

        assertTrue(Boolean.TRUE.equals(summary.getChanged()));
        assertTrue(summary.getTaskAdded().stream()
                .anyMatch(item -> item.contains("task_2_new") && item.contains("taskCode=2")));
        assertTrue(summary.getTaskRemoved().isEmpty());
    }

    @Test
    void buildDiffShouldDetectTaskRemoved() {
        RuntimeWorkflowDefinition baselineDef = definition("wf_a");
        baselineDef.setTasks(Arrays.asList(
                task(1L, "task_1", "SELECT 1", 11L, 21L),
                task(2L, "task_2_removed", "SELECT 2", 21L, 31L)));

        RuntimeWorkflowDefinition currentDef = definition("wf_a");
        currentDef.setTasks(Collections.singletonList(task(1L, "task_1", "SELECT 1", 11L, 21L)));

        RuntimeDiffSummary summary = buildDiff(baselineDef, currentDef,
                Collections.<RuntimeTaskEdge>emptyList(),
                Collections.<RuntimeTaskEdge>emptyList());

        assertTrue(Boolean.TRUE.equals(summary.getChanged()));
        assertTrue(summary.getTaskRemoved().stream()
                .anyMatch(item -> item.contains("task_2_removed") && item.contains("taskCode=2")));
        assertTrue(summary.getTaskAdded().isEmpty());
    }

    @Test
    void buildDiffShouldBeEmptyWhenSnapshotsAreAligned() {
        RuntimeWorkflowDefinition definition = definition("wf_aligned");
        definition.setDescription("aligned");
        definition.setGlobalParams("[{\"prop\":\"k\",\"value\":\"v\"}]");
        definition.setSchedule(schedule("0 0 1 * * ? *", "Asia/Shanghai"));
        definition.setTasks(Arrays.asList(
                task(1L, "task_1", "SELECT * FROM ods.t1", 11L, 21L),
                task(2L, "task_2", "SELECT * FROM dwd.t1", 21L, 31L)));

        RuntimeDiffSummary summary = buildDiff(
                definition,
                definition,
                Collections.singletonList(new RuntimeTaskEdge(1L, 2L)),
                Collections.singletonList(new RuntimeTaskEdge(1L, 2L)));

        assertFalse(Boolean.TRUE.equals(summary.getChanged()));
        assertTrue(summary.getWorkflowFieldChanges().isEmpty());
        assertTrue(summary.getTaskAdded().isEmpty());
        assertTrue(summary.getTaskRemoved().isEmpty());
        assertTrue(summary.getTaskModified().isEmpty());
        assertTrue(summary.getEdgeAdded().isEmpty());
        assertTrue(summary.getEdgeRemoved().isEmpty());
        assertTrue(summary.getScheduleChanges().isEmpty());
    }

    @Test
    void buildDiffShouldCompareSeatunnelParamsWithoutLeakingRawScriptOrPassword() throws Exception {
        String baselineScript = "env { parallelism = 1 }\nsource { Jdbc { password = ${ODW_DS_10_SYNC_PWD} } }";
        String hackedScript = "env { parallelism = 1 }\nsource { Jdbc { password = \"SuperSecretPwd!999\" } }";

        RuntimeWorkflowDefinition baselineDef = definition("wf_sync");
        baselineDef.setTasks(Collections.singletonList(
                seatunnelTask(1001L, "sync_orders", 9001L, baselineScript, true, "seatunnel.sh", "local", "")));

        RuntimeWorkflowDefinition currentDef = definition("wf_sync");
        currentDef.setTasks(Collections.singletonList(
                seatunnelTask(1001L, "sync_orders", 9002L, hackedScript, false, "custom.sh", "cluster", "--var pwd=HiddenSecret")));

        WorkflowRuntimeDiffService.RuntimeSnapshot baselineSnap =
                diffService.buildSnapshot(baselineDef, Collections.emptyList());
        WorkflowRuntimeDiffService.RuntimeSnapshot currentSnap =
                diffService.buildSnapshot(currentDef, Collections.emptyList());
        RuntimeDiffSummary summary = diffService.buildDiff(baselineSnap.getSnapshotJson(), currentSnap);

        assertTrue(Boolean.TRUE.equals(summary.getChanged()));
        assertTrue(summary.getTaskModified().size() == 1);
        java.util.List<String> changedFields = summary.getTaskModified().get(0).getFieldChanges().stream()
                .map(com.onedata.portal.dto.workflow.runtime.RuntimeDiffFieldChange::getField)
                .collect(java.util.stream.Collectors.toList());
        assertTrue(changedFields.contains("task.rawScript"));
        assertTrue(changedFields.contains("task.useCustom"));
        assertTrue(changedFields.contains("task.startupScript"));
        assertTrue(changedFields.contains("task.deployMode"));
        assertTrue(changedFields.contains("task.environmentCode"));
        assertTrue(changedFields.contains("task.others"));

        ObjectMapper mapper = new ObjectMapper();
        String serializedSummary = mapper.writeValueAsString(summary);
        String serializedCurrentSnap = currentSnap.getSnapshotJson();
        assertFalse(serializedSummary.contains("SuperSecretPwd!999"), "差异响应绝不能包含明文密码");
        assertFalse(serializedSummary.contains("HiddenSecret"), "差异响应绝不能包含 others 明文内容");
        assertFalse(serializedSummary.contains("ODW_DS_10_SYNC_PWD"), "差异响应绝不能包含 rawScript 正文");
        assertFalse(serializedCurrentSnap.contains("SuperSecretPwd!999"), "快照 JSON 绝不能包含 rawScript 明文");
        assertFalse(serializedCurrentSnap.contains("HiddenSecret"), "快照 JSON 绝不能包含 others 明文");
    }

    @Test
    void buildDiffShouldBeEmptyWhenSeatunnelTasksAreAlignedEvenWithLineEndingDiff() {
        String scriptLf = "env { parallelism = 2 }\nsource { Jdbc {} }";
        String scriptCrlf = "env { parallelism = 2 }\r\nsource { Jdbc {} }\r\n";

        RuntimeWorkflowDefinition baselineDef = definition("wf_sync");
        baselineDef.setTasks(Collections.singletonList(
                seatunnelTask(1001L, "sync_orders", 9001L, scriptLf, true, "seatunnel.sh", "local", "")));

        RuntimeWorkflowDefinition currentDef = definition("wf_sync");
        currentDef.setTasks(Collections.singletonList(
                seatunnelTask(1001L, "sync_orders", 9001L, scriptCrlf, true, "seatunnel.sh", "local", null)));

        RuntimeDiffSummary summary = buildDiff(baselineDef, currentDef,
                Collections.emptyList(), Collections.emptyList());

        assertFalse(Boolean.TRUE.equals(summary.getChanged()));
        assertTrue(summary.getTaskModified().isEmpty());
    }

    @Test
    void buildDiffAndAlignmentShouldNormalizeObservedDolphin322BaselineVsRuntimePayloads() {
        // 基于真实 DolphinScheduler 3.2.2 导出与平台发布快照（脱敏）构造：
        // 1) workflow.globalParams: 基线 null vs 运行态 "[]"
        // 2) workflow.description / task.description: null vs ""
        // 3) task.taskPriority: 平台数字 "5" vs Dolphin 枚举 "MEDIUM"
        // 4) task.taskGroupId: 基线 null vs Dolphin 默认 0
        // 5) task.flag: null/"" vs "YES"
        String rawScript = "env {\n  job.mode = \"BATCH\"\n  parallelism = 1\n}\n"
                + "source {\n  Jdbc {\n    user = \"sync_user\"\n    password = ${ODW_DS_2_SYNC_PWD}\n  }\n}\n"
                + "sink {\n  Doris {\n    username = \"doris_sync\"\n    password = ${ODW_DS_3_SYNC_PWD}\n  }\n}\n";

        RuntimeWorkflowDefinition publishedBaseline = new RuntimeWorkflowDefinition();
        publishedBaseline.setProjectCode(191740857856960L);
        publishedBaseline.setWorkflowCode(191740950423488L);
        publishedBaseline.setWorkflowName("wf_seatunnel_real_baseline");
        publishedBaseline.setDescription(null);
        publishedBaseline.setReleaseState("OFFLINE");
        publishedBaseline.setGlobalParams(null);
        RuntimeTaskDefinition baselineTask = seatunnelTask(
                1796677421005L, "seatunnel_sync_orders", 191740830880704L,
                rawScript, true, "seatunnel.sh", "local", "");
        baselineTask.setTaskVersion(1);
        baselineTask.setDescription(null);
        baselineTask.setTimeoutSeconds(300);
        baselineTask.setRetryTimes(1);
        baselineTask.setRetryInterval(1);
        baselineTask.setTaskPriority("5");
        baselineTask.setTaskGroupId(null);
        baselineTask.setFlag(null);
        publishedBaseline.setTasks(Collections.singletonList(baselineTask));

        RuntimeWorkflowDefinition dolphinRuntime = new RuntimeWorkflowDefinition();
        dolphinRuntime.setProjectCode(191740857856960L);
        dolphinRuntime.setWorkflowCode(191740950423488L);
        dolphinRuntime.setWorkflowName("wf_seatunnel_real_baseline");
        dolphinRuntime.setDescription("");
        dolphinRuntime.setReleaseState("OFFLINE");
        dolphinRuntime.setGlobalParams("[]");
        RuntimeTaskDefinition runtimeTask = seatunnelTask(
                1796677421005L, "seatunnel_sync_orders", 191740830880704L,
                rawScript, true, "seatunnel.sh", "local", "");
        runtimeTask.setTaskVersion(1);
        runtimeTask.setDescription("");
        runtimeTask.setTimeoutSeconds(300);
        runtimeTask.setRetryTimes(1);
        runtimeTask.setRetryInterval(1);
        runtimeTask.setTaskPriority("MEDIUM");
        runtimeTask.setTaskGroupId(0);
        runtimeTask.setFlag("YES");
        dolphinRuntime.setTasks(Collections.singletonList(runtimeTask));

        java.util.List<RuntimeTaskEdge> edges = Collections.singletonList(new RuntimeTaskEdge(0L, 1796677421005L));

        RuntimeDiffSummary summary = buildDiff(publishedBaseline, dolphinRuntime, edges, edges);
        assertFalse(Boolean.TRUE.equals(summary.getChanged()),
                "真实 Dolphin 3.2.2 与已发布基线无实质差异时不应产生虚假变更: " + summary);
        assertTrue(summary.getWorkflowFieldChanges().isEmpty());
        assertTrue(summary.getTaskModified().isEmpty());
        assertTrue(summary.getEdgeAdded().isEmpty());
        assertTrue(summary.getEdgeRemoved().isEmpty());

        assertTrue(diffService.isRuntimeAlignedWithPublishedBaseline(
                publishedBaseline, edges, dolphinRuntime, edges),
                "同一套规范化规则下基线对齐检查应返回 true");
    }

    @Test
    void buildDiffAndAlignmentShouldCanonicalizeGlobalParamsAndNumericPrioritiesAndDetectRealChanges() {
        RuntimeWorkflowDefinition baselineDef = definition("wf_gp_prio");
        baselineDef.setGlobalParams("[{\"prop\":\"biz_date\",\"value\":\"$[yyyy-MM-dd-1]\",\"direct\":\"IN\",\"type\":\"VARCHAR\"}]");
        RuntimeTaskDefinition baseTask1 = task(1L, "t_lowest", "SELECT 1", 11L, 21L);
        baseTask1.setTaskPriority("1");
        RuntimeTaskDefinition baseTask2 = task(2L, "t_highest", "SELECT 2", 21L, 31L);
        baseTask2.setTaskPriority("9");
        baselineDef.setTasks(Arrays.asList(baseTask1, baseTask2));

        RuntimeWorkflowDefinition runtimeDef = definition("wf_gp_prio");
        runtimeDef.setGlobalParams("[ { \"direct\": \"IN\", \"type\": \"VARCHAR\", \"prop\": \"biz_date\", \"value\": \"$[yyyy-MM-dd-1]\" } ]");
        RuntimeTaskDefinition rtTask1 = task(1L, "t_lowest", "SELECT 1", 11L, 21L);
        rtTask1.setTaskPriority("LOWEST");
        RuntimeTaskDefinition rtTask2 = task(2L, "t_highest", "SELECT 2", 21L, 31L);
        rtTask2.setTaskPriority("HIGHEST");
        runtimeDef.setTasks(Arrays.asList(rtTask1, rtTask2));

        java.util.List<RuntimeTaskEdge> edges = Arrays.asList(
                new RuntimeTaskEdge(0L, 1L), new RuntimeTaskEdge(1L, 2L));

        RuntimeDiffSummary alignedSummary = buildDiff(baselineDef, runtimeDef, edges, edges);
        assertFalse(Boolean.TRUE.equals(alignedSummary.getChanged()), "仅 JSON 键序与数字优先级映射不同不应报差异: " + alignedSummary);
        assertTrue(diffService.isRuntimeAlignedWithPublishedBaseline(baselineDef, edges, runtimeDef, edges));

        // 真实修改优先级（1/LOWEST -> HIGH）应同时在 diff 与对齐检查中检出
        rtTask1.setTaskPriority("HIGH");
        RuntimeDiffSummary changedSummary = buildDiff(baselineDef, runtimeDef, edges, edges);
        assertTrue(Boolean.TRUE.equals(changedSummary.getChanged()));
        assertTrue(changedSummary.getTaskModified().stream()
                .anyMatch(item -> item.contains("task.taskPriority")
                        && item.contains("LOWEST")
                        && item.contains("HIGH")));
        assertFalse(diffService.isRuntimeAlignedWithPublishedBaseline(baselineDef, edges, runtimeDef, edges));
    }

    private RuntimeTaskDefinition seatunnelTask(
            Long code,
            String name,
            Long environmentCode,
            String rawScript,
            Boolean useCustom,
            String startupScript,
            String deployMode,
            String others) {
        RuntimeTaskDefinition task = new RuntimeTaskDefinition();
        task.setTaskCode(code);
        task.setTaskName(name);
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
        params.put("others", others);
        task.setTaskParams(params);
        task.setInputTableIds(Collections.singletonList(101L));
        task.setOutputTableIds(Collections.singletonList(202L));
        return task;
    }

    private RuntimeDiffSummary buildDiff(RuntimeWorkflowDefinition baselineDef,
            RuntimeWorkflowDefinition currentDef,
            java.util.Collection<RuntimeTaskEdge> baselineEdges,
            java.util.Collection<RuntimeTaskEdge> currentEdges) {
        WorkflowRuntimeDiffService.RuntimeSnapshot baselineSnapshot = diffService.buildSnapshot(baselineDef, baselineEdges);
        WorkflowRuntimeDiffService.RuntimeSnapshot currentSnapshot = diffService.buildSnapshot(currentDef, currentEdges);
        return diffService.buildDiff(baselineSnapshot.getSnapshotJson(), currentSnapshot);
    }

    private RuntimeWorkflowDefinition definition(String name) {
        RuntimeWorkflowDefinition definition = new RuntimeWorkflowDefinition();
        definition.setProjectCode(1L);
        definition.setWorkflowCode(1001L);
        definition.setWorkflowName(name);
        definition.setGlobalParams("[]");
        return definition;
    }

    private RuntimeWorkflowSchedule schedule(String cron, String timezone) {
        RuntimeWorkflowSchedule schedule = new RuntimeWorkflowSchedule();
        schedule.setScheduleId(11L);
        schedule.setCrontab(cron);
        schedule.setTimezoneId(timezone);
        schedule.setReleaseState("ONLINE");
        return schedule;
    }

    private RuntimeTaskDefinition task(Long code, String name, String sql, Long inputTableId, Long outputTableId) {
        RuntimeTaskDefinition task = new RuntimeTaskDefinition();
        task.setTaskCode(code);
        task.setTaskName(name);
        task.setNodeType("SQL");
        task.setSql(sql);
        task.setDatasourceId(10L);
        task.setDatasourceName("doris_ds");
        task.setDatasourceType("DORIS");
        task.setFlag("YES");
        task.setInputTableIds(Collections.singletonList(inputTableId));
        task.setOutputTableIds(Collections.singletonList(outputTableId));
        return task;
    }
}
