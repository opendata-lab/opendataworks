package com.onedata.portal.service.backup;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.onedata.portal.dto.PageResult;
import com.onedata.portal.dto.backup.DataBackupModels.EstimateRequest;
import com.onedata.portal.dto.backup.DataBackupModels.EstimateResponse;
import com.onedata.portal.dto.backup.DataBackupModels.ItemResponse;
import com.onedata.portal.dto.backup.DataBackupModels.RunDetailResponse;
import com.onedata.portal.dto.backup.DataBackupModels.RunResponse;
import com.onedata.portal.dto.backup.DataBackupModels.ScopeRequest;
import com.onedata.portal.dto.backup.DataBackupModels.ScopeResponse;
import com.onedata.portal.dto.backup.DataBackupModels.SettingsRequest;
import com.onedata.portal.dto.backup.DataBackupModels.SettingsResponse;
import com.onedata.portal.entity.BackupItem;
import com.onedata.portal.entity.BackupPolicy;
import com.onedata.portal.entity.BackupRun;
import com.onedata.portal.entity.BackupScope;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.entity.MinioConfig;
import com.onedata.portal.entity.Space;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.BackupItemMapper;
import com.onedata.portal.mapper.BackupPolicyMapper;
import com.onedata.portal.mapper.BackupRunMapper;
import com.onedata.portal.mapper.BackupScopeMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.mapper.SpaceMapper;
import com.onedata.portal.service.ComputeSourceService;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.service.MinioConfigService;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 平台数据备份管理门面服务（设置、容量预估、备份范围、运行记录与重试）。
 */
@Service
@RequiredArgsConstructor
public class DataBackupService {

    private static final Pattern BUCKET_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$");

    private final BackupPolicyMapper policyMapper;
    private final BackupScopeMapper scopeMapper;
    private final BackupRunMapper runMapper;
    private final BackupItemMapper itemMapper;
    private final DorisClusterMapper clusterMapper;
    private final SpaceMapper spaceMapper;
    private final ComputeSourceService computeSourceService;
    private final MinioConfigService minioConfigService;
    private final DatasourceSubjectAccessService subjectAccessService;
    private final BackupS3Client s3Client;
    private final BackupDorisClient dorisClient;
    private final BackupRepositoryService repositoryService;
    private final BackupManifestService manifestService;
    private final BackupCapacityService capacityService;
    private final BackupExecutionService executionService;

    public SettingsResponse getSettings() {
        BackupPolicy policy = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        List<BackupRun> failedRuns = runMapper.findLatestFailedRunsForEnabledScopes();
        if (failedRuns == null) failedRuns = Collections.emptyList();
        List<Long> failedIds = failedRuns.stream().map(BackupRun::getId).toList();

        if (policy == null || policy.getMinioConfigId() == null) {
            return new SettingsResponse(
                    false, null, null, null, null,
                    7, "01:00", "01:00", "06:00", 2,
                    0L, 0L, null, null, 0, false,
                    failedIds.size(), failedIds, 0L);
        }
        MinioConfig minio = minioConfigService.getById(policy.getMinioConfigId());
        long cap = policy.getCapBytes() == null ? 0L : policy.getCapBytes();
        long used = policy.getUsedBytes() == null ? 0L : policy.getUsedBytes();
        int pct = cap > 0 ? (int) Math.min(999, Math.round(used * 100.0 / cap)) : 0;
        boolean overWarning = cap > 0 && used * 100L >= cap * 80L;
        EstimateResponse est = capacityService.estimate(policy, null);
        return new SettingsResponse(
                true,
                policy.getMinioConfigId(),
                minio != null ? minio.getConfigName() : null,
                minio != null ? minio.getEndpoint() : null,
                policy.getBucket(),
                policy.getFullWeekday(),
                policy.getFullTime(),
                policy.getWindowStart(),
                policy.getWindowEnd(),
                policy.getRetentionWeeks(),
                cap,
                used,
                policy.getMeasuredAt(),
                policy.getWarningSince(),
                pct,
                overWarning,
                failedIds.size(),
                failedIds,
                est.totalEstimatedBytes());
    }

