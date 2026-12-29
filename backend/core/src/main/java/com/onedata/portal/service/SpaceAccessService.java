package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.dto.portal.NotificationModels.MembershipChangedEvent;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.permission.SubjectAccessService;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class SpaceAccessService {
    private final SpaceMapper spaces;
    private final SpaceMemberMapper members;
    private final SysUserMapper users;
    private final DataWorkflowMapper workflows;
    private final DataTaskMapper tasks;
    private final DolphinConfigMapper configs;
    private final ApplicationEventPublisher events;

    private static final List<String> ROLE_ORDER = List.of("VIEWER", "DEVELOPER", "ADMIN");

    private record Access(List<Space> all, Map<Long, String> roles, Set<Long> explicit, Set<Long> publicSpaces) {}

    private Access access() {
        var principal = PrincipalContextHolder.getContext();
        if (principal == null) throw new ForbiddenException("缺少空间访问主体");
        return PrincipalContextHolder.cached(SpaceAccessService.class, () -> {
            // 已删除（回收期内或已清理）的空间对所有人隐藏，成员关系不再生效
            List<Space> all = spaces.selectList(Wrappers.<Space>lambdaQuery().isNull(Space::getDeletedAt).orderByAsc(Space::getId));
            Long caller = principal.getAccountType() == CurrentPrincipal.AccountType.USER
                    && principal.getAuthenticationMethod() == CurrentPrincipal.AuthenticationMethod.SERVICE_TOKEN
                    ? principal.getCallerServiceAccountId() : null;
            Map<Long, String> roles = new LinkedHashMap<>();
            Map<Long, String> callerRoles = new HashMap<>();
            Set<Long> explicit = new HashSet<>();
            Set<Long> publicSpaces = new HashSet<>();
            for (var m : members.selectList(SpaceMemberMapper.effectiveFor(principal, caller))) {
                Long id = m.getSpaceId();
                if (SpaceMember.ALL.equals(m.getSubjectType())) {
                    publicSpaces.add(id);
                    roles.putIfAbsent(id, "VIEWER");
                } else if (caller != null && "SERVICE".equals(m.getSubjectType())) {
                    callerRoles.put(id, m.getRole());
                } else {
                    explicit.add(id);
                    roles.put(id, m.getRole());
                }
            }
            // 成员记录在回收期内保留（恢复要用），但已删除空间的角色一律不生效
            Set<Long> activeIds = all.stream().map(Space::getId).collect(java.util.stream.Collectors.toSet());
            roles.keySet().retainAll(activeIds);
            explicit.retainAll(activeIds);
            publicSpaces.retainAll(activeIds);
            if (caller != null) {
                roles.keySet().retainAll(callerRoles.keySet());
                roles.replaceAll((id, role) ->
                        ROLE_ORDER.indexOf(role) <= ROLE_ORDER.indexOf(callerRoles.get(id)) ? role : callerRoles.get(id));
            }
            return new Access(all, roles, explicit, publicSpaces);
        });
    }

    public List<SubjectAccessService.Access> currentMemberships() {
        Access scope = access();
        return scope.all.stream().filter(s -> scope.roles.containsKey(s.getId()))
                .map(s -> new SubjectAccessService.Access(s.getId(), s.getName(), scope.roles.get(s.getId()),
                        scope.explicit.contains(s.getId()) ? "MEMBER" : "ALL", scope.publicSpaces.contains(s.getId())))
                .toList();
    }

    public record Summary(Long id, String name, boolean isDefault, String role,
                          Long dolphinConfigId, String configName, String projectName, String projectCode, long workflowCount) {}

    public List<Summary> list() {
        Access scope = access();
        return scope.all.stream().filter(s -> scope.roles.containsKey(s.getId())).map(s -> {
            var config = s.getDolphinConfigId() == null ? null : configs.selectById(s.getDolphinConfigId());
            return new Summary(s.getId(), s.getName(), s.getIsDefault(), scope.roles.get(s.getId()),
                    s.getDolphinConfigId(), config == null ? null : config.getConfigName(),
                    s.getProjectName(), Objects.toString(s.getProjectCode(), null),
                    workflows.selectCount(Wrappers.<DataWorkflow>lambdaQuery().eq(DataWorkflow::getSpaceId, s.getId())));
        }).toList();
    }

    public Set<Long> readable(Long spaceId) {
        if (spaceId == null) spaceId = PrincipalContextHolder.spaceId();
        if (spaceId == null) return access().roles.keySet();
        require(spaceId, false);
        return Set.of(spaceId);
    }

    public Map<Long, String> currentUserRoles() {
        return Collections.unmodifiableMap(access().roles);
    }

    public Map<Long, String> spaceNames() {
        Map<Long, String> map = new LinkedHashMap<>();
        for (Space s : access().all) {
            if (s != null && s.getId() != null) map.put(s.getId(), s.getName());
        }
        return map;
    }

    /** 仅当当前主体可访问该空间时返回空间名称，避免泄露未验证空间信息。 */
    public String verifiedSpaceName(Long spaceId) {
        if (spaceId == null || PrincipalContextHolder.getContext() == null) return null;
        try {
            Access scope = access();
            if (!scope.roles.containsKey(spaceId) && !PrincipalContextHolder.require().isAdmin()) return null;
            return scope.all.stream().filter(s -> spaceId.equals(s.getId())).map(Space::getName).findFirst().orElse(null);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    public boolean isMember(Long spaceId) {
        if (spaceId == null || PrincipalContextHolder.getContext() == null) return false;
        try {
            return access().roles.containsKey(spaceId);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /** 仅当工作流归属指定空间且当前主体是该空间成员时返回名称。 */
    public String verifiedWorkflowName(Long workflowId, Long spaceId) {
        if (workflowId == null || workflowId <= 0 || spaceId == null || !isMember(spaceId) || workflows == null) return null;
        try {
            DataWorkflow row = workflows.selectById(workflowId);
            return row != null && spaceId.equals(row.getSpaceId()) ? row.getWorkflowName() : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** 仅当任务归属指定空间且当前主体是该空间成员时返回名称。 */
    public String verifiedTaskName(Long taskId, Long spaceId) {
        if (taskId == null || taskId <= 0 || spaceId == null || !isMember(spaceId) || tasks == null) return null;
        try {
            DataTask row = tasks.selectById(taskId);
            return row != null && spaceId.equals(row.getSpaceId()) ? row.getTaskName() : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static boolean canDevelop(String role) {
        return "DEVELOPER".equals(role) || "ADMIN".equals(role);
    }

    public void require(Long spaceId, boolean write) {
        match(spaceId, PrincipalContextHolder.spaceId());
        String role = access().roles.get(spaceId);
        if (role == null || (write && !canDevelop(role)))
            throw new ForbiddenException("无权访问或修改该空间");
    }

    public void bind(Long id) {
        if (id == null || id <= 0) throw new IllegalArgumentException("请指定正整数 spaceId");
        match(id, PrincipalContextHolder.spaceId());
        if (!access().roles.containsKey(id))
            throw new ForbiddenException("你还不是空间 " + id + " 的成员，请联系空间管理员");
        PrincipalContextHolder.bindSpace(id);
        var audit = OperationAuditContext.active();
        if (audit != null && OperationAuditService.CAT_EXPORT.equals(audit.category())) auditVerifiedSpace(access(), id);
    }

    public <T> T inSpace(Long id, java.util.function.Supplier<T> action) {
        return PrincipalContextHolder.runWith(PrincipalContextHolder.require(), () -> {
            bind(id);
            return action.get();
        });
    }

    public Long current() {
        Long id = PrincipalContextHolder.spaceId();
        if (id == null) throw new IllegalArgumentException("请指定 spaceId");
        require(id, false);
        return id;
    }

    public String currentRole() {
        return access().roles.get(current());
    }

    public void requireTableWriter() {
        if (!"ADMIN".equals(currentRole())) throw new ForbiddenException("需要当前空间的管理员权限");
    }

    public void requireAdmin(Long spaceId) {
        requireAdmin(spaceId, "需要当前空间的管理员权限");
    }

    public void requireAdmin(Long spaceId, String message) {
        match(spaceId, PrincipalContextHolder.spaceId());
        if (!"ADMIN".equals(access().roles.get(spaceId))) {
            throw new ForbiddenException(message != null ? message : "需要当前空间的管理员权限");
        }
    }

    public Long target(Long id, boolean write) {
        if (id == null) {
            List<Space> all = access().all;
            if (all.size() != 1 || !all.get(0).getIsDefault())
                throw new IllegalArgumentException("请指定 spaceId");
            id = all.get(0).getId();
        }
        require(id, write);
        return id;
    }

    public static void match(Long actual, Long requested) {
        if (requested != null && !requested.equals(actual))
            throw new ForbiddenException("资源不属于指定空间");
    }

    public Long workflow(Long id, boolean write) {
        DataWorkflow workflow = workflows.selectById(id);
        if (workflow == null) throw new ForbiddenException("无权访问该工作流");
        require(workflow.getSpaceId(), write);
        return workflow.getSpaceId();
    }

    /** Migrated workflows may have a different binding from new drafts in their space. */
    public DolphinConfig optionTarget(DolphinSchedulerService scheduler, Long spaceId, Long workflowId, Long configId) {
        Long selected = target(spaceId, false);
        if (workflowId == null) return scheduler.spaceTarget(selected, configId, null);
        DataWorkflow workflow = workflows.selectById(workflowId);
        if (workflow == null) throw new ForbiddenException("无权访问该工作流");
        match(workflow.getSpaceId(), selected);
        var config = scheduler.target(workflow);
        match(config.getId(), configId);
        return config;
    }

    public Long task(Long id) {
        DataTask task = tasks.selectById(id);
        if (task == null) throw new ForbiddenException("无权访问该任务");
        require(task.getSpaceId(), false);
        return task.getSpaceId();
    }

    public void checkTasks(Long spaceId, Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        Set<Long> unique = new HashSet<>(ids);
        var rows = tasks.selectBatchIds(unique);
        if (rows.size() != unique.size() || rows.stream().anyMatch(t -> !spaceId.equals(t.getSpaceId())))
            throw new ForbiddenException("任务不存在或不属于当前空间");
    }

    public Set<Long> visibleTasks(Collection<Long> ids) {
        Set<Long> allowed = readable(null);
        if (ids.isEmpty() || allowed.isEmpty()) return Set.of();
        return tasks.selectList(Wrappers.<DataTask>lambdaQuery().select(DataTask::getId)
                .in(DataTask::getId, ids).in(DataTask::getSpaceId, allowed))
                .stream().map(DataTask::getId).collect(Collectors.toSet());
    }

    public boolean canReadWorkflow(Long id) {
        DataWorkflow row = id == null ? null : workflows.selectById(id);
        return row != null && readable(null).contains(row.getSpaceId());
    }

    public boolean workflowInSpace(Long id, Long spaceId) {
        DataWorkflow row = workflows.selectById(id);
        return row != null && spaceId.equals(row.getSpaceId());
    }

    public record Manageable(Long id, String name) {}

    public List<Manageable> manageable() {
        Access scope = access();
        boolean platform = PrincipalContextHolder.require().isAdmin();
        return scope.all.stream().filter(s -> platform || "ADMIN".equals(scope.roles.get(s.getId())))
                .map(s -> new Manageable(s.getId(), s.getName())).toList();
    }

    public void requireManager(Long spaceId) {
        Access scope = access();
        if ("ADMIN".equals(scope.roles.get(spaceId))) return;
        if (PrincipalContextHolder.require().isAdmin() && scope.all.stream().anyMatch(s -> s.getId().equals(spaceId))) return;
        if (scope.roles.containsKey(spaceId)) {
            auditVerifiedSpace(scope, spaceId);
        }
        throw new ForbiddenException("需要该空间的管理员权限");
    }

    public record MemberOption(Long id, String accountType, String username, String nickname) {}
    public record OwnerOption(Long id, String displayName) {}

    public List<MemberOption> memberOptions(Long spaceId) {
        requireManager(spaceId);
        return users.selectList(Wrappers.<SysUser>lambdaQuery()
                        .select(SysUser::getId, SysUser::getAccountType, SysUser::getUsername, SysUser::getNickname)
                        .eq(SysUser::getEnabled, true).orderByAsc(SysUser::getId))
                .stream().map(u -> new MemberOption(u.getId(), u.getAccountType(), u.getUsername(), u.getNickname()))
                .toList();
    }

    public List<OwnerOption> ownerOptions(Long spaceId) {
        require(spaceId, false);
        if (users == null) return List.of();
        List<Long> ids = members.selectList(Wrappers.<SpaceMember>lambdaQuery()
                        .eq(SpaceMember::getSpaceId, spaceId).eq(SpaceMember::getSubjectType, "USER")
                        .in(SpaceMember::getRole, List.of("DEVELOPER", "ADMIN")))
                .stream().map(SpaceMember::getSubjectId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return List.of();
        return users.selectList(Wrappers.<SysUser>lambdaQuery()
                        .select(SysUser::getId, SysUser::getUsername, SysUser::getNickname)
                        .in(SysUser::getId, ids).eq(SysUser::getAccountType, "USER")
                        .eq(SysUser::getEnabled, true).orderByAsc(SysUser::getId))
                .stream().map(u -> new OwnerOption(u.getId(), displayName(u))).toList();
    }

    public void requireValidOwner(Long spaceId, Long ownerUserId) {
        if (ownerUserId == null) return;
        if (ownerUserId <= 0 || users == null) throw new IllegalArgumentException("责任人无效");
        SysUser user = users.selectById(ownerUserId);
        if (user == null || !Boolean.TRUE.equals(user.getEnabled()) || !"USER".equals(user.getAccountType()))
            throw new IllegalArgumentException("责任人不存在、已停用或不是普通用户账号");
        SpaceMember member = members.selectOne(memberKey(spaceId, "USER", ownerUserId));
        if (member == null || !canDevelop(member.getRole()))
            throw new IllegalArgumentException("责任人必须是当前空间的开发成员或空间管理员");
    }

    public void requireValidPlatformUser(Long userId) {
        if (userId == null) return;
        if (userId <= 0 || users == null) throw new IllegalArgumentException("责任人无效");
        SysUser user = users.selectById(userId);
        if (user == null || !Boolean.TRUE.equals(user.getEnabled()) || !"USER".equals(user.getAccountType()))
            throw new IllegalArgumentException("责任人不存在、已停用或不是普通用户账号");
    }

    public List<OwnerOption> allEnabledHumanUsers() {
        if (users == null) return List.of();
        return users.selectList(Wrappers.<SysUser>lambdaQuery()
                        .select(SysUser::getId, SysUser::getUsername, SysUser::getNickname)
                        .eq(SysUser::getAccountType, "USER")
                        .eq(SysUser::getEnabled, true)
                        .orderByAsc(SysUser::getId))
                .stream().map(u -> new OwnerOption(u.getId(), displayName(u))).toList();
    }

    public Long defaultOwnerForCurrentUser(Long spaceId) {
        var principal = PrincipalContextHolder.getContext();
        if (principal == null || principal.getAccountType() != com.onedata.auth.context.CurrentPrincipal.AccountType.USER)
            return null;
        return canDevelop(access().roles.get(spaceId)) ? principal.getSubjectId() : null;
    }

    public String resolveUserDisplayName(Long userId) {
        return (userId == null || users == null) ? null : displayName(users.selectById(userId));
    }

    public Map<Long, String> resolveUserDisplayNames(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty() || users == null) return Map.of();
        Set<Long> unique = userIds.stream().filter(Objects::nonNull).collect(Collectors.toSet());
        if (unique.isEmpty()) return Map.of();
        return users.selectList(Wrappers.<SysUser>lambdaQuery()
                        .select(SysUser::getId, SysUser::getUsername, SysUser::getNickname).in(SysUser::getId, unique))
                .stream().collect(Collectors.toMap(SysUser::getId, SpaceAccessService::displayName, (a, b) -> a));
    }

    public static String displayName(SysUser user) {
        if (user == null) return null;
        if (user.getNickname() != null && !user.getNickname().isBlank()) return user.getNickname().trim();
        return user.getUsername() != null && !user.getUsername().isBlank() ? user.getUsername().trim() : null;
    }

    public List<SpaceMember> members(Long spaceId) {
        requireManager(spaceId);
        return members.selectList(Wrappers.<SpaceMember>lambdaQuery().eq(SpaceMember::getSpaceId, spaceId));
    }

    SysUser validateSubject(String type, Long id) {
        var user = id == null || id <= 0 ? null : users.selectById(id);
        if (user == null || !Boolean.TRUE.equals(user.getEnabled()) || !Objects.equals(type, user.getAccountType())
                || !("USER".equals(type) || "SERVICE".equals(type)))
            throw new IllegalArgumentException("账号不存在、已停用或类型不匹配");
        return user;
    }

    void insertMember(Long spaceId, String type, Long id, String role) {
        SpaceMember member = new SpaceMember();
        member.setSpaceId(spaceId);
        member.setSubjectType(type);
        member.setSubjectId(id);
        member.setRole(role);
        members.insert(member);
        publishMembershipEvent(spaceId, type, id, "ADDED:" + role);
    }

    public void saveMember(Long spaceId, String type, Long id, String role, boolean create) {
        auditSafeMemberId(type, id);
        requireManager(spaceId);
        auditVerifiedSpace(access(), spaceId);
        SysUser subject = null;
        if (SpaceMember.ALL.equals(type)) {
            if (!Long.valueOf(0).equals(id) || !"VIEWER".equals(role))
                throw new IllegalArgumentException("所有用户仅允许 ID 0 和只读角色");
        } else {
            subject = validateSubject(type, id);
        }
        if (!canDevelop(role) && !"VIEWER".equals(role))
            throw new IllegalArgumentException("无效的空间角色");
        if (create) {
            auditMemberTarget(type, id, SpaceMember.ALL.equals(type) ? "所有用户" : displayName(subject));
            insertMember(spaceId, type, id, role);
            auditRoleChange(null, role);
            return;
        }
        SpaceMember existing = members.selectOne(memberKey(spaceId, type, id));
        if (existing == null) {
            throw new IllegalArgumentException("成员不存在");
        }
        auditMemberTarget(existing.getSubjectType(), existing.getSubjectId(),
                SpaceMember.ALL.equals(existing.getSubjectType()) ? "所有用户" : displayName(subject));
        if (Objects.equals(existing.getRole(), role)) {
            OperationAuditContext.Handle audit = OperationAuditContext.active();
            if (audit != null) audit.putSummary("noChange", true);
            return;
        }
        SpaceMember member = new SpaceMember();
        member.setRole(role);
        if (members.update(member, memberKey(spaceId, type, id)) == 0) {
            throw new IllegalArgumentException("成员不存在");
        }
        auditRoleChange(existing.getRole(), role);
        publishMembershipEvent(spaceId, type, id, "ROLE_CHANGED:" + existing.getRole() + ":" + role);
    }

    public void removeMember(Long spaceId, String type, Long id) {
        auditSafeMemberId(type, id);
        requireManager(spaceId);
        OperationAuditContext.Handle audit = OperationAuditContext.active();
        SpaceMember existing = null;
        if (audit != null) {
            auditVerifiedSpace(access(), spaceId);
            try {
                existing = members.selectOne(memberKey(spaceId, type, id));
            } catch (Exception ex) {
                log.warn("Audit pre-lookup failed for member removal spaceId={}: {}", spaceId, ex.getMessage());
            }
        }
        int deleted = members.delete(memberKey(spaceId, type, id));
        if (audit != null) {
            if (deleted > 0) {
                if (existing != null) {
                    auditMemberTarget(existing.getSubjectType(), existing.getSubjectId(),
                            resolveMemberNameSafely(existing.getSubjectType(), existing.getSubjectId()));
                    auditRoleChange(existing.getRole(), null);
                } else if (validatedSubjectType(type, id) != null) {
                    auditMemberTarget(type, id, SpaceMember.ALL.equals(type) ? "所有用户" : String.valueOf(id));
                }
            } else {
                audit.putSummary("noChange", true);
            }
        }
        if (deleted > 0 && "USER".equals(type)) {
            publishMembershipEvent(spaceId, type, id, "REMOVED");
        }
    }

    private void auditVerifiedSpace(Access scope, Long spaceId) {
        OperationAuditContext.Handle a = OperationAuditContext.active();
        if (a == null || spaceId == null) return;
        a.space(spaceId, scope.all.stream().filter(s -> spaceId.equals(s.getId())).map(Space::getName).findFirst().orElse(null));
    }

    private void auditSafeMemberId(String type, Long id) {
        OperationAuditContext.Handle a = OperationAuditContext.active();
        String validType = validatedSubjectType(type, id);
        if (a != null && validType != null) a.object("SPACE_MEMBER", validType + ":" + id, null);
    }

    private void auditMemberTarget(String type, Long id, String displayName) {
        OperationAuditContext.Handle a = OperationAuditContext.active();
        String validType = validatedSubjectType(type, id);
        if (a == null || validType == null) return;
        a.object("SPACE_MEMBER", validType + ":" + id,
                displayName != null && !displayName.isBlank() ? displayName : String.valueOf(id));
    }

    private String resolveMemberNameSafely(String type, Long id) {
        if (SpaceMember.ALL.equals(type)) return "所有用户";
        if (users != null && id != null && id > 0) {
            try {
                String name = displayName(users.selectById(id));
                if (name != null) return name;
            } catch (Exception ex) {
                log.warn("Audit display-name lookup failed subjectId={}: {}", id, ex.getMessage());
            }
        }
        return id == null ? null : String.valueOf(id);
    }

    private static String validatedSubjectType(String type, Long id) {
        if (SpaceMember.ALL.equals(type) && Long.valueOf(0).equals(id)) return SpaceMember.ALL;
        if (("USER".equals(type) || "SERVICE".equals(type)) && id != null && id > 0) return type;
        return null;
    }

    private void auditRoleChange(String before, String after) {
        OperationAuditContext.Handle a = OperationAuditContext.active();
        if (a != null) a.addChange("role", before, after);
    }

    private void publishMembershipEvent(Long spaceId, String type, Long id, String detailCode) {
        if (!"USER".equals(type) || id == null || id <= 0) return;
        try {
            events.publishEvent(new MembershipChangedEvent(UUID.randomUUID().toString(), spaceId, id, detailCode));
        } catch (Exception ex) {
            log.warn("Failed to publish notification event category=MEMBERSHIP spaceId={} userId={}: {}",
                    spaceId, id, ex.getMessage());
        }
    }

    private LambdaQueryWrapper<SpaceMember> memberKey(Long spaceId, String type, Long id) {
        return Wrappers.<SpaceMember>lambdaQuery().eq(SpaceMember::getSpaceId, spaceId)
                .eq(SpaceMember::getSubjectType, type).eq(SpaceMember::getSubjectId, id);
    }
}
