package com.onedata.portal.controller;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.config.DataAgentProperties;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.service.AgentSettingsService;
import com.onedata.portal.service.SysConfigService;
import com.onedata.portal.service.dataagent.DataAgentClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AgentSettingsControllerTest {

    @Mock
    private AgentSettingsService agentSettingsService;

    @InjectMocks
    private AgentSettingsController controller;

    @AfterEach
    void clearPrincipal() {
        PrincipalContextHolder.clear();
    }

    @Test
    void returnsBothAssistantSelectionsAndWidgetSiteId() throws Exception {
        DataAgentProperties properties = new DataAgentProperties();
        properties.setWebsiteId("custom-portal");
        SysConfigService sysConfigService = mock(SysConfigService.class);
        when(sysConfigService.get(AgentSettingsService.METADATA_AGENT_ID_KEY)).thenReturn("agent_meta");
        when(sysConfigService.get(AgentSettingsService.QUERY_AGENT_ID_KEY)).thenReturn("agent_query");
        AgentSettingsService service = new AgentSettingsService(
                sysConfigService, mock(DataAgentClient.class), properties);

        MockMvc mockMvc =
                MockMvcBuilders.standaloneSetup(new AgentSettingsController(service))
                        .setControllerAdvice(new GlobalExceptionHandler())
                        .build();

        mockMvc.perform(get("/v1/settings/agent"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.metadataAgentId").value("agent_meta"))
                .andExpect(jsonPath("$.data.queryAgentId").value("agent_query"))
                .andExpect(jsonPath("$.data.widgetSiteId").value("custom-portal"));
    }

    @Test
    void delegatesUpdateWithCurrentUsername() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "alice", "admin", "local"));
        Map<String, String> body = Collections.singletonMap("queryAgentId", "agent_query");
        when(agentSettingsService.updateSettings(eq(body), eq("alice")))
                .thenReturn(Map.of("queryAgentId", "agent_query", "metadataAgentId", ""));

        Map<String, String> updated = controller.updateSettings(body).getData();

        assertEquals("agent_query", updated.get("queryAgentId"));
        verify(agentSettingsService).updateSettings(body, "alice");
    }

    @Test
    void returnsHttp400WithMessageWhenAssistantNotFound() throws Exception {
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "admin", "admin", "local"));
        when(agentSettingsService.updateSettings(
                        eq(Map.of("queryAgentId", "wrong_id")), eq("admin")))
                .thenThrow(new BusinessException("助手 ID 不存在：wrong_id"));

        MockMvc mockMvc =
                MockMvcBuilders.standaloneSetup(controller)
                        .setControllerAdvice(new GlobalExceptionHandler())
                        .build();

        mockMvc.perform(
                        put("/v1/settings/agent")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"queryAgentId\":\"wrong_id\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("助手 ID 不存在：wrong_id"));
    }

    @Test
    void returnsHttp400WithMessageWhenDataAgentUnreachable() throws Exception {
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "admin", "admin", "local"));
        String message = "无法连接 DataAgent 服务，请确认服务已启动并检查 ODW_DATAAGENT_BASE_URL 配置";
        when(agentSettingsService.updateSettings(
                        eq(Map.of("metadataAgentId", "agent_default")), eq("admin")))
                .thenThrow(new BusinessException(message));

        MockMvc mockMvc =
                MockMvcBuilders.standaloneSetup(controller)
                        .setControllerAdvice(new GlobalExceptionHandler())
                        .build();

        mockMvc.perform(
                        put("/v1/settings/agent")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"metadataAgentId\":\"agent_default\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(message));
    }
}
