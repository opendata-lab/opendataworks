package com.onedata.portal.service.dolphin;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.entity.DolphinConfig;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class DolphinOpenApiClientProjectTest {

    private DolphinConfig config() {
        DolphinConfig c = new DolphinConfig();
        c.setUrl("http://dolphin.test/dolphinscheduler");
        c.setToken("test-token");
        return c;
    }

    @Test
    void deleteProjectSucceedsOnCodeZeroAndNotFound() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        DolphinOpenApiClient client = new DolphinOpenApiClient(new ObjectMapper(), builder);
        DolphinConfig cfg = config();

        server.expect(requestTo("http://dolphin.test/dolphinscheduler/projects/101"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess("{\"code\":0,\"msg\":\"success\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://dolphin.test/dolphinscheduler/projects/102"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo("http://dolphin.test/dolphinscheduler/projects/103"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess("{\"code\":10018,\"msg\":\"project 103 not found\"}", MediaType.APPLICATION_JSON));

        assertDoesNotThrow(() -> client.deleteProject(cfg, 101L));
        assertDoesNotThrow(() -> client.deleteProject(cfg, 102L));
        assertDoesNotThrow(() -> client.deleteProject(cfg, 103L));
        server.verify();
    }

    @Test
    void deleteProjectThrowsOnNonNotFoundError() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        DolphinOpenApiClient client = new DolphinOpenApiClient(new ObjectMapper(), builder);
        DolphinConfig cfg = config();

        server.expect(requestTo("http://dolphin.test/dolphinscheduler/projects/104"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess("{\"code\":10019,\"msg\":\"delete project error: has process definitions\"}",
                        MediaType.APPLICATION_JSON));

        RuntimeException ex = assertThrows(RuntimeException.class, () -> client.deleteProject(cfg, 104L));
        assertTrue(ex.getMessage().contains("10019"), ex.getMessage());
        server.verify();
    }
}
