package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.Space;
import com.onedata.portal.entity.SpaceDatasource;
import com.onedata.portal.entity.TableTaskRelation;
import com.onedata.portal.entity.WorkflowTaskRelation;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.SpaceDatasourceMapper;
import com.onedata.portal.mapper.SpaceMapper;
import com.onedata.portal.mapper.TableTaskRelationMapper;
import com.onedata.portal.mapper.WorkflowTaskRelationMapper;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * One-shot upgrade migration (#591):
 * 1. Sync every existing space datasource's SCHEDULER account to its space's Dolphin environment.
 * 2. Bind existing SQL tasks with null space_datasource_id to a unique matching space datasource
 *    (only when workflow Dolphin environment matches the space's bound environment; match by
 *    table_task_relation cluster_id, or fallback to single source in space of matching type only
 *    when the task has no table relations at all).
 * 3. Log unmatched SQL tasks once at WARN with reason and leave them untouched; never touch live Dolphin workflows.
 */
@Slf4j
@Component
@Order(30)
@RequiredArgsConstructor
public class SchedulerAccountMigrationRunner implements ApplicationRunner {
    private final SpaceDatasourceMapper sources;
    private final DorisClusterMapper clusters;
    private final SpaceMapper spaces;
    private final DataTaskMapper tasks;
    private final TableTaskRelationMapper tableRelations;
    private final WorkflowTaskRelationMapper workflowTaskRelations;
    private final DataWorkflowMapper workflows;
    private final DolphinDatasourceSyncService syncService;

    private record UnmatchedTask(DataTask task, String reason) {}

    @Override
    public void run(ApplicationArguments args) {
        Integer completed = sources.selectSchedulerMigrationCompleted();
        if (completed != null && completed == 1) {
            return;
        }
        List<Long> pendingImports = sources.selectPendingImportClusterIds();
        if (pendingImports != null && !pendingImports.isEmpty()) {
            log.warn("Deferring scheduler account migration because {} legacy datasource import(s) are still pending",
                    pendingImports.size());
            return;
        }

        List<SpaceDatasource> allSources = sources.selectList(
                Wrappers.<SpaceDatasource>lambdaQuery().orderByAsc(SpaceDatasource::getId));
        int syncedCount = 0;
        int failedCount = 0;
        for (SpaceDatasource sd : allSources) {
            if (syncService.sync(sd.getId())) {
                syncedCount++;
            } else {
                failedCount++;
            }
        }
        if (!allSources.isEmpty()) {
            log.info("Scheduler account migration synced {} space datasource(s) to Dolphin ({} failed)",
                    syncedCount, failedCount);
        }

        Map<Long, Space> spaceById = new HashMap<>();
        List<Space> allSpaces = spaces.selectList(null);
        if (allSpaces != null) {
            for (Space s : allSpaces) {
                if (s != null && s.getId() != null) {
                    spaceById.put(s.getId(), s);
                }
            }
        }

        Map<Long, List<SpaceDatasource>> sourcesBySpace = allSources.stream()
                .collect(Collectors.groupingBy(SpaceDatasource::getSpaceId));
        Map<Long, String> endpointTypeByClusterId = new HashMap<>();
        for (SpaceDatasource sd : allSources) {
            if (sd.getClusterId() != null && !endpointTypeByClusterId.containsKey(sd.getClusterId())) {
                DorisCluster endpoint = clusters.selectById(sd.getClusterId());
                if (endpoint != null && StringUtils.hasText(endpoint.getSourceType())) {
                    endpointTypeByClusterId.put(
                            sd.getClusterId(),
                            DatasourceAdapterRegistry.normalize(endpoint.getSourceType()));
                }
            }
        }

        List<DataTask> sqlTasks = tasks.selectList(
                Wrappers.<DataTask>lambdaQuery()
                        .isNull(DataTask::getSpaceDatasourceId)
                        .apply("UPPER(TRIM(dolphin_node_type)) = 'SQL'")
                        .orderByAsc(DataTask::getId));

        Map<Long, DataWorkflow> workflowByTaskId = loadWorkflowsByTaskId(sqlTasks);

        int migratedTasks = 0;
        List<UnmatchedTask> unmatched = new ArrayList<>();
        for (DataTask task : sqlTasks) {
            Space space = spaceById.get(task.getSpaceId());
            if (space == null || space.getDolphinConfigId() == null) {
                unmatched.add(new UnmatchedTask(task, "空间尚未绑定调度环境"));
                continue;
            }
            DataWorkflow wf = workflowByTaskId.get(task.getId());
            if (wf != null && wf.getDolphinConfigId() != null
                    && !Objects.equals(wf.getDolphinConfigId(), space.getDolphinConfigId())) {
                unmatched.add(new UnmatchedTask(task, "工作流调度环境与空间绑定环境不一致"));
                continue;
            }
            List<SpaceDatasource> spaceSources = sourcesBySpace.getOrDefault(task.getSpaceId(), List.of());
            SpaceDatasource matched = matchSpaceDatasource(task, spaceSources, endpointTypeByClusterId);
            if (matched == null) {
                unmatched.add(new UnmatchedTask(task, "未能唯一匹配本空间数据源"));
                continue;
            }
            String sourceType = endpointTypeByClusterId.get(matched.getClusterId());
            String dolphinName = DolphinDatasourceSyncService.dolphinDatasourceName(matched.getSpaceId(), matched.getId());
            String dolphinType = StringUtils.hasText(sourceType)
                    ? DolphinDatasourceSyncService.dolphinDatasourceType(sourceType)
                    : task.getDatasourceType();
            tasks.update(
                    null,
                    Wrappers.<DataTask>lambdaUpdate()
                            .eq(DataTask::getId, task.getId())
                            .set(DataTask::getSpaceDatasourceId, matched.getId())
                            .set(DataTask::getDatasourceName, dolphinName)
                            .set(DataTask::getDatasourceType, dolphinType));
            migratedTasks++;
        }

        if (migratedTasks > 0) {
            log.info("Scheduler account migration bound {} existing SQL task(s) to space datasources", migratedTasks);
        }
        if (!unmatched.isEmpty()) {
            log.warn("存量 SQL 任务未能自动匹配空间数据源，共 {} 条（保持原样，请按需在任务编辑页选择本空间数据源并手动重新发布）：",
                    unmatched.size());
            for (UnmatchedTask item : unmatched) {
                DataTask t = item.task();
                log.warn("  taskId={} name={} spaceId={} datasourceName={} reason={}",
                        t.getId(),
                        t.getTaskName(),
                        t.getSpaceId(),
                        StringUtils.hasText(t.getDatasourceName()) ? t.getDatasourceName() : "-",
                        item.reason());
            }
        }

        sources.markSchedulerMigrationCompleted();
    }

    private Map<Long, DataWorkflow> loadWorkflowsByTaskId(List<DataTask> sqlTasks) {
        if (sqlTasks == null || sqlTasks.isEmpty()) {
            return Map.of();
        }
        List<Long> taskIds = sqlTasks.stream().map(DataTask::getId).filter(Objects::nonNull).toList();
        if (taskIds.isEmpty()) {
            return Map.of();
        }
        List<WorkflowTaskRelation> rels = workflowTaskRelations.selectList(
                Wrappers.<WorkflowTaskRelation>lambdaQuery().in(WorkflowTaskRelation::getTaskId, taskIds));
        if (rels == null || rels.isEmpty()) {
            return Map.of();
        }
        Set<Long> wfIds = rels.stream().map(WorkflowTaskRelation::getWorkflowId).filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (wfIds.isEmpty()) {
            return Map.of();
        }
        List<DataWorkflow> wfList = workflows.selectBatchIds(wfIds);
        Map<Long, DataWorkflow> wfById = new HashMap<>();
        if (wfList != null) {
            for (DataWorkflow wf : wfList) {
                if (wf != null && wf.getId() != null) {
                    wfById.put(wf.getId(), wf);
                }
            }
        }
        Map<Long, DataWorkflow> result = new HashMap<>();
        for (WorkflowTaskRelation rel : rels) {
            DataWorkflow wf = wfById.get(rel.getWorkflowId());
            if (wf != null) {
                result.putIfAbsent(rel.getTaskId(), wf);
            }
        }
        return result;
    }

    private SpaceDatasource matchSpaceDatasource(
            DataTask task,
            List<SpaceDatasource> spaceSources,
            Map<Long, String> endpointTypeByClusterId) {
        if (spaceSources.isEmpty()) {
            return null;
        }
        Long relationCount = tableRelations.selectCount(
                Wrappers.<TableTaskRelation>lambdaQuery().eq(TableTaskRelation::getTaskId, task.getId()));
        boolean hasTableRelations = relationCount != null && relationCount > 0;
        List<Long> rawClusterIds = tableRelations.selectClusterIdsByTaskId(task.getId());
        Set<Long> clusterIds = rawClusterIds == null
                ? Set.of()
                : rawClusterIds.stream().filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));

        if (hasTableRelations || !clusterIds.isEmpty()) {
            if (clusterIds.isEmpty()) {
                return null;
            }
            List<SpaceDatasource> byCluster = spaceSources.stream()
                    .filter(sd -> clusterIds.contains(sd.getClusterId()))
                    .toList();
            return byCluster.size() == 1 ? byCluster.get(0) : null;
        }

        // Single-source same-type fallback: only when task has no table relations AND the space has only this one source.
        if (spaceSources.size() != 1) {
            return null;
        }
        String taskType = normalizeTaskDatasourceType(task.getDatasourceType());
        if (!StringUtils.hasText(taskType)) {
            return null;
        }
        SpaceDatasource only = spaceSources.get(0);
        return taskType.equals(endpointTypeByClusterId.get(only.getClusterId())) ? only : null;
    }

    private static String normalizeTaskDatasourceType(String rawType) {
        if (!StringUtils.hasText(rawType)) {
            return null;
        }
        String trimmed = rawType.trim().toUpperCase(Locale.ROOT);
        if ("PG".equals(trimmed) || "POSTGRES".equals(trimmed)) {
            return "POSTGRESQL";
        }
        return trimmed;
    }
}
