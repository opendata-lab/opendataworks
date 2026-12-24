package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.portal.dto.workflow.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class SpaceAccessServiceTest {
    @BeforeAll
    static void initLambdaCache() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), SysUser.class);
    }
    private final SpaceMapper catalog = mock(SpaceMapper.class);
    private final SpaceMemberMapper members = mock(SpaceMemberMapper.class);
    private final SysUserMapper users = mock(SysUserMapper.class);
    private final DataTaskMapper tasks = mock(DataTaskMapper.class);
    private final DataWorkflowMapper workflows = mock(DataWorkflowMapper.class);
    private final SpaceAccessService access = new SpaceAccessService(catalog, members, users, workflows, tasks, null,
            mock(org.springframework.context.ApplicationEventPublisher.class));
    private final CurrentPrincipal alice = new CurrentPrincipal("5", "alice", "user", "local");
    private final CurrentPrincipal admin = new CurrentPrincipal("1", "admin", "admin", "local");

    private Space space(long id) {
        var row = new Space();
        row.setId(id);
        row.setIsDefault(id == 1);
        return row;
    }

    private SpaceMember role(long spaceId, String role) {
        var row = new SpaceMember();
        row.setSpaceId(spaceId);
        row.setRole(role);
        return row;
    }

    @AfterEach void clear() { PrincipalContextHolder.clear(); }

    @Test
    void delegatedScopeUsesBothMembershipsAndKeepsExplicitRoleAheadOfPublicRead() {
        when(catalog.selectList(any())).thenReturn(List.of(space(1), space(2), space(3), space(4), space(5)));
        var explicitAdmin = role(1, "ADMIN");
        var explicitDeveloper = role(2, "DEVELOPER");
        var userOnly = role(4, "ADMIN");
        for (var row : List.of(explicitAdmin, explicitDeveloper, userOnly)) row.setSubjectType("USER");
        var assistantDeveloper = role(1, "DEVELOPER");
        var assistantAdmin = role(2, "ADMIN");
        var publicAssistant = role(3, "ADMIN");
        var assistantOnly = role(5, "ADMIN");
        for (var row : List.of(assistantDeveloper, assistantAdmin, publicAssistant, assistantOnly))
            row.setSubjectType("SERVICE");
        var publicWithExplicit = role(1, "VIEWER");
        var publicOnly = role(3, "VIEWER");
        publicWithExplicit.setSubjectType(SpaceMember.ALL);
        publicOnly.setSubjectType(SpaceMember.ALL);
        when(members.selectList(any())).thenReturn(List.of(explicitAdmin, explicitDeveloper, userOnly,
                assistantDeveloper, assistantAdmin, publicAssistant, assistantOnly, publicWithExplicit, publicOnly));

        PrincipalContextHolder.setContext(CurrentPrincipal.serviceUser(5L, "alice", "user", "local", 9L, null, null));
        assertEquals(Map.of(1L, "DEVELOPER", 2L, "DEVELOPER", 3L, "VIEWER"), access.currentUserRoles());
        assertEquals(Set.of(1L, 2L, 3L), access.readable(null));
        var listed = access.currentMemberships();
        assertEquals(List.of(1L, 2L, 3L), listed.stream().map(row -> row.spaceId()).toList());
        assertEquals("MEMBER", listed.get(0).via());
        assertTrue(listed.get(0).publicReadOnly());
        assertEquals("ALL", listed.get(2).via());
        assertThrows(ForbiddenException.class, () -> access.bind(4L));
        assertThrows(ForbiddenException.class, () -> access.bind(5L));
        assertThrows(ForbiddenException.class, () -> access.require(3L, true));
        access.bind(1L);
        assertEquals("DEVELOPER", access.currentRole());
        assertThrows(ForbiddenException.class, access::requireTableWriter);

        when(members.selectList(any())).thenReturn(List.of(explicitAdmin, explicitDeveloper, userOnly,
                publicWithExplicit, publicOnly));
        PrincipalContextHolder.setContext(alice);
        assertEquals(Map.of(1L, "ADMIN", 2L, "DEVELOPER", 3L, "VIEWER", 4L, "ADMIN"), access.currentUserRoles());
    }

    @Test
    void oldServiceTokenUsesOnlyDefaultAndEachRequestReloadsMembership() {
        when(catalog.selectList(any())).thenReturn(List.of(space(1)));
        when(members.selectList(any())).thenReturn(List.of(role(1, "DEVELOPER")));
        PrincipalContextHolder.setContext(CurrentPrincipal.service(9L));
        assertEquals(1L, access.target(null, true));
        assertEquals("DEVELOPER", access.list().get(0).role());
        when(members.selectList(any())).thenReturn(List.of());
        access.bind(1L);
        assertThrows(ForbiddenException.class, access::requireTableWriter);
        PrincipalContextHolder.setContext(CurrentPrincipal.service(9L));
        assertTrue(access.list().isEmpty());
        assertThrows(ForbiddenException.class, () -> access.target(null, false));
        PrincipalContextHolder.bindSpace(1L);
        assertThrows(ForbiddenException.class, access::requireTableWriter);
    }

    @Test
    void developmentNeverAllowsTableWritesOrAnotherSpacesPublishOrImport() {
        when(catalog.selectList(any())).thenReturn(List.of(space(1), space(2)));
        when(members.selectList(any())).thenReturn(List.of(role(1, "DEVELOPER"), role(2, "VIEWER")));
        PrincipalContextHolder.setContext(alice);
        assertThrows(IllegalArgumentException.class, () -> access.target(null, true));
        assertEquals(1, access.target(1L, true));
        access.require(2L, false);
        access.bind(2L);
        assertThrows(ForbiddenException.class, access::requireTableWriter);
        var viewerWorkflow = new DataWorkflow();
        viewerWorkflow.setSpaceId(2L);
        when(workflows.selectById(8L)).thenReturn(viewerWorkflow);
        var dolphin = mock(DolphinSchedulerService.class);
        var publish = new WorkflowPublishService(access, null, null, workflows, tasks, null, null, null,
                null, null, dolphin, null, null, null, null, null, null, null);
        var request = new WorkflowPublishRequest();
        request.setOperation("online");
        assertThrows(ForbiddenException.class, () -> publish.publish(8L, request));
        var importer = new WorkflowDefinitionLifecycleService(access, null, null, dolphin, null,
                null, null, null, workflows, null, null, tasks, null, null, null);
        var preview = new WorkflowImportPreviewRequest();
        preview.setSpaceId(2L);
        assertThrows(ForbiddenException.class, () -> importer.preview(preview));
        var commit = new WorkflowImportCommitRequest();
        commit.setSpaceId(2L);
        assertThrows(ForbiddenException.class, () -> importer.commit(commit));
        verifyNoInteractions(dolphin);
        when(members.selectList(any())).thenReturn(List.of(role(2, "VIEWER")));
        PrincipalContextHolder.setContext(alice);
        access.bind(2L);
        assertThrows(ForbiddenException.class, access::requireTableWriter);
    }

    @Test
    void spaceAdminCanWriteWorkflowsAndTablesWithoutPlatformRights() {
        when(catalog.selectList(any())).thenReturn(List.of(space(1), space(2)));
        when(members.selectList(any())).thenReturn(List.of(role(1, "ADMIN"), role(2, "VIEWER")));
        var workflow = new DataWorkflow();
        workflow.setSpaceId(1L);
        when(workflows.selectById(8L)).thenReturn(workflow);
        PrincipalContextHolder.setContext(alice);
        assertEquals(1L, access.target(1L, true));
        assertEquals(1L, access.workflow(8L, true));
        access.bind(1L);
        access.requireTableWriter();
        assertThrows(ForbiddenException.class, () -> access.require(2L, true));
        assertThrows(ForbiddenException.class, () -> access.members(2L));
    }

    @Test
    void optionsFollowStoredWorkflowOnlyWithinSelectedSpace() {
        PrincipalContextHolder.setContext(admin);
        when(catalog.selectList(any())).thenReturn(List.of(space(1), space(2)));
        when(members.selectList(any())).thenReturn(List.of(role(1, "ADMIN"), role(2, "ADMIN")));
        when(workflows.selectCount(any())).thenReturn(3L);
        assertEquals(3L, access.list().get(0).workflowCount());
        var row = new DataWorkflow();
        row.setSpaceId(1L);
        when(workflows.selectById(8L)).thenReturn(row);
        var scheduler = mock(DolphinSchedulerService.class);
        assertThrows(ForbiddenException.class, () -> access.optionTarget(scheduler, 2L, 8L, null));
        verifyNoInteractions(scheduler);
        var legacy = new DolphinConfig();
        legacy.setId(9L);
        when(scheduler.target(row)).thenReturn(legacy);
        assertSame(legacy, access.optionTarget(scheduler, 1L, 8L, 9L));
        assertThrows(ForbiddenException.class, () -> access.optionTarget(scheduler, 1L, 8L, 10L));
    }

    @Test
    void forgedWorkflowTaskAndCascadeFailBeforeMutationEvenForAdmin() {
        PrincipalContextHolder.setContext(admin);
        when(catalog.selectList(any())).thenReturn(List.of(space(1), space(2)));
        when(members.selectList(any())).thenReturn(List.of(role(1, "ADMIN"), role(2, "ADMIN")));
        DataWorkflow workflow = new DataWorkflow();
        workflow.setSpaceId(1L);
        workflow.setWorkflowCode(22L);
        when(workflows.selectById(5L)).thenReturn(workflow);
        var relations = mock(WorkflowTaskRelationMapper.class);
        var relation = new WorkflowTaskRelation();
        relation.setTaskId(8L);
        when(relations.selectList(any())).thenReturn(List.of(relation));
        DataTask task = new DataTask();
        task.setId(8L);
        task.setSpaceId(2L);
        when(tasks.selectBatchIds(anyCollection())).thenReturn(List.of(task));
        var dolphin = mock(DolphinSchedulerService.class);
        var bindings = mock(WorkflowTaskRelationService.class);
        when(bindings.collectTaskIds(any())).thenReturn(List.of(8L));
        var commands = new WorkflowCommandService(access, workflows, relations, dolphin, tasks, null,
                null, null, null, null, null, null, null, bindings, null);
        var request = new WorkflowDefinitionRequest();
        request.setSpaceId(2L);
        assertThrows(ForbiddenException.class, () -> commands.updateWorkflow(5L, request));
        request.setSpaceId(1L);
        assertThrows(ForbiddenException.class, () -> commands.createWorkflow(request));
        assertThrows(ForbiddenException.class, () -> commands.deleteWorkflow(5L, true));
        verifyNoInteractions(dolphin);
        verify(workflows, never()).insert(any(DataWorkflow.class));
        verify(tasks, never()).deleteBatchIds(anyCollection());

        task.setDeleted(1);
        when(tasks.selectDeletedByTaskCode("shared")).thenReturn(task);
        var archive = new DataTaskIdentityArchiver(tasks);
        assertThrows(com.onedata.portal.exception.BusinessException.class,
                () -> archive.releaseDeletedTaskCode(1L, "shared"));
        verify(tasks, never()).archiveUniqueIdentity(any(), any(), any(), any());
    }

    @Test void platformManagementIsIndependentOfExplicitAndPublicMembership() {
        when(catalog.selectList(any())).thenReturn(List.of(space(1), space(2)));
        var all = role(1, "VIEWER");
        all.setSubjectType("ALL");
        when(members.selectList(any())).thenReturn(List.of(role(1, "DEVELOPER"), all), List.of(all), List.of());
        PrincipalContextHolder.setContext(admin);
        assertEquals(2, access.manageable().size());
        access.requireManager(2L);
        assertThrows(ForbiddenException.class, () -> access.require(2L, false));
        assertEquals(List.of("DEVELOPER"), access.list().stream().map(SpaceAccessService.Summary::role).toList());
        PrincipalContextHolder.setContext(admin);
        assertEquals("VIEWER", access.list().get(0).role());
        access.bind(1L);
        assertThrows(ForbiddenException.class, access::requireTableWriter);
        PrincipalContextHolder.setContext(admin);
        assertTrue(access.list().isEmpty());
    }

    @Test
    void noPrincipalIsDeniedAndMembershipWritesValidateRealAccount() {
        assertThrows(ForbiddenException.class, () -> access.readable(null));
        PrincipalContextHolder.setContext(admin);
        when(catalog.selectList(any())).thenReturn(List.of(space(1)));
        SysUser user = new SysUser();
        user.setAccountType("SERVICE");
        user.setEnabled(false);
        when(users.selectById(2L)).thenReturn(user);
        assertThrows(IllegalArgumentException.class,
                () -> access.saveMember(1L, "SERVICE", 2L, "DEVELOPER", true));
        user.setEnabled(true);
        assertThrows(IllegalArgumentException.class,
                () -> access.saveMember(1L, "USER", 2L, "VIEWER", true));
        assertThrows(IllegalArgumentException.class,
                () -> access.saveMember(1L, "SERVICE", 2L, "OWNER", true));
        access.saveMember(1L, "SERVICE", 2L, "VIEWER", true);
        verify(members).insert(any(SpaceMember.class));
    }

    @Test
    void ownerOptionsAndValidationEnforceEnabledSpaceDeveloperOrAdminUser() {
        when(catalog.selectList(any())).thenReturn(List.of(space(1), space(2)));
        var devMember = role(1, "DEVELOPER");
        devMember.setSubjectType("USER");
        devMember.setSubjectId(5L);
        var adminMember = role(1, "ADMIN");
        adminMember.setSubjectType("USER");
        adminMember.setSubjectId(6L);
        var viewerMember = role(1, "VIEWER");
        viewerMember.setSubjectType("USER");
        viewerMember.setSubjectId(7L);

        when(members.selectList(any())).thenReturn(List.of(devMember), List.of(devMember, adminMember));

        SysUser devUser = new SysUser();
        devUser.setId(5L);
        devUser.setUsername("alice");
        devUser.setNickname("Alice Dev");
        devUser.setAccountType("USER");
        devUser.setEnabled(true);

        SysUser adminUser = new SysUser();
        adminUser.setId(6L);
        adminUser.setUsername("bob");
        adminUser.setNickname("");
        adminUser.setAccountType("USER");
        adminUser.setEnabled(true);

        SysUser disabledUser = new SysUser();
        disabledUser.setId(8L);
        disabledUser.setUsername("disabled");
        disabledUser.setAccountType("USER");
        disabledUser.setEnabled(false);

        SysUser serviceAccount = new SysUser();
        serviceAccount.setId(9L);
        serviceAccount.setUsername("svc");
        serviceAccount.setAccountType("SERVICE");
        serviceAccount.setEnabled(true);

        SysUser viewerUser = new SysUser();
        viewerUser.setId(7L);
        viewerUser.setUsername("viewer");
        viewerUser.setAccountType("USER");
        viewerUser.setEnabled(true);

        SysUser otherSpaceUser = new SysUser();
        otherSpaceUser.setId(10L);
        otherSpaceUser.setUsername("outsider");
        otherSpaceUser.setAccountType("USER");
        otherSpaceUser.setEnabled(true);

        when(users.selectList(any())).thenReturn(List.of(devUser, adminUser));
        when(users.selectById(5L)).thenReturn(devUser);
        when(users.selectById(6L)).thenReturn(adminUser);
        when(users.selectById(7L)).thenReturn(viewerUser);
        when(users.selectById(8L)).thenReturn(disabledUser);
        when(users.selectById(9L)).thenReturn(serviceAccount);
        when(users.selectById(10L)).thenReturn(otherSpaceUser);
        when(members.selectOne(any())).thenReturn(devMember, adminMember, viewerMember, null);

        PrincipalContextHolder.setContext(alice);
        var options = access.ownerOptions(1L);
        assertEquals(List.of(
                new SpaceAccessService.OwnerOption(5L, "Alice Dev"),
                new SpaceAccessService.OwnerOption(6L, "bob")), options);
        assertThrows(ForbiddenException.class, () -> access.ownerOptions(2L));

        // null (empty/cleared) is allowed
        access.requireValidOwner(1L, null);
        // enabled DEVELOPER / ADMIN USER in this space is allowed
        access.requireValidOwner(1L, 5L);
        access.requireValidOwner(1L, 6L);
        // VIEWER, cross-space user, disabled user, SERVICE account, invalid id are rejected
        assertThrows(IllegalArgumentException.class, () -> access.requireValidOwner(1L, 7L));
        assertThrows(IllegalArgumentException.class, () -> access.requireValidOwner(1L, 10L));
        assertThrows(IllegalArgumentException.class, () -> access.requireValidOwner(1L, 8L));
        assertThrows(IllegalArgumentException.class, () -> access.requireValidOwner(1L, 9L));
        assertThrows(IllegalArgumentException.class, () -> access.requireValidOwner(1L, 0L));
        assertThrows(IllegalArgumentException.class, () -> access.requireValidOwner(1L, 999L));

        assertEquals(5L, access.defaultOwnerForCurrentUser(1L));
        PrincipalContextHolder.setContext(CurrentPrincipal.service(9L));
        assertNull(access.defaultOwnerForCurrentUser(1L));
    }

    @Test
    void membershipChangesEmitOnlyForActualHumanUserTransitionsNeverAllServiceOrNoOp() {
        var published = new java.util.ArrayList<Object>();
        var svc = new SpaceAccessService(catalog, members, users, workflows, tasks, null, published::add);
        PrincipalContextHolder.setContext(admin);
        when(catalog.selectList(any())).thenReturn(List.of(space(1)));
        when(members.selectList(any())).thenReturn(List.of(role(1, "ADMIN")));

        SysUser human = new SysUser();
        human.setId(5L); human.setAccountType("USER"); human.setEnabled(true);
        SysUser serviceAcct = new SysUser();
        serviceAcct.setId(9L); serviceAcct.setAccountType("SERVICE"); serviceAcct.setEnabled(true);
        when(users.selectById(5L)).thenReturn(human);
        when(users.selectById(9L)).thenReturn(serviceAcct);

        // ALL and SERVICE never emit
        svc.saveMember(1L, SpaceMember.ALL, 0L, "VIEWER", true);
        svc.saveMember(1L, "SERVICE", 9L, "VIEWER", true);
        assertTrue(published.isEmpty());

        // USER add emits ADDED:DEVELOPER
        svc.saveMember(1L, "USER", 5L, "DEVELOPER", true);
        assertEquals(1, published.size());
        var added = assertInstanceOf(com.onedata.portal.dto.portal.NotificationModels.MembershipChangedEvent.class, published.get(0));
        assertEquals("ADDED:DEVELOPER", added.detailCode());

        // No-op role save does NOT emit
        SpaceMember existing = role(1, "DEVELOPER");
        existing.setSubjectType("USER"); existing.setSubjectId(5L);
        when(members.selectOne(any())).thenReturn(existing);
        svc.saveMember(1L, "USER", 5L, "DEVELOPER", false);
        assertEquals(1, published.size());

        // Role demotion emits ROLE_CHANGED:DEVELOPER:VIEWER
        when(members.update(any(), any())).thenReturn(1);
        svc.saveMember(1L, "USER", 5L, "VIEWER", false);
        assertEquals(2, published.size());
        assertEquals("ROLE_CHANGED:DEVELOPER:VIEWER",
                ((com.onedata.portal.dto.portal.NotificationModels.MembershipChangedEvent) published.get(1)).detailCode());

        // Remove emits REMOVED without extra ALL query; remove when absent emits nothing
        when(members.delete(any())).thenReturn(1, 0);
        svc.removeMember(1L, "USER", 5L);
        svc.removeMember(1L, "USER", 5L);
        assertEquals(3, published.size());
        assertEquals("REMOVED",
                ((com.onedata.portal.dto.portal.NotificationModels.MembershipChangedEvent) published.get(2)).detailCode());
        verify(members, times(2)).selectOne(any()); // only from the two saveMember(update) calls above, never removeMember

        // Publish exception never fails the membership write
        var failingSvc = new SpaceAccessService(catalog, members, users, workflows, tasks, null, e -> {
            throw new RuntimeException("bus down");
        });
        assertDoesNotThrow(() -> failingSvc.saveMember(1L, "USER", 5L, "DEVELOPER", true));
    }

    @Test
    void membershipsOfADeletedSpaceGrantNothing() {
        // 空间 2 已删除：catalog 只返回未删除的空间，成员记录还在（回收期内保留），但角色不能生效
        PrincipalContextHolder.setContext(new CurrentPrincipal("7", "alice", "user", "local"));
        when(catalog.selectList(any())).thenReturn(List.of(space(1)));
        when(members.selectList(any())).thenReturn(List.of(role(1, "DEVELOPER"), role(2, "ADMIN")));
        assertThrows(ForbiddenException.class, () -> access.requireManager(2L));
        assertEquals(List.of(1L), access.list().stream().map(SpaceAccessService.Summary::id).toList());
    }
}
