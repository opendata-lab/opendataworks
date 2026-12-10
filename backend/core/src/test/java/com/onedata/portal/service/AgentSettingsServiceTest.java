package com.onedata.portal.service;

import com.onedata.portal.config.DataAgentProperties;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.service.dataagent.DataAgentClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AgentSettingsServiceTest {

    @Mock
    private SysConfigService sysConfigService;

    @Mock
    private DataAgentClient dataAgentClient;

    private DataAgentProperties dataAgentProperties;

    private AgentSettingsService service;

    @BeforeEach
    void setUp() {
        dataAgentProperties = new DataAgentProperties();
        service = new AgentSettingsService(sysConfigService, dataAgentClient, dataAgentProperties);
    }

    @Test
    void returnsBothAssistantSelectionsAndWidgetSiteIdFromProperties() {
        dataAgentProperties.setWebsiteId("  custom-portal-site  ");
        when(sysConfigService.get(AgentSettingsService.METADATA_AGENT_ID_KEY)).thenReturn("agent_meta");
        when(sysConfigService.get(AgentSettingsService.QUERY_AGENT_ID_KEY)).thenReturn("agent_query");

        Map<String, String> settings = service.getSettings();

        assertEquals("agent_meta", settings.get("metadataAgentId"));
        assertEquals("agent_query", settings.get("queryAgentId"));
        assertEquals("custom-portal-site", settings.get("widgetSiteId"));
    }

    @Test
    void returnsEmptyWidgetSiteIdWhenPropertyBlankOrNull() {
        dataAgentProperties.setWebsiteId("   ");
        when(sysConfigService.get(AgentSettingsService.METADATA_AGENT_ID_KEY)).thenReturn("");
        when(sysConfigService.get(AgentSettingsService.QUERY_AGENT_ID_KEY)).thenReturn("");

        assertEquals("", service.getSettings().get("widgetSiteId"));

        dataAgentProperties.setWebsiteId(null);
        assertEquals("", service.getSettings().get("widgetSiteId"));
    }

    @Test
    void ignoresReadOnlyWidgetSiteIdOnUpdate() {
        dataAgentProperties.setWebsiteId("configured-site");
        when(sysConfigService.get(AgentSettingsService.METADATA_AGENT_ID_KEY)).thenReturn("");
        when(sysConfigService.get(AgentSettingsService.QUERY_AGENT_ID_KEY)).thenReturn("");

        Map<String, String> updated =
                service.updateSettings(Collections.singletonMap("widgetSiteId", "spoofed-site"), "admin");

        verifyNoInteractions(dataAgentClient);
        verify(sysConfigService, never()).set(anyString(), anyString(), anyString());
        assertEquals("configured-site", updated.get("widgetSiteId"));
    }

    @Test
    void savesAfterDataAgentConfirmsAssistantExists() {
        when(dataAgentClient.lookupAssistant("agent_query", "admin"))
                .thenReturn(DataAgentClient.AssistantLookupResult.found());
        when(sysConfigService.get(AgentSettingsService.QUERY_AGENT_ID_KEY)).thenReturn("agent_query");
        when(sysConfigService.get(AgentSettingsService.METADATA_AGENT_ID_KEY)).thenReturn("");

        Map<String, String> updated =
                service.updateSettings(Collections.singletonMap("queryAgentId", "  agent_query  "), "admin");

        verify(dataAgentClient, times(1)).lookupAssistant("agent_query", "admin");
        verify(sysConfigService)
                .set(eq(AgentSettingsService.QUERY_AGENT_ID_KEY), eq("agent_query"), anyString());
        verify(sysConfigService, never())
                .set(eq(AgentSettingsService.METADATA_AGENT_ID_KEY), anyString(), anyString());
        assertEquals("agent_query", updated.get("queryAgentId"));
    }

    @Test
    void rejectsAndSavesNothingWhenAssistantNotFound() {
        when(dataAgentClient.lookupAssistant("wrong_id", "admin"))
                .thenReturn(DataAgentClient.AssistantLookupResult.notFound());

        BusinessException ex =
                assertThrows(
                        BusinessException.class,
                        () ->
                                service.updateSettings(
                                        Collections.singletonMap("queryAgentId", "wrong_id"), "admin"));

        assertEquals("助手 ID 不存在：wrong_id", ex.getMessage());
        verify(sysConfigService, never()).set(anyString(), anyString(), anyString());
    }

    @Test
    void rejectsAndSavesNothingWhenDataAgentUnreachable() {
        String unreachableMessage = "无法连接 DataAgent 服务，请确认服务已启动并检查 ODW_DATAAGENT_BASE_URL 配置";
        when(dataAgentClient.lookupAssistant("agent_default", "admin"))
                .thenReturn(DataAgentClient.AssistantLookupResult.unreachable(unreachableMessage));

        BusinessException ex =
                assertThrows(
                        BusinessException.class,
                        () ->
                                service.updateSettings(
                                        Collections.singletonMap("metadataAgentId", "agent_default"),
                                        "admin"));

        assertEquals(unreachableMessage, ex.getMessage());
        verify(sysConfigService, never()).set(anyString(), anyString(), anyString());
    }

    @Test
    void checksIdenticalAssistantIdOnlyOnceWhenBothFieldsMatch() {
        when(dataAgentClient.lookupAssistant("agent_default", "admin"))
                .thenReturn(DataAgentClient.AssistantLookupResult.found());
        when(sysConfigService.get(AgentSettingsService.QUERY_AGENT_ID_KEY)).thenReturn("agent_default");
        when(sysConfigService.get(AgentSettingsService.METADATA_AGENT_ID_KEY)).thenReturn("agent_default");

        Map<String, String> body = new LinkedHashMap<>();
        body.put("queryAgentId", "agent_default");
        body.put("metadataAgentId", "agent_default");
        service.updateSettings(body, "admin");

        verify(dataAgentClient, times(1)).lookupAssistant("agent_default", "admin");
        verify(sysConfigService)
                .set(eq(AgentSettingsService.QUERY_AGENT_ID_KEY), eq("agent_default"), anyString());
        verify(sysConfigService)
                .set(eq(AgentSettingsService.METADATA_AGENT_ID_KEY), eq("agent_default"), anyString());
    }

    @Test
    void writesNothingWhenSecondAssistantFailsValidation() {
        when(dataAgentClient.lookupAssistant("agent_ok", "admin"))
                .thenReturn(DataAgentClient.AssistantLookupResult.found());
        when(dataAgentClient.lookupAssistant("agent_bad", "admin"))
                .thenReturn(DataAgentClient.AssistantLookupResult.notFound());

        Map<String, String> body = new LinkedHashMap<>();
        body.put("queryAgentId", "agent_ok");
        body.put("metadataAgentId", "agent_bad");

        BusinessException ex =
                assertThrows(BusinessException.class, () -> service.updateSettings(body, "admin"));

        assertEquals("助手 ID 不存在：agent_bad", ex.getMessage());
        verify(sysConfigService, never()).set(anyString(), anyString(), anyString());
    }

    @Test
    void allowsClearingFieldWithoutCallingDataAgent() {
        Map<String, String> body = new HashMap<>();
        body.put("metadataAgentId", "   ");

        service.updateSettings(body, "admin");

        verifyNoInteractions(dataAgentClient);
        verify(sysConfigService)
                .set(eq(AgentSettingsService.METADATA_AGENT_ID_KEY), eq(""), anyString());
        verify(sysConfigService, never())
                .set(eq(AgentSettingsService.QUERY_AGENT_ID_KEY), anyString(), anyString());
    }
}
