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
import com.onedata.portal.dto.task.TaskLineageResponse;
import com.onedata.portal.dto.workflow.*;
import com.onedata.portal.dto.workflow.runtime.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.lineage.LineageValidationMode;
import com.onedata.portal.service.lineage.TaskLineageConsistencyChecker;
import com.onedata.portal.service.lineage.TaskLineageWriteService;
import java.util.*;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.*;

/**
 * 同步节点空间管理员权限单测（覆盖任务 CRUD、工作流绑定变更、发布/回滚增量判别、上下线/调度/运行放行及平台管理员/MCP 委托角色边界）。
 */
class SyncNodeSpaceAdminTest {

    private static final long SPACE_ID = 7L;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String SYNC_CONFIG_V1 =
            "{\"source\":{\"tableId\":101,\"where\":\"status = 1\"},"
                    + "\"target\":{\"tableId\":201,\"writeMode\":\"append\"},"
                    + "\"columns\":[{\"source\":\"id\",\"target\":\"id\"}],"
                    + "\"settings\":{\"parallelism\":1,\"batchSize\":1000}}";
    private static final String SYNC_CONFIG_V2 =
            "{\"source\":{\"tableId\":101,\"where\":\"status = 1\"},"
                    + "\"target\":{\"tableId\":201,\"writeMode\":\"upsert\",\"primaryKeys\":[\"id\"]},"
                    + "\"columns\":[{\"source\":\"id\",\"target\":\"id\"}],"
                    + "\"settings\":{\"parallelism\":4,\"batchSize\":1000}}";

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Space.class);
        TableInfoHelper.initTableInfo(assistant, SpaceMember.class);
        TableInfoHelper.initTableInfo(assistant, DataTask.class);
        TableInfoHelper.initTableInfo(assistant, DataWorkflow.class);
        TableInfoHelper.initTableInfo(assistant, WorkflowTaskRelation.class);
        TableInfoHelper.initTableInfo(assistant, WorkflowVersion.class);
        TableInfoHelper.initTableInfo(assistant, WorkflowPublishRecord.class);
        TableInfoHelper.initTableInfo(assistant, TableTaskRelation.class);
        TableInfoHelper.initTableInfo(assistant, DataLineage.class);
        TableInfoHelper.initTableInfo(assistant, TaskExecutionLog.class);
    }

    private SpaceMapper spaceMapper;
    private SpaceMemberMapper spaceMemberMapper;
    private SysUserMapper sysUserMapper;
    private DataWorkflowMapper dataWorkflowMapper;
    private DataTaskMapper dataTaskMapper;
    private SpaceAccessService spaceAccess;

    @BeforeEach
    void setUp() {
        spaceMapper = mock(SpaceMapper.class);
        spaceMemberMapper = mock(SpaceMemberMapper.class);
        sysUserMapper = mock(SysUserMapper.class);
        dataWorkflowMapper = mock(DataWorkflowMapper.class);
        dataTaskMapper = mock(DataTaskMapper.class);

        Space space = new Space();
        space.setId(SPACE_ID);
        space.setName("数据中台");
        space.setIsDefault(false);
        when(spaceMapper.selectList(any())).thenReturn(List.of(space));

        spaceAccess = new SpaceAccessService(
                spaceMapper, spaceMemberMapper, sysUserMapper, dataWorkflowMapper, dataTaskMapper, null,
                mock(org.springframework.context.ApplicationEventPublisher.class));
    }

    @AfterEach
    void tearDown() {
        PrincipalContextHolder.clear();
    }

    private void loginAs(String spaceRole, String platformRole) {
        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "alice", platformRole, "local"));
        SpaceMember member = new SpaceMember();
        member.setSpaceId(SPACE_ID);
        member.setSubjectType("USER");
        member.setSubjectId(5L);
        member.setRole(spaceRole);
        when(spaceMemberMapper.selectList(any())).thenReturn(List.of(member));
    }

    private void loginDelegated(String userRole, String serviceRole) {
        PrincipalContextHolder.setContext(
                CurrentPrincipal.serviceUser(5L, "alice", "user", "mcp", 9L, "agent", "alice"));
        SpaceMember userMember = new SpaceMember();
        userMember.setSpaceId(SPACE_ID);
        userMember.setSubjectType("USER");
        userMember.setSubjectId(5L);
        userMember.setRole(userRole);
        SpaceMember serviceMember = new SpaceMember();
        serviceMember.setSpaceId(SPACE_ID);
        serviceMember.setSubjectType("SERVICE");
        serviceMember.setSubjectId(9L);
        serviceMember.setRole(serviceRole);
        when(spaceMemberMapper.selectList(any())).thenReturn(List.of(userMember, serviceMember));
    }

    private DataTask syncTask(Long id, String syncConfigJson) {
        DataTask task = new DataTask();
        task.setId(id);
        task.setSpaceId(SPACE_ID);
        task.setTaskName("sync_orders");
        task.setTaskCode("sync_orders");
        task.setTaskType("batch");
        task.setEngine("dolphin");
        task.setDolphinNodeType(BatchSyncConfigService.NODE_TYPE_SEATUNNEL);
        task.setDolphinTaskCode(1000L + id);
        task.setDolphinTaskVersion(1);
        task.setDolphinFlag("YES");
        task.setPriority(5);
        task.setRetryTimes(1);
        task.setRetryInterval(1);
        task.setTimeoutSeconds(60);
        task.setSyncConfigJson(syncConfigJson);
        return task;
    }

    private DataTask sqlTask(Long id, String sql) {
        DataTask task = new DataTask();
        task.setId(id);
        task.setSpaceId(SPACE_ID);
        task.setTaskName("dwd_orders");
        task.setTaskCode("dwd_orders");
        task.setTaskType("batch");
        task.setEngine("dolphin");
        task.setDolphinNodeType("SQL");
        task.setTaskSql(sql);
        task.setSpaceDatasourceId(50L);
        task.setDatasourceName("odw_s7_ds50");
        task.setDatasourceType("MYSQL");
        task.setDolphinTaskCode(2000L + id);
        task.setDolphinTaskVersion(1);
        task.setDolphinFlag("YES");
        task.setPriority(5);
        task.setRetryTimes(1);
        task.setRetryInterval(1);
        task.setTimeoutSeconds(60);
        return task;
    }

    private String snapshotJson(List<DataTask> tasks) throws Exception {
        List<Map<String, Object>> defs = new ArrayList<>();
        for (DataTask task : tasks) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", task.getDolphinTaskCode());
            item.put("taskCode", task.getDolphinTaskCode());
            item.put("name", task.getTaskName());
            item.put("taskName", task.getTaskName());
            item.put("description", task.getTaskDesc());
            item.put("nodeType", task.getDolphinNodeType());
            item.put("taskType", task.getDolphinNodeType());
            item.put("flag", task.getDolphinFlag());
            item.put("failRetryTimes", task.getRetryTimes());
            item.put("failRetryInterval", task.getRetryInterval());
            item.put("timeout", task.getTimeoutSeconds());
            item.put("taskPriority", task.getPriority());
            item.put("taskGroupName", task.getTaskGroupName());
            item.put("inputTableIds", List.of(101L));
            item.put("outputTableIds", List.of(201L));
            if ("SQL".equalsIgnoreCase(task.getDolphinNodeType())) {
                item.put("taskSql", task.getTaskSql());
                item.put("spaceDatasourceId", task.getSpaceDatasourceId());
                item.put("datasourceName", task.getDatasourceName());
                item.put("datasourceType", task.getDatasourceType());
            }
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("taskId", task.getId());
            meta.put("platformTaskCode", task.getTaskCode());
            meta.put("engine", task.getEngine());
            meta.put("platformTaskType", task.getTaskType());
            meta.put("dolphinTaskCode", task.getDolphinTaskCode());
            meta.put("dolphinTaskVersion", task.getDolphinTaskVersion());
            if (task.getSpaceDatasourceId() != null) {
                meta.put("spaceDatasourceId", task.getSpaceDatasourceId());
            }
            if (task.getSyncConfigJson() != null) {
                meta.put("syncConfig", MAPPER.readTree(task.getSyncConfigJson()));
            }
            item.put("xPlatformTaskMeta", meta);
            defs.add(item);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schemaVersion", 3);
        root.put("processDefinition", Map.of("name", "wf_sync", "workflowCode", 9001L, "projectCode", 11L));
        root.put("taskDefinitionList", defs);
        root.put("processTaskRelationList", List.of());
        root.put("schedule", Map.of());
        return MAPPER.writeValueAsString(root);
    }

    private DataTaskService buildDataTaskService(
            WorkflowTaskRelationMapper wfRelMapper,
            BatchSyncConfigService batchSyncConfigService,
            SpaceDatasourceMapper spaceDsMapper,
            DorisClusterMapper clusterMapper) {
        DataTaskIdentityArchiver archiver = mock(DataTaskIdentityArchiver.class);
        lenient().when(archiver.archive(any())).thenReturn(true);
        DataLineageMapper lineageMapper = mock(DataLineageMapper.class);
        lenient().when(lineageMapper.selectList(any())).thenReturn(List.of());
        TableTaskRelationMapper ttrMapper = mock(TableTaskRelationMapper.class);
        lenient().when(ttrMapper.selectDeletedReferences(any())).thenReturn(List.of());
        WorkflowService wfService = mock(WorkflowService.class);
        TaskLineageWriteService lineageWrite = mock(TaskLineageWriteService.class);
        TaskLineageConsistencyChecker checker = mock(TaskLineageConsistencyChecker.class);
        WorkflowTableWriterGuard guard = mock(WorkflowTableWriterGuard.class);
        lenient().when(guard.checkSave(any(), any(), any())).thenReturn(List.of());
        DataTaskService svc = new DataTaskService(
                spaceAccess,
                dataTaskMapper,
                archiver,
                lineageMapper,
                mock(TaskExecutionLogMapper.class),
                ttrMapper,
                wfRelMapper,
                dataWorkflowMapper,
                mock(DolphinSchedulerService.class),
                mock(DataQueryService.class),
                mock(DorisClusterService.class),
                wfService,
                lineageWrite,
                checker,
                batchSyncConfigService,
                mock(DataTableService.class),
                guard,
                MAPPER);
        svc.setSpaceDatasourceDependencies(spaceDsMapper, clusterMapper);
        return svc;
    }

    // --- Anchor 1: DataTaskService create / update / delete / type change + platform admin no bypass + MCP delegated ---

    @Test
    void dataTaskCreateUpdateDeleteRejectsDeveloperOnSyncNodeAndAllowsSqlAndAdmin() {
        WorkflowTaskRelationMapper wfRelMapper = mock(WorkflowTaskRelationMapper.class);
        BatchSyncConfigService batchSync = mock(BatchSyncConfigService.class);
        SpaceDatasourceMapper sdMapper = mock(SpaceDatasourceMapper.class);
        DorisClusterMapper clusterMapper = mock(DorisClusterMapper.class);
        DataTaskService taskService = buildDataTaskService(wfRelMapper, batchSync, sdMapper, clusterMapper);

        SpaceDatasource sd = new SpaceDatasource();
        sd.setId(50L);
        sd.setSpaceId(SPACE_ID);
        sd.setClusterId(60L);
        when(sdMapper.selectById(50L)).thenReturn(sd);
        DorisCluster cluster = new DorisCluster();
        cluster.setId(60L);
        cluster.setSourceType("DORIS");
        when(clusterMapper.selectById(60L)).thenReturn(cluster);

        BatchSyncConfigService.ResolvedBatchSyncConfig resolved = mock(BatchSyncConfigService.ResolvedBatchSyncConfig.class);
        lenient().when(resolved.getSourceTableId()).thenReturn(101L);
        lenient().when(resolved.getTargetTableId()).thenReturn(201L);
        lenient().when(resolved.getCanonicalJson()).thenReturn(SYNC_CONFIG_V1);
        lenient().when(resolved.getExternalConfig()).thenReturn(new BatchSyncConfig());
        lenient().when(batchSync.resolveAndValidate(any())).thenReturn(resolved);
        lenient().when(batchSync.resolveAndValidateStored(any())).thenReturn(resolved);

        // 1) DEVELOPER creating SEATUNNEL -> ForbiddenException mentioning 空间管理员
        loginAs("DEVELOPER", "user");
        DataTask newSync = syncTask(10L, SYNC_CONFIG_V1);
        newSync.setSyncConfig(new BatchSyncConfig());
        ForbiddenException createEx = assertThrows(ForbiddenException.class,
                () -> taskService.create(newSync, null, null, LineageValidationMode.LENIENT));
        assertTrue(createEx.getMessage().contains("空间管理员"));
        verify(dataTaskMapper, never()).insert(any(DataTask.class));

        // 2) Platform admin who is only DEVELOPER in this space -> NO bypass!
        loginAs("DEVELOPER", "admin");
        DataTask newSyncByPlatformAdmin = syncTask(10L, SYNC_CONFIG_V1);
        newSyncByPlatformAdmin.setSyncConfig(new BatchSyncConfig());
        assertThrows(ForbiddenException.class,
                () -> taskService.create(newSyncByPlatformAdmin, null, null, LineageValidationMode.LENIENT));

        // 3) Delegated MCP call: USER=ADMIN + SERVICE=DEVELOPER -> effective DEVELOPER -> Forbidden
        loginDelegated("ADMIN", "DEVELOPER");
        DataTask newSyncMcp = syncTask(10L, SYNC_CONFIG_V1);
        newSyncMcp.setSyncConfig(new BatchSyncConfig());
        assertThrows(ForbiddenException.class,
                () -> taskService.create(newSyncMcp, null, null, LineageValidationMode.LENIENT));

        // 4) DEVELOPER updating existing SEATUNNEL, changing SQL->SEATUNNEL, changing SEATUNNEL->SQL, deleting SEATUNNEL
        loginAs("DEVELOPER", "user");
        DataTask existingSync = syncTask(10L, SYNC_CONFIG_V1);
        when(dataTaskMapper.selectOne(any())).thenReturn(existingSync);
        DataTask editSync = new DataTask();
        editSync.setId(10L);
        editSync.setTaskDesc("edited");
        assertThrows(ForbiddenException.class, () -> taskService.update(editSync, null, null));

        DataTask changeSyncToSql = new DataTask();
        changeSyncToSql.setId(10L);
        changeSyncToSql.setDolphinNodeType("SQL");
        assertThrows(ForbiddenException.class, () -> taskService.update(changeSyncToSql, List.of(), List.of(201L)));

        DataTask existingSql = sqlTask(11L, "SELECT 1");
        when(dataTaskMapper.selectOne(any())).thenReturn(existingSql);
        DataTask changeSqlToSync = new DataTask();
        changeSqlToSync.setId(11L);
        changeSqlToSync.setDolphinNodeType("SEATUNNEL");
        assertThrows(ForbiddenException.class, () -> taskService.update(changeSqlToSync, null, null));

        when(dataTaskMapper.selectById(10L)).thenReturn(existingSync);
        ForbiddenException deleteEx = assertThrows(ForbiddenException.class, () -> taskService.delete(10L));
        assertTrue(deleteEx.getMessage().contains("空间管理员"));
        verify(dataTaskMapper, never()).deleteById(10L);

        // 5) DEVELOPER creating & deleting SQL task -> OK
        when(dataTaskMapper.selectCount(any())).thenReturn(0L);
        when(dataTaskMapper.selectOne(any())).thenReturn(null);
        DataTask newSql = sqlTask(12L, "INSERT INTO dwd.t SELECT * FROM ods.t");
        assertDoesNotThrow(() -> taskService.create(newSql, List.of(101L), List.of(201L)));
        when(dataTaskMapper.selectById(12L)).thenReturn(existingSql);
        assertDoesNotThrow(() -> taskService.delete(12L));

        // 6) Space ADMIN creating & deleting SEATUNNEL task -> OK
        loginAs("ADMIN", "user");
        DataTask adminSync = syncTask(13L, SYNC_CONFIG_V1);
        adminSync.setSyncConfig(new BatchSyncConfig());
        assertDoesNotThrow(() -> taskService.create(adminSync, null, null));
        when(dataTaskMapper.selectById(10L)).thenReturn(existingSync);
        assertDoesNotThrow(() -> taskService.delete(10L));

        // 7) Delegated MCP call: USER=ADMIN + SERVICE=ADMIN -> OK
        loginDelegated("ADMIN", "ADMIN");
        DataTask mcpAdminSync = syncTask(14L, SYNC_CONFIG_V1);
        mcpAdminSync.setSyncConfig(new BatchSyncConfig());
        assertDoesNotThrow(() -> taskService.create(mcpAdminSync, null, null));
    }

    // --- Anchor 2a: WorkflowCommandService binding changes (add / remove last sync node / unchanged sync node) ---

    @Test
    void workflowCommandServiceBlocksDeveloperSyncBindingChangesAndAllowsUnchangedSyncWithSqlEdits() {
        WorkflowTaskRelationMapper wfRelMapper = mock(WorkflowTaskRelationMapper.class);
        WorkflowTopologyService topology = mock(WorkflowTopologyService.class);
        WorkflowTopologyResult topoResult = new WorkflowTopologyResult();
        topoResult.setEntryTaskIds(Set.of(10L));
        topoResult.setExitTaskIds(Set.of(11L));
        lenient().when(topology.buildTopology(any())).thenReturn(topoResult);
        WorkflowTaskRelationService relService = new WorkflowTaskRelationService(
                wfRelMapper,
                mock(TableTaskRelationMapper.class),
                dataTaskMapper,
                topology,
                MAPPER,
                mock(WorkflowTableWriterGuard.class));
        WorkflowDefinitionAssembler assembler = mock(WorkflowDefinitionAssembler.class);
        lenient().when(assembler.defaultJson(any())).thenReturn("{}");
        lenient().when(assembler.orderTaskIds(any(), any())).thenReturn(List.of());
        lenient().when(assembler.toJson(any())).thenReturn("[]");
        lenient().when(assembler.resolveDefinitionJson(any(), any(), any(), any())).thenReturn("{}");
        WorkflowVersionService versionService = mock(WorkflowVersionService.class);
        WorkflowVersion createdVersion = new WorkflowVersion();
        createdVersion.setId(500L);
        lenient().when(versionService.createVersion(any(), any(), any(), any(), any(), anyInt(), any()))
                .thenReturn(createdVersion);

        WorkflowCommandService commandService = new WorkflowCommandService(
                spaceAccess,
                dataWorkflowMapper,
                wfRelMapper,
                mock(DolphinSchedulerService.class),
                dataTaskMapper,
                mock(DataTaskIdentityArchiver.class),
                mock(DataLineageMapper.class),
                mock(TableTaskRelationMapper.class),
                versionService,
                mock(WorkflowVersionMapper.class),
                MAPPER,
                topology,
                mock(DolphinConfigService.class),
                relService,
                assembler);

        DataTask tSync = syncTask(10L, SYNC_CONFIG_V1);
        DataTask tSql1 = sqlTask(11L, "SELECT 1");
        DataTask tSql2 = sqlTask(12L, "SELECT 2");

        DataWorkflow wf = new DataWorkflow();
        wf.setId(100L);
        wf.setSpaceId(SPACE_ID);
        wf.setWorkflowName("wf_mixed");
        when(dataWorkflowMapper.selectById(100L)).thenReturn(wf);

        WorkflowTaskBinding bSync = new WorkflowTaskBinding();
        bSync.setTaskId(10L);
        WorkflowTaskBinding bSql1 = new WorkflowTaskBinding();
        bSql1.setTaskId(11L);
        WorkflowTaskBinding bSql2 = new WorkflowTaskBinding();
        bSql2.setTaskId(12L);

        when(dataTaskMapper.selectById(10L)).thenReturn(tSync);
        when(dataTaskMapper.selectById(11L)).thenReturn(tSql1);
        when(dataTaskMapper.selectById(12L)).thenReturn(tSql2);
        when(dataTaskMapper.selectBatchIds(anyCollection())).thenAnswer(inv -> {
            Collection<Long> ids = inv.getArgument(0);
            List<DataTask> out = new ArrayList<>();
            if (ids.contains(10L)) out.add(tSync);
            if (ids.contains(11L)) out.add(tSql1);
            if (ids.contains(12L)) out.add(tSql2);
            return out;
        });

        loginAs("DEVELOPER", "user");

        // Create workflow with sync node -> forbidden
        WorkflowDefinitionRequest createWithSync = new WorkflowDefinitionRequest();
        createWithSync.setSpaceId(SPACE_ID);
        createWithSync.setWorkflowName("wf_new");
        createWithSync.setTasks(List.of(bSync));
        assertThrows(ForbiddenException.class, () -> commandService.createWorkflow(createWithSync));

        // Existing workflow has [SQL 11] -> adding SYNC 10 -> forbidden
        WorkflowTaskRelation relSql1 = new WorkflowTaskRelation();
        relSql1.setWorkflowId(100L);
        relSql1.setTaskId(11L);
        when(wfRelMapper.selectList(any())).thenReturn(List.of(relSql1));
        WorkflowDefinitionRequest addSync = new WorkflowDefinitionRequest();
        addSync.setSpaceId(SPACE_ID);
        addSync.setWorkflowName("wf_mixed");
        addSync.setTasks(List.of(bSql1, bSync));
        assertThrows(ForbiddenException.class, () -> commandService.updateWorkflow(100L, addSync));

        // Existing workflow has [SYNC 10, SQL 11] -> removing the last SYNC 10 -> forbidden
        WorkflowTaskRelation relSync = new WorkflowTaskRelation();
        relSync.setWorkflowId(100L);
        relSync.setTaskId(10L);
        when(wfRelMapper.selectList(any())).thenReturn(List.of(relSync, relSql1));
        WorkflowDefinitionRequest removeLastSync = new WorkflowDefinitionRequest();
        removeLastSync.setSpaceId(SPACE_ID);
        removeLastSync.setWorkflowName("wf_mixed");
        removeLastSync.setTasks(List.of(bSql1));
        assertThrows(ForbiddenException.class, () -> commandService.updateWorkflow(100L, removeLastSync));

        // Existing workflow has [SYNC 10, SQL 11] -> adding SQL 12 while keeping SYNC 10 -> OK for DEVELOPER!
        WorkflowDefinitionRequest addSqlKeepSync = new WorkflowDefinitionRequest();
        addSqlKeepSync.setSpaceId(SPACE_ID);
        addSqlKeepSync.setWorkflowName("wf_mixed");
        addSqlKeepSync.setTasks(List.of(bSync, bSql1, bSql2));
        assertDoesNotThrow(() -> commandService.updateWorkflow(100L, addSqlKeepSync));

        // Space ADMIN removing SYNC 10 -> OK
        loginAs("ADMIN", "user");
        assertDoesNotThrow(() -> commandService.updateWorkflow(100L, removeLastSync));
    }

    // --- Anchor 2b: WorkflowPublishService (unchanged sync + SQL change -> OK; sync changed -> forbidden; first publish -> forbidden; online/offline -> OK) ---

    @Test
    void publishDeployChecksWhetherSyncNodesChangedAndAlwaysAllowsOnlineOfflineForDeveloper() throws Exception {
        WorkflowPublishRecordMapper publishRecordMapper = mock(WorkflowPublishRecordMapper.class);
        WorkflowVersionMapper versionMapper = mock(WorkflowVersionMapper.class);
        WorkflowTaskRelationMapper wfRelMapper = mock(WorkflowTaskRelationMapper.class);
        TableTaskRelationMapper ttrMapper = mock(TableTaskRelationMapper.class);
        DolphinRuntimeDefinitionService runtimeDefService = mock(DolphinRuntimeDefinitionService.class);
        WorkflowRuntimeDiffService diffService = mock(WorkflowRuntimeDiffService.class);
        WorkflowDeployService deployService = mock(WorkflowDeployService.class);
        DolphinSchedulerService dolphin = mock(DolphinSchedulerService.class);
        WorkflowService wfService = mock(WorkflowService.class);
        WorkflowDefinitionAssembler assembler = mock(WorkflowDefinitionAssembler.class);
        WorkflowVersionService versionService = mock(WorkflowVersionService.class);
        TaskLineageConsistencyChecker consistencyChecker = mock(TaskLineageConsistencyChecker.class);
        TaskLineageWriteService lineageWriter = mock(TaskLineageWriteService.class);
        RuntimeBindingLock bindingLock = mock(RuntimeBindingLock.class);

        WorkflowPublishService publishService = new WorkflowPublishService(
                spaceAccess,
                publishRecordMapper,
                versionMapper,
                dataWorkflowMapper,
                dataTaskMapper,
                wfRelMapper,
                ttrMapper,
                runtimeDefService,
                diffService,
                deployService,
                dolphin,
                wfService,
                assembler,
                versionService,
                consistencyChecker,
                lineageWriter,
                bindingLock,
                MAPPER);

        DataTask syncV1 = syncTask(10L, SYNC_CONFIG_V1);
        DataTask syncV2 = syncTask(10L, SYNC_CONFIG_V2);
        DataTask sqlV1 = sqlTask(11L, "SELECT 1");
        DataTask sqlV2 = sqlTask(11L, "SELECT 2");

        WorkflowVersion publishedV1 = new WorkflowVersion();
        publishedV1.setId(101L);
        publishedV1.setWorkflowId(1L);
        publishedV1.setVersionNo(1);
        publishedV1.setStructureSnapshot(snapshotJson(List.of(syncV1, sqlV1)));

        WorkflowVersion currentV2 = new WorkflowVersion();
        currentV2.setId(102L);
        currentV2.setWorkflowId(1L);
        currentV2.setVersionNo(2);
        currentV2.setStructureSnapshot(snapshotJson(List.of(syncV1, sqlV2)));

        DataWorkflow wf = new DataWorkflow();
        wf.setId(1L);
        wf.setSpaceId(SPACE_ID);
        wf.setWorkflowName("wf_sync");
        wf.setWorkflowCode(9001L);
        wf.setProjectCode(11L);
        wf.setStatus("online");
        wf.setPublishStatus("published");
        wf.setCurrentVersionId(102L);
        wf.setLastPublishedVersionId(101L);

        WorkflowTaskRelation r1 = new WorkflowTaskRelation();
        r1.setId(1L);
        r1.setWorkflowId(1L);
        r1.setTaskId(10L);
        WorkflowTaskRelation r2 = new WorkflowTaskRelation();
        r2.setId(2L);
        r2.setWorkflowId(1L);
        r2.setTaskId(11L);

        when(dataWorkflowMapper.selectById(1L)).thenReturn(wf);
        when(wfRelMapper.selectList(any())).thenReturn(List.of(r1, r2));
        when(versionMapper.selectById(101L)).thenReturn(publishedV1);
        when(versionMapper.selectById(102L)).thenReturn(currentV2);
        when(wfService.syncCurrentVersion(eq(1L), any(), any())).thenReturn(wf);
        when(consistencyChecker.resolveWorkflowRecreated(1L)).thenReturn(Map.of());
        when(consistencyChecker.checkWorkflow(any(), anyBoolean())).thenReturn(List.of());
        when(ttrMapper.selectList(any())).thenReturn(List.of());
        when(runtimeDefService.loadRuntimeDefinitionFromExportAtTarget(any(), any(), any()))
                .thenReturn(new RuntimeWorkflowDefinition());

        WorkflowRuntimeDiffService.RuntimeSnapshot snap = new WorkflowRuntimeDiffService.RuntimeSnapshot();
        snap.setSnapshotJson("{}");
        snap.setSnapshotHash("h");
        snap.setSnapshotNode(MAPPER.createObjectNode());
        when(diffService.buildSnapshot(any(), any())).thenReturn(snap);

        RuntimeDiffSummary sqlOnlyDiff = new RuntimeDiffSummary();
        sqlOnlyDiff.setChanged(true);
        RuntimeTaskChange sqlChange = new RuntimeTaskChange();
        sqlChange.setTaskCode(sqlV2.getDolphinTaskCode());
        sqlChange.setTaskName(sqlV2.getTaskName());
        sqlOnlyDiff.setTaskModified(List.of(sqlChange));
        when(diffService.buildDiff(any(), any())).thenReturn(sqlOnlyDiff);

        WorkflowDeployService.DeploymentResult deployResult = WorkflowDeployService.DeploymentResult.builder()
                .workflowCode(9001L)
                .projectCode(11L)
                .taskCount(2)
                .build();
        when(deployService.deploy(any())).thenReturn(deployResult);
        when(assembler.applyPostDeployWorkflowCodes(any(), any(), any())).thenReturn(currentV2.getStructureSnapshot());

        WorkflowPublishRequest deployReq = new WorkflowPublishRequest();
        deployReq.setOperation("deploy");
        deployReq.setOperator("alice");
        deployReq.setConfirmDiff(true);

        // Case 1: DEVELOPER publishes workflow with UNCHANGED sync node and CHANGED SQL node -> OK!
        loginAs("DEVELOPER", "user");
        when(dataTaskMapper.selectBatchIds(anyCollection())).thenReturn(List.of(syncV1, sqlV2));
        WorkflowPublishPreviewResponse previewSqlOnly = publishService.previewPublish(1L);
        assertFalse(Boolean.TRUE.equals(previewSqlOnly.getTouchesSyncNodes()));
        assertDoesNotThrow(() -> publishService.publish(1L, deployReq));

        // Case 2: DEVELOPER publishes after sync node config changed -> ForbiddenException!
        when(dataTaskMapper.selectBatchIds(anyCollection())).thenReturn(List.of(syncV2, sqlV2));
        WorkflowPublishPreviewResponse previewSyncChanged = publishService.previewPublish(1L);
        assertTrue(Boolean.TRUE.equals(previewSyncChanged.getTouchesSyncNodes()));
        ForbiddenException syncChangeEx = assertThrows(ForbiddenException.class,
                () -> publishService.publish(1L, deployReq));
        assertTrue(syncChangeEx.getMessage().contains("空间管理员"));

        // Case 3: Space ADMIN publishes after sync node config changed -> OK!
        loginAs("ADMIN", "user");
        assertDoesNotThrow(() -> publishService.publish(1L, deployReq));

        // Case 4: DEVELOPER first-publish of a workflow containing a sync node -> ForbiddenException!
        loginAs("DEVELOPER", "user");
        wf.setLastPublishedVersionId(null);
        wf.setPublishStatus("never");
        wf.setWorkflowCode(null);
        when(dataTaskMapper.selectBatchIds(anyCollection())).thenReturn(List.of(syncV1, sqlV1));
        assertThrows(ForbiddenException.class, () -> publishService.publish(1L, deployReq));

        // Case 5: DEVELOPER offline & online on a workflow containing a sync node -> OK!
        wf.setWorkflowCode(9001L);
        wf.setPublishStatus("published");
        wf.setLastPublishedVersionId(101L);
        wf.setStatus("online");
        WorkflowPublishRequest offlineReq = new WorkflowPublishRequest();
        offlineReq.setOperation("offline");
        offlineReq.setOperator("alice");
        assertDoesNotThrow(() -> publishService.publish(1L, offlineReq));
        WorkflowPublishRequest onlineReq = new WorkflowPublishRequest();
        onlineReq.setOperation("online");
        onlineReq.setOperator("alice");
        assertDoesNotThrow(() -> publishService.publish(1L, onlineReq));
    }

    // --- Anchor 2c: WorkflowScheduleService online/offline stays allowed for DEVELOPER ---

    @Test
    void scheduleOnlineOfflineRemainsAllowedForDeveloperOnWorkflowWithSyncNode() {
        DolphinSchedulerService dolphin = mock(DolphinSchedulerService.class);
        WorkflowScheduleService scheduleService = new WorkflowScheduleService(
                spaceAccess, dataWorkflowMapper, dolphin, MAPPER);

        DataWorkflow wf = new DataWorkflow();
        wf.setId(1L);
        wf.setSpaceId(SPACE_ID);
        wf.setWorkflowCode(9001L);
        wf.setStatus("online");
        wf.setDolphinScheduleId(300L);
        wf.setScheduleState("ONLINE");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(wf);

        loginAs("DEVELOPER", "user");
        assertDoesNotThrow(() -> scheduleService.offlineSchedule(1L));
        assertDoesNotThrow(() -> scheduleService.onlineSchedule(1L));
        verify(dolphin).offlineWorkflowScheduleAtTarget(any(), eq(300L));
        verify(dolphin).onlineWorkflowScheduleAtTarget(any(), eq(300L));
    }

    // --- Anchor 2d: WorkflowVersionOperationService rollback ---

    @Test
    void rollbackBlocksDeveloperWhenTargetVersionSyncNodeDiffersAndAllowsWhenOnlySqlDiffers() throws Exception {
        WorkflowVersionMapper versionMapper = mock(WorkflowVersionMapper.class);
        WorkflowTaskRelationMapper wfRelMapper = mock(WorkflowTaskRelationMapper.class);
        DataTaskService taskService = mock(DataTaskService.class);
        WorkflowService wfService = mock(WorkflowService.class);
        BatchSyncConfigService batchSync = mock(BatchSyncConfigService.class);
        TableTaskRelationMapper ttrMapper = mock(TableTaskRelationMapper.class);

        WorkflowVersionOperationService rollbackService = new WorkflowVersionOperationService(
                spaceAccess,
                versionMapper,
                dataWorkflowMapper,
                dataTaskMapper,
                mock(WorkflowPublishRecordMapper.class),
                mock(WorkflowRuntimeSyncRecordMapper.class),
                taskService,
                wfService,
                batchSync,
                MAPPER,
                new WorkflowTableWriterGuard(dataWorkflowMapper, ttrMapper));
        rollbackService.setWorkflowTaskRelationMapper(wfRelMapper);

        DataTask currentSyncV2 = syncTask(10L, SYNC_CONFIG_V2);
        DataTask targetSyncV1 = syncTask(10L, SYNC_CONFIG_V1);
        DataTask sqlV1 = sqlTask(11L, "SELECT 1");
        DataTask sqlV2 = sqlTask(11L, "SELECT 2");

        DataWorkflow wf = new DataWorkflow();
        wf.setId(1L);
        wf.setSpaceId(SPACE_ID);
        wf.setWorkflowName("wf_sync");
        wf.setCurrentVersionId(103L);
        when(dataWorkflowMapper.selectById(1L)).thenReturn(wf);

        WorkflowTaskRelation r1 = new WorkflowTaskRelation();
        r1.setWorkflowId(1L);
        r1.setTaskId(10L);
        WorkflowTaskRelation r2 = new WorkflowTaskRelation();
        r2.setWorkflowId(1L);
        r2.setTaskId(11L);
        when(wfRelMapper.selectList(any())).thenReturn(List.of(r1, r2));

        when(dataTaskMapper.selectBatchIds(anyCollection())).thenReturn(List.of(currentSyncV2, sqlV2));

        // Version 101: sync node has V1 config (differs from current V2!)
        WorkflowVersion v101SyncDiff = new WorkflowVersion();
        v101SyncDiff.setId(101L);
        v101SyncDiff.setWorkflowId(1L);
        v101SyncDiff.setVersionNo(1);
        v101SyncDiff.setSnapshotSchemaVersion(3);
        v101SyncDiff.setStructureSnapshot(snapshotJson(List.of(targetSyncV1, sqlV1)));
        when(versionMapper.selectById(101L)).thenReturn(v101SyncDiff);

        // Version 102: sync node has V2 config (IDENTICAL to current!), only SQL differs (V1 vs V2)
        WorkflowVersion v102SqlOnly = new WorkflowVersion();
        v102SqlOnly.setId(102L);
        v102SqlOnly.setWorkflowId(1L);
        v102SqlOnly.setVersionNo(2);
        v102SqlOnly.setSnapshotSchemaVersion(3);
        v102SqlOnly.setStructureSnapshot(snapshotJson(List.of(currentSyncV2, sqlV1)));
        when(versionMapper.selectById(102L)).thenReturn(v102SqlOnly);

        DataWorkflow updatedWf = new DataWorkflow();
        updatedWf.setId(1L);
        updatedWf.setCurrentVersionId(104L);
        when(wfService.updateWorkflow(eq(1L), any())).thenReturn(updatedWf);
        WorkflowVersion v104 = new WorkflowVersion();
        v104.setId(104L);
        v104.setVersionNo(4);
        when(versionMapper.selectById(104L)).thenReturn(v104);

        // Case 1: DEVELOPER rollback to v101 (sync node differs) -> ForbiddenException, zero mutations!
        loginAs("DEVELOPER", "user");
        ForbiddenException ex = assertThrows(ForbiddenException.class,
                () -> rollbackService.rollback(1L, 101L, new WorkflowVersionRollbackRequest()));
        assertTrue(ex.getMessage().contains("空间管理员"));
        verify(taskService, never()).restoreVersionTask(any(), any(), any());
        verify(wfService, never()).updateWorkflow(any(), any());

        // Case 2: DEVELOPER rollback to v102 (sync node UNCHANGED, only SQL differs) -> OK!
        WorkflowVersionRollbackResponse okResp = rollbackService.rollback(1L, 102L, new WorkflowVersionRollbackRequest());
        assertEquals(104L, okResp.getNewVersionId());
        // Only SQL task 11 should be restored; unchanged SEATUNNEL task 10 is untouched.
        verify(taskService, times(1)).restoreVersionTask(argThat(t -> Long.valueOf(11L).equals(t.getId())), any(), any());
        verify(taskService, never()).restoreVersionTask(argThat(t -> Long.valueOf(10L).equals(t.getId())), any(), any());

        // Case 3: Space ADMIN rollback to v101 (sync node differs) -> OK!
        loginAs("ADMIN", "user");
        when(batchSync.hydrateForDisplay(any())).thenReturn(new BatchSyncConfig());
        assertDoesNotThrow(() -> rollbackService.rollback(1L, 101L, new WorkflowVersionRollbackRequest()));
        verify(taskService).restoreVersionTask(argThat(t -> Long.valueOf(10L).equals(t.getId())), eq(null), eq(null));
    }

    // --- Anchor 3: Manual run & rerun remain allowed for DEVELOPER on a workflow with a sync node ---

    @Test
    void runAndRerunRemainAllowedForDeveloperOnWorkflowWithSyncNode() {
        WorkflowTaskRelationMapper wfRelMapper = mock(WorkflowTaskRelationMapper.class);
        TaskExecutionLogMapper execLogMapper = mock(TaskExecutionLogMapper.class);
        DolphinSchedulerService dolphin = mock(DolphinSchedulerService.class);
        WorkflowExecutionService execService = new WorkflowExecutionService(
                spaceAccess, dataWorkflowMapper, wfRelMapper, execLogMapper, dolphin, mock(RuntimeBindingLock.class));
        WorkflowExecutionMonitorService monitorService = new WorkflowExecutionMonitorService(
                dataWorkflowMapper, wfRelMapper, dataTaskMapper, execLogMapper,
                dolphin, mock(WorkflowInstanceCacheService.class));

        DataWorkflow wf = new DataWorkflow();
        wf.setId(1L);
        wf.setSpaceId(SPACE_ID);
        wf.setWorkflowName("wf_sync");
        wf.setWorkflowCode(9001L);
        wf.setStatus("online");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(wf);

        DataTask tSync = syncTask(10L, SYNC_CONFIG_V1);
        WorkflowTaskRelation rel = new WorkflowTaskRelation();
        rel.setWorkflowId(1L);
        rel.setTaskId(10L);
        when(wfRelMapper.selectOne(any())).thenReturn(rel);
        when(dataTaskMapper.selectBatchIds(anyCollection())).thenReturn(List.of(tSync));
        when(dolphin.startProcessInstanceAtTarget(any(), eq(9001L), isNull(), eq("wf_sync"))).thenReturn("exec-1");

        loginAs("DEVELOPER", "user");
        assertEquals("exec-1", execService.executeWorkflow(1L));

        // Controller check + monitor executeInstance (rerun workflow & rerun single sync node)
        assertEquals(SPACE_ID, spaceAccess.workflow(1L, true));
        assertDoesNotThrow(() -> monitorService.executeInstance(1L, 500L, WorkflowInstanceAction.REPEAT_RUNNING, null));
        assertDoesNotThrow(() -> monitorService.executeInstance(
                1L, 500L, WorkflowInstanceAction.TASK_ONLY, tSync.getDolphinTaskCode()));
        verify(dolphin).executeInstanceAtTarget(any(), eq(9001L), eq(500L), eq(WorkflowInstanceAction.REPEAT_RUNNING), isNull());
        verify(dolphin).executeInstanceAtTarget(
                any(), eq(9001L), eq(500L), eq(WorkflowInstanceAction.TASK_ONLY), eq(tSync.getDolphinTaskCode()));
    }

    // --- WorkflowQueryService exposes touchesSyncNodes & rollbackTouchesSyncNodes ---

    @Test
    void workflowQueryServicePopulatesTouchesSyncNodesAndRollbackFlags() throws Exception {
        WorkflowTaskRelationMapper wfRelMapper = mock(WorkflowTaskRelationMapper.class);
        WorkflowPublishRecordMapper publishRecordMapper = mock(WorkflowPublishRecordMapper.class);
        WorkflowVersionService versionService = mock(WorkflowVersionService.class);
        WorkflowVersionMapper versionMapper = mock(WorkflowVersionMapper.class);
        WorkflowInstanceCacheService cacheService = mock(WorkflowInstanceCacheService.class);
        DolphinSchedulerService dolphin = mock(DolphinSchedulerService.class);
        WorkflowRunService runService = mock(WorkflowRunService.class);

        WorkflowQueryService queryService = new WorkflowQueryService(
                spaceAccess, dataWorkflowMapper, wfRelMapper, publishRecordMapper,
                versionService, versionMapper, cacheService, dolphin, runService);
        queryService.setDataTaskMapper(dataTaskMapper);

        DataTask syncV1 = syncTask(10L, SYNC_CONFIG_V1);
        DataTask syncV2 = syncTask(10L, SYNC_CONFIG_V2);
        DataTask sqlV1 = sqlTask(11L, "SELECT 1");
        DataTask sqlV2 = sqlTask(11L, "SELECT 2");

        WorkflowVersion v1 = new WorkflowVersion();
        v1.setId(101L);
        v1.setWorkflowId(1L);
        v1.setVersionNo(1);
        v1.setSnapshotSchemaVersion(3);
        v1.setStructureSnapshot(snapshotJson(List.of(syncV1, sqlV1)));

        WorkflowVersion v2 = new WorkflowVersion();
        v2.setId(102L);
        v2.setWorkflowId(1L);
        v2.setVersionNo(2);
        v2.setSnapshotSchemaVersion(3);
        v2.setStructureSnapshot(snapshotJson(List.of(syncV2, sqlV1)));

        DataWorkflow wf = new DataWorkflow();
        wf.setId(1L);
        wf.setSpaceId(SPACE_ID);
        wf.setWorkflowName("wf_sync");
        wf.setWorkflowCode(9001L);
        wf.setPublishStatus("published");
        wf.setCurrentVersionId(102L);
        wf.setLastPublishedVersionId(102L);

        WorkflowTaskRelation r1 = new WorkflowTaskRelation();
        r1.setWorkflowId(1L);
        r1.setTaskId(10L);
        WorkflowTaskRelation r2 = new WorkflowTaskRelation();
        r2.setWorkflowId(1L);
        r2.setTaskId(11L);

        loginAs("DEVELOPER", "user");
        when(dataWorkflowMapper.selectById(1L)).thenReturn(wf);
        when(wfRelMapper.selectList(any())).thenReturn(List.of(r1, r2));
        when(versionService.listByWorkflow(1L)).thenReturn(List.of(v1, v2));
        when(publishRecordMapper.selectList(any())).thenReturn(List.of());
        when(dataTaskMapper.selectBatchIds(anyCollection())).thenReturn(List.of(syncV2, sqlV2));

        WorkflowDetailResponse detail = queryService.getDetail(1L);
        // Current sync is V2, lastPublished is V2 -> only SQL changed -> touchesSyncNodes = false
        assertFalse(Boolean.TRUE.equals(detail.getWorkflow().getTouchesSyncNodes()));
        // Rollback to v1 (sync V1 != current V2) -> true; rollback to v2 (sync V2 == current V2) -> false
        assertTrue(Boolean.TRUE.equals(detail.getVersions().get(0).getRollbackTouchesSyncNodes()));
        assertFalse(Boolean.TRUE.equals(detail.getVersions().get(1).getRollbackTouchesSyncNodes()));

        // List endpoint: if lastPublishedVersionId is v1 (sync V1 != current V2) -> touchesSyncNodes = true
        wf.setLastPublishedVersionId(101L);
        Page<DataWorkflow> page = new Page<>(1, 20);
        page.setRecords(List.of(wf));
        when(dataWorkflowMapper.selectPage(any(Page.class), any())).thenReturn(page);
        when(versionMapper.selectBatchIds(anyCollection())).thenReturn(List.of(v1, v2));

        WorkflowQueryRequest q = new WorkflowQueryRequest();
        q.setSpaceId(SPACE_ID);
        Page<DataWorkflow> listed = queryService.list(q);
        assertTrue(Boolean.TRUE.equals(listed.getRecords().get(0).getTouchesSyncNodes()));
    }
}
