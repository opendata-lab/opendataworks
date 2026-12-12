package com.onedata.portal.service.dolphin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.entity.DolphinConfig;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class DolphinOpenApiClientTaskLogTest {

    @Test
    void requestsProjectLogWithPagingParametersAndReadsText() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        DolphinConfig config = new DolphinConfig();
        config.setUrl("http://dolphin.test/dolphinscheduler");
        config.setToken("test-token");
        DolphinOpenApiClient client = new DolphinOpenApiClient(new ObjectMapper(), builder);

        server.expect(requestTo(startsWith("http://dolphin.test/dolphinscheduler/log/123/detail?")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(queryParam("taskInstanceId", "456"))
                .andExpect(queryParam("skipLineNum", "1000"))
                .andExpect(queryParam("limit", "500"))
                .andRespond(withSuccess("{\"code\":0,\"data\":\"first\\nsecond\\n\"}", MediaType.APPLICATION_JSON));

        assertEquals("first\nsecond\n", client.getTaskInstanceLog(config, 123L, 456L, 1000, 500));
        server.verify();
    }
}