    @Transactional
    public SettingsResponse updateSettings(SettingsRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("备份设置不能为空");
        }
        if (req.minioConfigId() == null) {
            throw new IllegalArgumentException("请选择 MinIO 存储环境");
        }
        MinioConfig minio = minioConfigService.getEnabledById(req.minioConfigId());
        if (minio == null) {
            throw new BusinessException("所选 MinIO 环境不存在或未启用");
        }
        String bucket = req.bucket() == null ? "" : req.bucket().trim();
        if (!BUCKET_PATTERN.matcher(bucket).matches()) {
            throw new IllegalArgumentException("bucket 名格式不合法（仅支持小写字母、数字、点与连字符，长度 3–63）");
        }
        int weekday = req.fullWeekday() == null ? 7 : req.fullWeekday();
        if (weekday < 1 || weekday > 7) {
            throw new IllegalArgumentException("全量备份星期必须为 1–7");
        }
        LocalTime start = BackupSchedulePlanner.parseTime(req.windowStart(), "windowStart");
        LocalTime end = BackupSchedulePlanner.parseTime(req.windowEnd(), "windowEnd");
        if (start.equals(end)) {
            throw new IllegalArgumentException("备份窗口开始和结束时间不能相同");
        }
        LocalTime fullTime = BackupSchedulePlanner.parseTime(req.fullTime(), "fullTime");
        if (!BackupSchedulePlanner.isTimeInWindow(fullTime, start, end)) {
            throw new IllegalArgumentException("全量备份时刻必须落在备份窗口内");
        }
        int retentionWeeks = req.retentionWeeks() == null ? 2 : req.retentionWeeks();
        if (retentionWeeks < 1 || retentionWeeks > 52) {
            throw new IllegalArgumentException("保留周数必须为 1–52 周");
        }
        long capBytes = req.capBytes() == null ? 0L : req.capBytes();
        if (capBytes <= 0) {
            throw new IllegalArgumentException("平台总容量上限必须大于 0");
        }

        // Validate bucket exists and is writable (never creates bucket, never leaks credentials).
        s3Client.validateBucketWritable(minio, bucket);

        BackupPolicy existing = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        EstimateResponse est = capacityService.estimate(
                existing, new EstimateRequest(null, null, null, null, retentionWeeks, capBytes));
        if (est.overCap()) {
            throw new BusinessException("按当前备份范围与保留期估算，预计总占用超出平台总容量上限，无法保存");
        }

        boolean storageChanged = existing != null
                && existing.getMinioConfigId() != null
                && (!Objects.equals(existing.getMinioConfigId(), minio.getId())
                        || !Objects.equals(existing.getBucket(), bucket));

