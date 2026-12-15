package com.onedata.portal.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.onedata.auth.aspect.AuthorizationAspect;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.entity.InspectionRecord;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.service.InspectionService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Collections;
import java.util.Map;

class InspectionControllerAuthorizationTest {

    private InspectionService inspectionService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        inspectionService = mock(InspectionService.class);
        AspectJProxyFactory factory = new AspectJProxyFactory(new InspectionController(inspectionService));
        factory.addAspect(new AuthorizationAspect());
        mockMvc = MockMvcBuilders.standaloneSetup((InspectionController) factory.getProxy())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @AfterEach
    void clearIdentity() {
        PrincipalContextHolder.clear();
    }

    private ResultActions putJson(String url, String body) throws Exception {
        return mockMvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions postJson(String url, String body) throws Exception {
        return mockMvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void nonAdminGets403OnRuleWriteRunAndFixEndpoints() throws Exception {
        PrincipalContextHolder.setContext(new CurrentPrincipal("17", "alice", "user", "local"));

        putJson("/v1/inspections/rules/1/enabled", "{\"enabled\":true}")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(403));
        putJson("/v1/inspections/rules/1", "{\"severity\":\"high\",\"ruleConfig\":\"{\\\"maxSizeGb\\\":100}\"}")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(403));
        postJson("/v1/inspections/run", "{\"createdBy\":\"alice\"}")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(403));
        postJson("/v1/inspections/issues/5/fix", "{\"fixedBy\":\"alice\"}")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(403));

        verifyNoInteractions(inspectionService);
    }

    @Test
    void adminSucceedsOnRuleWriteRunAndFixEndpoints() throws Exception {
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "admin", "admin", "local"));
        InspectionRecord record = new InspectionRecord();
        record.setId(9L);
        when(inspectionService.runFullInspection("manual", "admin")).thenReturn(record);
        when(inspectionService.fixIssue(5L, "admin")).thenReturn(Map.of("success", true));

        putJson("/v1/inspections/rules/1/enabled", "{\"enabled\":true}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        putJson("/v1/inspections/rules/1", "{\"severity\":\"high\",\"ruleConfig\":\"{\\\"maxSizeGb\\\":100}\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        postJson("/v1/inspections/run", "{\"createdBy\":\"admin\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        postJson("/v1/inspections/issues/5/fix", "{\"fixedBy\":\"admin\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));

        verify(inspectionService).updateRuleEnabled(1L, true);
        verify(inspectionService).updateRule(1L, null, null, "high", "{\"maxSizeGb\":100}");
        verify(inspectionService).runFullInspection("manual", "admin");
        verify(inspectionService).fixIssue(5L, "admin");
    }

    @Test
    void nonAdminCanReadInspectionDataAndUpdateIssueStatus() throws Exception {
        PrincipalContextHolder.setContext(new CurrentPrincipal("17", "alice", "user", "local"));
        when(inspectionService.getInspectionRules(null)).thenReturn(Collections.emptyList());
        when(inspectionService.getInspectionRecords(20)).thenReturn(Collections.emptyList());
        when(inspectionService.getInspectionIssues(any(), any(), any(), any(), any(), any()))
                .thenReturn(Collections.emptyList());

        mockMvc.perform(get("/v1/inspections/rules")).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(get("/v1/inspections/records")).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(get("/v1/inspections/issues")).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        putJson("/v1/inspections/issues/5/status", "{\"status\":\"resolved\",\"resolvedBy\":\"alice\",\"resolutionNote\":\"done\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));

        verify(inspectionService).updateIssueStatus(eq(5L), eq("resolved"), eq("alice"), eq("done"));
    }
}
