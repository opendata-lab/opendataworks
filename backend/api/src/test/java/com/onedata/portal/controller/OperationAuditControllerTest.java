package com.onedata.portal.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.annotation.RequireRole;
import com.onedata.auth.aspect.AuthorizationAspect;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.dto.Result;
import com.onedata.portal.entity.OperationAudit;
import com.onedata.portal.entity.Space;
import com.onedata.portal.entity.SpaceMember;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.mapper.OperationAuditMapper;
import com.onedata.portal.mapper.OperationAuditMapper.CountsRow;
import com.onedata.portal.mapper.SpaceMapper;
import com.onedata.portal.mapper.SpaceMemberMapper;
import com.onedata.portal.service.OperationAuditService;
import com.onedata.portal.service.SpaceAccessService;
import com.onedata.portal.service.SpaceLifecycleService;
import com.onedata.portal.service.SpaceProjectService;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

class OperationAuditControllerTest {

    private final OperationAuditMapper auditMapper = mock(OperationAuditMapper.class);
    private final SysUserMapper users = mock(SysUserMapper.class);
    private final SpaceMapper spaceMapper = mock(SpaceMapper.class);
    private final SpaceMemberMapper memberMapper = mock(SpaceMemberMapper.class);
    private final SpaceAccessService spaces = new SpaceAccessService(
            spaceMapper, memberMapper, users, null, null, null, null);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-28T10:00:00Z"), ZoneOffset.UTC);
    private final OperationAuditService auditService = new OperationAuditService(
            auditMapper, users, spaces, null, null, clock);

    private final CurrentPrincipal platformAdmin = new CurrentPrincipal("1", "admin", "admin", "local");
    private final CurrentPrincipal spaceAdmin = new CurrentPrincipal("5", "zhangmin", "user", "local");

    @RestController
    static class ProbeController {
        @RequireRole("admin")
        @AuditOperation(category = "SETTINGS", action = "PROBE_ADMIN", objectType = "SETTING")
        @PostMapping("/v1/audit-probe/admin")
        public Result<Void> adminOnly() { return Result.success(); }

        @AuditOperation(category = "SETTINGS", action = "PROBE_FAIL", objectType = "SETTING")
        @PostMapping("/v1/audit-probe/fail")
        public Result<Void> explicitFail() { return Result.fail("explicit fail"); }
    }

    @AfterEach
    void cleanup() {
        OperationAuditContext.clear();
        PrincipalContextHolder.clear();
    }

    private MockMvc buildMvc() {
        OperationAuditWebSupport webSupport = new OperationAuditWebSupport(auditService);
        return MockMvcBuilders.standaloneSetup(
                        proxy(new OperationAuditController(auditService)),
                        proxy(new SpaceController(spaces, mock(SpaceProjectService.class), mock(SpaceLifecycleService.class))),
                        proxy(new ProbeController()))
                .addInterceptors(webSupport)
                .setControllerAdvice(new GlobalExceptionHandler(auditService), webSupport)
                .build();
    }

    private static <T> T proxy(T target) {
        AspectJProxyFactory factory = new AspectJProxyFactory(target);
        factory.addAspect(new AuthorizationAspect());
        return factory.getProxy();
    }

