package com.onedata.portal.controller;

import com.onedata.portal.dto.workflow.WorkflowPublishRequest;
import com.onedata.portal.entity.WorkflowPublishRecord;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.service.WorkflowPublishService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WorkflowPublishControllerTest {

    @Test
    void publishReturnsBadRequestWithOriginalValidationMessage() throws Exception {
        String message = "发布前校验未通过: 任务[t_env_only_a(1001)] 缺少 datasourceId 元数据(数据源=ds_only_a)";
        WorkflowPublishService publishService = mock(WorkflowPublishService.class);
        when(publishService.publish(eq(9L), any())).thenThrow(new BusinessException(message));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new WorkflowController(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class), null, publishService, null, null, null, null, null))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(post("/v1/workflows/9/publish")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"operation":"deploy","confirmDiff":true}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(message));
    }

    @Test
    void publishIgnoresLegacyApprovalFieldsInRequestBody() throws Exception {
        WorkflowPublishService publishService = mock(WorkflowPublishService.class);
        WorkflowPublishRecord record = new WorkflowPublishRecord();
        record.setId(42L);
        record.setStatus("success");
        when(publishService.publish(eq(9L), any())).thenReturn(record);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new WorkflowController(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class), null, publishService, null, null, null, null, null))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(post("/v1/workflows/9/publish")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "operation": "deploy",
                                  "operator": "portal-ui",
                                  "confirmDiff": true,
                                  "requireApproval": true,
                                  "approved": false,
                                  "approvalComment": "legacy"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("success"));

        ArgumentCaptor<WorkflowPublishRequest> captor = ArgumentCaptor.forClass(WorkflowPublishRequest.class);
        verify(publishService).publish(eq(9L), captor.capture());
        assertEquals("deploy", captor.getValue().getOperation());
        assertEquals("portal-ui", captor.getValue().getOperator());
        assertTrue(Boolean.TRUE.equals(captor.getValue().getConfirmDiff()));
    }

    @Test
    void approveEndpointIsRemoved() throws Exception {
        WorkflowPublishService publishService = mock(WorkflowPublishService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new WorkflowController(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class), null, publishService, null, null, null, null, null))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(post("/v1/workflows/9/publish/42/approve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"approved":true,"approver":"reviewer"}
                                """))
                .andExpect(status().isNotFound());
    }
}
