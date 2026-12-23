package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.portal.NotificationModels;
import com.onedata.portal.dto.portal.ObjectRef;
import com.onedata.portal.dto.portal.NotificationModels.MetadataSyncKey;
import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRun;
import com.onedata.portal.entity.BackupScope;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.MetadataSyncHistory;
import com.onedata.portal.mapper.BackupPolicyMapper;
import com.onedata.portal.mapper.BackupRunMapper;
import com.onedata.portal.mapper.BackupScopeMapper;
import com.onedata.portal.mapper.DolphinConfigMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.MetadataSyncHistoryMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 平台管理员首页平台状态摘要服务。
 * 仅读取已落库的最近连通测试、计算源采集历史与备份配置，不触发外部探测，也不返回连接串、凭据或原始错误。
 */
@Service
public class PlatformStatusService {

    private static final String DORIS_FILTER = "UPPER(TRIM(COALESCE(source_type, 'DORIS'))) = 'DORIS'";

    public static final String STATE_OK = "OK";
    public static final String STATE_FAILED = "FAILED";
    public static final String STATE_UNTESTED = "UNTESTED";
    public static final String STATE_UNCONFIGURED = "UNCONFIGURED";
    public static final String STATE_CONFIGURED = "CONFIGURED";

    private final DorisClusterMapper dorisClusterMapper;
    private final DolphinConfigMapper dolphinConfigMapper;
    private final MetadataSyncHistoryMapper metadataSyncHistoryMapper;
    private final BackupPolicyMapper backupPolicyMapper;
    private final BackupScopeMapper backupScopeMapper;
    private final BackupRunMapper backupRunMapper;
    private final Clock clock;

    @Autowired
    public PlatformStatusService(
            DorisClusterMapper dorisClusterMapper,
            DolphinConfigMapper dolphinConfigMapper,
            MetadataSyncHistoryMapper metadataSyncHistoryMapper,
            BackupPolicyMapper backupPolicyMapper,
            BackupScopeMapper backupScopeMapper,
            BackupRunMapper backupRunMapper) {
        this(dorisClusterMapper, dolphinConfigMapper, metadataSyncHistoryMapper,
                backupPolicyMapper, backupScopeMapper, backupRunMapper, Clock.systemDefaultZone());
    }

