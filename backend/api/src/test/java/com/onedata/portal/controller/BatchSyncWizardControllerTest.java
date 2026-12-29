package com.onedata.portal.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.onedata.auth.context.*;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.dto.task.BatchSyncConfig;
import com.onedata.portal.dto.task.BatchSyncWizard.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class BatchSyncWizardControllerTest {
    private final SpaceAccessService access = mock(SpaceAccessService.class);
    private final DataTaskService tasks = mock(DataTaskService.class);
    private final DataTableMapper tables = mock(DataTableMapper.class);
    private final DataFieldMapper fields = mock(DataFieldMapper.class);
    private final DorisClusterService clusters = mock(DorisClusterService.class);
    private final BatchSyncConfigService configs = mock(BatchSyncConfigService.class);
    private final DataTableService visibility = mock(DataTableService.class);
    private final ObjectMapper json = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private DataTaskController controller(SpaceAccessService spaces) {
        return new DataTaskController(spaces, tasks, null, visibility, new BatchSyncWizardService(spaces,
                clusters, tables, fields, mock(TableTaskRelationMapper.class), visibility, configs,
                mock(WorkflowTableWriterGuard.class), tasks, mock(WorkflowService.class)));
    }

    @AfterEach void clear() {
        PrincipalContextHolder.clear();
        OperationAuditContext.clear();
    }

    @Test void developerAndNonMemberPlatformAdminCannotCallAnyEndpoint() {
        SpaceMapper catalog = mock(SpaceMapper.class);
        SpaceMemberMapper members = mock(SpaceMemberMapper.class);
        var space = new Space();
        space.setId(3L);
        var role = new SpaceMember();
        role.setRole("DEVELOPER");
        role.setSpaceId(3L);
        when(catalog.selectList(any())).thenReturn(List.of(space));
        when(members.selectList(any())).thenReturn(List.of(role), List.of());
        var api = controller(new SpaceAccessService(catalog, members, null, null, null, null, null));
        for (String type : List.of("user", "admin")) {
            PrincipalContextHolder.setContext(new CurrentPrincipal("7", "alice", type, "local"));
            assertThrows(ForbiddenException.class, () -> api.candidates(3L, 1L, "shop"));
            assertThrows(ForbiddenException.class, () -> api.preview(3L, null));
            assertThrows(ForbiddenException.class, () -> api.generate(3L, null));
        }
        verifyNoInteractions(clusters, tasks, tables);
    }

    private ObjectNode payload() throws Exception {
        return (ObjectNode) json.readTree("""
            {"sourceId":1,"db":"shop","targetSourceId":2,"targetDb":"dw","ownerUserId":9,
             "rows":[{"sourceTableId":10,"selected":true,"taskSql":"injected","status":"ok"}],
             "task":{"engine":"injected"},"syncConfig":{"source":{"where":"injected"}},"outputTableIds":[999]}
            """);
    }

    private void setupPair() {
        var from = new DataTable();
        var to = new DataTable();
        from.setId(10L); from.setClusterId(1L); from.setDbName("shop"); from.setTableName("orders");
        to.setId(20L); to.setClusterId(2L); to.setDbName("dw"); to.setTableName("ods_shop_orders");
        var mysql = new DorisCluster();
        var doris = new DorisCluster();
        mysql.setId(1L); mysql.setSourceType("MYSQL"); mysql.setClusterName("source");
        doris.setId(2L); doris.setSourceType("DORIS"); doris.setClusterName("target");
        when(clusters.getById(1L)).thenReturn(mysql);
        when(clusters.getById(2L)).thenReturn(doris);
        when(tables.selectList(any())).thenReturn(List.of(from, to));
        var sourceDate = new DataField();
        sourceDate.setTableId(10L); sourceDate.setFieldName("dt"); sourceDate.setFieldType("DATE");
        var targetDate = new DataField();
        targetDate.setTableId(20L); targetDate.setFieldName("dt"); targetDate.setFieldType("DATE");
        when(fields.selectList(any())).thenReturn(List.of(sourceDate, targetDate));
        when(visibility.isVisible(any())).thenReturn(true);
        when(configs.resolveAndValidate(any())).thenReturn(new BatchSyncConfigService.ResolvedBatchSyncConfig(
                null, null, null, mysql, doris, from, to, List.of(new BatchSyncConfig.ColumnMapping("dt", "dt"))));
        when(tasks.create(any(), eq(List.of(10L)), eq(List.of(20L)))).thenAnswer(call -> {
            DataTask task = call.getArgument(0);
            task.setId(81L);
            return task;
        });
    }

    @Test void rejectsForgedOwnerTargetAndSelectionAndNeverCopiesInjectedConfig() throws Exception {
        setupPair();
        var api = controller(access);
        doThrow(new IllegalArgumentException("owner")).when(access).requireValidOwner(3L, 99L);
        var body = payload();
        assertThrows(IllegalArgumentException.class, () -> api.preview(3L, json.treeToValue(body.put("ownerUserId", 99), Request.class)));
        body.put("ownerUserId", 9);
        var preview = api.preview(3L, json.treeToValue(body, Request.class)).getData();
        body.set("confirmed", json.valueToTree(preview));
        var row = (ObjectNode) body.at("/rows/0");
        row.put("targetTableId", 999);
        assertThrows(IllegalArgumentException.class, () -> api.generate(3L, json.treeToValue(body, Request.class)));
        row.put("targetTableId", 20).put("selected", false);
        assertThrows(IllegalArgumentException.class, () -> api.generate(3L, json.treeToValue(body, Request.class)));
        row.put("selected", true);
        var confirmed = (ObjectNode) body.at("/confirmed/rows/0");
        confirmed.put("taskName", "tampered");
        assertThrows(IllegalArgumentException.class, () -> api.generate(3L, json.treeToValue(body, Request.class)));
        body.set("confirmed", json.valueToTree(preview));
        api.generate(3L, json.treeToValue(body, Request.class));
        var task = ArgumentCaptor.forClass(DataTask.class);
        verify(tasks).create(task.capture(), eq(List.of(10L)), eq(List.of(20L)));
        assertNull(task.getValue().getTaskSql());
        assertNull(task.getValue().getSyncConfig().getSource().getWhere());
        assertEquals("dolphin", task.getValue().getEngine());
    }

    @Test void oneAuditPerGenerateIncludingFailures() throws Exception {
        setupPair();
        PrincipalContextHolder.setContext(new CurrentPrincipal("7", "alice", "user", "local"));
        var mapper = mock(OperationAuditMapper.class);
        var audit = new OperationAuditService(mapper, null, access, null, json, null);
        var support = new OperationAuditWebSupport(audit);
        var api = controller(access);
        var mvc = MockMvcBuilders.standaloneSetup(api).addInterceptors(support)
                .setControllerAdvice(new GlobalExceptionHandler(audit), support, new DataSpaceAdvice(access)).build();
        var body = payload().put("workflowId", 6);
        when(access.workflow(6L, true)).thenReturn(3L);
        body.set("confirmed", json.valueToTree(api.preview(3L, json.treeToValue(body, Request.class)).getData()));
        String uri = "/v1/tasks/batch-sync/generate?spaceId=3";
        mvc.perform(post(uri).contentType("application/json").content(body.toString())).andExpect(status().isOk());
        body.remove("confirmed");
        mvc.perform(post(uri).contentType("application/json").content(body.toString())).andExpect(status().isBadRequest());
        var events = ArgumentCaptor.forClass(OperationAudit.class);
        verify(mapper, times(2)).insert(events.capture());
        var success = events.getAllValues().get(0);
        assertEquals("SUCCESS", success.getResult());
        assertEquals("BATCH_SYNC_GENERATE", success.getAction());
        assertEquals(json.readTree("{\"selectedCount\":1,\"taskIds\":[81],\"workflowId\":6}"), json.readTree(success.getSummary()));
        assertEquals("FAILED", events.getValue().getResult());
        assertFalse(events.getValue().getSummary().contains("taskIds"));
    }
}
