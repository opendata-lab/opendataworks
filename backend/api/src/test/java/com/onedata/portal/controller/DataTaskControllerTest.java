package com.onedata.portal.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.onedata.portal.dto.TaskDefinitionRequest;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.service.DataTaskService;
import com.onedata.portal.service.DolphinSchedulerService;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

@ExtendWith(MockitoExtension.class)
class DataTaskControllerTest {

    @Mock private DataTaskService dataTaskService;
    @Mock private DolphinSchedulerService dolphinSchedulerService;
    @Mock private com.onedata.portal.service.DataTableService tables;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        DataTaskController controller =
                new DataTaskController(org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class), dataTaskService, dolphinSchedulerService, tables, null);
        mockMvc =
                MockMvcBuilders.standaloneSetup(controller)
                        .setControllerAdvice(new GlobalExceptionHandler())
                        .build();
    }

    @Test
    void updateOmittingWorkflowIdPreservesAbsentKeyInRequestPayload() throws Exception {
        DataTask updated = new DataTask();
        updated.setId(7L);
        updated.setTaskName("renamed_task");
        updated.setWorkflowId(10L);
        when(dataTaskService.updateFromRequest(eq(7L), any())).thenReturn(updated);

        mockMvc.perform(
                        put("/v1/tasks/7")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"task\":{\"taskName\":\"renamed_task\"},"
                                                + "\"inputTableIds\":[1],\"outputTableIds\":[2]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(7))
                .andExpect(jsonPath("$.data.workflowId").value(10));

        ArgumentCaptor<TaskDefinitionRequest> captor =
                ArgumentCaptor.forClass(TaskDefinitionRequest.class);
        verify(dataTaskService).updateFromRequest(eq(7L), captor.capture());
        assertFalse(captor.getValue().getTask().containsKey("workflowId"));
        assertEquals("renamed_task", captor.getValue().getTask().get("taskName"));
        assertEquals(List.of(1L), captor.getValue().getInputTableIds());
        assertEquals(List.of(2L), captor.getValue().getOutputTableIds());
    }

    @Test
    void updateWithExplicitNullWorkflowIdPreservesNullKeyForUnbind() throws Exception {
        DataTask updated = new DataTask();
        updated.setId(7L);
        updated.setTaskName("unbound_task");
        updated.setWorkflowId(null);
        when(dataTaskService.updateFromRequest(eq(7L), any())).thenReturn(updated);

        mockMvc.perform(
                        put("/v1/tasks/7")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"task\":{\"taskName\":\"unbound_task\",\"workflowId\":null}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.workflowId").value(Matchers.nullValue()));

        ArgumentCaptor<TaskDefinitionRequest> captor =
                ArgumentCaptor.forClass(TaskDefinitionRequest.class);
        verify(dataTaskService).updateFromRequest(eq(7L), captor.capture());
        assertTrue(captor.getValue().getTask().containsKey("workflowId"));
        assertNull(captor.getValue().getTask().get("workflowId"));
    }

    @Test
    void updateWithExplicitWorkflowIdPassesTargetWorkflowId() throws Exception {
        DataTask updated = new DataTask();
        updated.setId(7L);
        updated.setTaskName("rebound_task");
        updated.setWorkflowId(42L);
        when(dataTaskService.updateFromRequest(eq(7L), any())).thenReturn(updated);

        mockMvc.perform(
                        put("/v1/tasks/7")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"task\":{\"taskName\":\"rebound_task\",\"workflowId\":42}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.workflowId").value(42));

        ArgumentCaptor<TaskDefinitionRequest> captor =
                ArgumentCaptor.forClass(TaskDefinitionRequest.class);
        verify(dataTaskService).updateFromRequest(eq(7L), captor.capture());
        assertTrue(captor.getValue().getTask().containsKey("workflowId"));
        assertEquals(42L, ((Number) captor.getValue().getTask().get("workflowId")).longValue());
    }

    @Test
    void updateMissingTaskReturnsBadRequest() throws Exception {
        when(dataTaskService.updateFromRequest(eq(7L), any()))
                .thenThrow(new IllegalArgumentException("任务不能为空"));

        mockMvc.perform(put("/v1/tasks/7").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(500));
    }

    @Test
    void saveRejectsLineageTablesTheCallerCannotSee() throws Exception {
        when(tables.requireVisible(2L, null))
                .thenThrow(new com.onedata.auth.exception.ForbiddenException("无权查看"));

        mockMvc.perform(
                        put("/v1/tasks/7")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"task\":{\"taskName\":\"t\"},"
                                        + "\"inputTableIds\":[1],\"outputTableIds\":[2]}"))
                .andExpect(jsonPath("$.code").value(Matchers.not(200)));
        org.mockito.Mockito.verify(dataTaskService, org.mockito.Mockito.never()).updateFromRequest(any(), any());

        mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/v1/tasks")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"task\":{\"taskName\":\"t\"},"
                                        + "\"inputTableIds\":[1],\"outputTableIds\":[2]}"))
                .andExpect(jsonPath("$.code").value(Matchers.not(200)));
        org.mockito.Mockito.verify(dataTaskService, org.mockito.Mockito.never()).create(any(), any(), any());
    }
}
