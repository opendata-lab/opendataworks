package com.onedata.portal.service.backup;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.onedata.portal.dto.TablePartitionInfo;
import com.onedata.portal.dto.backup.DataBackupModels.EstimateRequest;
import com.onedata.portal.dto.backup.DataBackupModels.EstimateResponse;
import com.onedata.portal.dto.backup.DataBackupModels.TableSizeItem;
import com.onedata.portal.entity.BackupItem;
import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRepository;
import com.onedata.portal.entity.BackupRun;
import com.onedata.portal.entity.BackupScope;
import com.onedata.portal.entity.MinioConfig;
import com.onedata.portal.mapper.BackupItemMapper;
import com.onedata.portal.mapper.BackupPolicyMapper;
import com.onedata.portal.mapper.BackupRepositoryMapper;
import com.onedata.portal.mapper.BackupRunMapper;
import com.onedata.portal.mapper.BackupScopeMapper;
import com.onedata.portal.service.MinioConfigService;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 备份容量实测与 (W+1)×(F+6D) 峰值预估服务。
 */
@Slf4j
@Service
public class BackupCapacityService {

    private static final DateTimeFormatter DORIS_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final BackupPolicyMapper policyMapper;
    private final BackupRepositoryMapper repositoryMapper;
    private final BackupScopeMapper scopeMapper;
    private final BackupRunMapper runMapper;
    private final BackupItemMapper itemMapper;
    private final MinioConfigService minioConfigService;
    private final BackupS3Client s3Client;
    private final BackupDorisClient dorisClient;
    private final BackupManifestService manifestService;
    private final Clock clock;

    @Autowired
    public BackupCapacityService(
            BackupPolicyMapper policyMapper,
            BackupRepositoryMapper repositoryMapper,
            BackupScopeMapper scopeMapper,
            BackupRunMapper runMapper,
            BackupItemMapper itemMapper,
            MinioConfigService minioConfigService,
            BackupS3Client s3Client,
            BackupDorisClient dorisClient,
            BackupManifestService manifestService) {
        this(policyMapper, repositoryMapper, scopeMapper, runMapper, itemMapper,
                minioConfigService, s3Client, dorisClient, manifestService, Clock.systemDefaultZone());
    }

    BackupCapacityService(
            BackupPolicyMapper policyMapper,
            BackupRepositoryMapper repositoryMapper,
            BackupScopeMapper scopeMapper,
            BackupRunMapper runMapper,
            BackupItemMapper itemMapper,
            MinioConfigService minioConfigService,
            BackupS3Client s3Client,
            BackupDorisClient dorisClient,
            BackupManifestService manifestService,
            Clock clock) {
        this.policyMapper = policyMapper;
        this.repositoryMapper = repositoryMapper;
        this.scopeMapper = scopeMapper;
        this.runMapper = runMapper;
        this.itemMapper = itemMapper;
        this.minioConfigService = minioConfigService;
        this.s3Client = s3Client;
        this.dorisClient = dorisClient;
        this.manifestService = manifestService;
        this.clock = clock;
    }