    @Test
    void platformAndSpaceAuditEndpointsEnforceScopeAndHideCrossSpaceDetail() throws Exception {
        MockMvc mvc = buildMvc();
        Space s1 = new Space(); s1.setId(1L); s1.setName("交易");
        Space s2 = new Space(); s2.setId(2L); s2.setName("用户");
        when(spaceMapper.selectList(any())).thenReturn(List.of(s1, s2));

        SpaceMember m1 = new SpaceMember();
        m1.setSpaceId(1L); m1.setSubjectType("USER"); m1.setSubjectId(5L); m1.setRole("ADMIN");
        SpaceMember m2 = new SpaceMember();
        m2.setSpaceId(2L); m2.setSubjectType("USER"); m2.setSubjectId(5L); m2.setRole("DEVELOPER");
        when(memberMapper.selectList(any())).thenReturn(List.of(m1, m2));

        CountsRow empty = new CountsRow();
        when(auditMapper.selectCounts(any())).thenReturn(empty);

        OperationAudit row = new OperationAudit();
        row.setId(88L);
        row.setRequestId("req-88");
        row.setSpaceId(1L);
        row.setSpaceName("交易");
        row.setActorType("USER");
        row.setActorId(5L);
        row.setActorName("zhangmin");
        row.setSource("PORTAL");
        row.setCategory("MEMBER");
        row.setAction("MEMBER_UPDATE_ROLE");
        row.setResult("SUCCESS");
        row.setChanges("[{\"field\":\"role\",\"before\":\"DEVELOPER\",\"after\":\"VIEWER\"}]");
        when(auditMapper.selectVisibleById(eq(88L), eq(1L), any())).thenReturn(row);
        when(auditMapper.selectVisibleById(eq(88L), isNull(), any())).thenReturn(row);

        // Space 1 admin reads space 1 list & detail, rejected on platform and space 2, cross-space detail = 404
        PrincipalContextHolder.setContext(spaceAdmin);
        mvc.perform(get("/v1/spaces/1/operation-audits")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.counts.all").value(0));
        mvc.perform(get("/v1/spaces/1/operation-audits/88")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value("88"))
                .andExpect(jsonPath("$.data.changes[0].before").value("DEVELOPER"))
                .andExpect(jsonPath("$.data.changes[0].after").value("VIEWER"));
        mvc.perform(get("/v1/spaces/1/operation-audits/999")).andExpect(status().isNotFound());
        mvc.perform(get("/v1/spaces/2/operation-audits")).andExpect(status().isForbidden());
        mvc.perform(get("/v1/operation-audits")).andExpect(status().isForbidden());

        // Platform admin reads platform list & detail
        PrincipalContextHolder.setContext(platformAdmin);
        mvc.perform(get("/v1/operation-audits")).andExpect(status().isOk());
        mvc.perform(get("/v1/operation-audits/88")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value("88"));
    }

    @Test
    void mvcPipelineAuditsMemberChangeRoleDenialAndExplicitResultFailOnceEach() throws Exception {
        MockMvc mvc = buildMvc();
        List<OperationAudit> saved = new ArrayList<>();
        when(auditMapper.insert(any(OperationAudit.class))).thenAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return 1;
        });

        Space s1 = new Space(); s1.setId(1L); s1.setName("交易");
        when(spaceMapper.selectList(any())).thenReturn(List.of(s1));
        SpaceMember m1 = new SpaceMember();
        m1.setSpaceId(1L); m1.setSubjectType("USER"); m1.setSubjectId(5L); m1.setRole("ADMIN");
        when(memberMapper.selectList(any())).thenReturn(List.of(m1));
        SysUser lilei = new SysUser();
        lilei.setId(10L); lilei.setUsername("lilei"); lilei.setNickname("李雷");
        lilei.setAccountType("USER"); lilei.setEnabled(true);
        when(users.selectById(10L)).thenReturn(lilei);
        SpaceMember existing = new SpaceMember();
        existing.setSpaceId(1L); existing.setSubjectType("USER"); existing.setSubjectId(10L); existing.setRole("DEVELOPER");
        when(memberMapper.selectOne(any())).thenReturn(existing);
        when(memberMapper.update(any(SpaceMember.class), any())).thenReturn(1);

        PrincipalContextHolder.setContext(spaceAdmin);
        // 1. Member role change succeeds -> 1 SUCCESS row with before/after
        mvc.perform(put("/v1/spaces/1/members/USER/10")
                        .contentType("application/json").content("{\"role\":\"VIEWER\"}"))
                .andExpect(status().isOk());

