package com.onedata.portal.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.service.permission.SubjectAccessService;

import org.junit.jupiter.api.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Method;
import java.util.*;

class MyAccessControllerTest {
    private SubjectAccessService access;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        access = mock(SubjectAccessService.class);
        mvc = MockMvcBuilders.standaloneSetup(new MyAccessController(access))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void tearDown() {
        PrincipalContextHolder.clear();
    }

    @Test
    void endpointHasNoIdParameterAndAllowsNonAdminCaller() throws Exception {
        Method method = MyAccessController.class.getMethod("datasourceAccess");
        assertEquals(0, method.getParameterCount());
        assertNull(method.getAnnotation(RequireRole.class));

        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "alice", "user", "local", 0));
        when(access.selfAccess(5L)).thenReturn(Map.of(
                "username", "alice", "nickname", "Alice", "role", "user",
                "sources", List.of(Map.of("sourceId", 1L, "clusterName", "PG Prod", "engine", "POSTGRESQL",
                        "roles", List.of(Map.of("id", 10L, "name", "PG只读")), "accountStatus", "READY"))));

        mvc.perform(get("/v1/me/datasource-access").param("id", "99"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.username").value("alice"))
                .andExpect(jsonPath("$.data.role").value("user"))
                .andExpect(jsonPath("$.data.sources[0].roles[0].name").value("PG只读"))
                .andExpect(jsonPath("$.data.sources[0].accountStatus").value("READY"));
        verify(access).selfAccess(5L);
    }

    @Test
    void rejectsUnauthenticatedRequest() throws Exception {
        mvc.perform(get("/v1/me/datasource-access")).andExpect(status().isUnauthorized());
        verifyNoInteractions(access);
    }
}
