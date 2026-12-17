package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.dolphin.DolphinProject;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.dolphin.DolphinOpenApiClient;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.*;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.*;

class SpaceProjectServiceTest {
    private final RuntimeBindingLock lock = mock(RuntimeBindingLock.class);
    private final DolphinConfigMapper rows = mock(DolphinConfigMapper.class);
    private final DolphinConfigService configs = new DolphinConfigService(rows, lock);
    private final SpaceMapper spaces = mock(SpaceMapper.class);
    private final DolphinOpenApiClient api = mock(DolphinOpenApiClient.class);
    private final SpaceAccessService access = mock(SpaceAccessService.class);
    private final SpaceProjectService projects = new SpaceProjectService(lock, configs, spaces, api, access);
    private final DolphinConfig env = new DolphinConfig();
    private final long code = 9007199254740993L;

    @AfterEach void clear() { PrincipalContextHolder.clear(); }

    @BeforeEach void setup() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "creator", "admin", "local"));
        env.setId(7L);
        env.setIsActive(true);
        env.setUrl("http://dolphin.test");
        env.setToken("test");
        env.setProjectName("original");
        when(rows.selectById(7L)).thenReturn(env);
    }

    @Test void onlyCreatedWithBusinessSuccessReturnsTheFullCode() {
        var builder = RestClient.builder();
        var http = MockRestServiceServer.bindTo(builder).build();
        var client = new DolphinOpenApiClient(new ObjectMapper(), builder);
        String success = "{\"code\":0,\"data\":{\"code\":" + code + "}}";
        for (var response : new Object[][] {{201, "{\"code\":1}"}, {200, success}, {201, success}}) {
            http.expect(requestTo("http://dolphin.test/projects")).andExpect(method(HttpMethod.POST))
                    .andExpect(content().string("projectName=sample&description=marker"))
                    .andRespond(withStatus(HttpStatus.valueOf((Integer) response[0]))
                            .contentType(MediaType.APPLICATION_JSON).body((String) response[1]));
        }
        for (int i = 0; i < 2; i++)
            assertThrows(IllegalStateException.class, () -> client.createProject(env, "sample", "marker"));
        assertEquals(code, client.createProject(env, "sample", "marker"));
        http.verify();
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void savesOnlyAfterReadingBackThisRequestEvenOnTimeout(boolean timeout) {
        var remote = new AtomicReference<DolphinProject>();
        when(api.getProject(eq(env), anyString())).thenAnswer(call -> remote.get());
        when(api.createProject(eq(env), anyString(), anyString())).thenAnswer(call -> {
            var project = new DolphinProject();
            project.setCode(code);
            project.setName(call.getArgument(1));
            project.setDescription(call.getArgument(2));
            remote.set(project);
            if (timeout) throw new ResourceAccessException("timeout");
            return code;
        });
        when(spaces.insert(any(Space.class))).thenAnswer(call -> {
            call.getArgument(0, Space.class).setId(2L);
            return 1;
        });
        Space created = projects.create("second", 7L, "USER", 1L, true);
        verify(access).insertMember(2L, "USER", 1L, "ADMIN");
        verify(access).insertMember(2L, "ALL", 0L, "VIEWER");
        assertEquals(code, created.getProjectCode());
        assertEquals(remote.get().getName(), created.getProjectName());
        var order = inOrder(lock, rows, api, spaces);
        order.verify(lock).acquire();
        order.verify(rows).selectById(7L);
        order.verify(api).createProject(eq(env), eq(created.getProjectName()), anyString());
        order.verify(api).getProject(env, created.getProjectName());
        order.verify(spaces).insert(created);
        verify(api, times(1)).createProject(any(), any(), any());

        created.setId(2L);
        when(rows.space(2L)).thenReturn(created);
        var draft = new DataWorkflow();
        draft.setSpaceId(2L);
        configs.bindDraft(draft, null, null);
        var scheduler = new DolphinSchedulerService(configs, new ObjectMapper(), api);
        var target = scheduler.target(draft);
        assertEquals(created.getProjectName(), target.getProjectName());
        when(api.getProject(target, created.getProjectName())).thenReturn(remote.get());
        when(api.createOrUpdateProcessDefinition(target, code, "draft", "", null, null,
                "[]", "[]", "[]", null, null)).thenReturn(123L);
        assertEquals(123L, scheduler.syncWorkflowAtTarget(target, 0, "draft", null,
                java.util.List.of(), null, null, null));
        assertThrows(ForbiddenException.class, () -> scheduler.spaceTarget(2L, 7L, 42L));
    }

    @Test void refusesAnExistingNameAndAnUnrelatedTimeoutResult() {
        var other = new DolphinProject();
        other.setCode(code);
        when(api.getProject(any(), any())).thenReturn(other, null, other);
        assertThrows(IllegalStateException.class, () -> projects.create("second", 7L, null, null, false));
        verify(api, never()).createProject(any(), any(), any());
        when(api.createProject(any(), any(), any())).thenThrow(new ResourceAccessException("timeout"));
        assertThrows(IllegalStateException.class, () -> projects.create("second", 7L, null, null, false));
        verify(spaces, never()).insert(any(Space.class));
    }

    @Test void explicitDefaultBindingVerifiesBeforePinningAndCannotMove() {
        var space = new Space();
        space.setIsDefault(true);
        when(spaces.selectOne(any())).thenReturn(space);
        var project = new DolphinProject();
        project.setName("original");
        project.setCode(code);
        when(api.getProject(env, "original")).thenReturn(project);
        assertEquals(code, projects.bindDefault(7L, false).getProjectCode());
        verify(spaces).updateById(space);
        assertThrows(IllegalStateException.class, () -> projects.bindDefault(8L, false));
        verify(api, never()).createProject(any(), any(), any());
    }

    @Test void spaceSurvivesDefaultChangeAndRejectsRecreatedProjectAndForgedTargets() {
        var space = new Space();
        space.setIsDefault(true);
        space.setDolphinConfigId(7L);
        space.setProjectName("fixed");
        space.setProjectCode(code);
        when(rows.space(1L)).thenReturn(space);
        var other = new DolphinConfig();
        other.setId(8L);
        other.setIsActive(true);
        when(rows.selectById(8L)).thenReturn(other);
        configs.setDefault(8L);
        var workflow = new DataWorkflow();
        workflow.setSpaceId(1L);
        configs.bindDraft(workflow, null, null);
        assertEquals(7L, workflow.getDolphinConfigId());
        assertEquals(code, workflow.getProjectCode());
        assertThrows(ForbiddenException.class, () -> configs.bindDraft(workflow, 8L, null));
        assertThrows(ForbiddenException.class, () -> configs.bindDraft(workflow, null, 42L));
        var scheduler = new DolphinSchedulerService(configs, new ObjectMapper(), api);
        var target = scheduler.target(workflow);
        assertEquals("fixed", target.getProjectName());
        assertEquals("original", env.getProjectName());
        var replacement = new DolphinProject();
        replacement.setCode(42L);
        when(api.getProject(target, "fixed")).thenReturn(null, replacement);
        assertThrows(IllegalStateException.class, () -> scheduler.getProjectCodeAtTarget(target));
        assertThrows(IllegalStateException.class, () -> scheduler.getProjectCodeAtTarget(target));
        verify(api, never()).createProject(any(), any(), any());
        when(rows.countSpaces(7L)).thenReturn(1L);
        assertThrows(IllegalStateException.class, () -> configs.delete(7L));
        workflow.setDolphinConfigId(8L);
        workflow.setProjectCode(41L);
        assertEquals("41", scheduler.target(workflow).getProjectCode());
    }
}
