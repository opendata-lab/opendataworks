package com.onedata.portal.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.auth.annotation.RequireRole;
import com.onedata.auth.aspect.AuthorizationAspect;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.portal.dto.dolphin.DolphinProject;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.*;
import com.onedata.portal.service.dolphin.DolphinOpenApiClient;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class SpaceAuthorizationTest {
    private final SpaceMapper catalog = mock(SpaceMapper.class);
    private final SpaceMemberMapper members = mock(SpaceMemberMapper.class);
    private final DataWorkflowMapper workflows = mock(DataWorkflowMapper.class);
    private final SysUserMapper users = mock(SysUserMapper.class);
    private final SpaceAccessService access = new SpaceAccessService(catalog, members, users, workflows, null,
            mock(DolphinConfigMapper.class), mock(org.springframework.context.ApplicationEventPublisher.class));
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
                DataBackupController.class)) {
            int checked = 0;
            for (var method : controller.getDeclaredMethods()) {
                var get = method.getAnnotation(GetMapping.class);
                if (get == null && !method.isAnnotationPresent(PostMapping.class)
                        && !method.isAnnotationPresent(PutMapping.class)
                        && !method.isAnnotationPresent(DeleteMapping.class)) continue;
                if (get != null && controller != DolphinConfigController.class && controller != MinioConfigController.class
                        && controller != DataBackupController.class)
                    continue;
                // Issue triage stays open to logged-in users; issues are filtered by table visibility.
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

    private static final String BASE = "/v1/spaces";
    private static final String CREATE = """
            {"name":"A","dolphinConfigId":7,"adminSubjectType":"USER","adminSubjectId":9}
            """;
    private final DolphinOpenApiClient client = mock(DolphinOpenApiClient.class);
    private final CurrentPrincipal platform = new CurrentPrincipal("1", "admin", "admin", "local");

    private MockMvc spaceApi() {
        var projects = new SpaceProjectService(mock(RuntimeBindingLock.class), mock(DolphinConfigService.class),
                catalog, client, access);
        var proxy = new AspectJProxyFactory(new SpaceController(access, projects, mock(com.onedata.portal.service.SpaceLifecycleService.class)));
        proxy.addAspect(new AuthorizationAspect());
        SpaceController controller = proxy.getProxy();
        return MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void createsSpaceWithAnActiveAdminAndListsTheirRole() throws Exception {
        var mvc = spaceApi();
        PrincipalContextHolder.setContext(platform);
        var u = account(9L, "USER");
        u.setEnabled(false);
        mvc.perform(post(BASE).contentType("application/json").content(CREATE)).andExpect(status().isBadRequest());
        verifyNoInteractions(client);
        u.setEnabled(true);
        var remote = new DolphinProject();
        remote.setCode(123L);
        when(client.getProject(any(), anyString())).thenReturn(null, remote);
        when(client.createProject(any(), anyString(), anyString())).thenAnswer(call -> {
            remote.setName(call.getArgument(1));
            remote.setDescription(call.getArgument(2));
            return remote.getCode();
        });
        when(catalog.insert(any(Space.class))).thenAnswer(call -> {
            call.getArgument(0, Space.class).setId(1L);
            return 1;
        });
        mvc.perform(post(BASE).contentType("application/json").content(CREATE))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(1));
        var assigned = ArgumentCaptor.forClass(SpaceMember.class);
        verify(members, times(2)).insert(assigned.capture());
        assertEquals(1L, assigned.getAllValues().get(0).getSubjectId());
        assertEquals("ADMIN", assigned.getAllValues().get(0).getRole());
        SpaceMember admin = assigned.getValue();
        assertEquals(1L, admin.getSpaceId());
        assertEquals(9L, admin.getSubjectId());
        assertEquals("USER", admin.getSubjectType());
        assertEquals("ADMIN", admin.getRole());
        var a = new Space();
        a.setId(1L);
        a.setIsDefault(false);
        when(catalog.selectList(any())).thenReturn(List.of(a));
        when(members.selectList(any())).thenReturn(List.of(admin));
        PrincipalContextHolder.setContext(user);
        mvc.perform(get(BASE)).andExpect(jsonPath("$.data[0].role").value("ADMIN"));
    }

    @Test void nonMemberPlatformAdminManagesWithoutBusinessAccessAndCannotPromoteAll() throws Exception {
        var mvc = spaceApi();
        var space = new Space();
        space.setId(1L);
        space.setName("A");
        when(catalog.selectList(any())).thenReturn(List.of(space));
        PrincipalContextHolder.setContext(platform);
        mvc.perform(get(BASE)).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get(BASE + "/manageable")).andExpect(jsonPath("$.data[0].id").value(1))
                .andExpect(jsonPath("$.data[0].workflowCount").doesNotExist());
        String path = BASE + "/1/members";
        mvc.perform(post(path).contentType("application/json").content("""
                {"subjectType":"ALL","subjectId":0,"role":"VIEWER"}
                """)).andExpect(status().isOk());
        for (String role : List.of("ADMIN", "DEVELOPER"))
            mvc.perform(put(path + "/ALL/0").contentType("application/json").content("{\"role\":\"" + role + "\"}"))
                    .andExpect(status().isBadRequest());
        mvc.perform(post(path).contentType("application/json").content("""
                {"subjectType":"ALL","subjectId":1,"role":"VIEWER"}
                """)).andExpect(status().isBadRequest());
        mvc.perform(delete(path + "/ALL/0")).andExpect(status().isOk());
        verifyNoInteractions(users, workflows);
    }

    @Test
    void delegatesMembershipOnlyInAdminSpaceAndKeepsPlatformActionsRestricted() throws Exception {
        var mvc = spaceApi();
        var v = account(10L, "USER");
        var service = account(11L, "SERVICE");
        var admin = new SpaceMember();
        admin.setSpaceId(1L);
        admin.setSubjectId(9L);
        admin.setRole("ADMIN");
        var developer = new SpaceMember();
        developer.setSpaceId(2L);
        developer.setRole("DEVELOPER");
        when(catalog.selectList(any())).thenReturn(spacesWithIds(1, 2));
        when(members.selectList(any())).thenReturn(List.of(admin, developer), List.of(admin));
        PrincipalContextHolder.setContext(user);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "users"), SysUser.class);
        when(users.selectList(any())).thenReturn(List.of(v, service));
        mvc.perform(get(BASE + "/1/member-options")).andExpect(jsonPath("$.data[1].accountType").value("SERVICE"))
                .andExpect(jsonPath("$.data[0].email").doesNotExist());
        String path = BASE + "/1/members";
        mvc.perform(get(path)).andExpect(jsonPath("$.data[0].subjectId").value(9));
        String add = """
                {"subjectType":"USER","subjectId":10,"role":"DEVELOPER"}
                """;
        mvc.perform(post(path).contentType("application/json").content(add)).andExpect(status().isOk());
        mvc.perform(post(path).contentType("application/json").content("""
                {"subjectType":"SERVICE","subjectId":11,"role":"VIEWER"}
                """)).andExpect(status().isOk());
        var added = ArgumentCaptor.forClass(SpaceMember.class);
        verify(members, times(2)).insert(added.capture());
        assertEquals(List.of("DEVELOPER", "VIEWER"), added.getAllValues().stream().map(SpaceMember::getRole).toList());
        when(members.update(any(SpaceMember.class), any())).thenReturn(1);
        var currentDev = new SpaceMember();
        currentDev.setSpaceId(1L); currentDev.setSubjectType("USER"); currentDev.setSubjectId(10L); currentDev.setRole("DEVELOPER");
        var currentViewer = new SpaceMember();
        currentViewer.setSpaceId(1L); currentViewer.setSubjectType("USER"); currentViewer.setSubjectId(10L); currentViewer.setRole("VIEWER");
        when(members.selectOne(any())).thenReturn(currentDev, currentViewer);
        for (String role : List.of("VIEWER", "ADMIN"))
            mvc.perform(put(path + "/USER/10").contentType("application/json").content("{\"role\":\"" + role + "\"}"))
                    .andExpect(status().isOk());
        verify(members).update(argThat((SpaceMember m) -> "ADMIN".equals(m.getRole())), any());
        mvc.perform(delete(path + "/SERVICE/11")).andExpect(status().isOk());
        String other = BASE + "/2/members";
        for (var request : List.of(get(other), get(BASE + "/2/member-options"),
                post(other).contentType("application/json").content(add),
                put(other + "/USER/10").contentType("application/json").content(add),
                delete(other + "/USER/10"), post(BASE).contentType("application/json").content(CREATE),
                post(BASE + "/default/binding").contentType("application/json").content("{\"dolphinConfigId\":7}")))
            mvc.perform(request).andExpect(status().isForbidden());
        mvc.perform(delete(path + "/USER/9")).andExpect(status().isOk());
        PrincipalContextHolder.setContext(platform);
        var b = new Space();
        b.setId(2L);
        when(catalog.selectList(any())).thenReturn(List.of(b));
        mvc.perform(get(other)).andExpect(status().isOk());
        mvc.perform(post(other).contentType("application/json").content(add)).andExpect(status().isOk());
    }

    private SysUser account(long id, String type) {
        var account = new SysUser();
        account.setId(id);
        account.setAccountType(type);
        account.setEmail("private@example.org");
        account.setEnabled(true);
        when(users.selectById(id)).thenReturn(account);
        return account;
    }

    @Test
    void visibleTableRequiresSpaceAdminBeforeConfirmationAndManualRefresh() throws Exception {
        var tables = mock(DataTableService.class);
        var db = mock(DatasourceSubjectAccessService.class);
        var collector = mock(DorisMetadataSyncService.class);
        var sync = new DataTableMetadataSyncService(access, collector, null, null, tables, db);
        var mvc = MockMvcBuilders.standaloneSetup(new DataTableController(access, tables, null, sync, null, null, null))
                .setControllerAdvice(new GlobalExceptionHandler(), new DataSpaceAdvice(access)).build();
        var role = new SpaceMember();
        role.setSpaceId(1L);
        role.setRole("VIEWER");
        var table = new DataTable();
        table.setTableName("orders");
        when(tables.requireVisible(5L, null)).thenReturn(table);
        when(db.isVisible(2L, "dw", "orders")).thenReturn(true);
        when(catalog.selectList(any())).thenReturn(spacesWithIds(1, 2));
        when(members.selectList(any())).thenReturn(List.of(), List.of(role), List.of(role));
        for (int i = 0; i < 2; i++) {
            PrincipalContextHolder.setContext(user);
            mvc.perform(delete("/v1/tables/5?spaceId=1&confirmTableName=wrong")).andExpect(status().isForbidden());
            mvc.perform(post("/v1/tables/refresh?spaceId=1&clusterId=2&database=dw&tableName=orders"))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(tables, collector);
        role.setRole("DEVELOPER");
        PrincipalContextHolder.setContext(user);
        mvc.perform(put("/v1/tables/5?spaceId=1").contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        role.setRole("ADMIN");
        PrincipalContextHolder.setContext(user);
        mvc.perform(put("/v1/tables/5?spaceId=1").contentType("application/json").content("{\"layer\":\"DWD\"}"))
                .andExpect(status().isOk());
        verify(tables).updateTable(eq(5L), any(), isNull());
    }

    @Test
    void foreignWorkflowInstanceEndpointsRejectBeforeCallingMonitor() throws Exception {
        var monitor = mock(WorkflowExecutionMonitorService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new TaskExecutionController(access, monitor),
                new DataTaskController(access, null, null, null, null),
                new WorkflowController(access, null, null, null, null, null, null, null))
                .setControllerAdvice(new GlobalExceptionHandler(), new DataSpaceAdvice(access)).build();
        var viewer = new SpaceMember();
        viewer.setSpaceId(1L);
        viewer.setRole("VIEWER");
        var developer = new SpaceMember();
        developer.setSpaceId(2L);
        developer.setRole("DEVELOPER");
        when(members.selectList(any())).thenReturn(List.of(viewer, developer));
        var row = new DataWorkflow();
        row.setSpaceId(2L);
        when(workflows.selectById(6L)).thenReturn(row);
        PrincipalContextHolder.setContext(user);
        for (var path : List.of("/workflow-instances?workflowId=6", "/workflows/6/instances/3/tasks",
                "/workflows/6/task-instances/9/log?instanceId=3"))
            mvc.perform(get("/v1/executions" + path).param("spaceId", "1")).andExpect(status().isForbidden());
        mvc.perform(post("/v1/executions/workflows/6/instances/3/execute?action=STOP&spaceId=1"))
                .andExpect(status().isForbidden());
        for (String path : List.of("/v1/tasks", "/v1/workflows", "/v1/executions/workflow-instances")) {
            mvc.perform(get(path)).andExpect(status().isBadRequest());
            mvc.perform(get(path).param("spaceId", "1", "2")).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(monitor);
    }

    private static List<Space> spacesWithIds(long... ids) {
        var out = new java.util.ArrayList<Space>();
        for (long id : ids) { var sp = new Space(); sp.setId(id); sp.setName("S" + id); out.add(sp); }
        return out;
    }
}