        BackupPolicy target = existing != null ? existing : new BackupPolicy();
        target.setId(BackupPolicy.SINGLETON_ID);
        target.setMinioConfigId(minio.getId());
        target.setBucket(bucket);
        target.setFullWeekday(weekday);
        target.setFullTime(fullTime.format(BackupSchedulePlanner.HH_MM));
        target.setWindowStart(start.format(BackupSchedulePlanner.HH_MM));
        target.setWindowEnd(end.format(BackupSchedulePlanner.HH_MM));
        target.setRetentionWeeks(retentionWeeks);
        target.setCapBytes(capBytes);
        if (existing == null) {
            target.setUsedBytes(0L);
            policyMapper.insert(target);
        } else {
            policyMapper.updateById(target);
        }
        if (storageChanged) {
            repositoryService.markAllActiveReadOnly();
        }
        return getSettings();
    }

    public EstimateResponse estimate(EstimateRequest draft) {
        BackupPolicy policy = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        return capacityService.estimate(policy, draft);
    }

    public List<ScopeResponse> listScopes(Long clusterId) {
        LambdaQueryWrapper<BackupScope> query = new LambdaQueryWrapper<BackupScope>()
                .eq(BackupScope::getEnabled, true)
                .orderByAsc(BackupScope::getClusterId)
                .orderByAsc(BackupScope::getDbName);
        if (clusterId != null) {
            query.eq(BackupScope::getClusterId, clusterId);
        }
        List<BackupScope> scopes = scopeMapper.selectList(query);
        if (scopes == null || scopes.isEmpty()) {
            return Collections.emptyList();
        }

        Map<Long, String> clusterNames = new HashMap<>();
        Map<Long, String> spaceNames = new HashMap<>();
        Map<Long, Map<String, Set<Long>>> visibleSpacesByCluster = new HashMap<>();
        List<ScopeResponse> result = new ArrayList<>();

        for (BackupScope scope : scopes) {
            Long cid = scope.getClusterId();
            String clusterName = clusterNames.computeIfAbsent(cid, id -> {
                DorisCluster c = clusterMapper.selectById(id);
                return c != null ? c.getClusterName() : String.valueOf(id);
            });
            Map<String, Set<Long>> visMap = visibleSpacesByCluster.computeIfAbsent(
                    cid, subjectAccessService::visibleSpaceIdsByDatabase);
            List<String> visibleSpaces = visMap.getOrDefault(scope.getDbName(), Collections.emptySet())
                    .stream()
                    .map(sid -> spaceNames.computeIfAbsent(sid, id -> {
                        Space sp = spaceMapper.selectById(id);
                        return sp != null ? sp.getName() : null;
                    }))
                    .filter(StringUtils::hasText)
                    .toList();

            BackupRun lastFull = findLatestRun(scope.getId(), BackupRun.TYPE_FULL, BackupRun.STATUS_SUCCESS);
            BackupRun lastDelta = findLatestRun(scope.getId(), BackupRun.TYPE_DELTA, BackupRun.STATUS_SUCCESS);
            BackupRun latestRun = runMapper.selectOne(new LambdaQueryWrapper<BackupRun>()
                    .eq(BackupRun::getScopeId, scope.getId())
                    .in(BackupRun::getRunType, BackupRun.TYPE_FULL, BackupRun.TYPE_DELTA)
                    .orderByDesc(BackupRun::getId)
                    .last("LIMIT 1"));

            result.add(new ScopeResponse(
                    scope.getId(),
                    cid,
                    clusterName,
                    scope.getDbName(),
                    scope.getMode(),
                    manifestService.parseTableList(scope.getTablesJson()),
                    Boolean.TRUE.equals(scope.getEnabled()),
                    visibleSpaces,
                    lastFull != null ? lastFull.getFinishedAt() : null,
                    lastDelta != null ? lastDelta.getFinishedAt() : null,
                    scope.getUsedBytes() == null ? 0L : scope.getUsedBytes(),
                    latestRun != null ? latestRun.getId() : null,
                    latestRun != null ? latestRun.getStatus() : null,
                    latestRun != null ? latestRun.getErrorMessage() : null,
                    scope.getActiveRunId()));
        }
        return result;
    }

    @Transactional
    public ScopeResponse saveScope(ScopeRequest req) {
        BackupPolicy policy = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        if (policy == null || policy.getMinioConfigId() == null) {
            throw new BusinessException("请先配置全局备份设置后再添加备份库");
        }
        if (req == null || req.clusterId() == null || !StringUtils.hasText(req.dbName())) {
            throw new IllegalArgumentException("计算源与数据库不能为空");
        }
        DorisCluster cluster = computeSourceService.requireComputeSource(req.clusterId());
        if (!"active".equalsIgnoreCase(cluster.getStatus())) {
            throw new BusinessException("计算源已停用，无法纳入备份");
        }
        String dbName = req.dbName().trim();
        List<String> liveDbs = dorisClient.listDatabases(req.clusterId());
        if (!liveDbs.contains(dbName)) {
            throw new IllegalArgumentException("数据库不存在: " + dbName);
        }

        String mode = normalizeMode(req.mode());
        List<String> tables = normalizeTableList(req.tables());
        if (BackupScope.MODE_ONLY.equals(mode) && tables.isEmpty()) {
            throw new IllegalArgumentException("「只备份指定表」模式下请至少选择 1 张表");
        }
        if (BackupScope.MODE_ALL.equals(mode)) {
            tables = Collections.emptyList();
        }

        EstimateResponse est = capacityService.estimate(
                policy, new EstimateRequest(req.clusterId(), dbName, mode, tables, null, null));
        if (est.overCap()) {
            throw new BusinessException("超出平台总容量上限，无法保存");
        }

        BackupScope existing = scopeMapper.selectOne(new LambdaQueryWrapper<BackupScope>()
                .eq(BackupScope::getClusterId, req.clusterId())
                .eq(BackupScope::getDbName, dbName)
                .last("LIMIT 1"));
        if (existing == null) {
            BackupScope scope = new BackupScope();
            scope.setClusterId(req.clusterId());
            scope.setDbName(dbName);
            scope.setMode(mode);
            scope.setTablesJson(manifestService.writeTableList(tables));
            scope.setEnabled(true);
            scope.setUsedBytes(0L);
            scopeMapper.insert(scope);
            existing = scope;
        } else {
            scopeMapper.update(null, new LambdaUpdateWrapper<BackupScope>()
                    .eq(BackupScope::getId, existing.getId())
                    .set(BackupScope::getMode, mode)
                    .set(BackupScope::getTablesJson, manifestService.writeTableList(tables))
                    .set(BackupScope::getEnabled, true)
                    .set(BackupScope::getDisabledAt, null));
            existing = scopeMapper.selectById(existing.getId());
        }

        BackupScope saved = existing;
        return listScopes(saved.getClusterId()).stream()
                .filter(s -> Objects.equals(s.id(), saved.getId()))
                .findFirst()
                .orElseThrow();
    }

    @Transactional
    public void removeScope(Long id) {
        BackupScope scope = scopeMapper.selectById(id);
        if (scope == null) {
            return;
        }
        // Removing a scope is NEVER blocked by capacity cap; retains row & history for expiry/restore.
        scopeMapper.update(null, new LambdaUpdateWrapper<BackupScope>()
                .eq(BackupScope::getId, id)
                .set(BackupScope::getEnabled, false)
                .set(BackupScope::getDisabledAt, LocalDateTime.now()));
    }

    public PageResult<RunResponse> listRuns(
            Long clusterId, String status, String keyword, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        String like = StringUtils.hasText(keyword) ? "%" + keyword.trim() + "%" : null;
        String normalizedStatus = StringUtils.hasText(status) && !"ALL".equalsIgnoreCase(status.trim())
                ? status.trim().toUpperCase(Locale.ROOT)
                : null;
        long total = runMapper.countSearchRuns(clusterId, normalizedStatus, like);
        List<BackupRun> rows = total == 0
                ? Collections.emptyList()
                : runMapper.searchRuns(clusterId, normalizedStatus, like, safeSize, (safePage - 1) * safeSize);
        return PageResult.of(total, rows.stream().map(this::toRunResponse).toList());
    }

    public RunDetailResponse getRunDetail(Long runId) {
        BackupRun run = runMapper.selectById(runId);
        if (run == null) {
            throw new IllegalArgumentException("运行记录不存在: " + runId);
        }
        List<BackupItem> items = itemMapper.listByRunId(runId);
        List<ItemResponse> itemResponses = items == null ? Collections.emptyList()
                : items.stream().map(i -> new ItemResponse(
                        i.getTableName(),
                        i.getItemKind(),
                        i.getTableBytes() == null ? 0L : i.getTableBytes(),
                        i.getIncludedBytes() == null ? 0L : i.getIncludedBytes(),
                        i.getPartitionCount() == null ? 0 : i.getPartitionCount(),
                        manifestService.parsePartitions(i.getPartitionsJson()),
                        i.getStatus())).toList();
        return new RunDetailResponse(toRunResponse(run), itemResponses);
    }

    public RunResponse retryRun(Long runId) {
        return toRunResponse(executionService.retryRun(runId));
    }

    private BackupRun findLatestRun(Long scopeId, String runType, String status) {
        return runMapper.selectOne(new LambdaQueryWrapper<BackupRun>()
                .eq(BackupRun::getScopeId, scopeId)
                .eq(BackupRun::getRunType, runType)
                .eq(BackupRun::getStatus, status)
                .orderByDesc(BackupRun::getId)
                .last("LIMIT 1"));
    }

    private RunResponse toRunResponse(BackupRun run) {
        return new RunResponse(
                run.getId(),
                run.getScopeId(),
                run.getClusterId(),
                run.getDbName(),
                run.getBizDate(),
                run.getRunType(),
                run.getAttempt() == null ? 1 : run.getAttempt(),
                run.getStatus(),
                run.getStep(),
                run.getTriggerType(),
                Boolean.TRUE.equals(run.getEmptyRun()),
                run.getStartedAt(),
                run.getFinishedAt(),
                run.getActualBytes() == null ? 0L : run.getActualBytes(),
                run.getTableCount() == null ? 0 : run.getTableCount(),
                run.getPartitionCount() == null ? 0 : run.getPartitionCount(),
                run.getErrorMessage(),
                BackupRun.STATUS_FAILED.equals(run.getStatus()));
    }

    private String normalizeMode(String mode) {
        String m = mode == null ? BackupScope.MODE_ALL : mode.trim().toUpperCase(Locale.ROOT);
        if ("INCLUDE".equals(m)) m = BackupScope.MODE_ONLY;
        if (!BackupScope.MODE_ALL.equals(m)
                && !BackupScope.MODE_EXCLUDE.equals(m)
                && !BackupScope.MODE_ONLY.equals(m)) {
            throw new IllegalArgumentException("备份范围模式仅支持 ALL / EXCLUDE / ONLY");
        }
        return m;
    }

    private List<String> normalizeTableList(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String t : raw) {
            if (StringUtils.hasText(t)) {
                unique.add(t.trim());
            }
        }
        return new ArrayList<>(unique);
    }
}
