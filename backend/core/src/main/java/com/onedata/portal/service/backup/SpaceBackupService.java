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
        List<Long> scopeIds = visibility.visibleScopes().stream().map(BackupScope::getId).toList();
        if (scopeIds.isEmpty()) return PageResult.of(0L, List.of());
        int p = Math.max(1, page), s = Math.min(Math.max(1, size), 100);
        String like = StringUtils.hasText(keyword) ? "%" + keyword.trim() + "%" : null;
        String st = StringUtils.hasText(status) && !"ALL".equalsIgnoreCase(status.trim()) ? status.trim().toUpperCase(Locale.ROOT) : null;
        long total = runMapper.countScopeRuns(scopeIds, st, like);
        List<BackupRun> rows = total == 0 ? List.of() : runMapper.searchScopeRuns(scopeIds, st, like, s, (p - 1) * s);
        // 空间页不提供重试（由平台管理员处理）
        return PageResult.of(total, rows.stream().map(r -> withoutRetry(platform.toRunResponse(r))).toList());
    }

    public RunDetailResponse runDetail(Long spaceId, Long runId) {
        requireSpaceAdmin(spaceId);
        BackupRun run = runMapper.selectById(runId);
        // 不存在和看不到给同样的回答，猜 ID 拿不到别的空间的库表
        if (run == null || !visibility.visible(run.getClusterId(), run.getDbName())) {
            throw new IllegalArgumentException("运行记录不存在: " + runId);
        }
        RunDetailResponse detail = platform.getRunDetail(runId);
        return new RunDetailResponse(withoutRetry(detail.run()), detail.items());
    }

    /** 调用方已确认当前用户能看到这张表。 */
    public TableBackupStatus tableStatus(DataTable table) {
        String name = TableVisibility.name(table.getDbName(), table.getTableName());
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

    private static RunResponse withoutRetry(RunResponse r) {
        return new RunResponse(r.id(), r.scopeId(), r.clusterId(), r.dbName(), r.bizDate(), r.runType(), r.attempt(),
                r.status(), r.step(), r.triggerType(), r.emptyRun(), r.startedAt(), r.finishedAt(), r.actualBytes(),
                r.tableCount(), r.partitionCount(), r.errorMessage(), false);
    }
}
