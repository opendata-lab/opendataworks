package com.onedata.portal.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.auth.aspect.AuthorizationAspect;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.*;
import java.util.List;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class SpaceAuthorizationTest {
    private final SpaceMapper catalog = mock(SpaceMapper.class);
    private final SpaceMemberMapper members = mock(SpaceMemberMapper.class);
    private final DataWorkflowMapper workflows = mock(DataWorkflowMapper.class);
    private final SpaceAccessService access = new SpaceAccessService(catalog, members, null, workflows, null, null);
    private final CurrentPrincipal user = new CurrentPrincipal("9", "alice", "user", "local");

    @AfterEach void clear() { PrincipalContextHolder.clear(); }

    @Test
    void everyManagementWriteAndRestrictedReadRequiresAdminEvenForDevelopers() {
        var aspect = new AuthorizationAspect();
        var point = mock(JoinPoint.class);
        var signature = mock(MethodSignature.class);
        when(point.getSignature()).thenReturn(signature);
        for (Class<?> controller : List.of(AgentSettingsController.class, BusinessDomainController.class,
                DataDomainController.class, DolphinConfigController.class, MinioConfigController.class,
                DorisClusterController.class, InspectionController.class, SpaceController.class)) {
            int checked = 0;
            for (var method : controller.getDeclaredMethods()) {
                var get = method.getAnnotation(GetMapping.class);
                if (get == null && !method.isAnnotationPresent(PostMapping.class)
                        && !method.isAnnotationPresent(PutMapping.class)
                        && !method.isAnnotationPresent(DeleteMapping.class)) continue;
                if (get != null && controller != DolphinConfigController.class && controller != MinioConfigController.class
                        && !(controller == SpaceController.class && get.value().length > 0)
                        && !(controller == DorisClusterController.class && String.join("", get.value()).contains("schema-backups")))
                    continue;
                // Issue triage stays open to logged-in users; issues are filtered by table visibility.
                if (controller == InspectionController.class && method.getName().equals("updateIssueStatus")) continue;
                assertNotNull(method.getAnnotation(RequireRole.class), method.toString());
                when(signature.getMethod()).thenReturn(method);
                PrincipalContextHolder.setContext(user);
                assertThrows(ForbiddenException.class, () -> aspect.checkRole(point), method.toString());
                PrincipalContextHolder.setContext(new CurrentPrincipal("1", "admin", "admin", "local"));
                aspect.checkRole(point);
                checked++;
            }
            assertTrue(checked > 0, controller.getName());
        }
    }

    @Test
    void visibleTableRequiresDevelopmentBeforeConfirmationAndManualRefresh() throws Exception {
        var tables = mock(DataTableService.class);
        var db = mock(DatasourceSubjectAccessService.class);
        var collector = mock(DorisMetadataSyncService.class);
        var sync = new DataTableMetadataSyncService(access, collector, null, null, tables, db);
        var mvc = MockMvcBuilders.standaloneSetup(new DataTableController(access, tables, null, sync, null))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        var role = new SpaceMember();
        role.setSpaceId(1L);
        role.setRole("VIEWER");
        var table = new DataTable();
        table.setTableName("orders");
        when(tables.requireVisible(5L, null)).thenReturn(table);
        when(db.isVisible(2L, "dw", "orders")).thenReturn(true);
        when(members.selectList(any())).thenReturn(List.of(), List.of(role), List.of(role));
        for (int i = 0; i < 2; i++) {
            PrincipalContextHolder.setContext(user);
            mvc.perform(delete("/v1/tables/5?confirmTableName=wrong")).andExpect(status().isForbidden());
            mvc.perform(post("/v1/tables/refresh?clusterId=2&database=dw&tableName=orders"))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(tables, collector);
        role.setRole("DEVELOPER");
        PrincipalContextHolder.setContext(user);
        mvc.perform(put("/v1/tables/5").contentType("application/json").content("{\"layer\":\"DWD\"}"))
                .andExpect(status().isOk());
        verify(tables).updateTable(eq(5L), any(), isNull());
    }

    @Test
    void foreignWorkflowInstanceEndpointsRejectBeforeCallingMonitor() throws Exception {
        var monitor = mock(WorkflowExecutionMonitorService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new TaskExecutionController(access, monitor))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        var row = new DataWorkflow();
        row.setSpaceId(2L);
        when(workflows.selectById(6L)).thenReturn(row);
        PrincipalContextHolder.setContext(user);
        for (var path : List.of("/workflow-instances?workflowId=6", "/workflows/6/instances/3/tasks",
                "/workflows/6/task-instances/9/log?instanceId=3"))
            mvc.perform(get("/v1/executions" + path)).andExpect(status().isForbidden());
        verifyNoInteractions(monitor);
    }
}
