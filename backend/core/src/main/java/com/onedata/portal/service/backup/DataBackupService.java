package com.onedata.portal.service.backup;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.onedata.portal.dto.PageResult;
import com.onedata.portal.dto.backup.DataBackupModels.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.ComputeSourceService;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.service.MinioConfigService;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/** 平台数据备份管理门面服务（设置、备份范围、运行记录与重试）。 */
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
    private final BackupExecutionService executionService;
    private final BackupCapacityService capacityService;

    public SettingsResponse getSettings() {
        BackupPolicy policy = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        List<BackupRun> failed = Optional.ofNullable(runMapper.findLatestFailedRunsForEnabledScopes()).orElse(List.of());
        List<Long> failedIds = failed.stream().map(BackupRun::getId).toList();
        boolean storageLocked = repositoryService.hasAnyRepository();
        if (policy == null || policy.getMinioConfigId() == null) {
            return new SettingsResponse(false, storageLocked, null, null, null, null,
                    7, "01:00", "01:00", "06:00", 2, 0L, 0L, null, null, 0, false, false, failedIds.size(), failedIds);
        }
        MinioConfig minio = minioConfigService.getById(policy.getMinioConfigId());
        long cap = policy.getCapBytes() == null ? 0L : policy.getCapBytes();
        long used = policy.getUsedBytes() == null ? 0L : policy.getUsedBytes();
        int pct = cap > 0 ? (int) Math.min(999, Math.round(used * 100.0 / cap)) : 0;
        return new SettingsResponse(
                true, storageLocked, policy.getMinioConfigId(),
                minio != null ? minio.getConfigName() : null, minio != null ? minio.getEndpoint() : null,
                policy.getBucket(), policy.getFullWeekday(), policy.getFullTime(),
                policy.getWindowStart(), policy.getWindowEnd(), policy.getRetentionWeeks(),
                cap, used, policy.getMeasuredAt(), policy.getWarningSince(), pct,
                cap > 0 && used * 100L >= cap * 80L, cap > 0 && used >= cap,
                failedIds.size(), failedIds);
    }

    @Transactional
    public SettingsResponse updateSettings(SettingsRequest req) {
        if (req == null || req.minioConfigId() == null) throw new IllegalArgumentException("请选择 MinIO 存储环境");
        MinioConfig minio = minioConfigService.getEnabledById(req.minioConfigId());
        if (minio == null) throw new BusinessException("所选 MinIO 环境不存在或未启用");
        String bucket = req.bucket() == null ? "" : req.bucket().trim();
        if (!BUCKET_PATTERN.matcher(bucket).matches()) {
            throw new IllegalArgumentException("bucket 名格式不合法（仅支持小写字母、数字、点与连字符，长度 3–63）");
        }
        int weekday = req.fullWeekday() == null ? 7 : req.fullWeekday();
        if (weekday < 1 || weekday > 7) throw new IllegalArgumentException("全量备份星期必须为 1–7");
        LocalTime start = BackupSchedulePlanner.parseTime(req.windowStart(), "windowStart");
        LocalTime end = BackupSchedulePlanner.parseTime(req.windowEnd(), "windowEnd");
        if (start.equals(end)) throw new IllegalArgumentException("备份窗口开始和结束时间不能相同");
        LocalTime fullTime = BackupSchedulePlanner.parseTime(req.fullTime(), "fullTime");
        if (!BackupSchedulePlanner.isTimeInWindow(fullTime, start, end)) {
            throw new IllegalArgumentException("全量备份时刻必须落在备份窗口内");
        }
        int retentionWeeks = req.retentionWeeks() == null ? 2 : req.retentionWeeks();
        if (retentionWeeks < 1 || retentionWeeks > 52) throw new IllegalArgumentException("保留周数必须为 1–52 周");
        long capBytes = req.capBytes() == null ? 0L : req.capBytes();
        if (capBytes <= 0) throw new IllegalArgumentException("平台总容量上限必须大于 0");

        BackupPolicy existing = policyMapper.selectById(BackupPolicy.SINGLETON_ID);
        if (existing != null && repositoryService.hasAnyRepository()
                && (!Objects.equals(existing.getMinioConfigId(), minio.getId())
                        || !Objects.equals(existing.getBucket(), bucket))) {
            throw new BusinessException("已存在备份仓库，不允许更换 MinIO 环境或 bucket");
        }
        s3Client.validateBucketWritable(minio, bucket);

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
            // 只写可编辑列，不把读到的旧「已用空间」写回去
            policyMapper.update(null, new LambdaUpdateWrapper<BackupPolicy>()
                    .eq(BackupPolicy::getId, BackupPolicy.SINGLETON_ID)
                    .set(BackupPolicy::getMinioConfigId, target.getMinioConfigId())
                    .set(BackupPolicy::getBucket, target.getBucket())
                    .set(BackupPolicy::getFullWeekday, target.getFullWeekday())
                    .set(BackupPolicy::getFullTime, target.getFullTime())
                    .set(BackupPolicy::getWindowStart, target.getWindowStart())
                    .set(BackupPolicy::getWindowEnd, target.getWindowEnd())
                    .set(BackupPolicy::getRetentionWeeks, target.getRetentionWeeks())
                    .set(BackupPolicy::getCapBytes, target.getCapBytes()));
            // 上限变了，预警按已存用量立即重算（不等下次实测）
            capacityService.reevaluateWarning();
        }
        return getSettings();
    }

    public List<ScopeResponse> listScopes(Long clusterId) {
        LambdaQueryWrapper<BackupScope> q = new LambdaQueryWrapper<BackupScope>()
                .eq(BackupScope::getEnabled, true)
                .orderByAsc(BackupScope::getClusterId).orderByAsc(BackupScope::getDbName);
        if (clusterId != null) q.eq(BackupScope::getClusterId, clusterId);
        List<BackupScope> scopes = scopeMapper.selectList(q);
        if (scopes == null || scopes.isEmpty()) return List.of();

        Map<Long, String> clusterNames = new HashMap<>();
        Map<Long, String> spaceNames = new HashMap<>();
        Map<Long, Map<String, Set<Long>>> visByCluster = new HashMap<>();
        List<ScopeResponse> out = new ArrayList<>();
        for (BackupScope s : scopes) {
            String cname = clusterNames.computeIfAbsent(s.getClusterId(), id -> {
                DorisCluster c = clusterMapper.selectById(id);
                return c != null ? c.getClusterName() : String.valueOf(id);
            });
            List<String> spaces = visByCluster.computeIfAbsent(s.getClusterId(), subjectAccessService::visibleSpaceIdsByDatabase)
                    .getOrDefault(s.getDbName(), Set.of()).stream()
                    .map(sid -> spaceNames.computeIfAbsent(sid, id -> {
                        Space sp = spaceMapper.selectById(id);
                        return sp != null && sp.getDeletedAt() == null ? sp.getName() : null;
                    })).filter(StringUtils::hasText).toList();
            BackupRun lastFull = findLatestRun(s.getId(), BackupRun.TYPE_FULL, BackupRun.STATUS_SUCCESS);
            BackupRun lastDelta = findLatestRun(s.getId(), BackupRun.TYPE_DELTA, BackupRun.STATUS_SUCCESS);
            BackupRun latest = runMapper.selectOne(new LambdaQueryWrapper<BackupRun>()
                    .eq(BackupRun::getScopeId, s.getId())
                    .in(BackupRun::getRunType, BackupRun.TYPE_FULL, BackupRun.TYPE_DELTA)
                    .orderByDesc(BackupRun::getId).last("LIMIT 1"));
            out.add(new ScopeResponse(s.getId(), s.getClusterId(), cname, s.getDbName(), s.getMode(),
                    manifestService.parseTableList(s.getTablesJson()), Boolean.TRUE.equals(s.getEnabled()),
                    spaces, lastFull != null ? lastFull.getFinishedAt() : null,
                    lastDelta != null ? lastDelta.getFinishedAt() : null,
                    s.getUsedBytes() == null ? 0L : s.getUsedBytes(),
                    latest != null ? latest.getId() : null, latest != null ? latest.getStatus() : null,
                    latest != null ? latest.getErrorMessage() : null, s.getActiveRunId()));
        }
        return out;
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
        if (!"active".equalsIgnoreCase(cluster.getStatus())) throw new BusinessException("计算源已停用，无法纳入备份");
        String dbName = req.dbName().trim();
        if (!dorisClient.listDatabases(req.clusterId()).contains(dbName)) {
            throw new IllegalArgumentException("数据库不存在: " + dbName);
        }
        String mode = normalizeMode(req.mode());
        List<String> tables = BackupScope.MODE_ALL.equals(mode) ? List.of() : normalizeTables(req.tables());
        if (BackupScope.MODE_ONLY.equals(mode) && tables.isEmpty()) {
            throw new IllegalArgumentException("「只备份指定表」模式下请至少选择 1 张表");
        }
        if (!tables.isEmpty()) {
            List<String> known = dorisClient.listOlapTables(req.clusterId(), dbName);
            List<String> unknown = tables.stream().filter(t -> !known.contains(t)).toList();
            if (!unknown.isEmpty()) throw new IllegalArgumentException("库 " + dbName + " 中没有这些表: " + String.join(", ", unknown));
        }

        BackupScope existing = scopeMapper.selectOne(new LambdaQueryWrapper<BackupScope>()
                .eq(BackupScope::getClusterId, req.clusterId()).eq(BackupScope::getDbName, dbName).last("LIMIT 1"));

        long cap = policy.getCapBytes() == null ? 0L : policy.getCapBytes();
        long used = policy.getUsedBytes() == null ? 0L : policy.getUsedBytes();
        if (cap > 0 && used >= cap) {
            boolean adding = existing == null || !Boolean.TRUE.equals(existing.getEnabled());
            boolean widening = !adding && isWidening(existing.getMode(), manifestService.parseTableList(existing.getTablesJson()), mode, tables);
            if (adding || widening) {
                throw new BusinessException("当前备份已用空间已达或超出平台总上限，暂不允许新增库或扩大备份范围；可缩小范围、移出库或调高上限");
            }
        }

        if (existing == null) {
            existing = new BackupScope();
            existing.setClusterId(req.clusterId());
            existing.setDbName(dbName);
            existing.setMode(mode);
            existing.setTablesJson(manifestService.writeTableList(tables));
            existing.setEnabled(true);
            existing.setUsedBytes(0L);
            scopeMapper.insert(existing);
        } else {
            scopeMapper.update(null, new LambdaUpdateWrapper<BackupScope>()
                    .eq(BackupScope::getId, existing.getId()).set(BackupScope::getMode, mode)
                    .set(BackupScope::getTablesJson, manifestService.writeTableList(tables))
                    .set(BackupScope::getEnabled, true).set(BackupScope::getDisabledAt, null));
        }
        Long savedId = existing.getId();
        return listScopes(req.clusterId()).stream().filter(s -> Objects.equals(s.id(), savedId)).findFirst().orElseThrow();
    }

    /** 判断范围变更是否扩大（超上限时仅允许缩小或不变，禁止新增或扩大）。 */
    public static boolean isWidening(String oldMode, List<String> oldTables, String newMode, List<String> newTables) {
        Set<String> oldSet = oldTables == null ? Set.of() : new HashSet<>(oldTables);
        Set<String> newSet = newTables == null ? Set.of() : new HashSet<>(newTables);
        if (BackupScope.MODE_ALL.equals(oldMode)) return false;
        if (BackupScope.MODE_ALL.equals(newMode)) return true;
        if (BackupScope.MODE_ONLY.equals(oldMode) && BackupScope.MODE_EXCLUDE.equals(newMode)) return true;
        if (BackupScope.MODE_ONLY.equals(oldMode) && BackupScope.MODE_ONLY.equals(newMode)) {
            return !oldSet.containsAll(newSet); // added tables
        }
        if (BackupScope.MODE_EXCLUDE.equals(oldMode) && BackupScope.MODE_EXCLUDE.equals(newMode)) {
            return !newSet.containsAll(oldSet); // removed exclusions
        }
        // EXCLUDE -> ONLY: widening only if new ONLY includes a previously excluded table
        return !Collections.disjoint(oldSet, newSet);
    }

    @Transactional
    public void removeScope(Long id) {
        if (scopeMapper.selectById(id) == null) return;
        scopeMapper.update(null, new LambdaUpdateWrapper<BackupScope>()
                .eq(BackupScope::getId, id).set(BackupScope::getEnabled, false)
                .set(BackupScope::getDisabledAt, LocalDateTime.now()));
    }

    public PageResult<RunResponse> listRuns(Long clusterId, String status, String keyword, int page, int size) {
        int p = Math.max(1, page), s = Math.min(Math.max(1, size), 100);
        String like = StringUtils.hasText(keyword) ? "%" + keyword.trim() + "%" : null;
        String st = StringUtils.hasText(status) && !"ALL".equalsIgnoreCase(status.trim()) ? status.trim().toUpperCase(Locale.ROOT) : null;
        long total = runMapper.countSearchRuns(clusterId, st, like);
        List<BackupRun> rows = total == 0 ? List.of() : runMapper.searchRuns(clusterId, st, like, s, (p - 1) * s);
        return PageResult.of(total, rows.stream().map(this::toRunResponse).toList());
    }

    public RunDetailResponse getRunDetail(Long runId) {
        BackupRun run = runMapper.selectById(runId);
        if (run == null) throw new IllegalArgumentException("运行记录不存在: " + runId);
        List<BackupItem> items = Optional.ofNullable(itemMapper.listByRunId(runId)).orElse(List.of());
        return new RunDetailResponse(toRunResponse(run), items.stream().map(i -> new ItemResponse(
                i.getTableName(), i.getItemKind(), i.getTableBytes() == null ? 0L : i.getTableBytes(),
                i.getIncludedBytes() == null ? 0L : i.getIncludedBytes(),
                i.getPartitionCount() == null ? 0 : i.getPartitionCount(),
                manifestService.parsePartitions(i.getPartitionsJson()), i.getStatus())).toList());
    }

    public RunResponse retryRun(Long runId) { return toRunResponse(executionService.retryRun(runId)); }

    public RunResponse runNow(Long scopeId) { return toRunResponse(executionService.runNow(scopeId)); }

    private BackupRun findLatestRun(Long scopeId, String type, String status) {
        return runMapper.selectOne(new LambdaQueryWrapper<BackupRun>()
                .eq(BackupRun::getScopeId, scopeId).eq(BackupRun::getRunType, type)
                .eq(BackupRun::getStatus, status).orderByDesc(BackupRun::getId).last("LIMIT 1"));
    }

    RunResponse toRunResponse(BackupRun r) {
        return new RunResponse(r.getId(), r.getScopeId(), r.getClusterId(), r.getDbName(), r.getBizDate(),
                r.getRunType(), r.getAttempt() == null ? 1 : r.getAttempt(), r.getStatus(), r.getStep(),
                r.getTriggerType(), Boolean.TRUE.equals(r.getEmptyRun()), r.getStartedAt(), r.getFinishedAt(),
                r.getActualBytes() == null ? 0L : r.getActualBytes(),
                r.getTableCount() == null ? 0 : r.getTableCount(),
                r.getPartitionCount() == null ? 0 : r.getPartitionCount(),
                r.getErrorMessage(), BackupRun.STATUS_FAILED.equals(r.getStatus())
                        && (BackupRun.TYPE_FULL.equals(r.getRunType()) || BackupRun.TYPE_DELTA.equals(r.getRunType())),
                r.getTargetTable(), r.getTargetBackupAt(), r.getBackupTableName());
    }

    private static String normalizeMode(String mode) {
        String m = mode == null ? BackupScope.MODE_ALL : mode.trim().toUpperCase(Locale.ROOT);
        if ("INCLUDE".equals(m)) m = BackupScope.MODE_ONLY;
        if (!BackupScope.MODE_ALL.equals(m) && !BackupScope.MODE_EXCLUDE.equals(m) && !BackupScope.MODE_ONLY.equals(m)) {
            throw new IllegalArgumentException("备份范围模式仅支持 ALL / EXCLUDE / ONLY");
        }
        return m;
    }

    private static List<String> normalizeTables(List<String> raw) {
        if (raw == null || raw.isEmpty()) return List.of();
        return raw.stream().filter(StringUtils::hasText).map(String::trim).distinct().toList();
    }
}
