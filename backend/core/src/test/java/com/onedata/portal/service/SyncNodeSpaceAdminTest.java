package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.portal.dto.execution.WorkflowInstanceAction;
import com.onedata.portal.dto.task.BatchSyncConfig;
import com.onedata.portal.dto.workflow.*;
import com.onedata.portal.dto.workflow.runtime.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.lineage.TaskLineageConsistencyChecker;
import com.onedata.portal.service.lineage.TaskLineageWriteService;
import java.time.LocalDateTime;
import java.util.*;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.*;

class SyncNodeSpaceAdminTest {

    private static final long SPACE_ID = 7L;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 28, 10, 0);
    private static final String SYNC_V1 = "{\"source\":{\"tableId\":101},\"target\":{\"tableId\":201,\"writeMode\":\"append\"}}";
    private static final String SYNC_V2 = "{\"source\":{\"tableId\":101},\"target\":{\"tableId\":201,\"writeMode\":\"upsert\",\"primaryKeys\":[\"id\"]}}";

    @BeforeAll
    static void initTableInfo() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        for (Class<?> cls : List.of(Space.class, SpaceMember.class, DataTask.class, DataWorkflow.class,
                WorkflowTaskRelation.class, WorkflowVersion.class, WorkflowPublishRecord.class,
                TableTaskRelation.class, DataLineage.class, TaskExecutionLog.class)) {
            TableInfoHelper.initTableInfo(assistant, cls);
        }
    }

    private SpaceMemberMapper spaceMemberMapper;
    private DataWorkflowMapper dataWorkflowMapper;
    private DataTaskMapper dataTaskMapper;
    private SpaceAccessService spaceAccess;

    @BeforeEach
    void setUp() {
        SpaceMapper spaceMapper = mock(SpaceMapper.class);
        spaceMemberMapper = mock(SpaceMemberMapper.class);
        dataWorkflowMapper = mock(DataWorkflowMapper.class);
        dataTaskMapper = mock(DataTaskMapper.class);
        Space space = new Space(); space.setId(SPACE_ID); space.setName("数据中台"); space.setIsDefault(false);
        when(spaceMapper.selectList(any())).thenReturn(List.of(space));
        spaceAccess = new SpaceAccessService(spaceMapper, spaceMemberMapper, mock(SysUserMapper.class),
                dataWorkflowMapper, dataTaskMapper, null, mock(org.springframework.context.ApplicationEventPublisher.class));
    }

    @AfterEach
    void tearDown() { PrincipalContextHolder.clear(); }

    private void loginAs(String spaceRole, String platformRole) {
        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "alice", platformRole, "local"));
        SpaceMember m = new SpaceMember(); m.setSpaceId(SPACE_ID); m.setSubjectType("USER"); m.setSubjectId(5L); m.setRole(spaceRole);
        when(spaceMemberMapper.selectList(any())).thenReturn(List.of(m));
    }

    private void loginDelegated(String userRole, String serviceRole) {
        PrincipalContextHolder.setContext(CurrentPrincipal.serviceUser(5L, "alice", "user", "mcp", 9L, "agent", "alice"));
        SpaceMember u = new SpaceMember(); u.setSpaceId(SPACE_ID); u.setSubjectType("USER"); u.setSubjectId(5L); u.setRole(userRole);
        SpaceMember s = new SpaceMember(); s.setSpaceId(SPACE_ID); s.setSubjectType("SERVICE"); s.setSubjectId(9L); s.setRole(serviceRole);
        when(spaceMemberMapper.selectList(any())).thenReturn(List.of(u, s));
    }

    private DataTask task(Long id, String nodeType, String syncJson, LocalDateTime updatedAt) {
        DataTask t = new DataTask();
        t.setId(id); t.setSpaceId(SPACE_ID); t.setTaskName("t_" + id); t.setTaskCode("t_" + id);
        t.setTaskType("batch"); t.setEngine("dolphin"); t.setDolphinNodeType(nodeType);
        t.setDolphinTaskCode(1000L + id); t.setDolphinTaskVersion(1); t.setDolphinFlag("YES");
        t.setPriority(5); t.setRetryTimes(1); t.setRetryInterval(1); t.setTimeoutSeconds(60); t.setUpdatedAt(updatedAt);
        if ("SQL".equals(nodeType)) { t.setTaskSql("SELECT " + id); t.setSpaceDatasourceId(50L); } else { t.setSyncConfigJson(syncJson); }
        return t;
    }

    private String snapshot(List<DataTask> tasks) throws Exception {
        return snapshot(tasks, null);
    }

    private String snapshot(List<DataTask> tasks, Long envCode) throws Exception {
        List<Map<String, Object>> defs = new ArrayList<>();
        for (DataTask t : tasks) {
            Map<String, Object> meta = new LinkedHashMap<>(Map.of(
                    "taskId", t.getId(), "engine", "dolphin", "platformTaskType", "batch",
                    "dolphinTaskCode", t.getDolphinTaskCode(), "dolphinTaskVersion", t.getDolphinTaskVersion()));
            if (t.getSyncConfigJson() != null) meta.put("syncConfig", MAPPER.readTree(t.getSyncConfigJson()));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", t.getDolphinTaskCode()); item.put("taskCode", t.getDolphinTaskCode());
            item.put("version", t.getDolphinTaskVersion()); item.put("taskName", t.getTaskName());
            item.put("description", t.getTaskDesc()); item.put("nodeType", t.getDolphinNodeType());
            item.put("taskType", t.getDolphinNodeType()); item.put("flag", t.getDolphinFlag());
            item.put("failRetryTimes", t.getRetryTimes()); item.put("failRetryInterval", t.getRetryInterval());
            item.put("timeout", t.getTimeoutSeconds()); item.put("taskPriority", t.getPriority());
            item.put("taskGroupName", t.getTaskGroupName());
            item.put("inputTableIds", List.of(101L)); item.put("outputTableIds", List.of(201L));
            if (envCode != null) {
                item.put("environmentCode", envCode);
                item.put("taskParams", Map.of("rawScript", "rendered-script-" + envCode));
            }
            if (t.getTaskSql() != null) item.put("taskSql", t.getTaskSql());
            item.put("xPlatformTaskMeta", meta);
            defs.add(item);
        }
        return MAPPER.writeValueAsString(Map.of("schemaVersion", 3, "processDefinition", Map.of("name", "wf"),
                "taskDefinitionList", defs, "processTaskRelationList", List.of(), "schedule", Map.of()));
    }

    private WorkflowVersion ver(Long id, int no, LocalDateTime createdAt, String snap) {
        WorkflowVersion v = new WorkflowVersion();
        v.setId(id); v.setWorkflowId(1L); v.setVersionNo(no); v.setSnapshotSchemaVersion(3);
        v.setCreatedAt(createdAt); v.setStructureSnapshot(snap);
        return v;
    }

    @Test
    void dataTaskCrudRestrictsSyncNodeToSpaceAdminWithoutPlatformBypass() {
        BatchSyncConfigService batchSync = mock(BatchSyncConfigService.class);
        var resolved = mock(BatchSyncConfigService.ResolvedBatchSyncConfig.class);
        lenient().when(resolved.getSourceTableId()).thenReturn(101L);
        lenient().when(resolved.getTargetTableId()).thenReturn(201L);
        lenient().when(resolved.getCanonicalJson()).thenReturn(SYNC_V1);
        lenient().when(resolved.getExternalConfig()).thenReturn(new BatchSyncConfig());
        lenient().when(batchSync.resolveAndValidate(any())).thenReturn(resolved);
        DataTaskIdentityArchiver archiver = mock(DataTaskIdentityArchiver.class);
        lenient().when(archiver.archive(any())).thenReturn(true);
        SpaceDatasourceMapper sdMapper = mock(SpaceDatasourceMapper.class);
        SpaceDatasource sd = new SpaceDatasource(); sd.setId(50L); sd.setSpaceId(SPACE_ID); sd.setClusterId(60L);
        when(sdMapper.selectById(50L)).thenReturn(sd);
        DorisClusterMapper clusterMapper = mock(DorisClusterMapper.class);
        DorisCluster c = new DorisCluster(); c.setId(60L); c.setSourceType("DORIS");
        when(clusterMapper.selectById(60L)).thenReturn(c);

        DataTaskService svc = new DataTaskService(spaceAccess, dataTaskMapper, archiver, mock(DataLineageMapper.class),
                mock(TaskExecutionLogMapper.class), mock(TableTaskRelationMapper.class), mock(WorkflowTaskRelationMapper.class),
                dataWorkflowMapper, mock(DolphinSchedulerService.class), mock(DataQueryService.class),
                mock(DorisClusterService.class), mock(WorkflowService.class), mock(TaskLineageWriteService.class),
                mock(TaskLineageConsistencyChecker.class), batchSync, mock(DataTableService.class),
                mock(WorkflowTableWriterGuard.class), MAPPER);
        svc.setSpaceDatasourceDependencies(sdMapper, clusterMapper);

        DataTask sync = task(10L, "SEATUNNEL", SYNC_V1, T0); sync.setSyncConfig(new BatchSyncConfig());
        DataTask sql = task(11L, "SQL", null, T0);

        loginAs("DEVELOPER", "user");
        assertTrue(assertThrows(ForbiddenException.class, () -> svc.create(sync, null, null)).getMessage().contains("空间管理员"));
        loginAs("DEVELOPER", "admin"); // platform admin gets no bypass
        assertThrows(ForbiddenException.class, () -> svc.create(sync, null, null));
        loginDelegated("ADMIN", "DEVELOPER"); // MCP delegated lower role
        assertThrows(ForbiddenException.class, () -> svc.create(sync, null, null));

        loginAs("DEVELOPER", "user");
        when(dataTaskMapper.selectOne(any())).thenReturn(sync);
        DataTask edit = new DataTask(); edit.setId(10L); edit.setTaskDesc("x");
        assertThrows(ForbiddenException.class, () -> svc.update(edit, null, null));
        DataTask toSql = new DataTask(); toSql.setId(10L); toSql.setDolphinNodeType("SQL");
        assertThrows(ForbiddenException.class, () -> svc.update(toSql, List.of(), List.of(201L)));
        when(dataTaskMapper.selectOne(any())).thenReturn(sql);
        DataTask toSync = new DataTask(); toSync.setId(11L); toSync.setDolphinNodeType("SEATUNNEL");
        assertThrows(ForbiddenException.class, () -> svc.update(toSync, null, null));
        when(dataTaskMapper.selectById(10L)).thenReturn(sync);
        assertThrows(ForbiddenException.class, () -> svc.delete(10L));

        when(dataTaskMapper.selectOne(any())).thenReturn(null);
        assertDoesNotThrow(() -> svc.create(sql, List.of(101L), List.of(201L)));
        loginAs("ADMIN", "user");
        assertDoesNotThrow(() -> svc.create(sync, null, null));
        assertDoesNotThrow(() -> svc.delete(10L));
    }

    @Test
    void workflowBindingsRestrictSyncAddRemoveToAdminAndAllowSqlEdits() {
        WorkflowTaskRelationMapper wfRel = mock(WorkflowTaskRelationMapper.class);
        WorkflowTopologyService topo = mock(WorkflowTopologyService.class);
        WorkflowTopologyResult tr = new WorkflowTopologyResult(); tr.setEntryTaskIds(Set.of(10L)); tr.setExitTaskIds(Set.of(11L));
        lenient().when(topo.buildTopology(any())).thenReturn(tr);
        WorkflowDefinitionAssembler asm = mock(WorkflowDefinitionAssembler.class);
        lenient().when(asm.defaultJson(any())).thenReturn("{}");
        lenient().when(asm.orderTaskIds(any(), any())).thenReturn(List.of());
        lenient().when(asm.toJson(any())).thenReturn("[]");
        lenient().when(asm.resolveDefinitionJson(any(), any(), any(), any())).thenReturn("{}");
        WorkflowVersionService verSvc = mock(WorkflowVersionService.class);
        lenient().when(verSvc.createVersion(any(), any(), any(), any(), any(), anyInt(), any())).thenReturn(ver(500L, 1, T0, "{}"));

        WorkflowCommandService cmd = new WorkflowCommandService(spaceAccess, dataWorkflowMapper, wfRel,
                mock(DolphinSchedulerService.class), dataTaskMapper, mock(DataTaskIdentityArchiver.class),
                mock(DataLineageMapper.class), mock(TableTaskRelationMapper.class), verSvc, mock(WorkflowVersionMapper.class),
                MAPPER, topo, mock(DolphinConfigService.class),
                new WorkflowTaskRelationService(wfRel, mock(TableTaskRelationMapper.class), dataTaskMapper, topo, MAPPER, mock(WorkflowTableWriterGuard.class)), asm);

        DataTask tSync = task(10L, "SEATUNNEL", SYNC_V1, T0), tSql1 = task(11L, "SQL", null, T0), tSql2 = task(12L, "SQL", null, T0);
        DataWorkflow wf = new DataWorkflow(); wf.setId(100L); wf.setSpaceId(SPACE_ID); wf.setWorkflowName("wf");
        when(dataWorkflowMapper.selectById(100L)).thenReturn(wf);
        when(dataTaskMapper.selectById(10L)).thenReturn(tSync); when(dataTaskMapper.selectById(11L)).thenReturn(tSql1); when(dataTaskMapper.selectById(12L)).thenReturn(tSql2);
        when(dataTaskMapper.selectBatchIds(anyCollection())).thenAnswer(inv -> {
            Collection<Long> ids = inv.getArgument(0);
            return List.of(tSync, tSql1, tSql2).stream().filter(t -> ids.contains(t.getId())).toList();
        });

        WorkflowTaskBinding bSync = new WorkflowTaskBinding(); bSync.setTaskId(10L);
        WorkflowTaskBinding bSql1 = new WorkflowTaskBinding(); bSql1.setTaskId(11L);
        WorkflowTaskBinding bSql2 = new WorkflowTaskBinding(); bSql2.setTaskId(12L);
        WorkflowTaskRelation rSync = new WorkflowTaskRelation(); rSync.setWorkflowId(100L); rSync.setTaskId(10L);
        WorkflowTaskRelation rSql1 = new WorkflowTaskRelation(); rSql1.setWorkflowId(100L); rSql1.setTaskId(11L);

        loginAs("DEVELOPER", "user");
        WorkflowDefinitionRequest req = new WorkflowDefinitionRequest(); req.setSpaceId(SPACE_ID); req.setWorkflowName("wf");
        when(wfRel.selectList(any())).thenReturn(List.of(rSql1)); req.setTasks(List.of(bSql1, bSync));
        assertThrows(ForbiddenException.class, () -> cmd.updateWorkflow(100L, req)); // add sync
        when(wfRel.selectList(any())).thenReturn(List.of(rSync, rSql1)); req.setTasks(List.of(bSql1));
        assertThrows(ForbiddenException.class, () -> cmd.updateWorkflow(100L, req)); // remove last sync
        req.setTasks(List.of(bSync, bSql1, bSql2));
        assertDoesNotThrow(() -> cmd.updateWorkflow(100L, req)); // unchanged sync + add SQL
        loginAs("ADMIN", "user"); req.setTasks(List.of(bSql1));
        assertDoesNotThrow(() -> cmd.updateWorkflow(100L, req));
    }

    @Test
    void publishDeployGuardsOnlySyncChangesAndAlwaysAllowsOnlineOffline() throws Exception {
        WorkflowVersionMapper verMapper = mock(WorkflowVersionMapper.class);
        WorkflowTaskRelationMapper wfRel = mock(WorkflowTaskRelationMapper.class);
        WorkflowRuntimeDiffService diffSvc = mock(WorkflowRuntimeDiffService.class);
        WorkflowDeployService deploySvc = mock(WorkflowDeployService.class);
        WorkflowService wfSvc = mock(WorkflowService.class);
        WorkflowDefinitionAssembler asm = mock(WorkflowDefinitionAssembler.class);
        TaskLineageConsistencyChecker checker = mock(TaskLineageConsistencyChecker.class);
        WorkflowPublishService pub = new WorkflowPublishService(spaceAccess, mock(WorkflowPublishRecordMapper.class),
                verMapper, dataWorkflowMapper, dataTaskMapper, wfRel, mock(TableTaskRelationMapper.class),
                mock(DolphinRuntimeDefinitionService.class), diffSvc, deploySvc, mock(DolphinSchedulerService.class),
                wfSvc, asm, mock(WorkflowVersionService.class), checker, mock(TaskLineageWriteService.class),
                mock(RuntimeBindingLock.class), MAPPER);

        DataTask syncPublished = task(10L, "SEATUNNEL", SYNC_V1, T0);
        // Live sync task bumped by deploy/runtime writebacks (later updatedAt, version=2, processCode, status=published)
        DataTask syncLiveRuntimeOnly = task(10L, "SEATUNNEL", SYNC_V1, T0.plusHours(2));
        syncLiveRuntimeOnly.setDolphinTaskVersion(2);
        syncLiveRuntimeOnly.setDolphinProcessCode(9001L);
        syncLiveRuntimeOnly.setStatus("published");
        DataTask syncEdited = task(10L, "SEATUNNEL", SYNC_V2, T0.plusHours(3));
        DataTask sql = task(11L, "SQL", null, T0.plusHours(2));
        WorkflowVersion v1 = ver(101L, 1, T0, snapshot(List.of(syncPublished, sql), 8001L));
        WorkflowVersion v2 = ver(102L, 2, T0.plusMinutes(5), snapshot(List.of(syncLiveRuntimeOnly, sql)));

        DataWorkflow wf = new DataWorkflow();
        wf.setId(1L); wf.setSpaceId(SPACE_ID); wf.setWorkflowName("wf"); wf.setWorkflowCode(9001L);
        wf.setProjectCode(11L); wf.setStatus("online"); wf.setPublishStatus("published");
        wf.setCurrentVersionId(102L); wf.setLastPublishedVersionId(101L);

        WorkflowTaskRelation r1 = new WorkflowTaskRelation(); r1.setWorkflowId(1L); r1.setTaskId(10L);
        WorkflowTaskRelation r2 = new WorkflowTaskRelation(); r2.setWorkflowId(1L); r2.setTaskId(11L);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(wf);
        when(wfRel.selectList(any())).thenReturn(List.of(r1, r2));
        when(verMapper.selectById(101L)).thenReturn(v1); when(verMapper.selectById(102L)).thenReturn(v2);
        when(wfSvc.syncCurrentVersion(eq(1L), any(), any())).thenReturn(wf);
        when(checker.resolveWorkflowRecreated(1L)).thenReturn(Map.of());
        when(checker.checkWorkflow(any(), anyBoolean())).thenReturn(List.of());
        var snap = new WorkflowRuntimeDiffService.RuntimeSnapshot();
        snap.setSnapshotJson("{}"); snap.setSnapshotHash("h"); snap.setSnapshotNode(MAPPER.createObjectNode());
        when(diffSvc.buildSnapshot(any(), any())).thenReturn(snap);
        when(diffSvc.buildDiff(any(), any())).thenReturn(new RuntimeDiffSummary());
        when(deploySvc.deploy(any())).thenReturn(WorkflowDeployService.DeploymentResult.builder().workflowCode(9001L).projectCode(11L).taskCount(2).build());
        when(asm.applyPostDeployWorkflowCodes(any(), any(), any())).thenReturn(v2.getStructureSnapshot());

        WorkflowPublishRequest deploy = new WorkflowPublishRequest(); deploy.setOperation("deploy"); deploy.setOperator("alice"); deploy.setConfirmDiff(true);
        // 1) DEVELOPER publish allowed when live sync task only differs in runtime fields & later updatedAt
        loginAs("DEVELOPER", "user");
        when(dataTaskMapper.selectBatchIds(anyCollection())).thenReturn(List.of(syncLiveRuntimeOnly, sql));
        assertFalse(Boolean.TRUE.equals(pub.previewPublish(1L).getTouchesSyncNodes()));
        assertDoesNotThrow(() -> pub.publish(1L, deploy));

        // 2) Editing syncConfig after publish -> DEVELOPER blocked, ADMIN allowed
        when(dataTaskMapper.selectBatchIds(anyCollection())).thenReturn(List.of(syncEdited, sql));
        assertTrue(Boolean.TRUE.equals(pub.previewPublish(1L).getTouchesSyncNodes()));
        assertThrows(ForbiddenException.class, () -> pub.publish(1L, deploy));

        loginAs("ADMIN", "user");
        assertDoesNotThrow(() -> pub.publish(1L, deploy));

        loginAs("DEVELOPER", "user");
        wf.setLastPublishedVersionId(null); wf.setPublishStatus("never"); wf.setWorkflowCode(null);
        assertThrows(ForbiddenException.class, () -> pub.publish(1L, deploy)); // first publish with sync
        wf.setWorkflowCode(9001L); wf.setPublishStatus("published"); wf.setLastPublishedVersionId(101L);
        WorkflowPublishRequest off = new WorkflowPublishRequest(); off.setOperation("offline"); off.setOperator("alice");
        assertDoesNotThrow(() -> pub.publish(1L, off));
    }

    @Test
    void rollbackGuardsOnlyWhenTargetSyncSnapshotDiffersFromCurrentTasks() throws Exception {
        WorkflowVersionMapper verMapper = mock(WorkflowVersionMapper.class);
        DataTaskService taskSvc = mock(DataTaskService.class);
        WorkflowService wfSvc = mock(WorkflowService.class);
        BatchSyncConfigService batchSync = mock(BatchSyncConfigService.class);
        WorkflowVersionOperationService svc = new WorkflowVersionOperationService(spaceAccess, verMapper, dataWorkflowMapper,
                dataTaskMapper, mock(WorkflowPublishRecordMapper.class), mock(WorkflowRuntimeSyncRecordMapper.class),
                taskSvc, wfSvc, batchSync, MAPPER, new WorkflowTableWriterGuard(dataWorkflowMapper, mock(TableTaskRelationMapper.class)));

        DataTask syncV1 = task(10L, "SEATUNNEL", SYNC_V1, T0), syncV2 = task(10L, "SEATUNNEL", SYNC_V2, T0);
        DataTask syncV2RuntimeDiff = task(10L, "SEATUNNEL", SYNC_V2, T0);
        syncV2RuntimeDiff.setDolphinTaskVersion(5); syncV2RuntimeDiff.setDolphinTaskCode(9999L);
        DataTask sqlV1 = task(11L, "SQL", null, T0), sqlV2 = task(11L, "SQL", null, T0); sqlV2.setTaskSql("SELECT 999");
        DataWorkflow wf = new DataWorkflow(); wf.setId(1L); wf.setSpaceId(SPACE_ID); wf.setWorkflowName("wf");
        wf.setLastPublishedVersionId(102L); wf.setCurrentVersionId(103L);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(wf);
        when(verMapper.selectById(101L)).thenReturn(ver(101L, 1, T0, snapshot(List.of(syncV1, sqlV1), 8001L)));
        when(verMapper.selectById(102L)).thenReturn(ver(102L, 2, T0, snapshot(List.of(syncV2, sqlV1), 8002L)));
        when(verMapper.selectById(105L)).thenReturn(ver(105L, 3, T0, snapshot(List.of(syncV2RuntimeDiff, sqlV1), 8009L)));
        when(verMapper.selectById(104L)).thenReturn(ver(104L, 4, T0, "{}"));
        when(dataTaskMapper.selectBatchIds(anyCollection())).thenReturn(List.of(syncV2, sqlV2));
        when(taskSvc.listWorkflowTasks(1L)).thenReturn(List.of(syncV2, sqlV2));
        DataWorkflow updated = new DataWorkflow(); updated.setId(1L); updated.setCurrentVersionId(104L);
        when(wfSvc.updateWorkflow(eq(1L), any())).thenReturn(updated);

        // 3) Differing syncConfig -> DEVELOPER blocked; differing only in sync runtime fields -> DEVELOPER allowed
        loginAs("DEVELOPER", "user");
        assertThrows(ForbiddenException.class, () -> svc.rollback(1L, 101L, new WorkflowVersionRollbackRequest()));
        verify(taskSvc, never()).restoreVersionTask(any(), any(), any());

        assertEquals(104L, svc.rollback(1L, 105L, new WorkflowVersionRollbackRequest()).getNewVersionId());
        verify(taskSvc, never()).restoreVersionTask(argThat(t -> Long.valueOf(10L).equals(t.getId())), any(), any());

        loginAs("ADMIN", "user");
        when(batchSync.hydrateForDisplay(any())).thenReturn(new BatchSyncConfig());
        assertDoesNotThrow(() -> svc.rollback(1L, 101L, new WorkflowVersionRollbackRequest()));

        // Unpublished sync change (admin rolled back to v1, not published): restoring the published sync config
        // is a sync change too, so the developer is blocked (e2e 2026-12-28 found it was allowed and silently skipped).
        when(taskSvc.listWorkflowTasks(1L)).thenReturn(List.of(syncV1, sqlV2));
        loginAs("DEVELOPER", "user");
        assertThrows(ForbiddenException.class, () -> svc.rollback(1L, 102L, new WorkflowVersionRollbackRequest()));
    }

    @Test
    void scheduleRunRerunAllowedForDeveloperAndQueryExposesSyncFlags() throws Exception {
        DolphinSchedulerService dolphin = mock(DolphinSchedulerService.class);
        WorkflowTaskRelationMapper wfRel = mock(WorkflowTaskRelationMapper.class);
        WorkflowScheduleService sched = new WorkflowScheduleService(spaceAccess, dataWorkflowMapper, dolphin, MAPPER);
        WorkflowExecutionService exec = new WorkflowExecutionService(spaceAccess, dataWorkflowMapper, wfRel,
                mock(TaskExecutionLogMapper.class), dolphin, mock(RuntimeBindingLock.class));
        WorkflowExecutionMonitorService mon = new WorkflowExecutionMonitorService(dataWorkflowMapper, wfRel, dataTaskMapper,
                mock(TaskExecutionLogMapper.class), dolphin, mock(WorkflowInstanceCacheService.class));

        DataWorkflow wf = new DataWorkflow();
        wf.setId(1L); wf.setSpaceId(SPACE_ID); wf.setWorkflowName("wf"); wf.setWorkflowCode(9001L);
        wf.setStatus("online"); wf.setPublishStatus("published"); wf.setDolphinScheduleId(300L);
        wf.setLastPublishedVersionId(101L); wf.setCurrentVersionId(102L);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(wf);
        when(dolphin.startProcessInstanceAtTarget(any(), eq(9001L), isNull(), eq("wf"))).thenReturn("exec-1");

        loginAs("DEVELOPER", "user");
        assertDoesNotThrow(() -> sched.offlineSchedule(1L));
        assertDoesNotThrow(() -> sched.onlineSchedule(1L));
        assertEquals("exec-1", exec.executeWorkflow(1L));
        assertEquals(SPACE_ID, spaceAccess.workflow(1L, true));
        assertDoesNotThrow(() -> mon.executeInstance(1L, 500L, WorkflowInstanceAction.REPEAT_RUNNING, null));
        assertDoesNotThrow(() -> mon.executeInstance(1L, 500L, WorkflowInstanceAction.TASK_ONLY, 1010L));

        WorkflowVersionService verSvc = mock(WorkflowVersionService.class);
        WorkflowVersionMapper verMapper = mock(WorkflowVersionMapper.class);
        WorkflowQueryService query = new WorkflowQueryService(spaceAccess, dataWorkflowMapper, wfRel,
                mock(WorkflowPublishRecordMapper.class), verSvc, verMapper, mock(WorkflowInstanceCacheService.class),
                dolphin, mock(WorkflowRunService.class));
        query.setDataTaskMapper(dataTaskMapper);

        DataTask syncNew = task(10L, "SEATUNNEL", SYNC_V2, T0.plusHours(1));
        WorkflowVersion v1 = ver(101L, 1, T0, snapshot(List.of(task(10L, "SEATUNNEL", SYNC_V1, T0))));
        WorkflowVersion v2 = ver(102L, 2, T0.plusHours(1), snapshot(List.of(syncNew)));
        WorkflowTaskRelation rel = new WorkflowTaskRelation(); rel.setWorkflowId(1L); rel.setTaskId(10L);
        when(wfRel.selectList(any())).thenReturn(List.of(rel));
        when(dataTaskMapper.selectBatchIds(anyCollection())).thenReturn(List.of(syncNew));
        when(verSvc.listByWorkflow(1L)).thenReturn(List.of(v1, v2));
        when(verMapper.selectBatchIds(anyCollection())).thenReturn(List.of(v1));

        WorkflowDetailResponse detail = query.getDetail(1L);
        assertTrue(Boolean.TRUE.equals(detail.getWorkflow().getTouchesSyncNodes()));
        assertTrue(Boolean.TRUE.equals(detail.getVersions().get(0).getRollbackTouchesSyncNodes()));
        assertFalse(Boolean.TRUE.equals(detail.getVersions().get(1).getRollbackTouchesSyncNodes()));
        Page<DataWorkflow> page = new Page<>(1, 20); page.setRecords(List.of(wf));
        when(dataWorkflowMapper.selectPage(any(Page.class), any())).thenReturn(page);
        WorkflowQueryRequest qr = new WorkflowQueryRequest(); qr.setSpaceId(SPACE_ID);
        assertTrue(Boolean.TRUE.equals(query.list(qr).getRecords().get(0).getTouchesSyncNodes()));
    }
}
