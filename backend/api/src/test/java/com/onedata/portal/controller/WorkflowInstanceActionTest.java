package com.onedata.portal.controller;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.execution.WorkflowInstanceAction;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.service.DolphinConfigService;
import com.onedata.portal.service.DolphinSchedulerService;
import com.onedata.portal.service.WorkflowExecutionMonitorService;
import com.onedata.portal.service.dolphin.DolphinOpenApiClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

class WorkflowInstanceActionTest {
    private final DataWorkflow workflow = new DataWorkflow();
    private WorkflowExecutionMonitorService service;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        DataWorkflowMapper workflows = mock(DataWorkflowMapper.class);
        workflow.setWorkflowCode(3001L);
        workflow.setDolphinConfigId(20L);
        workflow.setStatus("online");
        when(workflows.selectById(10L)).thenReturn(workflow);
        DolphinConfigService configs = mock(DolphinConfigService.class);
        DolphinConfig config = new DolphinConfig();
        config.setUrl("http://dolphin.test");
        config.setToken("test-token");
        config.setProjectName("test");
        when(configs.target(workflow)).thenReturn(config);
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        ObjectMapper json = new ObjectMapper();
        DolphinSchedulerService dolphin = new DolphinSchedulerService(
                configs, json, new DolphinOpenApiClient(json, builder));
        service = new WorkflowExecutionMonitorService(workflows, null, null, null, dolphin, null);
    }

    private void expectInstance(String state) {
        server.expect(requestTo(startsWith("http://dolphin.test/projects?")))
                .andRespond(withSuccess("""
                        {"code":0,"data":{"totalList":[{"name":"test","code":123}]}}
                        """, APPLICATION_JSON));
        server.expect(requestTo("http://dolphin.test/projects/123/process-instances/456"))
                .andRespond(withSuccess("""
                        {"code":0,"data":{"id":456,"processDefinitionCode":3001,"state":"%s"}}
                        """.formatted(state), APPLICATION_JSON));
    }

    @ParameterizedTest
    @CsvSource({"FAILURE,START_FAILURE_TASK_PROCESS,", "SUCCESS,REPEAT_RUNNING,", "STOP,REPEAT_RUNNING,",
            "RUNNING_EXECUTION,STOP,", "FAILURE,TASK_ONLY,7001", "SUCCESS,TASK_POST,7001"})
    void submitsConfirmedActionToDolphin(String state, String action, String taskCode) throws Exception {
        expectInstance(state);
        if (taskCode != null) server.expect(requestTo(startsWith("http://dolphin.test/projects/123/task-instances?")))
                .andRespond(withSuccess("""
                        {"code":0,"data":{"totalList":[{"id":88,"processInstanceId":456,"taskCode":7001}]}}
                        """, APPLICATION_JSON));
        String endpoint = taskCode == null ? "execute" : "execute-task";
        String form = taskCode == null ? "executeType=" + action : "startNodeList=7001&taskDependType=" + action;
        server.expect(requestTo("http://dolphin.test/projects/123/executors/" + endpoint))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string("processInstanceId=456&" + form))
                .andRespond(withSuccess("{\"code\":0}", APPLICATION_JSON));
        var request = post("/v1/executions/workflows/10/instances/456/execute").param("action", action);
        if (taskCode != null) request.param("taskCode", taskCode);
        MockMvcBuilders.standaloneSetup(new TaskExecutionController(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class), service)).build()
                .perform(request).andExpect(jsonPath("$.code").value(200));
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({"3001,SUCCESS,START_FAILURE_TASK_PROCESS,", "3001,RUNNING_EXECUTION,TASK_ONLY,7001",
            "3001,FAILURE,STOP,", "3002,SUCCESS,REPEAT_RUNNING,"})
    void rejectsStaleOrUnrelatedInstance(long code, String state, WorkflowInstanceAction action, Long taskCode) {
        workflow.setWorkflowCode(code);
        expectInstance(state);
        assertThrows(IllegalStateException.class, () -> service.executeInstance(10, 456, action, taskCode));
        server.verify();
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void rejectsForeignTaskBeforeLogOrRerun(boolean log) {
        expectInstance("SUCCESS");
        server.expect(requestTo(startsWith("http://dolphin.test/projects/123/task-instances?")))
                .andRespond(withSuccess("""
                        {"code":0,"data":{"totalList":[{"id":8,"processInstanceId":999,"taskCode":7}]}}
                        """, APPLICATION_JSON));
        assertThrows(com.onedata.auth.exception.ForbiddenException.class, () -> {
            if (log) service.getTaskInstanceLog(10, 456, 8, 0, 20);
            else service.executeInstance(10, 456, WorkflowInstanceAction.TASK_ONLY, 7L);
        });
        server.verify();
    }

    @Test
    void readsVerifiedLogFromTheParentProject() {
        expectInstance("SUCCESS");
        server.expect(requestTo(startsWith("http://dolphin.test/projects/123/task-instances?")))
                .andRespond(withSuccess("""
                        {"code":0,"data":{"totalList":[{"id":8,"processInstanceId":456,"taskCode":7}]}}
                        """, APPLICATION_JSON));
        server.expect(requestTo(startsWith("http://dolphin.test/log/123/detail?taskInstanceId=8")))
                .andRespond(withSuccess("{\"code\":0,\"data\":\"ok\"}", APPLICATION_JSON));
        service.getTaskInstanceLog(10, 456, 8, 0, 20);
        server.verify();
    }

    @Test
    void rejectsMissingCodeAndOfflineRerunBeforeContactingDolphin() {
        assertThrows(IllegalArgumentException.class,
                () -> service.executeInstance(10, 456, WorkflowInstanceAction.TASK_ONLY, null));
        workflow.setStatus("offline");
        assertThrows(IllegalStateException.class,
                () -> service.executeInstance(10, 456, WorkflowInstanceAction.REPEAT_RUNNING, null));
    }
}
