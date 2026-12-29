package com.onedata.portal.service;

import static com.onedata.portal.audit.OperationAuditContext.enrich;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.Space;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.entity.SpaceMember;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.mapper.SpaceMapper;
import com.onedata.portal.mapper.SpaceMemberMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 空间改名、删除（进入 14 天回收期）和恢复。设计见 docs/design/2026-12-24-space-rename-delete-design.md。
 * 删除时下线上线中的定时调度、停用空间数据源，空间对所有人隐藏；恢复时重新启用这些数据源，工作流保持下线。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SpaceLifecycleService {
    public static final Duration RETENTION = Duration.ofDays(14);
    public static final String DELETED_SPACE_LABEL = "已删除的空间";

    private final SpaceMapper spaces;
    private final SpaceAccessService access;
    private final SpaceMemberMapper members;
    private final SpaceDatasourceMapper sources;
    private final SpaceDatasourceService datasources;
    private final DataWorkflowMapper workflows;
    private final DataTaskMapper tasks;
    private final TableTaskRelationMapper tableRelations;
    private final DolphinSchedulerService scheduler;
    private final RuntimeBindingLock lock;
    private final ObjectMapper json;
    private final Clock clock;

    public record DownstreamWorkflow(String spaceName, String workflowName) {}
    public record DeletionPreview(String name, long workflows, long onlineSchedules, long tasks, long members,
                                  long datasources, String dropLoginSql, List<DownstreamWorkflow> downstreamWorkflows) {}
    public record DeletionResult(int offlinedSchedules, List<String> failedSchedules) {}
    public record DeletedSpace(Long id, String name, LocalDateTime deletedAt, String deletedBy, LocalDateTime purgeAfter,
                               long workflows, long tasks) {}
    record Snapshot(List<Long> datasourceIds, List<Long> offlinedWorkflowIds) {}

    public static String displayName(Space space) {
        if (space == null || space.getDeletedAt() != null || !StringUtils.hasText(space.getName())) {
            return DELETED_SPACE_LABEL;
        }
        return space.getName();
    }

    /** 平台管理员或该空间的空间管理员改门户里的空间名称；Dolphin 项目名不变。 */
    @Transactional
    public Space rename(Long spaceId, String name) {
        Space space = spaces.selectById(spaceId);
        if (space == null) throw new IllegalArgumentException("空间不存在");
        if (space.getDeletedAt() == null) access.requireManager(spaceId);
        else requirePlatformAdmin(); // 回收期内只有平台管理员能改（恢复前腾名字）
        enrich(h -> h.space(spaceId, space.getName()).target(spaceId, space.getName()));
        String next = name == null ? "" : name.trim();
        if (next.isEmpty() || next.length() > 100) throw new IllegalArgumentException("空间名称为 1–100 个字");
        if (space.getDeletedAt() == null && spaces.exists(Wrappers.<Space>lambdaQuery().eq(Space::getName, next)
                .isNull(Space::getDeletedAt).ne(Space::getId, spaceId))) {
            throw new IllegalArgumentException("空间名称已存在");
        }
        spaces.update(null, Wrappers.<Space>lambdaUpdate().eq(Space::getId, spaceId).set(Space::getName, next));
        enrich(h -> h.changed("name", space.getName(), next));
        space.setName(next);
        return space;
    }

    public DeletionPreview preview(Long spaceId) {
        Space space = activeForDelete(spaceId);
        long online = workflows.selectCount(Wrappers.<DataWorkflow>lambdaQuery().eq(DataWorkflow::getSpaceId, spaceId)
                .eq(DataWorkflow::getScheduleState, "ONLINE"));
        List<TableTaskRelationMapper.DownstreamWorkflow> refs = tableRelations.selectCrossSpaceDownstreamWorkflows(spaceId);
        List<DownstreamWorkflow> downstream = refs == null ? List.of()
                : refs.stream().map(r -> new DownstreamWorkflow(r.spaceName(), r.workflowName())).toList();
        return new DeletionPreview(space.getName(),
                workflows.selectCount(Wrappers.<DataWorkflow>lambdaQuery().eq(DataWorkflow::getSpaceId, spaceId)), online,
                tasks.selectCount(Wrappers.<DataTask>lambdaQuery().eq(DataTask::getSpaceId, spaceId)),
                members.selectCount(Wrappers.<SpaceMember>lambdaQuery().eq(SpaceMember::getSpaceId, spaceId)),
                sources.selectCount(Wrappers.<SpaceDatasource>lambdaQuery().eq(SpaceDatasource::getSpaceId, spaceId)),
                datasources.dropLoginSql(spaceId), downstream);
    }

    /** 平台管理员删除空间：进入回收期，下线上线中的定时调度（正在跑的实例不处理），停用空间数据源。 */
    @Transactional
    public DeletionResult delete(Long spaceId, String confirmName) {
        Space space = activeForDelete(spaceId);
        lock.acquire();
        enrich(h -> h.space(spaceId, space.getName()).target(spaceId, space.getName()));
        if (confirmName == null || !space.getName().equals(confirmName.trim())) {
            throw new IllegalArgumentException("请输入空间名称「" + space.getName() + "」确认删除");
        }
        List<Long> activeSources = sources.selectList(Wrappers.<SpaceDatasource>lambdaQuery()
                .eq(SpaceDatasource::getSpaceId, spaceId).eq(SpaceDatasource::getStatus, "active"))
                .stream().map(SpaceDatasource::getId).toList();
        List<Long> offlined = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (DataWorkflow workflow : workflows.selectList(Wrappers.<DataWorkflow>lambdaQuery()
                .eq(DataWorkflow::getSpaceId, spaceId).eq(DataWorkflow::getScheduleState, "ONLINE"))) {
            try {
                if (workflow.getDolphinScheduleId() != null && workflow.getDolphinScheduleId() > 0) {
                    scheduler.offlineWorkflowScheduleAtTarget(scheduler.target(workflow), workflow.getDolphinScheduleId());
                }
                workflows.update(null, Wrappers.<DataWorkflow>lambdaUpdate().eq(DataWorkflow::getId, workflow.getId())
                        .set(DataWorkflow::getScheduleState, "OFFLINE"));
                offlined.add(workflow.getId());
            } catch (RuntimeException e) {
                // 下线失败不挡删除：空间已对所有人隐藏，回收期满清理时会删掉 Dolphin 里的定义
                log.warn("Space {} delete: failed to offline schedule of workflow {}: {}", spaceId, workflow.getId(), e.getMessage());
                failed.add(workflow.getWorkflowName());
            }
        }
        if (!activeSources.isEmpty()) {
            sources.update(null, Wrappers.<SpaceDatasource>lambdaUpdate().in(SpaceDatasource::getId, activeSources)
                    .set(SpaceDatasource::getStatus, "inactive"));
        }
        spaces.update(null, Wrappers.<Space>lambdaUpdate().eq(Space::getId, spaceId).isNull(Space::getDeletedAt)
                .set(Space::getDeletedAt, now()).set(Space::getDeletedBy, operator())
                .set(Space::getDeletedSnapshot, write(new Snapshot(activeSources, offlined))));
        enrich(h -> h.addChange("name", space.getName(), null).putSummary("retentionDays", RETENTION.toDays()));
        log.info("Space {} ({}) deleted by {}: {} schedules offlined, {} failed, {} datasources disabled",
                spaceId, space.getName(), operator(), offlined.size(), failed.size(), activeSources.size());
        return new DeletionResult(offlined.size(), failed);
    }

    /** 平台管理员在回收期内恢复：重新启用删除时停用的数据源；工作流保持下线，由空间管理员确认后自己上线。 */
    @Transactional
    public Space restore(Long spaceId) {
        requirePlatformAdmin();
        lock.acquire();
        Space space = spaces.selectById(spaceId);
        if (space == null || space.getDeletedAt() == null) throw new IllegalArgumentException("空间不在回收期内");
        enrich(h -> h.space(spaceId, space.getName()).target(spaceId, space.getName()));
        if (space.getPurgedAt() != null || space.getDeletedAt().plus(RETENTION).isBefore(now())) {
            throw new IllegalArgumentException("已过回收期，不能恢复");
        }
        if (spaces.exists(Wrappers.<Space>lambdaQuery().eq(Space::getName, space.getName()).isNull(Space::getDeletedAt))) {
            throw new IllegalArgumentException("已有同名空间「" + space.getName() + "」，请先给这个空间改名再恢复");
        }
        Snapshot snapshot = read(space.getDeletedSnapshot());
        if (!snapshot.datasourceIds().isEmpty()) {
            sources.update(null, Wrappers.<SpaceDatasource>lambdaUpdate().in(SpaceDatasource::getId, snapshot.datasourceIds())
                    .eq(SpaceDatasource::getSpaceId, spaceId).set(SpaceDatasource::getStatus, "active"));
        }
        spaces.update(null, Wrappers.<Space>lambdaUpdate().eq(Space::getId, spaceId)
                .set(Space::getDeletedAt, null).set(Space::getDeletedBy, null).set(Space::getDeletedSnapshot, null));
        enrich(h -> h.addChange("name", null, space.getName()));
        space.setDeletedAt(null);
        return space;
    }

    public List<DeletedSpace> deleted() {
        requirePlatformAdmin();
        return spaces.selectList(Wrappers.<Space>lambdaQuery().isNotNull(Space::getDeletedAt).isNull(Space::getPurgedAt)
                        .orderByDesc(Space::getDeletedAt)).stream()
                .map(s -> new DeletedSpace(s.getId(), s.getName(), s.getDeletedAt(), s.getDeletedBy(), s.getDeletedAt().plus(RETENTION),
                        workflows.selectCount(Wrappers.<DataWorkflow>lambdaQuery().eq(DataWorkflow::getSpaceId, s.getId())),
                        tasks.selectCount(Wrappers.<DataTask>lambdaQuery().eq(DataTask::getSpaceId, s.getId()))))
                .toList();
    }

    private Space activeForDelete(Long spaceId) {
        requirePlatformAdmin();
        Space space = spaces.selectById(spaceId);
        if (space == null || space.getDeletedAt() != null) throw new IllegalArgumentException("空间不存在或已删除");
        if (Boolean.TRUE.equals(space.getIsDefault())) throw new IllegalArgumentException("默认空间不能删除");
        return space;
    }

    private static void requirePlatformAdmin() {
        if (!PrincipalContextHolder.require().isAdmin()) throw new ForbiddenException("仅平台管理员可以删除或恢复空间");
    }

    private static String operator() {
        var p = PrincipalContextHolder.getContext();
        return p == null ? "system" : p.getUsername();
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).withNano(0);
    }

    private String write(Snapshot snapshot) {
        try { return json.writeValueAsString(snapshot); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private Snapshot read(String value) {
        if (!StringUtils.hasText(value)) return new Snapshot(List.of(), List.of());
        try {
            return json.readValue(value, new TypeReference<Snapshot>() {});
        } catch (Exception e) {
            throw new IllegalStateException("无法读取空间删除记录", e);
        }
    }
}
