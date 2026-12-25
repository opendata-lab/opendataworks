package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.portal.entity.DataLineage;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.Space;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.entity.SpaceMember;
import com.onedata.portal.entity.TableTaskRelation;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.mapper.DataLineageMapper;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.mapper.SpaceMapper;
import com.onedata.portal.mapper.SpaceMemberMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.mapper.UserObjectMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import com.onedata.portal.service.dolphin.DolphinOpenApiClient;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 空间 14 天回收期满后的自动清理：删除工作流（含 Dolphin 定义）、游离任务、Dolphin 项目、
 * 空间数据源、成员、收藏和最近访问，最后标记 {@code purged_at}。
 * 历史表（workflow_run、data_query_history、table_quality_result、backup_run、notification_event）不动。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SpacePurgeService {

    private final SpaceMapper spaces;
    private final DataWorkflowMapper workflows;
    private final WorkflowCommandService workflowCommands;
    private final DataTaskMapper tasks;
    private final DataLineageMapper lineages;
    private final TableTaskRelationMapper tableRelations;
    private final WorkflowTaskRelationMapper workflowRelations;
    private final DataTaskIdentityArchiver taskIdentityArchiver;
    private final DolphinConfigService dolphinConfigs;
    private final DolphinOpenApiClient dolphinClient;
    private final SpaceDatasourceMapper sources;
    private final SpaceMemberMapper members;
    private final UserObjectMapper userObjects;
    private final Clock clock;

    /** 查找已超过 14 天回收期且未清理的空间并逐个清理；单个失败不阻塞其余空间，下小时重试。 */
    public int purgeDueSpaces() {
        LocalDateTime now = now();
        LocalDateTime cutoff = now.minus(SpaceLifecycleService.RETENTION);
        List<Space> due = spaces.selectList(Wrappers.<Space>lambdaQuery()
                .isNotNull(Space::getDeletedAt)
                .lt(Space::getDeletedAt, cutoff)
                .isNull(Space::getPurgedAt)
                .orderByAsc(Space::getId));
        if (due == null || due.isEmpty()) return 0;

        int purged = 0;
        for (Space space : due) {
            if (space == null || space.getId() == null || Boolean.TRUE.equals(space.getIsDefault())) continue;
            try {
                purgeSpace(space, now);
                purged++;
            } catch (Exception e) {
                log.error("Space {} ({}) purge failed, will retry next hour: {}",
                        space.getId(), space.getName(), e.getMessage(), e);
            }
        }
        return purged;
    }

    void purgeSpace(Space space, LocalDateTime now) {
        Long spaceId = space.getId();

        // 1. 删除空间下的工作流（含 Dolphin 工作流定义和关联任务软删）
        List<DataWorkflow> spaceWorkflows = workflows.selectList(
                Wrappers.<DataWorkflow>lambdaQuery().eq(DataWorkflow::getSpaceId, spaceId));
        if (spaceWorkflows != null) {
            for (DataWorkflow wf : spaceWorkflows) {
                if (wf != null && wf.getId() != null) {
                    workflowCommands.deleteWorkflowForSpacePurge(wf.getId());
                }
            }
        }

        // 2. 软删除不属于任何工作流的游离任务
        List<DataTask> looseTasks = tasks.selectList(Wrappers.<DataTask>lambdaQuery()
                .select(DataTask::getId).eq(DataTask::getSpaceId, spaceId));
        List<Long> looseIds = looseTasks == null ? List.of()
                : looseTasks.stream().map(DataTask::getId).filter(Objects::nonNull).toList();
        if (!looseIds.isEmpty()) {
            lineages.delete(Wrappers.<DataLineage>lambdaQuery().in(DataLineage::getTaskId, looseIds));
            tableRelations.delete(Wrappers.<TableTaskRelation>lambdaQuery().in(TableTaskRelation::getTaskId, looseIds));
            workflowRelations.delete(Wrappers.<WorkflowTaskRelation>lambdaQuery().in(WorkflowTaskRelation::getTaskId, looseIds));
            taskIdentityArchiver.archiveByIds(looseIds);
            tasks.deleteBatchIds(looseIds);
        }

        // 3. 删除 Dolphin 项目（不存在视为成功；失败抛出，不标记 purged_at，下小时重试）
        if (space.getDolphinConfigId() != null && space.getProjectCode() != null && space.getProjectCode() > 0) {
            DolphinConfig config = dolphinConfigs.getById(space.getDolphinConfigId());
            if (config != null) {
                dolphinClient.deleteProject(config, space.getProjectCode());
            } else {
                log.warn("Space {} purge: Dolphin config {} not found, skipping remote project delete",
                        spaceId, space.getDolphinConfigId());
            }
        }

        // 4. 删除空间数据源（账号随外键级联删除；不删 Dolphin 数据源与 Doris 账号）、成员、收藏与最近访问
        sources.delete(Wrappers.<SpaceDatasource>lambdaQuery().eq(SpaceDatasource::getSpaceId, spaceId));
        members.delete(Wrappers.<SpaceMember>lambdaQuery().eq(SpaceMember::getSpaceId, spaceId));
        userObjects.deleteBySpaceId(spaceId);

        // 5. 标记清理完成
        spaces.update(null, Wrappers.<Space>lambdaUpdate()
                .eq(Space::getId, spaceId)
                .isNotNull(Space::getDeletedAt)
                .isNull(Space::getPurgedAt)
                .set(Space::getPurgedAt, now)
                .set(Space::getDeletedSnapshot, null));
        log.info("Space {} ({}) purged: {} workflows, {} loose tasks",
                spaceId, space.getName(), spaceWorkflows == null ? 0 : spaceWorkflows.size(), looseIds.size());
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).withNano(0);
    }
}
