package com.onedata.portal.controller;

import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.service.WorkflowPublishService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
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
                        new WorkflowController(null, publishService, null, null, null, null, null))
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
}