        // 2. @RequireRole("admin") denial -> 1 DENIED row
        mvc.perform(post("/v1/audit-probe/admin")).andExpect(status().isForbidden());

        // 3. HTTP 200 with Result.fail -> 1 FAILED row
        mvc.perform(post("/v1/audit-probe/fail")).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(500));

        assertEquals(3, saved.size());
        assertEquals("SUCCESS", saved.get(0).getResult());
        assertEquals("MEMBER_UPDATE_ROLE", saved.get(0).getAction());
        assertEquals(1L, saved.get(0).getSpaceId());
        assertTrue(saved.get(0).getChanges().contains("\"before\":\"DEVELOPER\""));
        assertTrue(saved.get(0).getChanges().contains("\"after\":\"VIEWER\""));

        assertEquals("DENIED", saved.get(1).getResult());
        assertEquals("FORBIDDEN", saved.get(1).getReasonCode());
        assertEquals("PROBE_ADMIN", saved.get(1).getAction());

        assertEquals("FAILED", saved.get(2).getResult());
        assertEquals("RESULT_FAILED", saved.get(2).getReasonCode());
        assertEquals("PROBE_FAIL", saved.get(2).getAction());
    }

    @Test
    void exportEnforcesPermissionCapCsvFormulaDefenseJsonProjectionAndExcludesSelf() throws Exception {
        MockMvc mvc = buildMvc();
        List<OperationAudit> store = new ArrayList<>();
        OperationAudit row = new OperationAudit();
        row.setId(501L);
        row.setRequestId("req-501");
        row.setOccurredAt(LocalDateTime.of(2026, 12, 28, 9, 55, 0));
        row.setActorType("USER");
        row.setActorId(5L);
        row.setActorName("=CMD('calc')");
        row.setSource("PORTAL");
        row.setIp("10.0.8.21");
        row.setSpaceId(1L);
        row.setSpaceName("交易");
        row.setCategory("DATASOURCE");
        row.setAction("DATASOURCE_UPDATE");
        row.setObjectType("DATASOURCE");
        row.setObjectId("12");
        row.setObjectName("+evil,\"quoted\"\nline2");
        row.setResult("SUCCESS");
        row.setChanges("[{\"field\":\"password\",\"before\":null,\"after\":\"凭据已变更\"}]");
        row.setSummary("{\"format\":\"CSV\",\"rowCount\":3}");
        store.add(row);

        when(auditMapper.insert(any(OperationAudit.class))).thenAnswer(inv -> {
            OperationAudit inserted = inv.getArgument(0);
            inserted.setId(900L + store.size());
            store.add(inserted);
            return 1;
        });

        // 1. Space admin & service token calling platform export -> 403 + DENIED self-audit
        PrincipalContextHolder.setContext(spaceAdmin);
        mvc.perform(post("/v1/operation-audits/export")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"format\":\"CSV\"}"))
                .andExpect(status().isForbidden());
        assertEquals("DENIED", store.get(store.size() - 1).getResult());
        assertEquals("AUDIT_EXPORT", store.get(store.size() - 1).getAction());

        CurrentPrincipal svcAdmin = new CurrentPrincipal(9L, CurrentPrincipal.AccountType.SERVICE,
                CurrentPrincipal.AuthenticationMethod.SERVICE_TOKEN, "svc-admin", "admin",
                "service_token", 0, null, null, 9L);
        PrincipalContextHolder.setContext(svcAdmin);
        mvc.perform(post("/v1/operation-audits/export")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"format\":\"CSV\"}"))
                .andExpect(status().isForbidden());
        assertEquals("DENIED", store.get(store.size() - 1).getResult());

        // 2. Cap boundary: 50,001 rejected before streaming (no rowCount in summary); 50,000 allowed
        PrincipalContextHolder.setContext(platformAdmin);
        CountsRow overCap = new CountsRow();
        overCap.setAllCount(50_001);
        when(auditMapper.selectCounts(any())).thenReturn(overCap);
        mvc.perform(post("/v1/operation-audits/export")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"format\":\"CSV\"}"))
                .andExpect(status().isBadRequest());
        verify(auditMapper, never()).selectPage(any());
        OperationAudit capFail = store.get(store.size() - 1);
        assertEquals("FAILED", capFail.getResult());
        assertEquals("EXPORT_LIMIT_EXCEEDED", capFail.getReasonCode());
        assertFalse(capFail.getSummary().contains("rowCount"));

        CountsRow atCap = new CountsRow();
        atCap.setAllCount(50_000);
        when(auditMapper.selectCounts(any())).thenReturn(atCap);
        when(auditMapper.selectPage(any())).thenAnswer(inv -> List.of(row));
        MvcResult csvRes = mvc.perform(post("/v1/operation-audits/export")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"format\":\"CSV\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString(".csv")))
                .andReturn();
        String csv = new String(csvRes.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("\uFEFFid,requestId,occurredAt,"));
        // OWASP formula defense + RFC 4180 quoting
        assertTrue(csv.contains("'=CMD('calc')"));
        assertTrue(csv.contains("\"'+evil,\"\"quoted\"\"\nline2\""));
        // Export does not include its own self-audit row
        assertFalse(csv.contains("AUDIT_EXPORT"));
        OperationAudit csvAudit = store.get(store.size() - 1);
        assertEquals("SUCCESS", csvAudit.getResult());
        assertEquals("AUDIT_EXPORT", csvAudit.getAction());
        assertTrue(csvAudit.getSummary().contains("\"format\":\"CSV\""));
        assertTrue(csvAudit.getSummary().contains("\"rowCount\":1"));

        // 3. JSON export returns sanitized projection and excludes itself
        CountsRow one = new CountsRow();
        one.setAllCount(1);
        when(auditMapper.selectCounts(any())).thenReturn(one);
        when(auditMapper.selectPage(any())).thenAnswer(inv -> List.of(row));
        MvcResult jsonRes = mvc.perform(post("/v1/operation-audits/export")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"format\":\"JSON\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString(".json")))
                .andReturn();
        JsonNode arr = new ObjectMapper().readTree(jsonRes.getResponse().getContentAsByteArray());
        assertEquals(1, arr.size());
        assertEquals("501", arr.get(0).get("id").asText());
        assertEquals("2026-12-28 09:55:00", arr.get(0).get("occurredAt").asText());
        assertEquals("凭据已变更", arr.get(0).get("changes").get(0).get("after").asText());
        assertNotEquals("AUDIT_EXPORT", arr.get(0).get("action").asText());
        OperationAudit jsonAudit = store.get(store.size() - 1);
        assertEquals("SUCCESS", jsonAudit.getResult());
        assertTrue(jsonAudit.getSummary().contains("\"format\":\"JSON\""));

        // 4. Broken stream during write records FAILED (STREAM_WRITE_FAILED) without rowCount
        OperationAuditContext.Handle h = auditService.open("req-broken", platformAdmin,
                OperationAuditService.SOURCE_PORTAL, null, "10.0.0.9",
                OperationAuditService.CAT_EXPORT, OperationAuditService.ACTION_AUDIT_EXPORT, "OPERATION_AUDIT");
        try {
            assertThrows(IOException.class, () -> auditService.exportPlatform(
                    new OperationAuditService.ExportRequest(null, null, null, null, null, null, null, null, null, "CSV"),
                    meta -> new OutputStream() {
                        @Override public void write(int b) throws IOException { throw new IOException("client reset"); }
                    }));
        } finally {
            auditService.close(h);
        }
        OperationAudit brokenAudit = store.get(store.size() - 1);
        assertEquals("FAILED", brokenAudit.getResult());
        assertEquals("STREAM_WRITE_FAILED", brokenAudit.getReasonCode());
        assertFalse(brokenAudit.getSummary().contains("rowCount"));
    }
}
