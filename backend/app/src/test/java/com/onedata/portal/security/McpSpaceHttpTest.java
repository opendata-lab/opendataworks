package com.onedata.portal.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.user.McpUserProvisioner;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.portal.controller.SqlTableMatcherController;
import com.onedata.portal.dto.SqlTableMatchRequest;
import com.onedata.portal.dto.TableInspectionResponse;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.mcp.*;
import com.onedata.portal.service.McpToolAccessService;
import com.onedata.portal.service.*;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import com.onedata.portal.service.datasource.core.DatasourceConnectionFactory;
import com.onedata.portal.service.datasource.model.Namespace;
import com.onedata.portal.service.lineage.LineageConsistencyProperties;
import com.onedata.portal.service.lineage.TaskLineageConsistencyChecker;
import com.onedata.portal.service.lineage.TaskLineageWriteService;
import com.onedata.portal.service.permission.PermissionCredentialCipher;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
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
    private static final String SQL_TASK = """
            {"spaceId":1,"task":{"taskName":"load-orders","dolphinNodeType":"SQL",
             "datasourceName":"test-source","taskSql":"INSERT INTO sales.orders SELECT * FROM finance.payroll"},
             "inputTableIds":%s,"outputTableIds":%s}
            """;
    private static final long PAYROLL_ID = 99001L;
    private static final long ORDERS_ID = 101L;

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
    void serviceAccountToolSelectionFiltersListAndCallsEvenWhenDelegating(String path) throws Exception {
        var fixture = new Fixture(path);
        // 默认全部：升级后的账号看到全部工具
        var full = new ObjectMapper().readTree(fixture.list("sales").andExpect(status().isOk())
                .andExpect(jsonPath("$.result.tools.length()").value(24)).andReturn().getResponse().getContentAsByteArray());

        // 平台管理员把 sales 助手设成「全部只读」
        var registry = new McpToolSchemaRegistry(new ObjectMapper());
        List<String> readOnly = new ArrayList<>();
        Set<String> known = new HashSet<>();
        registry.tools().forEach(t -> {
            known.add(t.path("name").asText());
            if (t.path("readOnly").asBoolean()) readOnly.add(t.path("name").asText());
        });
        var saved = fixture.toolAccess.save(7L, new McpToolAccessService.Selection(false, readOnly), known);
        fixture.users.get("svc_sales").setMcpTools(new ObjectMapper().writeValueAsString(saved.tools()));

        fixture.list("sales").andExpect(status().isOk()).andExpect(jsonPath("$.result.tools.length()").value(14))
                .andExpect(jsonPath("$.result.tools[?(@.name == 'odw_create_table')]").isEmpty())
                .andExpect(jsonPath("$.id").value(5));
        // 过滤后的每个工具和 SDK 自己输出的完全一样（字段、注解、入参结构）
        var filtered = new ObjectMapper().readTree(fixture.list("sales").andReturn().getResponse().getContentAsByteArray());
        for (var tool : filtered.at("/result/tools")) {
            var original = java.util.stream.StreamSupport.stream(full.at("/result/tools").spliterator(), false)
                    .filter(t -> t.path("name").equals(tool.path("name"))).findFirst().orElseThrow();
            assertEquals(original, tool, tool.path("name").asText());
        }
        assertEquals(full.path("jsonrpc"), filtered.path("jsonrpc"));
        // 代用户调用时按 Token 所属的服务账号判断，zhangsan 在空间 1 的角色不影响
        fixture.denied("sales", "zhangsan", "create_task", "{\"spaceId\":1}")
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("未开通工具 odw_create_task")));
        fixture.ok("sales", "zhangsan", "search_tables", "{\"spaceId\":1}");
        // 其他服务账号不受影响
        fixture.list("finance").andExpect(jsonPath("$.result.tools.length()").value(24));

        // 只留必需工具也能保存，且必需工具不会被去掉
        var minimal = fixture.toolAccess.save(7L, new McpToolAccessService.Selection(false, List.of()), known);
        assertEquals(List.of(McpToolAccessService.ALWAYS), minimal.tools());
        assertThrows(IllegalArgumentException.class, () -> fixture.toolAccess.save(7L,
                new McpToolAccessService.Selection(false, List.of("odw_not_a_tool")), known));
        assertThrows(IllegalArgumentException.class, () -> fixture.toolAccess.save(42L,
                new McpToolAccessService.Selection(true, List.of()), known), "普通用户不能设工具权限");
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

    @Test
    void developerAssistantRejectsHiddenCreateAndPartialUpdateLineageBeforeWriting() throws Exception {
        var fixture = new Fixture("/mcp", true);
        fixture.salesDeveloper();
        String update = """
                {"spaceId":1,"taskId":12,"task":{"taskName":"renamed"},"%s":[%d]}
                """;
        String visible = "[101]";
        String hidden = "[101,99001]";
        for (String args : List.of(SQL_TASK.formatted(hidden, visible), SQL_TASK.formatted(visible, hidden))) {
            assertEquals("403 任务血缘包含不存在或不可见的表", fixture.toolError("create_task", args));
        }
        for (String side : List.of("inputTableIds", "outputTableIds")) {
            assertEquals("403 任务血缘包含不存在或不可见的表",
                    fixture.toolError("update_task", update.formatted(side, PAYROLL_ID)));
        }
        fixture.verifyNoTaskWrites();

        fixture.ok("sales", "zhangsan", "create_task", SQL_TASK.formatted(visible, visible));
        fixture.ok("sales", "zhangsan", "update_task", update.formatted("inputTableIds", ORDERS_ID));
        var lineage = ArgumentCaptor.forClass(DataLineage.class);
        var relations = ArgumentCaptor.forClass(TableTaskRelation.class);
        verify(fixture.lineageRows, times(4)).insert(lineage.capture());
        verify(fixture.tableRelations, times(4)).insert(relations.capture());
        assertEquals(List.of(ORDERS_ID, ORDERS_ID), lineage.getAllValues().stream()
                .map(DataLineage::getDownstreamTableId).filter(Objects::nonNull).toList());
        assertTrue(relations.getAllValues().stream().allMatch(row -> ORDERS_ID == row.getTableId()));
        verify(fixture.factory, atLeastOnce()).open(eq("MYSQL"), any(), isNull(), eq("sales_developer"), any(), eq(true));
    }

    @Test
    void publishPreviewAndStrictSaveTreatHiddenSqlReferencesAsUnmatched() throws Exception {
        var fixture = new Fixture("/mcp", true);
        var preview = fixture.ok("sales", "zhangsan", "preview_publish", "{\"spaceId\":1,\"workflowId\":11}")
                .andReturn().getResponse().getContentAsString();
        assertTrue(preview.contains("LINEAGE_SQL_UNRESOLVED"), preview);
        assertTrue(preview.contains("finance.payroll"), preview);
        assertFalse(preview.contains(Long.toString(PAYROLL_ID)), preview);

        fixture.salesDeveloper();
        fixture.ok("sales", "zhangsan", "create_task", SQL_TASK.formatted("[]", "[101]"));

        var request = new SqlTableMatchRequest();
        request.setSql("SELECT * FROM finance.payroll");
        var controller = new SqlTableMatcherController(fixture.tableService, fixture.matcher, fixture.sources);
        var portal = new CurrentPrincipal("42", "zhangsan", "user", "local");
        PrincipalContextHolder.runWith(portal, () -> {
            fixture.spaces.bind(1L);
            var match = controller.analyze(request).getData().getInputRefs().get(0);
            assertEquals("unmatched", match.getMatchStatus());
            assertNull(match.getChosenTable());
            assertTrue(match.getCandidates().isEmpty());
            return null;
        });
        var task = fixture.taskRows.selectById(12L);
        String unrestricted = fixture.checker.findHighConfidenceGap(task, List.of(), List.of(ORDERS_ID)).describe();
        assertTrue(unrestricted.contains("finance.payroll(id=" + PAYROLL_ID + ")"), unrestricted);
        var admin = new CurrentPrincipal("42", "zhangsan", "admin", "local");
        assertEquals(unrestricted, PrincipalContextHolder.runWith(admin, () -> {
            fixture.spaces.bind(1L);
            return fixture.checker.findHighConfidenceGap(task, List.of(), List.of(ORDERS_ID)).describe();
        }));
    }

    @Test
    void seaTunnelRejectsHiddenTablesLikeAbsentTablesAndHidesStoredConfig() throws Exception {
        var fixture = new Fixture("/mcp", true);
        fixture.salesAdmin(); // sync nodes are space-admin only
        String create = """
                {"spaceId":1,"task":{"taskName":"sync-orders","dolphinNodeType":"SEATUNNEL",
                "syncConfig":{"source":{"datasource":"test-source","table":"finance.payroll"},
                "target":{"datasource":"doris-source","table":"sales.orders","writeMode":"append"}}}}
                """;
        when(fixture.tableRows.selectList(any())).thenReturn(List.of(fixture.payroll));
        String hidden = fixture.toolError("create_task", create);
        when(fixture.tableRows.selectList(any())).thenReturn(List.of());
        assertEquals(fixture.toolError("create_task", create), hidden);
        assertTrue(hidden.contains("不存在或未采集"), hidden);
        fixture.verifyNoTaskWrites();

        var task = new DataTask();
        task.setId(13L);
        task.setSpaceId(1L);
        task.setDolphinNodeType("SEATUNNEL");
        task.setSyncConfigJson("""
                {"source":{"tableId":99001},"target":{"tableId":101},
                 "columns":[{"source":"salary","target":"amount"}]}
                """);
        when(fixture.taskRows.selectById(13L)).thenReturn(task);
        var response = fixture.ok("sales", "zhangsan", "get_task", "{\"spaceId\":1,\"taskId\":13}")
                .andExpect(jsonPath("$.result.structuredContent.syncConfig").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertFalse(response.contains("payroll"), response);
        assertFalse(response.contains("salary"), response);
        verifyNoInteractions(fixture.fieldRows);
    }

    @Test
    void ddlNameLookupReturnsSameErrorForInvisibleAndAbsentCatalogRows() throws Exception {
        var fixture = new Fixture("/mcp", true);
        String args = "{\"spaceId\":1,\"database\":\"finance\",\"table\":\"payroll\"}";
        when(fixture.tableRows.selectList(any())).thenReturn(List.of(fixture.payroll));
        String hidden = fixture.toolError("get_table_ddl", args);
        when(fixture.tableRows.selectList(any())).thenReturn(List.of());
        assertEquals(fixture.toolError("get_table_ddl", args), hidden);
        assertTrue(hidden.contains("当前空间未找到可见的数据库"), hidden);
    }

    @Test
    void seaTunnelRequiresVisibleColumnsBeforeBuildingMappings() throws Exception {
        var fixture = new Fixture("/mcp", true);
        fixture.salesAdmin(); // sync nodes are space-admin only
        var source = table(ORDERS_ID, "sales", "orders");
        var target = table(102L, "sales", "order_copy");
        target.setClusterId(2L);
        target.setTableModel("UNIQUE");
        when(fixture.tableRows.selectList(any())).thenReturn(List.of(source), List.of(target));
        var visible = new DataField();
        visible.setFieldName("id");
        var hidden = new DataField();
        hidden.setFieldName("internal_notes");
        when(fixture.fieldRows.selectList(any())).thenReturn(List.of(visible, hidden), List.of(visible));
        String error = fixture.toolError("create_task", """
                {"spaceId":1,"task":{"taskName":"sync-orders","dolphinNodeType":"SEATUNNEL",
                "syncConfig":{"source":{"datasource":"test-source","table":"sales.orders"},
                "target":{"datasource":"doris-source","table":"sales.order_copy","writeMode":"append"}}}}
                """);
        assertEquals("403 无权查看", error);
        fixture.verifyNoTaskWrites();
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
        private final DataTaskMapper taskRows = mock(DataTaskMapper.class);
        private final DataTableMapper tableRows = mock(DataTableMapper.class);
        private final DataFieldMapper fieldRows = mock(DataFieldMapper.class);
        private final DataLineageMapper lineageRows = mock(DataLineageMapper.class);
        private final TableTaskRelationMapper tableRelations = mock(TableTaskRelationMapper.class);
        private final SpaceDatasourceMapper sourceRows = mock(SpaceDatasourceMapper.class);
        private final DorisClusterMapper clusters = mock(DorisClusterMapper.class);
        private final DatasourceAdapterRegistry adapters = mock(DatasourceAdapterRegistry.class, RETURNS_DEEP_STUBS);
        private final SpaceAccessService spaces;
        private final DatasourceSubjectAccessService sources;
        private final DataTable payroll = table(PAYROLL_ID, "finance", "payroll");
        private DataTableService tableService;
        private SqlTableMatcherService matcher;
        private McpToolAccessService toolAccess;
        private TaskLineageConsistencyChecker checker;

        private Fixture(String path) throws Exception {
            this(path, false);
        }

        private Fixture(String path, boolean testTableResolution) throws Exception {
            this.path = path;
            if (testTableResolution) {
                memberships.stream().filter(row -> row.getSpaceId() == 2L && row.getSubjectId() == 42L)
                        .findFirst().orElseThrow().setRole("ADMIN");
            }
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
            when(sysUsers.selectById(anyLong())).thenAnswer(call -> users.values().stream()
                    .filter(u -> u.getId().equals(call.getArgument(0))).findFirst().orElse(null));
            toolAccess = new McpToolAccessService(sysUsers, new ObjectMapper());
            when(sysUsers.findAllByUsername(anyString())).thenAnswer(call -> users.get(call.getArgument(0)));
            when(sysUsers.insert(any(SysUser.class))).thenAnswer(call -> {
                SysUser u = call.getArgument(0);
                u.setId(userSeq.incrementAndGet());
                users.put(u.getUsername(), u);
                return 1;
            });

            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), SpaceMember.class);
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), SysUser.class);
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
            sales.setId(11L);
            sales.setSpaceId(1L);
            var finance = new DataWorkflow();
            finance.setSpaceId(2L);
            when(workflowRows.selectById(11L)).thenReturn(sales);
            when(workflowRows.selectById(22L)).thenReturn(finance);
            var financeTask = new DataTask();
            financeTask.setSpaceId(2L);
            when(taskRows.selectById(22L)).thenReturn(financeTask);
            spaces = new SpaceAccessService(catalog, members, sysUsers, workflowRows, taskRows, null, null);
            var tables = mock(DataTableQueryService.class);
            when(tables.inspect(isNull(), isNull(), isNull(), eq(12))).thenReturn(new TableInspectionResponse());

            var mapper = new ObjectMapper();
            sources = datasourceAccess(testTableResolution);
            var queries = new DataQueryService(null, null, histories, mapper, sources, event -> {});
            var registry = new McpToolSchemaRegistry(mapper);
            var handlers = testTableResolution ? tableResolutionHandlers(registry, mapper, workflowRows, queries)
                    : new McpToolHandlers(registry, mapper, tables, null, null, queries, sources,
                            null, tasks, workflows, publish, null, spaces);
            var auth = new HttpAuthenticationFilter(null, new HttpSecurityProperties(), null, null,
                    tokens, new McpUserProvisioner(sysUsers));
            mvc = MockMvcBuilders.routerFunctions(new McpServerConfiguration().mcpRoutes(registry, handlers, toolAccess))
                    .addFilters(auth).build();
        }

        private DatasourceSubjectAccessService datasourceAccess(boolean testTableResolution) throws Exception {
            var accountRows = mock(SpaceDatasourceAccountMapper.class);
            var credentials = mock(PermissionCredentialCipher.class);
            var cluster = new DorisCluster();
            cluster.setId(1L);
            cluster.setSourceType("MYSQL");
            when(clusters.selectById(1L)).thenReturn(cluster);
            when(sourceRows.selectList(any())).thenAnswer(call -> {
                var source = new SpaceDatasource();
                source.setId(1L);
                source.setSpaceId(PrincipalContextHolder.spaceId());
                source.setClusterId(1L);
                source.setName("test-source");
                source.setConnectionOptions(Map.of("syncUsername", "worker"));
                if (!testTableResolution) return List.of(source);
                var dorisSource = new SpaceDatasource();
                dorisSource.setSpaceId(source.getSpaceId());
                dorisSource.setClusterId(2L);
                dorisSource.setName("doris-source");
                dorisSource.setConnectionOptions(source.getConnectionOptions());
                return List.of(source, dorisSource);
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
            when(adapters.require("MYSQL").metadata().visibleColumns(any())).thenAnswer(call ->
                    PrincipalContextHolder.spaceId() == 1L ? Map.of("sales\0orders", Set.of("id"))
                            : Map.of("finance\0payroll", Set.of("salary")));

            var connection = mock(Connection.class, RETURNS_DEEP_STUBS);
            var statement = mock(Statement.class, RETURNS_DEEP_STUBS);
            when(connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY))
                    .thenReturn(statement);
            when(factory.open(anyString(), any(), nullable(String.class), anyString(), any(), eq(true)))
                    .thenReturn(connection);
            when(adapters.require("DORIS").metadata().visibleColumns(any()))
                    .thenReturn(Map.of("sales\0order_copy", Set.of("id")));
            return new DatasourceSubjectAccessService(spaces, sourceRows, accountRows, clusters, factory,
                    credentials, adapters);
        }

        private McpToolHandlers tableResolutionHandlers(McpToolSchemaRegistry registry, ObjectMapper mapper,
                DataWorkflowMapper workflowRows, DataQueryService queries) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), DataTask.class);
            var orders = table(ORDERS_ID, "sales", "orders");
            when(tableRows.selectById(PAYROLL_ID)).thenReturn(payroll);
            when(tableRows.selectById(ORDERS_ID)).thenReturn(orders);
            when(tableRows.selectBatchIds(anyCollection())).thenAnswer(call -> {
                Collection<Long> ids = call.getArgument(0);
                return List.of(payroll, orders).stream().filter(row -> ids.contains(row.getId())).toList();
            });
            when(tableRows.selectActiveByDbAndTable("finance", "payroll")).thenReturn(List.of(payroll));
            when(tableRows.selectActiveByDbAndTable("sales", "orders")).thenReturn(List.of(orders));

            var sqlTask = new DataTask();
            sqlTask.setId(12L);
            sqlTask.setSpaceId(1L);
            sqlTask.setSpaceDatasourceId(1L);
            sqlTask.setTaskName("load-orders");
            sqlTask.setDolphinNodeType("SQL");
            sqlTask.setTaskSql("INSERT INTO sales.orders SELECT * FROM finance.payroll");
            when(taskRows.selectById(12L)).thenReturn(sqlTask);
            when(taskRows.selectOne(any())).thenAnswer(call -> {
                LambdaQueryWrapper<DataTask> query = call.getArgument(0);
                return query.getSqlSegment().contains("FOR UPDATE") ? sqlTask : null;
            });
            when(taskRows.selectBatchIds(List.of(12L))).thenReturn(List.of(sqlTask));
            when(taskRows.insert(any(DataTask.class))).thenAnswer(call -> {
                call.<DataTask>getArgument(0).setId(20L);
                return 1;
            });

            var workflowLinks = mock(WorkflowTaskRelationMapper.class);
            var link = new WorkflowTaskRelation();
            link.setWorkflowId(11L);
            link.setTaskId(12L);
            when(workflowLinks.selectList(any())).thenReturn(List.of(link));
            var output = new DataLineage();
            output.setDownstreamTableId(ORDERS_ID);
            when(lineageRows.selectList(any())).thenReturn(List.of(output));

            var sqlSource = new SpaceDatasource();
            sqlSource.setId(1L);
            sqlSource.setClusterId(1L);
            sqlSource.setSpaceId(1L);
            when(sourceRows.selectOne(any())).thenReturn(sqlSource);
            when(sourceRows.selectById(1L)).thenReturn(sqlSource);
            var dorisEndpoint = new DorisCluster();
            dorisEndpoint.setId(2L);
            dorisEndpoint.setSourceType("DORIS");
            when(clusters.selectById(2L)).thenReturn(dorisEndpoint);

            var writer = new TaskLineageWriteService(lineageRows, tableRelations, workflowLinks, workflows);
            var clusterService = new DorisClusterService(clusters, tableRows, adapters, sources);
            tableService = new DataTableService(spaces, null, null, null, null, tableRows, fieldRows,
                    tableRelations, taskRows, null, lineageRows, clusters, null, adapters, null, writer, sources, null);
            matcher = new SqlTableMatcherService(tableRows, clusters, writer);
            checker = new TaskLineageConsistencyChecker(matcher, taskRows, workflowRows, tableRelations,
                    workflowLinks, new LineageConsistencyProperties(), mapper, tableService);
            var sync = new BatchSyncConfigService(clusterService, tableRows, fieldRows, adapters, mapper, tableService);
            var realTasks = new DataTaskService(spaces, taskRows, mock(DataTaskIdentityArchiver.class), lineageRows,
                    null, tableRelations, workflowLinks, workflowRows, null, queries, clusterService,
                    workflows, writer, checker, sync, tableService,
                    new com.onedata.portal.service.WorkflowTableWriterGuard(workflowRows, tableRelations), mapper);
            ReflectionTestUtils.setField(realTasks, "spaceDatasourceMapper", sourceRows);
            ReflectionTestUtils.setField(realTasks, "dorisClusterMapper", clusters);
            var realTables = new DataTableQueryService(tableService, null, null, null, null,
                    adapters, tableRows, fieldRows, clusters, null, sources, null);
            var realPublish = new WorkflowPublishService(spaces, null, null, workflowRows, taskRows, workflowLinks,
                    tableRelations, null, new WorkflowRuntimeDiffService(mapper), mock(WorkflowDeployService.class),
                    null, workflows, null, null, checker, writer, null, mapper);
            return new McpToolHandlers(registry, mapper, realTables, null, null, queries, sources,
                    null, realTasks, workflows, realPublish, null, spaces);
        }

        private void salesDeveloper() {
            memberships.removeIf(row -> "SERVICE".equals(row.getSubjectType()) && row.getSubjectId() == 7L);
            memberships.add(member(1L, "SERVICE", 7L, "DEVELOPER"));
        }

        private void salesAdmin() {
            memberships.removeIf(row -> "SERVICE".equals(row.getSubjectType()) && row.getSubjectId() == 7L);
            memberships.add(member(1L, "SERVICE", 7L, "ADMIN"));
        }

        private String toolError(String tool, String args) throws Exception {
            var result = call("sales", "zhangsan", tool, args)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.result.isError").value(true)).andReturn();
            return new ObjectMapper().readTree(result.getResponse().getContentAsByteArray())
                    .at("/result/content/0/text").asText();
        }

        private void verifyNoTaskWrites() {
            verify(taskRows, never()).insert(any(DataTask.class));
            verify(taskRows, never()).updateById(any(DataTask.class));
            verify(lineageRows, never()).insert(any(DataLineage.class));
            verify(lineageRows, never()).delete(any());
            verify(tableRelations, never()).insert(any(TableTaskRelation.class));
            verify(tableRelations, never()).hardDeleteByTaskId(any());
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

        private ResultActions list(String token) throws Exception {
            return mvc.perform(post("/api" + path).contextPath("/api")
                    .with(req -> {
                        req.setServletPath(path);
                        return req;
                    })
                    .header("Authorization", "Bearer " + token)
                    .contentType("application/json").accept("application/json", "text/event-stream")
                    .content("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/list\",\"params\":{}}"));
        }

        private ResultActions ok(String token, String user, String tool, String args) throws Exception {
            return call(token, user, tool, args).andExpect(status().isOk()).andExpect(result -> {
                var body = new ObjectMapper().readTree(result.getResponse().getContentAsByteArray());
                assertEquals(BooleanNode.FALSE, body.at("/result/isError"), body::toString);
            });
        }

        private ResultActions denied(String token, String user, String tool, String args) throws Exception {
            return call(token, user, tool, args).andExpect(status().isForbidden());
        }
    }

    private static DataTable table(long id, String database, String name) {
        var table = new DataTable();
        table.setId(id);
        table.setClusterId(1L);
        table.setDbName(database);
        table.setTableName(name);
        table.setIsSynced(1);
        return table;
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
