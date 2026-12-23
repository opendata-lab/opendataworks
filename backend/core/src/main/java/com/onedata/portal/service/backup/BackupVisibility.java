package com.onedata.portal.service.backup;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRun;
import com.onedata.portal.entity.BackupScope;
import com.onedata.portal.mapper.BackupPolicyMapper;
import com.onedata.portal.mapper.BackupRunMapper;
import com.onedata.portal.mapper.BackupScopeMapper;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 库不属于空间：空间能看到哪些备份库，按空间数据源（当前空间的账号）能看到哪些库来算，和元数据目录一致。
 * 调用方先绑定空间（SpaceAccessService.bind / inSpace）。
 */
@Service
@RequiredArgsConstructor
public class BackupVisibility {
    private final DatasourceSubjectAccessService access;
    private final BackupScopeMapper scopeMapper;
    private final BackupRunMapper runMapper;
    private final BackupPolicyMapper policyMapper;

    /** 当前空间可见的备份库（含已移出、仍有历史记录的库）。 */
    public List<BackupScope> visibleScopes() {
        Set<Long> clusters = access.activeSourceNames().keySet();
        if (clusters.isEmpty()) return List.of();
        List<BackupScope> scopes = scopeMapper.selectList(new LambdaQueryWrapper<BackupScope>()
                .in(BackupScope::getClusterId, clusters));
        if (scopes == null || scopes.isEmpty()) return List.of();
        Map<Long, Set<String>> databases = new HashMap<>();
        return scopes.stream().filter(s -> databases
                .computeIfAbsent(s.getClusterId(), id -> new HashSet<>(access.databases(id)))
                .contains(s.getDbName())).toList();
    }

    public boolean visible(Long clusterId, String dbName) {
        return clusterId != null && access.activeSourceNames().containsKey(clusterId) && access.databases(clusterId).contains(dbName);
    }

    /** 能看到这个库的空间（通知收件范围）；按各空间数据源的管理员账号枚举，不用平台账号推断。 */
    public Set<Long> spacesSeeing(BackupRun run) {
        return access.visibleSpaceIdsByDatabase(run.getClusterId()).getOrDefault(run.getDbName(), Set.of());
    }

    /** 失败是否仍未解决：它仍是该库最近一次备份，且库仍在备份范围内。 */
    public boolean openFailure(BackupRun run) {
        if (run == null || !BackupRun.STATUS_FAILED.equals(run.getStatus())) return false;
        BackupScope scope = scopeMapper.selectById(run.getScopeId());
        if (scope == null || !Boolean.TRUE.equals(scope.getEnabled())) return false;
        BackupRun latest = runMapper.selectOne(new LambdaQueryWrapper<BackupRun>()
                .eq(BackupRun::getScopeId, run.getScopeId())
                .in(BackupRun::getRunType, BackupRun.TYPE_FULL, BackupRun.TYPE_DELTA)
                .orderByDesc(BackupRun::getId).last("LIMIT 1"));
        return latest != null && latest.getId().equals(run.getId());
    }

    public List<BackupRun> openFailures() {
        return Optional.ofNullable(runMapper.findLatestFailedRunsForEnabledScopes()).orElse(List.of()).stream()
                .filter(r -> BackupRun.STATUS_FAILED.equals(r.getStatus())).toList();
    }

    public BackupPolicy policy() {
        return policyMapper.selectById(BackupPolicy.SINGLETON_ID);
    }

    public static int usagePct(BackupPolicy policy) {
        long cap = policy == null || policy.getCapBytes() == null ? 0L : policy.getCapBytes();
        long used = policy == null || policy.getUsedBytes() == null ? 0L : policy.getUsedBytes();
        return cap > 0 ? (int) Math.min(999, Math.round(used * 100.0 / cap)) : 0;
    }
}
