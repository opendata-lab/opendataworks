package com.onedata.portal.service.backup;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.PageResult;
import com.onedata.portal.dto.backup.DataBackupModels.*;
import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRun;
import com.onedata.portal.entity.BackupScope;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.mapper.BackupRunMapper;
import com.onedata.portal.mapper.BackupScopeMapper;
import com.onedata.portal.service.SpaceAccessService;
import com.onedata.portal.service.TableVisibility;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 空间管理员的「备份记录」：只列当前空间能看到的库；搜索、计数、分页和展开明细都只在这些库里做。
 * 表详情的备份状态给能看到这张表的所有人。
 */
@Service
@RequiredArgsConstructor
public class SpaceBackupService {
    private final SpaceAccessService spaces;
    private final BackupVisibility visibility;
    private final BackupRunMapper runMapper;
    private final BackupScopeMapper scopeMapper;
    private final DataBackupService platform;
    private final BackupManifestService manifestService;

    public SpaceSummaryResponse summary(Long spaceId) {
        requireSpaceAdmin(spaceId);
        BackupPolicy policy = visibility.policy();
        boolean configured = policy != null && policy.getMinioConfigId() != null;
        long cap = configured && policy.getCapBytes() != null ? policy.getCapBytes() : 0L;
        long used = configured && policy.getUsedBytes() != null ? policy.getUsedBytes() : 0L;
        return new SpaceSummaryResponse(configured, cap, used, configured ? BackupVisibility.usagePct(policy) : 0,
                cap > 0 && used * 100L >= cap * 80L,
                configured ? policy.getFullWeekday() : null, configured ? policy.getFullTime() : null,
                configured ? policy.getRetentionWeeks() : null, configured ? policy.getMeasuredAt() : null);
    }

    public PageResult<RunResponse> runs(Long spaceId, String status, String keyword, int page, int size) {
        requireSpaceAdmin(spaceId);
        List<BackupScope> scopes = visibility.visibleScopes();
        List<Long> scopeIds = scopes.stream().map(BackupScope::getId).toList();
        if (scopeIds.isEmpty()) return PageResult.of(0L, List.of());
        int p = Math.max(1, page), s = Math.min(Math.max(1, size), 100);
        String like = StringUtils.hasText(keyword) ? "%" + keyword.trim() + "%" : null;
        String st = StringUtils.hasText(status) && !"ALL".equalsIgnoreCase(status.trim()) ? status.trim().toUpperCase(Locale.ROOT) : null;
        // 表名只按当前空间看得到的表去搜，搜不到看不见的表，计数和分页也不会因此变化
        List<String> tableKeys = like == null ? List.of() : visibleTableKeys(scopes, like);
        long total = runMapper.countScopeRuns(spaceId, scopeIds, st, like, tableKeys);
        List<BackupRun> rows = total == 0 ? List.of() : runMapper.searchScopeRuns(spaceId, scopeIds, st, like, tableKeys, s, (p - 1) * s);
        // 空间页不提供重试（由平台管理员处理）；失败原因里看不到的表名会被换掉
        return PageResult.of(total, rows.stream().map(r -> forSpace(platform.toRunResponse(r), r)).toList());
    }

    public RunDetailResponse runDetail(Long spaceId, Long runId) {
        requireSpaceAdmin(spaceId);
        BackupRun run = runMapper.selectById(runId);
        // 不存在和看不到给同样的回答，猜 ID 拿不到别的空间的库表
        boolean restore = run != null && (BackupRun.TYPE_RESTORE.equals(run.getRunType()) || BackupRun.TYPE_RECOVER.equals(run.getRunType()));
        // 恢复记录和列表一样只属于发起的空间（表名可能是别的空间看不到的）
        if (run == null || !visibility.visible(run.getClusterId(), run.getDbName())
                || (restore && !java.util.Objects.equals(run.getSpaceId(), spaceId))) {
            throw new IllegalArgumentException("运行记录不存在: " + runId);
        }
        RunDetailResponse detail = platform.getRunDetail(runId);
        List<ItemResponse> items = detail.items().stream()
                .filter(i -> visibility.tableVisible(run.getClusterId(), run.getDbName(), i.tableName())).toList();
        return new RunDetailResponse(forSpace(detail.run(), run), items);
    }

    /** 调用方已确认当前用户能看到这张表。 */
    public TableBackupStatus tableStatus(DataTable table) {
        String name = TableVisibility.name(table.getDbName(), table.getTableName());
        // 视图等非 OLAP 表不会进快照
        if (table.getTableType() != null && table.getTableType().toUpperCase(Locale.ROOT).contains("VIEW")) {
            return new TableBackupStatus(TableBackupStatus.NOT_IN_SCOPE, null, null);
        }
        BackupScope scope = table.getClusterId() == null ? null : scopeMapper.selectOne(new LambdaQueryWrapper<BackupScope>()
                .eq(BackupScope::getClusterId, table.getClusterId()).eq(BackupScope::getDbName, table.getDbName())
                .eq(BackupScope::getEnabled, true).last("LIMIT 1"));
        if (scope == null || !inScope(scope, name)) return new TableBackupStatus(TableBackupStatus.NOT_IN_SCOPE, null, null);
        BackupRun last = runMapper.findLatestSuccessForTable(scope.getId(), name);
        return last == null ? new TableBackupStatus(TableBackupStatus.PENDING_FIRST, null, null)
                : new TableBackupStatus(TableBackupStatus.BACKED_UP, last.getFinishedAt(), last.getRunType());
    }

    private boolean inScope(BackupScope scope, String table) {
        List<String> tables = manifestService.parseTableList(scope.getTablesJson());
        return switch (scope.getMode()) {
            case BackupScope.MODE_ONLY -> tables.contains(table);
            case BackupScope.MODE_EXCLUDE -> !tables.contains(table);
            default -> true;
        };
    }

    private void requireSpaceAdmin(Long spaceId) {
        spaces.bind(spaceId);
        if (!"ADMIN".equals(spaces.currentRole())) throw new ForbiddenException("需要当前空间的管理员权限");
    }

    private List<String> visibleTableKeys(List<BackupScope> scopes, String like) {
        Map<Long, BackupScope> byId = new HashMap<>();
        scopes.forEach(sc -> byId.put(sc.getId(), sc));
        return runMapper.matchingTables(byId.keySet(), like).stream()
                .filter(t -> {
                    BackupScope sc = byId.get(t.getScopeId());
                    return sc != null && visibility.tableVisible(sc.getClusterId(), sc.getDbName(), t.getTableName());
                })
                .map(t -> t.getScopeId() + ":" + t.getTableName()).toList();
    }

    private RunResponse forSpace(RunResponse r, BackupRun run) {
        return new RunResponse(r.id(), r.scopeId(), r.clusterId(), r.dbName(), r.bizDate(), r.runType(), r.attempt(),
                r.status(), r.step(), r.triggerType(), r.emptyRun(), r.startedAt(), r.finishedAt(), r.actualBytes(),
                r.tableCount(), r.partitionCount(), r.errorMessage() == null ? null : visibility.spaceSafeError(run), false,
                r.targetTable(), r.targetBackupAt(), r.backupTableName());
    }
}
