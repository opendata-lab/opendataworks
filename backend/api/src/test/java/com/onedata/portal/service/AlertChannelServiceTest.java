package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.aspect.AuthorizationAspect;
import com.onedata.auth.context.*;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.controller.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.permission.PermissionCredentialCipher;
import java.util.*;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.boot.test.system.*;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(OutputCaptureExtension.class)
class AlertChannelServiceTest {
    private static final String API = "/v1/alerts/channels";
    private static final String CREATE = """
            {"name":"工单","type":"WEBHOOK","url":"https://192.0.2.1/private-url","secret":"private-key",
             "headers":{"Authorization":"private-header"},"allSpaces":false,"spaceIds":[2]}
            """;
    private final AlertChannelMapper channels = mock(AlertChannelMapper.class);
    private final List<OperationAudit> audit = new ArrayList<>();
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final PermissionCredentialCipher cipher = new PermissionCredentialCipher("");
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer http = MockRestServiceServer.bindTo(builder).build();
    private final List<AlertChannel> rows = new ArrayList<>();
    private MockMvc mvc;

    @BeforeEach void setup() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "admin", "admin", "local"));
        var spaces = mock(SpaceAccessService.class);
        when(spaces.manageable()).thenReturn(List.of(new SpaceAccessService.Manageable(2L, "交易")));
        when(channels.insert(any())).thenAnswer(i -> { AlertChannel r = i.getArgument(0); r.setId(7L); rows.add(r); return 1; });
        when(channels.selectList(any())).thenReturn(rows);
        when(channels.selectById(7L)).thenAnswer(i -> rows.get(0));
        when(channels.lock(7L)).thenAnswer(i -> rows.get(0));
        when(channels.updateById(any())).thenReturn(1);
        when(channels.deleteById(7L)).thenReturn(1);
        var sender = new AlertSender(json, "https://portal.test") {
            @Override RestClient client(CloseableHttpClient client) { return builder.build(); }
        };
        var service = new AlertChannelService(channels, spaces, cipher, json, sender);
        var factory = new AspectJProxyFactory(new AlertChannelController(service));
        factory.addAspect(new AuthorizationAspect());
        var mapper = mock(OperationAuditMapper.class);
        when(mapper.insert(any())).thenAnswer(i -> { audit.add(i.getArgument(0)); return 1; });
        var audits = new OperationAuditService(mapper, null, spaces, null, json, null);
        var support = new OperationAuditWebSupport(audits);
        mvc = MockMvcBuilders.standaloneSetup((AlertChannelController) factory.getProxy()).addInterceptors(support)
                .setControllerAdvice(new GlobalExceptionHandler(audits), support).build();
    }

    @AfterEach void clear() { PrincipalContextHolder.clear(); OperationAuditContext.clear(); }

    @Test void testBeforeSaveAndAfterEditWithoutExposingCredentials(CapturedOutput output) throws Exception {
        http.expect(org.springframework.test.web.client.ExpectedCount.twice(), requestTo("https://192.0.2.1/private-url"))
                .andExpect(header("Authorization", "private-header")).andExpect(header("X-ODW-Signature", org.hamcrest.Matchers.startsWith("sha256=")))
                .andRespond(withNoContent());
        mvc.perform(post(API + "/test").contentType(MediaType.APPLICATION_JSON).content(CREATE))
                .andExpect(jsonPath("$.data.success").value(true));
        assertThat(rows).isEmpty();
        String created = mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON).content(CREATE))
                .andExpect(jsonPath("$.data.secretConfigured").value(true)).andReturn().getResponse().getContentAsString();
        String listed = mvc.perform(get(API)).andExpect(jsonPath("$.data[0].spaceIds[0]").value(2))
                .andReturn().getResponse().getContentAsString();
        mvc.perform(put(API + "/7").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(jsonPath("$.data.enabled").value(false));
        mvc.perform(post(API + "/test").contentType(MediaType.APPLICATION_JSON).content("{\"id\":7}"))
                .andExpect(jsonPath("$.data.httpStatus").value(204));
        mvc.perform(get(API + "/7/refs")).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(delete(API + "/7")).andExpect(status().isOk());
        http.verify();
        assertThat(audit).extracting(OperationAudit::getAction).containsExactly(
                "ALERT_CHANNEL_CREATE", "ALERT_CHANNEL_DISABLE", "ALERT_CHANNEL_DELETE");
        assertThat(created + listed + rows.get(0).getTargetCipher() + json.writeValueAsString(audit) + output.getAll())
                .doesNotContain("private-url", "private-key", "private-header", "Authorization", "targetCipher");
    }

    @Test void rejectsReplacementAndSanitizesBadDraft(CapturedOutput output) throws Exception {
        mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON).content(CREATE)).andExpect(status().isOk());
        String change = "{\"id\":7,\"url\":\"https://192.0.2.3/other\"}";
        mvc.perform(post(API + "/test").contentType(MediaType.APPLICATION_JSON).content(change))
                .andExpect(jsonPath("$.data.success").value(false));
        mvc.perform(put(API + "/7").contentType(MediaType.APPLICATION_JSON).content(change)).andExpect(status().isBadRequest());
        mvc.perform(post(API + "/test").contentType(MediaType.APPLICATION_JSON).content("{\"url\":\"private-url\"}"))
                .andExpect(jsonPath("$.data.reason").value(org.hamcrest.Matchers.containsString("http(s)")));
        mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON).content("{\"id\":\"private-key\"}"))
                .andExpect(status().isBadRequest());
        verify(channels, never()).updateById(any());
        assertThat(output.getAll() + json.writeValueAsString(audit)).doesNotContain("private-key", "private-url");
    }

    @Test void deniesNonAdminAndDelegatedAdminBeforeAccess() throws Exception {
        for (var p : List.of(new CurrentPrincipal("2", "dev", "user", "local"),
                CurrentPrincipal.serviceUser(1L, "admin", "admin", "local", 9L, null, null))) {
            PrincipalContextHolder.setContext(p);
            mvc.perform(get(API)).andExpect(status().isForbidden());
            mvc.perform(post(API + "/test").contentType(MediaType.APPLICATION_JSON).content(CREATE)).andExpect(status().isForbidden());
            mvc.perform(delete(API + "/7")).andExpect(status().isForbidden());
        }
        verifyNoInteractions(channels);
    }

    @Test void referencesBlockDeletionAndAuthorizationNarrowingButAllowDisable() throws Exception {
        mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON).content(CREATE.replace("[2]","[2,3]")
                .replace("\"allSpaces\":false","\"allSpaces\":true"))).andExpect(status().isOk());
        when(channels.references(7L)).thenReturn(List.of(
                new com.onedata.portal.dto.portal.AlertChannelModels.Reference(3L,"Ops",9L,"daily")));
        mvc.perform(delete(API+"/7")).andExpect(status().isConflict()).andExpect(jsonPath("$.data[0].ruleName").value("daily"));
        mvc.perform(put(API+"/7").contentType(MediaType.APPLICATION_JSON).content("{\"spaceIds\":[2]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(API+"/7").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isOk());
        verify(channels,never()).deleteById(7L);
    }

    @Test void rotatesWholeTargetUnderCurrentKey() throws Exception {
        mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON).content(CREATE)).andExpect(status().isOk());
        var next = new PermissionCredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
        new CredentialKeyRotationRunner(mock(SpaceDatasourceAccountMapper.class), mock(DorisClusterMapper.class),
                next, channels).run(null);
        verify(channels).update(isNull(), argThat(w -> {
            w.getSqlSegment();
            var values = ((UpdateWrapper<AlertChannel>) w).getParamNameValuePairs().values();
            return values.stream().anyMatch(v -> v instanceof String s && next.isCurrent(s)
                    && next.decrypt(s).equals(cipher.decrypt(rows.get(0).getTargetCipher())));
        }));
    }
}
