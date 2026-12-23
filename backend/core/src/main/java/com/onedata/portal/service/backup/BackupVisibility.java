package com.onedata.portal.service.backup;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.onedata.portal.entity.BackupItem;
import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRun;
import com.onedata.portal.entity.BackupScope;
import com.onedata.portal.mapper.BackupItemMapper;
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
    private final BackupItemMapper itemMapper;
    private final BackupDorisClient dorisClient;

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

    /** 库可见时还要逐表判断：空间账号可能只授权了库里的部分表。 */
    public boolean tableVisible(Long clusterId, String dbName, String table) {
        return access.isVisible(clusterId, dbName, table);
    }

    /**
     * 给空间看的失败原因：把当前空间看不到的表名换掉（原文只给平台管理员）。
     * 候选表名取本次运行的清单；清单还没生成时取库里的全部表（平台账号）。
     */
    public String spaceSafeError(BackupRun run) {
        String message = run.getErrorMessage();
        if (message == null || message.isBlank()) return message;
        List<String> names = Optional.ofNullable(itemMapper.listByRunId(run.getId())).orElse(List.of()).stream()
                .map(BackupItem::getTableName).toList();
        if (names.isEmpty()) {
            try {
                names = dorisClient.listOlapTables(run.getClusterId(), run.getDbName());
            } catch (RuntimeException e) {
                return "备份执行失败（详情请联系平台管理员）";
            }
        }
        for (String name : names.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList()) {
            if (message.contains(name) && !tableVisible(run.getClusterId(), run.getDbName(), name)) {
                message = message.replace(name, "（无权查看的表）");
            }
        }
        return message;
    }

    /** 能看到这个库的空间（通知收件范围）；按各空间数据源的管理员账号枚举，不用平台账号推断。 */
    public Set<Long> spacesSeeing(BackupRun run) {
        return access.visibleSpaceIdsByDatabase(run.getClusterId()).getOrDefault(run.getDbName(), Set.of());
    }

    /** 失败是否仍未解决：它仍是该库最近一次有结果（成功或失败）的备份，且库仍在备份范围内；重试排队、运行中或跳过都不算恢复。 */
    public boolean openFailure(BackupRun run) {
        if (run == null || !BackupRun.STATUS_FAILED.equals(run.getStatus())) return false;
        BackupScope scope = scopeMapper.selectById(run.getScopeId());
        if (scope == null || !Boolean.TRUE.equals(scope.getEnabled())) return false;
        BackupRun latest = runMapper.selectOne(new LambdaQueryWrapper<BackupRun>()
                .eq(BackupRun::getScopeId, run.getScopeId())
                .in(BackupRun::getRunType, BackupRun.TYPE_FULL, BackupRun.TYPE_DELTA)
                .in(BackupRun::getStatus, BackupRun.STATUS_SUCCESS, BackupRun.STATUS_FAILED, BackupRun.STATUS_NEEDS_ATTENTION)
                .orderByDesc(BackupRun::getId).last("LIMIT 1"));
        return latest != null && latest.getId().equals(run.getId());
    }

    public List<BackupRun> openFailures() {
        return Optional.ofNullable(runMapper.findLatestFailedRunsForEnabledScopes()).orElse(List.of()).stream()
                .filter(r -> BackupRun.STATUS_FAILED.equals(r.getStatus())).toList();
    }

    /** 需要平台管理员人工处理、还没解除的恢复。 */
    public List<BackupRun> attentionRestores() {
        return Optional.ofNullable(runMapper.selectList(new LambdaQueryWrapper<BackupRun>()
                .in(BackupRun::getRunType, BackupRun.TYPE_RESTORE, BackupRun.TYPE_RECOVER)
                .eq(BackupRun::getStatus, BackupRun.STATUS_NEEDS_ATTENTION).orderByDesc(BackupRun::getId))).orElse(List.of());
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