    PlatformStatusService(
            DorisClusterMapper dorisClusterMapper,
            DolphinConfigMapper dolphinConfigMapper,
            MetadataSyncHistoryMapper metadataSyncHistoryMapper,
            BackupPolicyMapper backupPolicyMapper,
            BackupScopeMapper backupScopeMapper,
            BackupRunMapper backupRunMapper,
            Clock clock) {
        this.dorisClusterMapper = dorisClusterMapper;
        this.dolphinConfigMapper = dolphinConfigMapper;
        this.metadataSyncHistoryMapper = metadataSyncHistoryMapper;
        this.backupPolicyMapper = backupPolicyMapper;
        this.backupScopeMapper = backupScopeMapper;
        this.backupRunMapper = backupRunMapper;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public record SectionStatus(
            String state,
            LocalDateTime asOf,
            int totalCount,
            int okCount,
            int failedCount,
            int untestedCount) {}

    public record BackupStatus(
            String state,
            LocalDateTime asOf,
            int configuredCount,
            int enabledCount,
            String primaryClusterId,
            long usedBytes,
            long capBytes,
            int failedCount) {
        public BackupStatus(
                String state, LocalDateTime asOf, int configuredCount, int enabledCount, String primaryClusterId) {
            this(state, asOf, configuredCount, enabledCount, primaryClusterId, 0L, 0L, 0);
        }
    }

    public record PlatformStatus(
            LocalDateTime asOf,
            SectionStatus compute,
            SectionStatus metadata,
            SectionStatus scheduler,
            BackupStatus backup) {}

    public PlatformStatus getPlatformStatus() {
        if (!PrincipalContextHolder.require().isAdmin()) {
            throw new ForbiddenException("仅平台管理员可查看平台状态");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        List<DorisCluster> clusters = safeList(dorisClusterMapper.selectList(
                new QueryWrapper<DorisCluster>()
                        .apply(DORIS_FILTER)
                        .eq("status", "active")
                        .orderByDesc("is_default")
                        .orderByAsc("id")));
        List<DolphinConfig> schedulers = safeList(dolphinConfigMapper.selectList(
                new QueryWrapper<DolphinConfig>()
                        .eq("is_active", true)
                        .orderByDesc("is_default")
                        .orderByAsc("id")));

        SectionStatus compute = summarizeTests(clusters, DorisCluster::getTestOk, DorisCluster::getTestedAt);
        SectionStatus scheduler = summarizeTests(schedulers, DolphinConfig::getTestOk, DolphinConfig::getTestedAt);
        SectionStatus metadata = summarizeMetadata(clusters);
        BackupStatus backup = summarizeBackup(clusters);
        return new PlatformStatus(now, compute, metadata, scheduler, backup);
    }

    private <T> SectionStatus summarizeTests(
            List<T> items,
            java.util.function.Function<T, Boolean> okGetter,
            java.util.function.Function<T, LocalDateTime> testedAtGetter) {
        if (items.isEmpty()) {
            return new SectionStatus(STATE_UNCONFIGURED, null, 0, 0, 0, 0);
        }
        int ok = 0, failed = 0, untested = 0;
        LocalDateTime latest = null;
        for (T item : items) {
            Boolean testOk = okGetter.apply(item);
            LocalDateTime testedAt = testedAtGetter.apply(item);
            if (testOk == null || testedAt == null) {
                untested++;
            } else {
                latest = maxTime(latest, testedAt);
                if (Boolean.TRUE.equals(testOk)) {
                    ok++;
                } else {
                    failed++;
                }
            }
        }
        String state = failed > 0 ? STATE_FAILED : (untested > 0 ? STATE_UNTESTED : STATE_OK);
        return new SectionStatus(state, latest, items.size(), ok, failed, untested);
    }

    private SectionStatus summarizeMetadata(List<DorisCluster> clusters) {
        if (clusters.isEmpty()) {
            return new SectionStatus(STATE_UNCONFIGURED, null, 0, 0, 0, 0);
        }
        List<Long> clusterIds = clusters.stream().map(DorisCluster::getId).filter(Objects::nonNull).toList();
        if (clusterIds.isEmpty()) {
            return new SectionStatus(STATE_UNCONFIGURED, null, 0, 0, 0, 0);
        }
        List<MetadataSyncHistory> histories = safeList(metadataSyncHistoryMapper.selectList(
                new QueryWrapper<MetadataSyncHistory>()
                        .in("cluster_id", clusterIds)
                        .isNull("space_datasource_id")
                        .select("id", "cluster_id", "source_type", "scope_type",
                                "scope_target", "status", "started_at", "finished_at")));
        List<MetadataSyncHistory> sorted = new ArrayList<>(histories);
        sorted.sort(Comparator
                .comparing(PlatformStatusService::historyTime, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(MetadataSyncHistory::getId, Comparator.nullsLast(Comparator.naturalOrder())));

        Map<MetadataSyncKey, List<MetadataSyncHistory>> byKey = new LinkedHashMap<>();
        Set<Long> clustersWithSuccess = new HashSet<>();
        LocalDateTime latest = null;
        for (MetadataSyncHistory h : sorted) {
            latest = maxTime(latest, historyTime(h));
            MetadataSyncKey key = MetadataSyncKey.from(h);
            if (key == null || !ObjectRef.COMPUTE_SOURCE.equals(key.sourceKind())) {
                continue;
            }
            byKey.computeIfAbsent(key, k -> new ArrayList<>()).add(h);
            if (NotificationModels.isSuccessSyncStatus(h.getStatus()) && h.getClusterId() != null) {
                clustersWithSuccess.add(h.getClusterId());
            }
        }

        int unresolvedKeys = 0;
        Set<Long> failedClusters = new HashSet<>();
        for (var entry : byKey.entrySet()) {
            if (hasUnresolvedAbnormal(entry.getValue())) {
                unresolvedKeys++;
                failedClusters.add(entry.getKey().sourceId());
            }
        }
        int okClusters = 0, untestedClusters = 0;
        for (Long cid : clusterIds) {
            if (failedClusters.contains(cid)) continue;
            if (clustersWithSuccess.contains(cid)) okClusters++;
            else untestedClusters++;
        }
        String state = unresolvedKeys > 0 ? STATE_FAILED : (untestedClusters > 0 ? STATE_UNTESTED : STATE_OK);
        return new SectionStatus(state, latest, clusterIds.size(), okClusters, unresolvedKeys, untestedClusters);
    }

    private BackupStatus summarizeBackup(List<DorisCluster> clusters) {
        List<Long> clusterIds = clusters.stream().map(DorisCluster::getId).filter(Objects::nonNull).toList();
        if (clusterIds.isEmpty()) {
            return new BackupStatus(STATE_UNCONFIGURED, null, 0, 0, null, 0L, 0L, 0);
        }
        BackupPolicy policy = backupPolicyMapper.selectById(BackupPolicy.SINGLETON_ID);
        if (policy == null || policy.getMinioConfigId() == null) {
            return new BackupStatus(STATE_UNCONFIGURED, null, 0, 0, null, 0L, 0L, 0);
        }
        List<BackupScope> enabledScopes = safeList(backupScopeMapper.selectList(
                new QueryWrapper<BackupScope>()
                        .in("cluster_id", clusterIds)
                        .eq("enabled", true)
                        .select("id", "cluster_id", "enabled")));
        int enabledCount = enabledScopes.size();
        LocalDateTime latestSuccess = backupRunMapper.findLatestSuccessTime();
        List<BackupRun> failedRuns = safeList(backupRunMapper.findLatestFailedRunsForEnabledScopes());
        int failedCount = failedRuns.size();
        long usedBytes = policy.getUsedBytes() == null ? 0L : policy.getUsedBytes();
        long capBytes = policy.getCapBytes() == null ? 0L : policy.getCapBytes();
        Long primaryClusterId = clusters.stream()
                .filter(c -> Integer.valueOf(1).equals(c.getIsDefault()))
                .map(DorisCluster::getId)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(clusterIds.get(0));
        String state = failedCount > 0 ? STATE_FAILED : STATE_CONFIGURED;
        return new BackupStatus(
                state, latestSuccess, enabledCount, enabledCount, String.valueOf(primaryClusterId),
                usedBytes, capBytes, failedCount);
    }

    private static boolean hasUnresolvedAbnormal(List<MetadataSyncHistory> sortedSeries) {
        int lastOkIdx = -1;
        for (int i = 0; i < sortedSeries.size(); i++) {
            if (NotificationModels.isSuccessSyncStatus(sortedSeries.get(i).getStatus())) {
                lastOkIdx = i;
            }
        }
        for (int i = lastOkIdx + 1; i < sortedSeries.size(); i++) {
            if (NotificationModels.isAbnormalSyncStatus(sortedSeries.get(i).getStatus())) {
                return true;
            }
        }
        return false;
    }

    private static LocalDateTime historyTime(MetadataSyncHistory h) {
        return h.getFinishedAt() != null ? h.getFinishedAt() : h.getStartedAt();
    }

    private static LocalDateTime maxTime(LocalDateTime a, LocalDateTime b) {
        if (a == null) return b;
        if (b == null) return a;
        return b.isAfter(a) ? b : a;
    }

    private static <T> List<T> safeList(List<T> list) {
        return list == null ? Collections.emptyList() : list;
    }
}
