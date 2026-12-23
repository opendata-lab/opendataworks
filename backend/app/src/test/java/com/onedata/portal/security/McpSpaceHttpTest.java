package com.onedata.portal.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.user.McpUserProvisioner;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.portal.dto.TableInspectionResponse;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.mcp.*;
import com.onedata.portal.service.*;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.datasource.core.DatasourceConnectionFactory;
import com.onedata.portal.service.datasource.model.Namespace;
import com.onedata.portal.service.permission.PermissionCredentialCipher;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

class McpSpaceHttpTest {
    private static final String CALL =
            """
            {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"odw_%s","arguments":%s}}
            """;
    private static final String SPACES = "$.result.structuredContent.spaces";
    private static final String SALES_QUERY = """
            {"spaceId":1,"database":"sales","sql":"SELECT 1"}
            """;
    private static final String FINANCE_QUERY = """
            {"spaceId":2,"database":"finance","sql":"SELECT 1"}
            """;

    @ParameterizedTest
    @ValueSource(strings = {"/mcp", "/mcp/"})
    void listAndToolCallsUseBothScopesAndTheLowerRole(String path) throws Exception {
        var fixture = new Fixture(path);

        for (String assistant : List.of("sales", "finance")) {
            boolean sales = "sales".equals(assistant);
            int allowed = sales ? 1 : 2;
            int denied = sales ? 2 : 1;
            fixture.call(assistant, "zhangsan", "list_my_spaces", "{}")
                    .andExpect(status().isOk()).andExpect(jsonPath(SPACES + ".length()").value(1))
                    .andExpect(jsonPath(SPACES + "[0].spaceId").value(allowed))
                    .andExpect(jsonPath(SPACES + "[0].spaceName").value(assistant))
                    .andExpect(jsonPath(SPACES + "[0].role").value(sales ? "VIEWER" : "DEVELOPER"))
                    .andExpect(jsonPath(SPACES + "[0].via").value("MEMBER"))
                    .andExpect(jsonPath(SPACES + "[0].publicReadOnly").value(false));
            fixture.ok(assistant, "zhangsan", "search_tables", "{\"spaceId\":" + allowed + "}");
            fixture.ok(assistant, "zhangsan", "query_readonly", sales ? SALES_QUERY : FINANCE_QUERY);
            fixture.denied(assistant, "zhangsan", "search_tables", "{\"spaceId\":" + denied + "}");
            fixture.denied(assistant, "zhangsan", "query_readonly", sales ? FINANCE_QUERY : SALES_QUERY);
        }
        verify(fixture.factory).open(eq("MYSQL"), any(), eq("sales"), eq("sales_ro"), any(), eq(true));
        verify(fixture.factory, never()).open(eq("MYSQL"), any(), eq("sales"), eq("sales_admin"), any(), eq(true));

        fixture.call("finance", "lisi", "list_my_spaces", "{}")
                .andExpect(status().isOk()).andExpect(jsonPath(SPACES).isEmpty());
        fixture.denied("finance", "lisi", "query_readonly", FINANCE_QUERY);

        fixture.denied("sales", "zhangsan", "create_table", "{\"spaceId\":1}");
        fixture.denied("sales", "zhangsan", "create_task", "{\"spaceId\":1}");
        fixture.denied("sales", "zhangsan", "publish_workflow", "{\"spaceId\":1,\"workflowId\":11}");
        fixture.denied("sales", "zhangsan", "get_workflow", "{\"spaceId\":1,\"workflowId\":22}");
        fixture.denied("sales", "zhangsan", "get_task", "{\"spaceId\":1,\"taskId\":22}");
        verifyNoInteractions(fixture.workflows, fixture.publish, fixture.tasks);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/mcp", "/mcp/"})
    void allUsersAndProvisioningStillRequireAssistantMembership(String path) throws Exception {
        var fixture = new Fixture(path);
        var publicFinance = member(2L, SpaceMember.ALL, 0L, "VIEWER");
        fixture.memberships.add(publicFinance);

        fixture.call("finance", "lisi", "list_my_spaces", "{}")
                .andExpect(status().isOk()).andExpect(jsonPath(SPACES + ".length()").value(1))
                .andExpect(jsonPath(SPACES + "[0].spaceId").value(2))
                .andExpect(jsonPath(SPACES + "[0].role").value("VIEWER"))
                .andExpect(jsonPath(SPACES + "[0].via").value("ALL"))
                .andExpect(jsonPath(SPACES + "[0].publicReadOnly").value(true));
        fixture.ok("finance", "lisi", "search_tables", "{\"spaceId\":2}");
        fixture.denied("sales", "lisi", "search_tables", "{\"spaceId\":2}");

        fixture.ok("finance", "new_public_user", "query_readonly", FINANCE_QUERY);
        SysUser created = fixture.users.get("new_public_user");
        assertNotNull(created);
        assertEquals("mcp", created.getAuthSource());
        assertEquals("new_public_user", created.getNickname());
        assertNull(created.getPasswordHash());
        var history = ArgumentCaptor.forClass(DataQueryHistory.class);
        verify(fixture.histories).insert(history.capture());
        assertEquals(created.getId().toString(), history.getValue().getExecutedBy());
        assertEquals("8", history.getValue().getAgentId());
        assertEquals(2L, history.getValue().getSpaceId());

        fixture.denied("sales", "new_wrong_assistant", "query_readonly", FINANCE_QUERY);
        assertTrue(fixture.users.containsKey("new_wrong_assistant"));
        fixture.memberships.remove(publicFinance);
        fixture.denied("finance", "new_private_user", "query_readonly", FINANCE_QUERY)
                .andExpect(jsonPath("$.message").value("你还不是空间 2 的成员，请联系空间管理员"));
        var privateUser = fixture.users.get("new_private_user");
        assertNotNull(privateUser);
        fixture.memberships.add(member(2L, "USER", privateUser.getId(), "VIEWER"));
        fixture.ok("finance", "new_private_user", "query_readonly", FINANCE_QUERY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/mcp", "/mcp/"})
    void authenticationAndServiceAccountOnlyCallsKeepTheirBehavior(String path) throws Exception {
        var fixture = new Fixture(path);
        fixture.memberships.add(member(2L, SpaceMember.ALL, 0L, "VIEWER"));
        fixture.call("bad", "ghost", "list_my_spaces", "{}").andExpect(status().isUnauthorized());
        assertFalse(fixture.users.containsKey("ghost"));
        fixture.call("sales", "local:admin", "list_my_spaces", "{}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("X-Agent-User-Name 格式不合法"));
        assertFalse(fixture.users.containsKey("local:admin"));
        for (String blocked : List.of("disabled_u", "deleted_u", "svc_sales"))
            fixture.denied("sales", blocked, "list_my_spaces", "{}");

        fixture.call("sales", null, "list_my_spaces", "{}")
                .andExpect(status().isOk()).andExpect(jsonPath(SPACES + ".length()").value(1))
                .andExpect(jsonPath(SPACES + "[0].spaceId").value(1))
                .andExpect(jsonPath(SPACES + "[0].role").value("VIEWER"));
        fixture.denied("sales", null, "search_tables", "{\"spaceId\":2}");
        when(fixture.tasks.listTasks(eq("orders"), isNull(), eq(50), eq(1L))).thenAnswer(call -> {
            CurrentPrincipal principal = PrincipalContextHolder.require();
            return List.of(principal.getAccountType().name() + ":" + principal.getUserId());
        });
        fixture.ok("sales", null, "list_tasks", "{\"keyword\":\"orders\",\"spaceId\":1}")
                .andExpect(jsonPath("$.result.structuredContent.result[0]").value("SERVICE:7"));
        fixture.ok("sales", "zhangsan", "list_tasks", "{\"keyword\":\"orders\",\"spaceId\":1}")
                .andExpect(jsonPath("$.result.structuredContent.result[0]").value("USER:42"));
        fixture.mvc.perform(fixture.request("sales", null, "list_tasks", "{\"keyword\":\"orders\",\"spaceId\":1}")
                        .header("X-Agent-User-Id", "999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.structuredContent.result[0]").value("SERVICE:7"));
        assertFalse(fixture.users.containsKey("999"));

        for (String args : List.of("{}", "{\"spaceId\":null}", "{\"spaceId\":0}", "{\"spaceId\":-1}",
                "{\"spaceId\":1.5}", "{\"spaceId\":\"1\"}", "{\"spaceId\":9223372036854775808}")) {
            fixture.call("sales", null, "get_workflow", args).andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.isError").value(true))
                    .andExpect(jsonPath("$.result.content[0].text")
                            .value("请先调用 odw_list_my_spaces 获取空间，并在参数中传入正整数 spaceId"));
        }
    }

    private static class Fixture {
        private final String path;
        private final MockMvc mvc;
        private final Map<String, SysUser> users = new LinkedHashMap<>();
        private final List<SpaceMember> memberships = new ArrayList<>(List.of(
                member(1L, "USER", 42L, "ADMIN"), member(2L, "USER", 42L, "DEVELOPER"),
                member(1L, "USER", 45L, "DEVELOPER"), member(1L, "SERVICE", 7L, "VIEWER"),
                member(2L, "SERVICE", 8L, "ADMIN")));
        private final WorkflowService workflows = mock(WorkflowService.class);
        private final WorkflowPublishService publish = mock(WorkflowPublishService.class);
        private final DataTaskService tasks = mock(DataTaskService.class);
        private final DataQueryHistoryMapper histories = mock(DataQueryHistoryMapper.class);
        private final DatasourceConnectionFactory factory = mock(DatasourceConnectionFactory.class);

        private Fixture(String path) throws Exception {
            this.path = path;
            var tokens = mock(ServiceAccountTokenService.class);
            when(tokens.authenticate("bad")).thenThrow(new IllegalArgumentException());
            when(tokens.authenticate("sales")).thenReturn("7");
            when(tokens.authenticate("finance")).thenReturn("8");

            users.put("zhangsan", user(42L, "zhangsan", "USER", true, 0));
            users.put("lisi", user(45L, "lisi", "USER", true, 0));
            users.put("disabled_u", user(43L, "disabled_u", "USER", false, 0));
            users.put("deleted_u", user(44L, "deleted_u", "USER", true, 1));
            users.put("svc_sales", user(7L, "svc_sales", "SERVICE", true, 0));
            AtomicLong userSeq = new AtomicLong(100);
            var sysUsers = mock(SysUserMapper.class);
            when(sysUsers.findAllByUsername(anyString())).thenAnswer(call -> users.get(call.getArgument(0)));
            when(sysUsers.insert(any(SysUser.class))).thenAnswer(call -> {
                SysUser u = call.getArgument(0);
                u.setId(userSeq.incrementAndGet());
                users.put(u.getUsername(), u);
                return 1;
            });

            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), SpaceMember.class);
            var catalog = mock(SpaceMapper.class);
            when(catalog.selectList(any())).thenReturn(List.of(space(1L, "sales"), space(2L, "finance")));
            var members = mock(SpaceMemberMapper.class);
            when(members.selectList(any())).thenAnswer(call -> {
                LambdaQueryWrapper<SpaceMember> query = call.getArgument(0);
                query.getSqlSegment();
                var params = query.getParamNameValuePairs().values();
                return memberships.stream().filter(m -> params.contains(m.getSubjectType())
                        && params.contains(m.getSubjectId())).toList();
            });
            var workflowRows = mock(DataWorkflowMapper.class);
            var sales = new DataWorkflow();
            sales.setSpaceId(1L);
            var finance = new DataWorkflow();
            finance.setSpaceId(2L);
            when(workflowRows.selectById(11L)).thenReturn(sales);
            when(workflowRows.selectById(22L)).thenReturn(finance);
            var taskRows = mock(DataTaskMapper.class);
            var financeTask = new DataTask();
            financeTask.setSpaceId(2L);
            when(taskRows.selectById(22L)).thenReturn(financeTask);
            var spaces = new SpaceAccessService(catalog, members, sysUsers, workflowRows, taskRows, null, null);
            var tables = mock(DataTableQueryService.class);
            when(tables.inspect(isNull(), isNull(), isNull(), eq(12))).thenReturn(new TableInspectionResponse());

            var mapper = new ObjectMapper();
            var sources = datasourceAccess(spaces);
            var queries = new DataQueryService(null, null, histories, mapper, sources, event -> {});
            var registry = new McpToolSchemaRegistry(mapper);
            var handlers = new McpToolHandlers(registry, mapper, tables, null, null, queries, sources,
                    null, tasks, workflows, publish, null, spaces);
            var auth = new HttpAuthenticationFilter(null, new HttpSecurityProperties(), null, null,
                    tokens, new McpUserProvisioner(sysUsers));
            mvc = MockMvcBuilders.routerFunctions(new McpServerConfiguration().mcpRoutes(registry, handlers))
                    .addFilters(auth).build();
        }

        private DatasourceSubjectAccessService datasourceAccess(SpaceAccessService spaces) throws Exception {
            var sourceRows = mock(SpaceDatasourceMapper.class);
            var accountRows = mock(SpaceDatasourceAccountMapper.class);
            var clusters = mock(DorisClusterMapper.class);
            var adapters = mock(DatasourceAdapterRegistry.class, RETURNS_DEEP_STUBS);
            var credentials = mock(PermissionCredentialCipher.class);
            var cluster = new DorisCluster();
            cluster.setId(1L);
            cluster.setSourceType("MYSQL");
            when(clusters.selectById(1L)).thenReturn(cluster);
            when(sourceRows.selectList(any())).thenAnswer(call -> {
                var source = new SpaceDatasource();
                source.setSpaceId(PrincipalContextHolder.spaceId());
                source.setClusterId(1L);
                source.setName("test-source");
                return List.of(source);
            });
            when(accountRows.slot(any(), anyString())).thenAnswer(call -> {
                SpaceDatasource source = call.getArgument(0);
                String role = call.getArgument(1);
                var account = new SpaceDatasourceAccount();
                String database = source.getSpaceId() == 1 ? "sales" : "finance";
                account.setUsername(database + "_" + ("VIEWER".equals(role) ? "ro" : role.toLowerCase(Locale.ROOT)));
                return account;
            });
            when(adapters.require("MYSQL").descriptor().getAgentEngine()).thenReturn("mysql");
            when(adapters.require("MYSQL").metadata().namespaces(any())).thenAnswer(call -> {
                String database = PrincipalContextHolder.spaceId() == 1 ? "sales" : "finance";
                return List.of(new Namespace(null, null, database));
            });

            var connection = mock(Connection.class, RETURNS_DEEP_STUBS);
            var statement = mock(Statement.class, RETURNS_DEEP_STUBS);
            when(connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY))
                    .thenReturn(statement);
            when(factory.open(eq("MYSQL"), any(), nullable(String.class), anyString(), any(), eq(true)))
                    .thenReturn(connection);
            return new DatasourceSubjectAccessService(spaces, sourceRows, accountRows, clusters, factory,
                    credentials, adapters);
        }

        private ResultActions call(String token, String user, String tool, String args) throws Exception {
            return mvc.perform(request(token, user, tool, args));
        }

        private MockHttpServletRequestBuilder request(String token, String user, String tool, String args) {
            var request = post("/api" + path).contextPath("/api")
                    .with(req -> {
                        req.setServletPath(path);
                        return req;
                    })
                    .header("Authorization", "Bearer " + token)
                    .contentType("application/json").accept("application/json", "text/event-stream")
                    .content(CALL.formatted(tool, args));
            if (user != null) request.header("X-Agent-User-Name", user);
            return request;
        }

        private ResultActions ok(String token, String user, String tool, String args) throws Exception {
            return call(token, user, tool, args).andExpect(status().isOk()).andExpect(jsonPath("$.result.isError").value(false));
        }

        private ResultActions denied(String token, String user, String tool, String args) throws Exception {
            return call(token, user, tool, args).andExpect(status().isForbidden());
        }
    }

    private static SysUser user(Long id, String username, String type, boolean enabled, int deleted) {
        var user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setAccountType(type);
        user.setRole("user");
        user.setEnabled(enabled);
        user.setDeleted(deleted);
        user.setAuthSource("local");
        user.setNickname(username);
        user.setSessionVersion(0);
        return user;
    }

    private static SpaceMember member(Long spaceId, String type, Long id, String role) {
        var member = new SpaceMember();
        member.setSpaceId(spaceId);
        member.setSubjectType(type);
        member.setSubjectId(id);
        member.setRole(role);
        return member;
    }

    private static Space space(Long id, String name) {
        var space = new Space();
        space.setId(id);
        space.setName(name);
        return space;
    }
}
