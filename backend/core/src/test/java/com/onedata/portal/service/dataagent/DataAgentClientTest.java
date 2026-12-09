package com.onedata.portal.service.dataagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.config.DataAgentProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class DataAgentClientTest {

    private DataAgentProperties properties;
    private MockRestServiceServer server;
    private DataAgentClient client;

    @BeforeEach
    void setUp() {
        properties = new DataAgentProperties();
        properties.setBaseUrl("http://dataagent.internal:8900/");
        properties.setWebsiteId("opendataworks-portal");

        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new DataAgentClient(properties, new ObjectMapper(), builder.build());
    }

    @Test
    void returnsFoundWhenDataAgentReturnsMatchingAgent() {
        server.expect(requestTo("http://dataagent.internal:8900/api/v1/dataagent/agents/agent_default"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(DataAgentClient.HEADER_CLIENT, DataAgentClient.CLIENT_WIDGET))
                .andExpect(header(DataAgentClient.HEADER_WEBSITE_ID, "opendataworks-portal"))
                .andExpect(header(DataAgentClient.HEADER_USER_ID, "admin"))
                .andExpect(headerDoesNotExist("Origin"))
                .andRespond(
                        withSuccess(
                                "{\"agent_id\":\"agent_default\",\"name\":\"默认助手\"}",
                                MediaType.APPLICATION_JSON));

        DataAgentClient.AssistantLookupResult result = client.lookupAssistant("agent_default", "admin");

        assertEquals(DataAgentClient.LookupStatus.FOUND, result.status());
        server.verify();
    }

    @Test
    void returnsNotFoundOnDataAgent404AgentNotFound() {
        server.expect(requestTo("http://dataagent.internal:8900/api/v1/dataagent/agents/missing_agent"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(
                        withStatus(HttpStatus.NOT_FOUND)
                                .contentType(MediaType.APPLICATION_JSON)
                                .body("{\"detail\":\"agent not found\"}"));

        DataAgentClient.AssistantLookupResult result = client.lookupAssistant("missing_agent", "admin");

        assertEquals(DataAgentClient.LookupStatus.NOT_FOUND, result.status());
        server.verify();
    }

    @Test
    void returnsUnreachableOnUnexpected404RouteMiss() {
        server.expect(requestTo("http://dataagent.internal:8900/api/v1/dataagent/agents/agent_default"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(
                        withStatus(HttpStatus.NOT_FOUND)
                                .contentType(MediaType.APPLICATION_JSON)
                                .body("{\"detail\":\"Not Found\"}"));

        DataAgentClient.AssistantLookupResult result = client.lookupAssistant("agent_default", "admin");

        assertEquals(DataAgentClient.LookupStatus.UNREACHABLE, result.status());
        assertTrue(result.detail().contains("ODW_DATAAGENT_BASE_URL"));
        server.verify();
    }

    @Test
    void returnsUnreachableOnForbiddenWidgetSite() {
        server.expect(requestTo("http://dataagent.internal:8900/api/v1/dataagent/agents/agent_default"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(
                        withStatus(HttpStatus.FORBIDDEN)
                                .contentType(MediaType.APPLICATION_JSON)
                                .body("{\"detail\":\"Widget site is not allowed\"}"));

        DataAgentClient.AssistantLookupResult result = client.lookupAssistant("agent_default", "admin");

        assertEquals(DataAgentClient.LookupStatus.UNREACHABLE, result.status());
        assertTrue(result.detail().contains("HTTP 403"));
        assertTrue(result.detail().contains("Widget site is not allowed"));
        server.verify();
    }

    @Test
    void returnsUnreachableOnServerError() {
        server.expect(requestTo("http://dataagent.internal:8900/api/v1/dataagent/agents/agent_default"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(
                        withStatus(HttpStatus.SERVICE_UNAVAILABLE)
                                .contentType(MediaType.APPLICATION_JSON)
                                .body("{\"detail\":{\"code\":\"UNAVAILABLE\",\"message\":\"upstream down\"}}"));

        DataAgentClient.AssistantLookupResult result = client.lookupAssistant("agent_default", "admin");

        assertEquals(DataAgentClient.LookupStatus.UNREACHABLE, result.status());
        assertTrue(result.detail().contains("HTTP 503"));
        assertTrue(result.detail().contains("upstream down"));
        server.verify();
    }

    @Test
    void returnsUnreachableOnNetworkFailure() {
        server.expect(requestTo("http://dataagent.internal:8900/api/v1/dataagent/agents/agent_default"))
                .andRespond(
                        request -> {
                            throw new ResourceAccessException("Connection refused", new IOException("refused"));
                        });

        DataAgentClient.AssistantLookupResult result = client.lookupAssistant("agent_default", "admin");

        assertEquals(DataAgentClient.LookupStatus.UNREACHABLE, result.status());
        assertTrue(result.detail().contains("无法连接 DataAgent 服务"));
        server.verify();
    }

    @Test
    void returnsUnreachableWhen200BodyIsNotValidAgentPayload() {
        server.expect(requestTo("http://dataagent.internal:8900/api/v1/dataagent/agents/agent_default"))
                .andRespond(withSuccess("<html>login</html>", MediaType.TEXT_HTML));

        DataAgentClient.AssistantLookupResult result = client.lookupAssistant("agent_default", "admin");

        assertEquals(DataAgentClient.LookupStatus.UNREACHABLE, result.status());
        assertTrue(result.detail().contains("无效响应"));
        server.verify();
    }

    @Test
    void returnsNotFoundWhenReturnedAgentIdDoesNotMatch() {
        server.expect(requestTo("http://dataagent.internal:8900/api/v1/dataagent/agents/agent_a"))
                .andRespond(withSuccess("{\"agent_id\":\"agent_b\"}", MediaType.APPLICATION_JSON));

        DataAgentClient.AssistantLookupResult result = client.lookupAssistant("agent_a", "admin");

        assertEquals(DataAgentClient.LookupStatus.NOT_FOUND, result.status());
        server.verify();
    }

    @Test
    void rejectsPathTraversalCharactersAsNotFoundWithoutCallingDataAgent() {
        DataAgentClient.AssistantLookupResult slash = client.lookupAssistant("foo/bar", "admin");
        DataAgentClient.AssistantLookupResult dotdot = client.lookupAssistant("..", "admin");

        assertEquals(DataAgentClient.LookupStatus.NOT_FOUND, slash.status());
        assertEquals(DataAgentClient.LookupStatus.NOT_FOUND, dotdot.status());
        server.verify();
    }

    @Test
    void returnsUnreachableWhenBaseUrlIsBlankOrInvalid() {
        properties.setBaseUrl("   ");
        DataAgentClient.AssistantLookupResult blank = client.lookupAssistant("agent_default", "admin");
        assertEquals(DataAgentClient.LookupStatus.UNREACHABLE, blank.status());
        assertTrue(blank.detail().contains("ODW_DATAAGENT_BASE_URL"));

        properties.setBaseUrl("not-a-valid-url");
        DataAgentClient.AssistantLookupResult invalid = client.lookupAssistant("agent_default", "admin");
        assertEquals(DataAgentClient.LookupStatus.UNREACHABLE, invalid.status());
        assertTrue(invalid.detail().contains("无效"));
        server.verify();
    }

    @Test
    void returnsUnreachableWhenOperatorUsernameIsBlank() {
        DataAgentClient.AssistantLookupResult result = client.lookupAssistant("agent_default", " ");

        assertEquals(DataAgentClient.LookupStatus.UNREACHABLE, result.status());
        assertTrue(result.detail().contains("登录用户"));
        server.verify();
    }
}
