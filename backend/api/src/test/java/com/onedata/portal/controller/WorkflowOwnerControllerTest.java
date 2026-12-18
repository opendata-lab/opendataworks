package com.onedata.portal.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.Space;
import com.onedata.portal.entity.SpaceMember;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.SpaceMapper;
import com.onedata.portal.mapper.SpaceMemberMapper;
import com.onedata.portal.service.SpaceAccessService;
import com.onedata.portal.service.WorkflowCommandService;
import com.onedata.portal.service.WorkflowService;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class WorkflowOwnerControllerTest {

    @BeforeAll
    static void initLambdaCache() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), SysUser.class);
    }

    private SpaceMapper spaceMapper;
    private SpaceMemberMapper memberMapper;
    private SysUserMapper userMapper;
    private DataWorkflowMapper workflowMapper;
    private SpaceAccessService spaces;
    private WorkflowCommandService commandService;
    private WorkflowService workflowService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        spaceMapper = mock(SpaceMapper.class);
        memberMapper = mock(SpaceMemberMapper.class);
        userMapper = mock(SysUserMapper.class);
        workflowMapper = mock(DataWorkflowMapper.class);
        spaces = new SpaceAccessService(spaceMapper, memberMapper, userMapper, workflowMapper, null, null,
                mock(org.springframework.context.ApplicationEventPublisher.class));
        commandService = new WorkflowCommandService(
                spaces, workflowMapper, null, null, null, null, null, null, null, null, null, null, null, null, null);
        workflowService = new WorkflowService(
                workflowMapper, null, null, null, null, null, commandService, null);
        WorkflowController controller = new WorkflowController(
                spaces, workflowService, null, null, null, null, null, null);
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new DataSpaceAdvice(spaces), new GlobalExceptionHandler())
                .build();

        Space s1 = new Space();
        s1.setId(1L);
        s1.setIsDefault(true);
        Space s2 = new Space();
        s2.setId(2L);
        s2.setIsDefault(false);
        when(spaceMapper.selectList(any())).thenReturn(List.of(s1, s2));
    }

    @AfterEach
    void tearDown() {
        PrincipalContextHolder.clear();
    }

    private SpaceMember member(long spaceId, long userId, String role) {
        SpaceMember m = new SpaceMember();
        m.setSpaceId(spaceId);
        m.setSubjectType("USER");
        m.setSubjectId(userId);
        m.setRole(role);
        return m;
    }

    private SysUser user(long id, String username, String nickname, boolean enabled) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(username);
        u.setNickname(nickname);
        u.setAccountType("USER");
        u.setEnabled(enabled);
        return u;
    }

    @Test
    void ownerOptionsExposesOnlySpaceEnabledDevelopersAndAdmins() throws Exception {
        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "alice", "user", "local"));
        when(memberMapper.selectList(any())).thenReturn(
                List.of(member(1L, 5L, "DEVELOPER")),
                List.of(member(1L, 5L, "DEVELOPER"), member(1L, 6L, "ADMIN")));
        when(userMapper.selectList(any())).thenReturn(List.of(
                user(5L, "alice", "Alice", true),
                user(6L, "bob", "Bob Admin", true)));

        mvc.perform(get("/v1/workflows/owner-options").param("spaceId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].id").value(5))
                .andExpect(jsonPath("$.data[0].displayName").value("Alice"))
                .andExpect(jsonPath("$.data[0].username").doesNotExist())
                .andExpect(jsonPath("$.data[1].id").value(6))
                .andExpect(jsonPath("$.data[1].displayName").value("Bob Admin"));
    }

    @Test
    void developerCanTransferAndClearOwnerViaDedicatedColumnUpdate() throws Exception {
        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "alice", "user", "local"));
        when(memberMapper.selectList(any())).thenReturn(List.of(member(1L, 5L, "DEVELOPER")));

        DataWorkflow existing = new DataWorkflow();
        existing.setId(10L);
        existing.setSpaceId(1L);
        existing.setOwnerUserId(5L);

        DataWorkflow transferred = new DataWorkflow();
        transferred.setId(10L);
        transferred.setSpaceId(1L);
        transferred.setOwnerUserId(6L);

        DataWorkflow cleared = new DataWorkflow();
        cleared.setId(10L);
        cleared.setSpaceId(1L);
        cleared.setOwnerUserId(null);

        when(workflowMapper.selectById(10L)).thenReturn(existing, existing, transferred, existing, existing, cleared);
        when(userMapper.selectById(6L)).thenReturn(user(6L, "bob", "Bob", true));
        when(memberMapper.selectOne(any())).thenReturn(member(1L, 6L, "ADMIN"));
        when(workflowMapper.updateOwnerUserId(10L, 1L, 6L)).thenReturn(1);
        when(workflowMapper.updateOwnerUserId(10L, 1L, null)).thenReturn(1);

        mvc.perform(put("/v1/workflows/10/owner")
                        .param("spaceId", "1")
                        .contentType(APPLICATION_JSON)
                        .content("{\"ownerUserId\":6,\"spaceId\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ownerUserId").value(6))
                .andExpect(jsonPath("$.data.ownerDisplayName").value("Bob"));

        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "alice", "user", "local"));
        mvc.perform(put("/v1/workflows/10/owner")
                        .param("spaceId", "1")
                        .contentType(APPLICATION_JSON)
                        .content("{\"ownerUserId\":null,\"spaceId\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ownerUserId").isEmpty());

        verify(workflowMapper).updateOwnerUserId(10L, 1L, 6L);
        verify(workflowMapper).updateOwnerUserId(10L, 1L, null);
        verify(workflowMapper, never()).updateById(any(DataWorkflow.class));
    }

    @Test
    void rejectsViewerCrossSpaceAndInvalidOwnerTarget() throws Exception {
        DataWorkflow wf1 = new DataWorkflow();
        wf1.setId(10L);
        wf1.setSpaceId(1L);
        DataWorkflow wf2 = new DataWorkflow();
        wf2.setId(20L);
        wf2.setSpaceId(2L);
        when(workflowMapper.selectById(10L)).thenReturn(wf1);
        when(workflowMapper.selectById(20L)).thenReturn(wf2);

        // VIEWER cannot update owner -> 403
        PrincipalContextHolder.setContext(new CurrentPrincipal("7", "viewer", "user", "local"));
        when(memberMapper.selectList(any())).thenReturn(List.of(member(1L, 7L, "VIEWER")));
        mvc.perform(put("/v1/workflows/10/owner")
                        .param("spaceId", "1")
                        .contentType(APPLICATION_JSON)
                        .content("{\"ownerUserId\":6}"))
                .andExpect(status().isForbidden());

        // Cross-space workflow (space 2 workflow under spaceId=1) -> 403
        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "alice", "user", "local"));
        when(memberMapper.selectList(any())).thenReturn(List.of(member(1L, 5L, "DEVELOPER"), member(2L, 5L, "DEVELOPER")));
        mvc.perform(put("/v1/workflows/20/owner")
                        .param("spaceId", "1")
                        .contentType(APPLICATION_JSON)
                        .content("{\"ownerUserId\":5}"))
                .andExpect(status().isForbidden());

        // Invalid target owner (VIEWER in space 1) -> 400
        PrincipalContextHolder.setContext(new CurrentPrincipal("5", "alice", "user", "local"));
        when(userMapper.selectById(7L)).thenReturn(user(7L, "viewer", "Viewer", true));
        when(memberMapper.selectOne(any())).thenReturn(member(1L, 7L, "VIEWER"));
        mvc.perform(put("/v1/workflows/10/owner")
                        .param("spaceId", "1")
                        .contentType(APPLICATION_JSON)
                        .content("{\"ownerUserId\":7}"))
                .andExpect(status().isBadRequest());

        verify(workflowMapper, never()).updateOwnerUserId(any(), any(), any());
    }

    @Test
    void ownerUserIdFieldUsesNeverUpdateStrategySoWorkflowSaveAndPublishCannotOverwriteIt() throws Exception {
        TableField annotation = DataWorkflow.class.getDeclaredField("ownerUserId").getAnnotation(TableField.class);
        assertNotNull(annotation);
        assertEquals(FieldStrategy.NEVER, annotation.updateStrategy());
    }
}