    /**
     * 扫描所有在用及只读仓库独立前缀的对象字节和，更新仓库、快照运行、库及策略总用量。
     * 失败时保留上次测量值与采样时间。
     */
    public void refreshUsage() {
        BackupPolicy policy = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        if (policy == null || policy.getMinioConfigId() == null) {
            return;
        }
        List<BackupRepository> repos = repositoryMapper.selectList(
                new LambdaQueryWrapper<BackupRepository>()
                        .in(BackupRepository::getStatus,
                                BackupRepository.STATUS_ACTIVE, BackupRepository.STATUS_READ_ONLY));
        if (repos.isEmpty()) {
            return;
        }

        LocalDateTime now = LocalDateTime.now(clock);
        Set<String> seenPrefixes = new HashSet<>();
        long platformTotal = 0L;
        Map<Long, Long> scopeTotals = new HashMap<>();

        for (BackupRepository repo : repos) {
            String prefixKey = repo.getMinioConfigId() + "|" + repo.getBucket() + "|" + repo.getBasePath();
            if (!seenPrefixes.add(prefixKey)) {
                continue;
            }
            MinioConfig minio = minioConfigService.getById(repo.getMinioConfigId());
            if (minio == null) {
                log.warn("Skip usage scan for repo {} because minioConfig {} not found",
                        repo.getRepoName(), repo.getMinioConfigId());
                return;
            }
            BackupS3Client.RepoUsage usage;
            try {
                usage = s3Client.measureRepoUsage(minio, repo.getBucket(), repo.getBasePath(), repo.getRepoName());
            } catch (RuntimeException e) {
                log.warn("Usage measurement failed for repo {}, keeping previous measurement: {}",
                        repo.getRepoName(), e.getMessage());
                return;
            }
            platformTotal += usage.totalBytes();
            repositoryMapper.update(null, new LambdaUpdateWrapper<BackupRepository>()
                    .eq(BackupRepository::getId, repo.getId())
                    .set(BackupRepository::getUsedBytes, usage.totalBytes())
                    .set(BackupRepository::getMeasuredAt, now));

            List<BackupRun> runs = runMapper.selectList(new LambdaQueryWrapper<BackupRun>()
                    .eq(BackupRun::getRepoId, repo.getId())
                    .isNotNull(BackupRun::getSnapshotName));
            for (BackupRun run : runs) {
                Long snapBytes = usage.bytesBySnapshot().get(run.getSnapshotName());
                if (snapBytes != null) {
                    if (!Objects.equals(run.getActualBytes(), snapBytes)) {
                        runMapper.update(null, new LambdaUpdateWrapper<BackupRun>()
                                .eq(BackupRun::getId, run.getId())
                                .set(BackupRun::getActualBytes, snapBytes));
                    }
                    if (run.getScopeId() != null) {
                        scopeTotals.merge(run.getScopeId(), snapBytes, Long::sum);
                    }
                }
            }
        }

        List<BackupScope> allScopes = scopeMapper.selectList(null);
        for (BackupScope scope : allScopes) {
            long bytes = scopeTotals.getOrDefault(scope.getId(), 0L);
            if (!Objects.equals(scope.getUsedBytes(), bytes)) {
                scopeMapper.update(null, new LambdaUpdateWrapper<BackupScope>()
                        .eq(BackupScope::getId, scope.getId())
                        .set(BackupScope::getUsedBytes, bytes));
            }
        }

        long cap = policy.getCapBytes() == null ? 0L : policy.getCapBytes();
        boolean over80 = cap > 0 && platformTotal * 100L >= cap * 80L;
        LocalDateTime warningSince = over80
                ? (policy.getWarningSince() != null ? policy.getWarningSince() : now)
                : null;
        policyMapper.update(null, new LambdaUpdateWrapper<BackupPolicy>()
                .eq(BackupPolicy::getId, BackupPolicy.SINGLETON_ID)
                .set(BackupPolicy::getUsedBytes, platformTotal)
                .set(BackupPolicy::getMeasuredAt, now)
                .set(BackupPolicy::getWarningSince, warningSince));
    }

    /**
     * 公式：(W + 1) * (F + 6 * D)。
     */
    public static long peakBytes(int retentionWeeks, long fullBytes, long dailyDeltaBytes) {
        int w = Math.max(1, retentionWeeks);
        long f = Math.max(0L, fullBytes);
        long d = Math.max(0L, dailyDeltaBytes);
        return Math.multiplyExact((long) (w + 1), Math.addExact(f, Math.multiplyExact(6L, d)));
    }

