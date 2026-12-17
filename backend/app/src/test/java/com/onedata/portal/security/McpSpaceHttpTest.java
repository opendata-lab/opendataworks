package com.onedata.portal.security;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.mcp.*;
import com.onedata.portal.service.*;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class McpSpaceHttpTest {
    @ParameterizedTest
    @ValueSource(strings = {"/mcp", "/mcp/"})
    void tokenDeterminesScopeBeforeTheSdkAndAllowedBodySurvives(String path) throws Exception {
        var tokens = mock(ServiceAccountTokenService.class);
        when(tokens.authenticate("bad")).thenThrow(new IllegalArgumentException());
        when(tokens.authenticate("valid")).thenReturn("7");
        var auth = new HttpAuthenticationFilter(null, new HttpSecurityProperties(), null, null, tokens);
        var catalog = mock(SpaceMapper.class);
        var members = mock(SpaceMemberMapper.class);
        var rows = mock(DataWorkflowMapper.class);
        var workflow = new DataWorkflow();
        workflow.setSpaceId(2L);
        when(rows.selectById(42L)).thenReturn(workflow);
        var member = new SpaceMember();
        member.setSpaceId(1L);
        member.setRole("DEVELOPER");
        when(members.selectList(any())).thenReturn(List.of(member));
        var access = new SpaceAccessService(catalog, members, null, rows, null, null);
        var publish = mock(WorkflowPublishService.class);
        var workflows = mock(WorkflowService.class);
        var tasks = mock(DataTaskService.class);
        when(tasks.listTasks("orders", null, 50, 1L)).thenReturn(List.of("allowed"));
        var mapper = new ObjectMapper();
        var registry = new McpToolSchemaRegistry(mapper);
        var handlers = new McpToolHandlers(registry, mapper, null, null, null, null, null, null,
                tasks, workflows, publish, null, access, null);
        var mvc = MockMvcBuilders.routerFunctions(new McpServerConfiguration().mcpRoutes(registry, handlers))
                .addFilters(auth).build();
        org.springframework.test.web.servlet.request.RequestPostProcessor servlet = req -> {
            req.setServletPath(path);
            return req;
        };
        String call = """
                {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"odw_%s","arguments":%s}}
                """;
        mvc.perform(post(path).with(servlet).header("Authorization", "Bearer bad")
                .contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        for (String tool : List.of("get_workflow", "publish_workflow")) {
            String args = tool.equals("get_workflow") ? "{\"spaceId\":1,\"workflowId\":42}" : "{\"spaceId\":1,\"workflowId\":42,\"operation\":\"deploy\"}";
            mvc.perform(post(path).with(servlet).header("Authorization", "Bearer valid")
                    .header("X-Agent-User-Id", "local:admin").contentType("application/json")
                    .content(call.formatted(tool, args))).andExpect(status().isForbidden());
        }
        mvc.perform(post(path).with(servlet).header("Authorization", "Bearer valid")
                .header("X-Agent-User-Id", "admin").contentType("application/json")
                .content(call.formatted("search_tables", "{\"spaceId\":2}")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("你还不是空间 2 的成员，请联系空间管理员"));
        verifyNoInteractions(publish, workflows);
        mvc.perform(post(path).with(servlet).header("Authorization", "Bearer valid")
                .contentType("application/json").accept("application/json", "text/event-stream")
                .content(call.formatted("list_tasks", "{\"keyword\":\"orders\",\"spaceId\":1}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.isError").value(false));
        verify(tasks).listTasks("orders", null, 50, 1L);
    }
}
