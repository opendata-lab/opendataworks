package com.onedata.portal.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.user.McpUserProvisioner;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.mcp.*;
import com.onedata.portal.service.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

class McpSpaceHttpTest {
    private static final String CALL =
            """
            {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"odw_%s","arguments":%s}}
            """;

    private static SysUser user(
            Long id, String username, String accountType, boolean enabled, int deleted) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(username);
        u.setAccountType(accountType);
        u.setRole("user");
        u.setEnabled(enabled);
        u.setDeleted(deleted);
        u.setAuthSource("local");
        u.setNickname(username);
        u.setSessionVersion(0);
        return u;
    }

    private static SpaceMember member(Long spaceId, String subjectType, Long subjectId, String role) {
        SpaceMember m = new SpaceMember();
        m.setSpaceId(spaceId);
        m.setSubjectType(subjectType);
        m.setSubjectId(subjectId);
        m.setRole(role);
        return m;
    }

    @ParameterizedTest
    @ValueSource(strings = {"/mcp", "/mcp/"})
    void tokenAndAgentUserHeaderDetermineEffectivePrincipalAndSpaceAccess(String path)
            throws Exception {
        var tokens = mock(ServiceAccountTokenService.class);
        when(tokens.authenticate("bad")).thenThrow(new IllegalArgumentException());
        when(tokens.authenticate("valid")).thenReturn("7");

        Map<String, SysUser> userStore = new LinkedHashMap<>();
        userStore.put("zhangsan", user(42L, "zhangsan", "USER", true, 0));
        userStore.put("disabled_u", user(43L, "disabled_u", "USER", false, 0));
        userStore.put("deleted_u", user(44L, "deleted_u", "USER", true, 1));
        userStore.put("svc_bot", user(7L, "svc_bot", "SERVICE", true, 0));
        AtomicLong userSeq = new AtomicLong(100);

        var sysUsers = mock(SysUserMapper.class);
        when(sysUsers.findAllByUsername(anyString()))
                .thenAnswer(call -> userStore.get(call.getArgument(0)));
        when(sysUsers.insert(any(SysUser.class)))
                .thenAnswer(
                        call -> {
                            SysUser u = call.getArgument(0);
                            u.setId(userSeq.incrementAndGet());
                            userStore.put(u.getUsername(), u);
                            return 1;
                        });

        var auth =
                new HttpAuthenticationFilter(
                        null,
                        new HttpSecurityProperties(),
                        null,
                        null,
                        tokens,
                        new McpUserProvisioner(sysUsers));

        // Space 1: zhangsan is DEVELOPER; service account 7 is NOT a member of space 1.
        // Space 2: workflow 42 belongs here; neither zhangsan nor service 7 is a member.
        // Space 3: ALL (VIEWER) is enabled; service account 7 has NO explicit membership here.
        // Space 4: service account 7 is explicitly DEVELOPER.
        List<SpaceMember> allMembers =
                List.of(
                        member(1L, "USER", 42L, "DEVELOPER"),
                        member(3L, SpaceMember.ALL, 0L, "VIEWER"),
                        member(4L, "SERVICE", 7L, "DEVELOPER"));

        var catalog = mock(SpaceMapper.class);
        var members = mock(SpaceMemberMapper.class);
        when(members.selectList(any()))
                .thenAnswer(
                        call -> {
                            CurrentPrincipal p = PrincipalContextHolder.require();
                            return allMembers.stream()
                                    .filter(
                                            m ->
                                                    (m.getSubjectType().equals(p.getAccountType().name())
                                                                    && m.getSubjectId()
                                                                            .equals(p.getSubjectId()))
                                                            || (p.getAccountType()
                                                                            == CurrentPrincipal.AccountType
                                                                                    .USER
                                                                    && SpaceMember.ALL.equals(
                                                                            m.getSubjectType())))
                                    .toList();
                        });

        var rows = mock(DataWorkflowMapper.class);
        var workflow = new DataWorkflow();
        workflow.setSpaceId(2L);
        when(rows.selectById(42L)).thenReturn(workflow);

        var access = new SpaceAccessService(catalog, members, null, rows, null, null,
                mock(org.springframework.context.ApplicationEventPublisher.class));
        var publish = mock(WorkflowPublishService.class);
        var workflows = mock(WorkflowService.class);
        var tasks = mock(DataTaskService.class);
        when(tasks.listTasks(eq("orders"), isNull(), eq(50), anyLong()))
                .thenAnswer(
                        call -> {
                            CurrentPrincipal p = PrincipalContextHolder.require();
                            return List.of(
                                    p.getAccountType().name()
                                            + ":"
                                            + p.getUserId()
                                            + ":caller="
                                            + p.getCallerServiceAccountId());
                        });

        var mapper = new ObjectMapper();
        var registry = new McpToolSchemaRegistry(mapper);
        var handlers =
                new McpToolHandlers(
                        registry, mapper, null, null, null, null, null, null, tasks, workflows,
                        publish, null, access, null);
        MockMvc mvc =
                MockMvcBuilders.routerFunctions(
                                new McpServerConfiguration().mcpRoutes(registry, handlers))
                        .addFilters(auth)
                        .build();
        RequestPostProcessor servlet =
                req -> {
                    req.setServletPath(path);
                    return req;
                };

        // 1. Invalid token -> 401 and no user created
        mvc.perform(
                        post(path)
                                .with(servlet)
                                .header("Authorization", "Bearer bad")
                                .header("X-Agent-User-Name", "ghost")
                                .contentType("application/json")
                                .content("{}"))
                .andExpect(status().isUnauthorized());
        assertFalse(userStore.containsKey("ghost"));

        // 2. Invalid X-Agent-User-Name or an ID without a name -> 400
        mvc.perform(
                        post(path)
                                .with(servlet)
                                .header("Authorization", "Bearer valid")
                                .header("X-Agent-User-Name", "local:admin")
                                .contentType("application/json")
                                .content(CALL.formatted("list_tasks", "{\"keyword\":\"orders\",\"spaceId\":1}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("X-Agent-User-Name 格式不合法"));
        assertFalse(userStore.containsKey("local:admin"));

        // A legacy ID without a username still runs in the service account's space.
        mvc.perform(
                        post(path)
                                .with(servlet)
                                .header("Authorization", "Bearer valid")
                                .header("X-Agent-User-Id", "3")
                                .contentType("application/json")
                                .accept("application/json", "text/event-stream")
                                .content(CALL.formatted("list_tasks", "{\"keyword\":\"orders\",\"spaceId\":4}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.isError").value(false))
                .andExpect(jsonPath("$.result.structuredContent.result[0]").value("SERVICE:7:caller=7"));

        // 3. Disabled / soft-deleted / service-name -> 403 and no new row
        for (String blocked : List.of("disabled_u", "deleted_u", "svc_bot")) {
            mvc.perform(
                            post(path)
                                    .with(servlet)
                                    .header("Authorization", "Bearer valid")
                                    .header("X-Agent-User-Name", blocked)
                                    .contentType("application/json")
                                    .content(
                                            CALL.formatted(
                                                    "list_tasks",
                                                    "{\"keyword\":\"orders\",\"spaceId\":1}")))
                    .andExpect(status().isForbidden());
        }

        for (String args : List.of("{}", "{\"spaceId\":null}", "{\"spaceId\":0}", "{\"spaceId\":-1}",
                "{\"spaceId\":1.5}", "{\"spaceId\":\"1\"}", "{\"spaceId\":9223372036854775808}")) {
            mvc.perform(post(path).with(servlet).header("Authorization", "Bearer valid")
                            .contentType("application/json").accept("application/json", "text/event-stream")
                            .content(CALL.formatted("get_workflow", args)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.isError").value(true))
                    .andExpect(jsonPath("$.result.content[0].text")
                            .value("请先调用 odw_list_my_spaces 获取空间，并在参数中传入正整数 spaceId"));
        }

        // 4. DataAgent user zhangsan can access space 1 through their own membership
        mvc.perform(
                        post(path)
                                .with(servlet)
                                .header("Authorization", "Bearer valid")
                                .header("X-Agent-User-Name", "zhangsan")
                                .header("X-Agent-Id", "agent_sales")
                                .contentType("application/json")
                                .accept("application/json", "text/event-stream")
                                .content(
                                        CALL.formatted(
                                                "list_tasks",
                                                "{\"keyword\":\"orders\",\"spaceId\":1}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.isError").value(false))
                .andExpect(jsonPath("$.result.structuredContent.result[0]").value("USER:42:caller=7"));
        assertFalse(userStore.containsKey("3"));

        // 5. Existing user zhangsan denied on space 2 workflow -> 403 before SDK
        for (String tool : List.of("get_workflow", "publish_workflow")) {
            String args =
                    tool.equals("get_workflow")
                            ? "{\"spaceId\":1,\"workflowId\":42}"
                            : "{\"spaceId\":1,\"workflowId\":42,\"operation\":\"deploy\"}";
            mvc.perform(
                            post(path)
                                    .with(servlet)
                                    .header("Authorization", "Bearer valid")
                                    .header("X-Agent-User-Name", "zhangsan")
                                    .contentType("application/json")
                                    .content(CALL.formatted(tool, args)))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(post(path).with(servlet).header("Authorization", "Bearer valid")
                .header("X-Agent-User-Name", "zhangsan").contentType("application/json")
                .content(CALL.formatted("search_tables", "{\"spaceId\":2}")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("你还不是空间 2 的成员，请联系空间管理员"));
        verifyNoInteractions(publish, workflows);

        // 6. Unknown user auto-provisioned with auth_source=mcp can read space 3 via ALL (VIEWER)
        mvc.perform(
                        post(path)
                                .with(servlet)
                                .header("Authorization", "Bearer valid")
                                .header("X-Agent-User-Name", "new_mcp_user")
                                .contentType("application/json")
                                .accept("application/json", "text/event-stream")
                                .content(
                                        CALL.formatted(
                                                "list_tasks",
                                                "{\"keyword\":\"orders\",\"spaceId\":3}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.isError").value(false))
                .andExpect(
                        jsonPath("$.result.structuredContent.result[0]").value("USER:101:caller=7"));
        SysUser created = userStore.get("new_mcp_user");
        assertNotNull(created);
        assertEquals("mcp", created.getAuthSource());
        assertEquals("new_mcp_user", created.getNickname());
        assertNull(created.getPasswordHash());

        // 7. Unknown user accessing private space 2 is auto-provisioned, then rejected 403
        mvc.perform(
                        post(path)
                                .with(servlet)
                                .header("Authorization", "Bearer valid")
                                .header("X-Agent-User-Name", "new_non_member")
                                .contentType("application/json")
                                .content(
                                        CALL.formatted(
                                                "list_tasks",
                                                "{\"keyword\":\"orders\",\"spaceId\":2}")))
                .andExpect(status().isForbidden());
        assertTrue(userStore.containsKey("new_non_member"));

        // 8. No user headers -> runs as SERVICE account 7 (explicit membership in space 4)
        mvc.perform(
                        post(path)
                                .with(servlet)
                                .header("Authorization", "Bearer valid")
                                .contentType("application/json")
                                .content(
                                        CALL.formatted(
                                                "list_tasks",
                                                "{\"keyword\":\"orders\",\"spaceId\":3}")))
                .andExpect(status().isForbidden());
        mvc.perform(
                        post(path)
                                .with(servlet)
                                .header("Authorization", "Bearer valid")
                                .contentType("application/json")
                                .accept("application/json", "text/event-stream")
                                .content(
                                        CALL.formatted(
                                                "list_tasks",
                                                "{\"keyword\":\"orders\",\"spaceId\":4}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.isError").value(false))
                .andExpect(
                        jsonPath("$.result.structuredContent.result[0]").value("SERVICE:7:caller=7"));
    }
}