    public EstimateResponse estimate(BackupPolicy policy, EstimateRequest draft) {
        int weeks = draft != null && draft.retentionWeeks() != null
                ? draft.retentionWeeks()
                : (policy != null && policy.getRetentionWeeks() != null ? policy.getRetentionWeeks() : 2);
        long cap = draft != null && draft.capBytes() != null
                ? draft.capBytes()
                : (policy != null && policy.getCapBytes() != null ? policy.getCapBytes() : 0L);

        List<BackupScope> existingScopes = scopeMapper.selectList(null);
        if (existingScopes == null) {
            existingScopes = Collections.emptyList();
        }

        boolean hasDraftScope = draft != null && draft.clusterId() != null && StringUtils.hasText(draft.dbName());
        long draftScopeEst = 0L;
        boolean draftColdStart = false;
        List<TableSizeItem> draftTables = Collections.emptyList();

        if (hasDraftScope) {
            BackupScope matchingExisting = existingScopes.stream()
                    .filter(s -> Objects.equals(s.getClusterId(), draft.clusterId())
                            && Objects.equals(s.getDbName(), draft.dbName()))
                    .findFirst()
                    .orElse(null);
            ScopeEstimate se = estimateScope(
                    draft.clusterId(),
                    draft.dbName(),
                    draft.mode() == null ? BackupScope.MODE_ALL : draft.mode(),
                    draft.tables() == null ? Collections.emptyList() : draft.tables(),
                    matchingExisting != null ? matchingExisting.getId() : null,
                    weeks,
                    true);
            draftScopeEst = se.estimatedBytes;
            draftColdStart = se.coldStart;
            draftTables = se.tables;
        }

        long total = 0L;
        boolean draftAccounted = false;
        for (BackupScope scope : existingScopes) {
            long retained = scope.getUsedBytes() == null ? 0L : scope.getUsedBytes();
            if (hasDraftScope
                    && Objects.equals(scope.getClusterId(), draft.clusterId())
                    && Objects.equals(scope.getDbName(), draft.dbName())) {
                total += Math.max(draftScopeEst, retained);
                draftAccounted = true;
                continue;
            }
            if (!Boolean.TRUE.equals(scope.getEnabled())) {
                // Removed scope: count only retained snapshot bytes
                total += retained;
                continue;
            }
            ScopeEstimate se = estimateScope(
                    scope.getClusterId(),
                    scope.getDbName(),
                    scope.getMode(),
                    manifestService.parseTableList(scope.getTablesJson()),
                    scope.getId(),
                    weeks,
                    false);
            total += Math.max(se.estimatedBytes, retained);
        }

        if (hasDraftScope && !draftAccounted) {
            total += draftScopeEst;
        }

        boolean overCap = cap > 0 && total > cap;
        return new EstimateResponse(draftScopeEst, total, cap, overCap, draftColdStart, draftTables);
    }

    private record ScopeEstimate(long estimatedBytes, boolean coldStart, List<TableSizeItem> tables) {}

    private ScopeEstimate estimateScope(
            Long clusterId,
            String dbName,
            String mode,
            List<String> configuredTables,
            Long scopeId,
            int retentionWeeks,
            boolean fetchLiveTableDetails) {
        List<BackupDorisClient.DorisTableInfo> liveTables = Collections.emptyList();
        try {
            liveTables = dorisClient.listOlapTables(clusterId, dbName);
        } catch (RuntimeException e) {
            log.debug("Could not query live tables for estimate cluster={} db={}: {}", clusterId, dbName, e.getMessage());
        }

        Map<String, Long> tableSizeMap = new LinkedHashMap<>();
        List<TableSizeItem> tableItems = new ArrayList<>();
        long coldStartRecentDayBytes = 0L;

        // Try last successful run items as fast fallback for non-draft scopes
        Map<String, Long> lastKnownTableBytes = loadLastKnownTableBytes(scopeId);

        for (BackupDorisClient.DorisTableInfo t : liveTables) {
            long bytes = t.dataLengthBytes();
            if (fetchLiveTableDetails || bytes <= 0) {
                try {
                    List<TablePartitionInfo> parts = dorisClient.listPartitions(clusterId, dbName, t.tableName());
                    long singleTotal = 0L;
                    for (TablePartitionInfo p : parts) {
                        singleTotal += BackupManifestService.singleReplicaBytes(
                                p.getDataSize(), BackupManifestService.normalizeReplication(p.getReplicationNum()));
                    }
                    if (singleTotal > 0) {
                        bytes = singleTotal;
                    }
                } catch (RuntimeException ignored) {
                    if (bytes <= 0) {
                        bytes = lastKnownTableBytes.getOrDefault(t.tableName(), 0L);
                    }
                }
            }
            tableSizeMap.put(t.tableName(), bytes);
            if (fetchLiveTableDetails) {
                tableItems.add(new TableSizeItem(t.tableName(), bytes));
            }
        }

        List<String> selectedNames = liveTables.isEmpty()
                ? new ArrayList<>(lastKnownTableBytes.keySet())
                : BackupManifestService.filterScopeTables(
                        new ArrayList<>(tableSizeMap.keySet()), mode, configuredTables);

        long fullBytes = 0L;
        for (String name : selectedNames) {
            fullBytes += tableSizeMap.getOrDefault(name, lastKnownTableBytes.getOrDefault(name, 0L));
        }

        Long historyDailyDelta = computeRecentDailyDelta(scopeId);
        boolean coldStart = historyDailyDelta == null;
        long dailyDelta;
        if (!coldStart) {
            dailyDelta = historyDailyDelta;
        } else {
            if (fetchLiveTableDetails) {
                coldStartRecentDayBytes = estimateColdStartDailyDelta(clusterId, dbName, selectedNames);
            }
            dailyDelta = coldStartRecentDayBytes;
        }
        return new ScopeEstimate(peakBytes(retentionWeeks, fullBytes, dailyDelta), coldStart, tableItems);
    }

    private Map<String, Long> loadLastKnownTableBytes(Long scopeId) {
        if (scopeId == null) return Collections.emptyMap();
        BackupRun latest = runMapper.selectOne(new LambdaQueryWrapper<BackupRun>()
                .eq(BackupRun::getScopeId, scopeId)
                .in(BackupRun::getRunType, BackupRun.TYPE_FULL, BackupRun.TYPE_DELTA)
                .eq(BackupRun::getStatus, BackupRun.STATUS_SUCCESS)
                .orderByDesc(BackupRun::getId)
                .last("LIMIT 1"));
        if (latest == null) return Collections.emptyMap();
        Map<String, Long> map = new LinkedHashMap<>();
        for (BackupItem item : itemMapper.listByRunId(latest.getId())) {
            if (!BackupItem.KIND_ABSENT.equals(item.getItemKind())) {
                map.put(item.getTableName(), item.getTableBytes() == null ? 0L : item.getTableBytes());
            }
        }
        return map;
    }

    private Long computeRecentDailyDelta(Long scopeId) {
        if (scopeId == null) return null;
        LocalDate since = LocalDate.now(clock).minusDays(7);
        List<BackupRun> deltas = runMapper.selectList(new LambdaQueryWrapper<BackupRun>()
                .eq(BackupRun::getScopeId, scopeId)
                .eq(BackupRun::getRunType, BackupRun.TYPE_DELTA)
                .eq(BackupRun::getStatus, BackupRun.STATUS_SUCCESS)
                .ge(BackupRun::getBizDate, since));
        if (deltas == null || deltas.isEmpty()) {
            return null;
        }
        long sum = 0L;
        for (BackupRun run : deltas) {
            if (Boolean.TRUE.equals(run.getEmptyRun())) {
                continue;
            }
            long runIncluded = 0L;
            for (BackupItem item : itemMapper.listByRunId(run.getId())) {
                if (item.getIncludedBytes() != null) {
                    runIncluded += item.getIncludedBytes();
                }
            }
            sum += runIncluded;
        }
        return sum / deltas.size();
    }

    private long estimateColdStartDailyDelta(Long clusterId, String dbName, List<String> selectedNames) {
        LocalDate latestDay = null;
        Map<LocalDate, Long> bytesByDay = new HashMap<>();
        for (String tableName : selectedNames) {
            try {
                for (TablePartitionInfo p : dorisClient.listPartitions(clusterId, dbName, tableName)) {
                    LocalDate day = parseVisibleDate(p.getVisibleVersionTime());
                    if (day == null) continue;
                    long single = BackupManifestService.singleReplicaBytes(
                            p.getDataSize(), BackupManifestService.normalizeReplication(p.getReplicationNum()));
                    bytesByDay.merge(day, single, Long::sum);
                    if (latestDay == null || day.isAfter(latestDay)) {
                        latestDay = day;
                    }
                }
            } catch (RuntimeException ignored) {
                // Skip unreadable table during cold-start estimate
            }
        }
        return latestDay == null ? 0L : bytesByDay.getOrDefault(latestDay, 0L);
    }

    private LocalDate parseVisibleDate(String ts) {
        if (!StringUtils.hasText(ts)) return null;
        try {
            return LocalDateTime.parse(ts.trim(), DORIS_TS).toLocalDate();
        } catch (Exception e) {
            return null;
        }
    }
}
