package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.portal.dto.DashboardTableAccessItem;
import com.onedata.portal.dto.DashboardTableAccessSummary;
import com.onedata.portal.dto.portal.ObjectRef;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.Space;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.PortalRunMapper;
import com.onedata.portal.mapper.SpaceMapper;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/** 门户数据总览、运维概览与统一运行记录查询服务。 */
@Service
public class PortalOverviewService {

    private static final List<String> STANDARD_LAYERS = List.of("ODS", "DWD", "DIM", "DWS", "ADS");
    private static final List<String> STATUS_ORDER = List.of("success", "failed", "running", "killed", "paused", "pending");

    private final SpaceAccessService spaces;
    private final SpaceMapper spaceMapper;
    private final DataTableService tables;
    private final DataTableMapper dataTableMapper;
    private final DataTaskMapper dataTaskMapper;
    private final DataWorkflowMapper dataWorkflowMapper;
    private final InspectionService inspectionService;
    private final DorisTableAccessService dorisTableAccessService;
    private final PortalRunMapper portalRunMapper;
    private final WorkflowExecutionMonitorService executionMonitorService;
    private final Clock clock;

    @Autowired
    public PortalOverviewService(SpaceAccessService spaces, SpaceMapper spaceMapper, DataTableService tables,
                                 DataTableMapper dataTableMapper, DataTaskMapper dataTaskMapper,
                                 DataWorkflowMapper dataWorkflowMapper, InspectionService inspectionService,
                                 DorisTableAccessService dorisTableAccessService, PortalRunMapper portalRunMapper,
                                 WorkflowExecutionMonitorService executionMonitorService) {
        this(spaces, spaceMapper, tables, dataTableMapper, dataTaskMapper, dataWorkflowMapper,
                inspectionService, dorisTableAccessService, portalRunMapper, executionMonitorService,
                Clock.systemDefaultZone());
    }

    PortalOverviewService(SpaceAccessService spaces, SpaceMapper spaceMapper, DataTableService tables,
                          DataTableMapper dataTableMapper, DataTaskMapper dataTaskMapper,
                          DataWorkflowMapper dataWorkflowMapper, InspectionService inspectionService,
                          DorisTableAccessService dorisTableAccessService, PortalRunMapper portalRunMapper,
                          WorkflowExecutionMonitorService executionMonitorService, Clock clock) {
        this.spaces = spaces;
        this.spaceMapper = spaceMapper;
        this.tables = tables;
        this.dataTableMapper = dataTableMapper;
        this.dataTaskMapper = dataTaskMapper;
        this.dataWorkflowMapper = dataWorkflowMapper;
        this.inspectionService = inspectionService;
        this.dorisTableAccessService = dorisTableAccessService;
        this.portalRunMapper = portalRunMapper;
        this.executionMonitorService = executionMonitorService;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public record NameCount(String name, long count) {}
    public record TableAccessEntry(String tableId, String spaceId, Long clusterId, String dbName, String tableName,
                                   String layer, String owner, long accessCount, LocalDateTime lastAccessTime,
                                   Long daysSinceLastAccess) {}
    public record StorageTableItem(String tableId, String spaceId, String dbName, String tableName, String layer,
                                   long storageSize, long rowCount) {}
    public record StorageSummary(long totalBytes, long totalRows, List<StorageTableItem> topTables, LocalDateTime asOf) {}
    public record StorageTrendPoint(String date, long totalBytes) {}
    public record StorageTrend(int windowDays, List<StorageTrendPoint> points, LocalDateTime asOf) {}
    public record IncompleteTableItem(String tableId, String spaceId, String dbName, String tableName,
                                      List<String> missingFields) {}
    public record CompletenessSummary(long totalTables, double withCommentRate, double withOwnerRate,
                                      double withLayerRate, List<IncompleteTableItem> leastCompleteTables,
                                      LocalDateTime asOf) {}
    public record DataOverview(LocalDateTime asOf, String assetAsOfNote, int sourceCount, long totalTables,
                               int totalDomains, List<NameCount> layerDistribution,
                               List<NameCount> businessDomainDistribution, Integer hotWindowDays,
                               Integer coldWindowDays, List<TableAccessEntry> hotTables,
                               List<TableAccessEntry> longUnusedTables, Boolean dorisAuditEnabled,
                               String dorisAuditSource, String tableAccessSyncStatus,
                               LocalDateTime tableAccessCoverageStart, Boolean tableAccessCoverageComplete,
                               LocalDateTime tableAccessLastSyncedAt, String tableAccessNote,
                               StorageSummary storage, StorageTrend storageTrend, CompletenessSummary completeness) {}

    public record SpaceCount(String spaceId, String spaceName, long count) {}
    public record SpaceIssueCount(String spaceId, String spaceName, long openCount, long criticalCount) {}
    public record CompletionTrendPoint(int hour, Long todayCompleted, double avg7dCompleted) {}
    public record SlowestRunItem(String runId, String spaceId, String spaceName, String workflowId,
                                 String workflowName, long durationMs, Integer durationSeconds,
                                 LocalDateTime startTime) {}
    public record TopFailedWorkflowItem(String workflowId, String workflowName, String spaceId,
                                        String spaceName, long failedCount) {}
    public record OpsOverview(String scope, String spaceId, LocalDateTime updatedAt, LocalDateTime lastSyncedAt,
                              LocalDateTime coverageStart, long unlinkedLocalLogCount, boolean hasRunData,
                              LocalDateTime todayFrom, LocalDateTime todayTo,
                              LocalDateTime recent7dFrom, LocalDateTime recent7dTo,
                              long totalTasks, List<SpaceCount> tasksBySpace,
                              long openIssues, long criticalIssues, List<SpaceIssueCount> issuesBySpace,
                              long totalExecutions, long runningExecutions, long successExecutions,
                              long failedExecutions, long killedExecutions, double executionSuccessRate,
                              long todayExecutions, long todaySuccessExecutions, long todayFailedExecutions,
                              long todayRunningExecutions, long todayKilledExecutions, double todaySuccessRate,
                              long recent7dExecutions, long recent7dSuccessExecutions, long recent7dFailedExecutions,
                              long recent7dRunningExecutions, long recent7dKilledExecutions, double recent7dSuccessRate,
                              List<CompletionTrendPoint> completionTrend, List<SlowestRunItem> slowestRuns,
                              List<TopFailedWorkflowItem> topFailedWorkflows) {}

    public record WorkflowOption(String id, String name, String spaceId, String spaceName) {}
    public record OwnerOption(String id, String displayName) {}
    public record PortalRunItem(String id, ObjectRef ref, String spaceId, String spaceName,
                                String workflowId, String workflowName, Long workflowCode, boolean workflowOnline,
                                String ownerId, String ownerName, Long instanceId, Long localExecutionLogId,
                                String status, String triggerType, String source, String executionSource,
                                LocalDateTime scheduleTime, LocalDateTime startTime, LocalDateTime endTime,
                                Long durationMs, Integer durationSeconds, String errorMessage,
                                boolean submitFailed, boolean expandable, boolean canOperate,
                                String dolphinInstanceUrl, LocalDateTime firstFailedAt, LocalDateTime recoveredAt,
                                LocalDateTime observedAt) {}
    public record PortalRunPage(List<PortalRunItem> records, Map<String, Long> counts, long total, int page, int size,
                                LocalDateTime updatedAt, LocalDateTime coverageStart, Long unlinkedLocalLogCount,
                                List<WorkflowOption> workflowOptions, List<OwnerOption> ownerOptions) {}

    public DataOverview getDataOverview() {
        LocalDateTime now = LocalDateTime.now(clock);
        Set<Long> allowed = spaces.readable(null);
        Map<Long, DataTable> visibleById = new LinkedHashMap<>();
        Map<Long, Long> firstSpaceByTable = new HashMap<>();
        if (!allowed.isEmpty()) {
            List<DataTable> candidates = dataTableMapper.selectList(
                    new QueryWrapper<DataTable>().select("id", "cluster_id", "db_name", "table_name",
                            "table_comment", "layer", "business_domain", "data_domain", "owner",
                            "storage_size", "row_count", "status"));
            List<DataTable> active = candidates.stream()
                    .filter(t -> t != null && t.getId() != null && !"deprecated".equalsIgnoreCase(t.getStatus())).toList();
            for (Long sid : allowed) {
                for (DataTable table : spaces.inSpace(sid, () -> active.stream().filter(tables::isVisible).toList())) {
                    visibleById.putIfAbsent(table.getId(), table);
                    firstSpaceByTable.putIfAbsent(table.getId(), sid);
                }
            }
        }
        Collection<DataTable> visibleTables = visibleById.values();
        int sourceCount = (int) visibleTables.stream().map(DataTable::getClusterId).filter(Objects::nonNull).distinct().count();
        int totalDomains = (int) visibleTables.stream().map(DataTable::getDataDomain).filter(StringUtils::hasText)
                .map(String::trim).distinct().count();
        DashboardTableAccessSummary access = dorisTableAccessService.getDashboardAccessSummary(
                null, visibleById.keySet(), 30, 10, 90, 10);
        return new DataOverview(now, "截至本次查询", sourceCount, visibleTables.size(), totalDomains,
                buildLayerDistribution(visibleTables), buildBusinessDomainDistribution(visibleTables),
                access.getHotWindowDays(), access.getColdWindowDays(),
                mapAccessItems(access.getHotTables(), firstSpaceByTable),
                mapAccessItems(access.getLongUnusedTables(), firstSpaceByTable),
                access.getDorisAuditEnabled(), access.getDorisAuditSource(), access.getTableAccessSyncStatus(),
                access.getTableAccessCoverageStart(), access.getTableAccessCoverageComplete(),
                access.getTableAccessLastSyncedAt(), access.getNote(),
                buildStorageSummary(visibleTables, firstSpaceByTable, now),
                buildStorageTrend(visibleById.keySet(), now),
                buildCompletenessSummary(visibleTables, firstSpaceByTable, now));
    }

    public OpsOverview getOpsOverview(String scope, Long spaceId) {
        ScopeContext ctx = resolveScope(scope, spaceId, false);
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        LocalDateTime todayStart = today.atStartOfDay();
        LocalDateTime tomorrowStart = todayStart.plusDays(1);
        LocalDateTime recent7dStart = today.minusDays(6).atStartOfDay();

        long totalTasks = 0L;
        List<SpaceCount> tasksBySpace = new ArrayList<>();
        if (!ctx.allowed.isEmpty()) {
            List<DataTask> tasks = dataTaskMapper.selectList(
                    Wrappers.<DataTask>lambdaQuery().select(DataTask::getId, DataTask::getSpaceId)
                            .in(DataTask::getSpaceId, ctx.allowed));
            Map<Long, Long> taskCounts = tasks.stream().filter(t -> t.getSpaceId() != null)
                    .collect(Collectors.groupingBy(DataTask::getSpaceId, Collectors.counting()));
            totalTasks = tasks.size();
            for (Long sid : ctx.allowed) {
                tasksBySpace.add(new SpaceCount(String.valueOf(sid), ctx.spaceName(sid), taskCounts.getOrDefault(sid, 0L)));
            }
        }

        Map<Long, InspectionIssue> dedupIssues = new LinkedHashMap<>();
        List<SpaceIssueCount> issuesBySpace = new ArrayList<>();
        for (Long sid : ctx.allowed) {
            List<InspectionIssue> spaceOpen = spaces.inSpace(sid,
                    () -> inspectionService.getInspectionIssues(null, "open", null));
            long open = 0L, critical = 0L;
            if (spaceOpen != null) {
                for (InspectionIssue issue : spaceOpen) {
                    if (issue == null || issue.getId() == null) continue;
                    open++;
                    if ("critical".equalsIgnoreCase(issue.getSeverity())) critical++;
                    dedupIssues.putIfAbsent(issue.getId(), issue);
                }
            }
            issuesBySpace.add(new SpaceIssueCount(String.valueOf(sid), ctx.spaceName(sid), open, critical));
        }
        long openIssues = dedupIssues.size();
        long criticalIssues = dedupIssues.values().stream().filter(i -> "critical".equalsIgnoreCase(i.getSeverity())).count();

        if (ctx.allowed.isEmpty()) {
            return new OpsOverview(ctx.scope, str(ctx.singleSpaceId), now, null, null, 0L, false,
                    todayStart, tomorrowStart, recent7dStart, tomorrowStart,
                    0L, List.of(), 0L, 0L, List.of(),
                    0L, 0L, 0L, 0L, 0L, 0.0, 0L, 0L, 0L, 0L, 0L, 0.0, 0L, 0L, 0L, 0L, 0L, 0.0,
                    List.of(), List.of(), List.of());
        }

        PortalRunMapper.OpsRunSummary s = portalRunMapper.selectOpsRunSummary(ctx.allowed, todayStart, tomorrowStart, recent7dStart);
        PortalRunMapper.PreSubmitFailureSummary pf = portalRunMapper.selectPreSubmitFailureSummary(ctx.allowed, todayStart, tomorrowStart, recent7dStart);
        long unlinked = nvl(portalRunMapper.countUnlinkedLocalLogs(ctx.allowed));
        boolean hasRunData = s != null && nvl(s.getRunCount()) > 0;

        long pfTotal = pf == null ? 0L : nvl(pf.getTotalFailed());
        long pfToday = pf == null ? 0L : nvl(pf.getTodayFailed());
        long pf7d = pf == null ? 0L : nvl(pf.getRecent7dFailed());

        long totalExec = (s == null ? 0L : nvl(s.getTotalExecutions())) + pfTotal;
        long totalSuccess = s == null ? 0L : nvl(s.getSuccessExecutions());
        long totalFailed = (s == null ? 0L : nvl(s.getFailedExecutions())) + pfTotal;
        long totalRunning = s == null ? 0L : nvl(s.getRunningExecutions());
        long totalKilled = s == null ? 0L : nvl(s.getKilledExecutions());

        long todayExec = (s == null ? 0L : nvl(s.getTodayExecutions())) + pfToday;
        long todaySuccess = s == null ? 0L : nvl(s.getTodaySuccessExecutions());
        long todayFailed = (s == null ? 0L : nvl(s.getTodayFailedExecutions())) + pfToday;
        long todayRunning = s == null ? 0L : nvl(s.getTodayRunningExecutions());
        long todayKilled = s == null ? 0L : nvl(s.getTodayKilledExecutions());

        long r7dExec = (s == null ? 0L : nvl(s.getRecent7dExecutions())) + pf7d;
        long r7dSuccess = s == null ? 0L : nvl(s.getRecent7dSuccessExecutions());
        long r7dFailed = (s == null ? 0L : nvl(s.getRecent7dFailedExecutions())) + pf7d;
        long r7dRunning = s == null ? 0L : nvl(s.getRecent7dRunningExecutions());
        long r7dKilled = s == null ? 0L : nvl(s.getRecent7dKilledExecutions());

        List<CompletionTrendPoint> trend = hasRunData
                ? buildCompletionTrend(portalRunMapper.selectCompletionWindow(ctx.allowed, today.minusDays(7).atStartOfDay(), tomorrowStart), today, now.getHour())
                : List.of();
        List<SlowestRunItem> slowest = hasRunData
                ? safeList(portalRunMapper.selectSlowestRuns(ctx.allowed, recent7dStart, tomorrowStart, 10)).stream()
                    .map(r -> new SlowestRunItem(str(r.getRunId()), str(r.getSpaceId()), ctx.spaceName(r.getSpaceId()),
                            str(r.getWorkflowId()), r.getWorkflowName(), nvl(r.getDurationMs()),
                            executionMonitorService.resolveWorkflowDurationSeconds(r.getStartTime(), r.getEndTime(), r.getDurationMs()),
                            r.getStartTime()))
                    .toList()
                : List.of();
        List<TopFailedWorkflowItem> topFailed = hasRunData
                ? safeList(portalRunMapper.selectTopFailedWorkflows(ctx.allowed, recent7dStart, tomorrowStart, 5)).stream()
                    .map(r -> new TopFailedWorkflowItem(str(r.getWorkflowId()), r.getWorkflowName(),
                            str(r.getSpaceId()), ctx.spaceName(r.getSpaceId()), nvl(r.getFailedCount())))
                    .toList()
                : List.of();

        return new OpsOverview(ctx.scope, str(ctx.singleSpaceId), now,
                s == null ? null : s.getMaxObservedAt(), s == null ? null : s.getMinStartTime(),
                unlinked, hasRunData, todayStart, tomorrowStart, recent7dStart, tomorrowStart,
                totalTasks, tasksBySpace, openIssues, criticalIssues, issuesBySpace,
                totalExec, totalRunning, totalSuccess, totalFailed, totalKilled, rate(totalSuccess, totalExec),
                todayExec, todaySuccess, todayFailed, todayRunning, todayKilled, rate(todaySuccess, todayExec),
                r7dExec, r7dSuccess, r7dFailed, r7dRunning, r7dKilled, rate(r7dSuccess, r7dExec),
                trend, slowest, topFailed);
    }

    public PortalRunPage listRuns(String scope, Long spaceId, Long workflowId, String status,
                                  LocalDateTime from, LocalDateTime to, Long ownerId, Long runId,
                                  int page, int size) {
        ScopeContext ctx = resolveScope(scope, spaceId, true);
        int resolvedPage = Math.max(page, 1);
        int resolvedSize = Math.min(Math.max(size, 1), 100);
        LocalDateTime now = LocalDateTime.now(clock);
        if (ctx.allowed.isEmpty()) {
            return new PortalRunPage(List.of(), zeroCounts(), 0L, resolvedPage, resolvedSize, now, null, 0L, List.of(), List.of());
        }

        LocalDateTime effFrom = runId != null ? null : from;
        LocalDateTime effTo = runId != null ? null : to;
        String normStatus = normalizeStatusFilter(status);

        // Lightweight workflow projection for filter options & display metadata (no definitionJson/globalParams)
        List<DataWorkflow> workflows = dataWorkflowMapper.selectList(
                Wrappers.<DataWorkflow>lambdaQuery()
                        .select(DataWorkflow::getId, DataWorkflow::getSpaceId, DataWorkflow::getWorkflowName,
                                DataWorkflow::getOwnerUserId, DataWorkflow::getWorkflowCode,
                                DataWorkflow::getDolphinConfigId, DataWorkflow::getProjectCode, DataWorkflow::getStatus)
                        .in(DataWorkflow::getSpaceId, ctx.allowed)
                        .orderByAsc(DataWorkflow::getSpaceId).orderByAsc(DataWorkflow::getId));
        Map<Long, DataWorkflow> wfById = workflows.stream().filter(w -> w != null && w.getId() != null)
                .collect(Collectors.toMap(DataWorkflow::getId, w -> w, (a, b) -> a, LinkedHashMap::new));
        Set<Long> ownerIds = workflows.stream().map(DataWorkflow::getOwnerUserId).filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, String> ownerNames = ownerIds.isEmpty() ? Map.of() : spaces.resolveUserDisplayNames(ownerIds);

        List<WorkflowOption> wfOptions = workflows.stream()
                .map(w -> new WorkflowOption(str(w.getId()), w.getWorkflowName(), str(w.getSpaceId()), ctx.spaceName(w.getSpaceId())))
                .toList();
        List<OwnerOption> ownerOptions = ownerIds.stream()
                .map(id -> new OwnerOption(str(id), ownerNames.getOrDefault(id, "用户 #" + id))).toList();

        // Pre-status-filter counts pushed down to SQL
        Map<String, Long> counts = zeroCounts();
        for (PortalRunMapper.StatusCountRow row : safeList(portalRunMapper.selectRunStatusCounts(ctx.allowed, workflowId, ownerId, effFrom, effTo, runId))) {
            String st = normalizeState(row.getStatus());
            counts.merge(st, nvl(row.getCnt()), Long::sum);
        }
        if (runId == null) {
            counts.merge("failed", nvl(portalRunMapper.countPreSubmitFailures(ctx.allowed, workflowId, ownerId, effFrom, effTo)), Long::sum);
        }
        long allCount = counts.entrySet().stream().filter(e -> !"all".equals(e.getKey())).mapToLong(Map.Entry::getValue).sum();
        counts.put("all", allCount);
        long total = normStatus == null ? allCount : counts.getOrDefault(normStatus, 0L);

        // Point lookup (runId != null) and page turns (page > 1) skip coverage/unlinked scans
        LocalDateTime coverageStart = null;
        Long unlinkedCount = null;
        if (runId == null && resolvedPage == 1) {
            PortalRunMapper.RunCoverage cov = portalRunMapper.selectRunCoverage(ctx.allowed);
            coverageStart = cov == null ? null : cov.getMinStartTime();
            unlinkedCount = nvl(portalRunMapper.countUnlinkedLocalLogs(ctx.allowed));
        }

        // Paginated rows pushed down to SQL; enrich ONLY the current page
        int offset = (resolvedPage - 1) * resolvedSize;
        List<PortalRunMapper.UnifiedRunRow> pageRows = total == 0
                ? List.of()
                : safeList(portalRunMapper.selectRunPage(ctx.allowed, workflowId, ownerId, effFrom, effTo, runId, normStatus, resolvedSize, offset));

        Map<String, PortalRunMapper.LocalRunRow> matchedLocal = loadPageMatchedLogs(pageRows);
        Map<Long, String> webuiCache = new HashMap<>();
        List<PortalRunItem> items = new ArrayList<>(pageRows.size());
        for (PortalRunMapper.UnifiedRunRow row : pageRows) {
            DataWorkflow wf = wfById.get(row.getWorkflowId());
            if (wf == null) continue;
            Long wfOwner = wf.getOwnerUserId();
            if (row.getRunId() != null) {
                PortalRunMapper.LocalRunRow local = row.getInstanceId() == null ? null
                        : matchedLocal.get(row.getSpaceId() + ":" + row.getWorkflowId() + ":" + row.getInstanceId());
                boolean expandable = row.getInstanceId() != null && wf.getWorkflowCode() != null && wf.getWorkflowCode() > 0;
                String trigger = local != null && StringUtils.hasText(local.getTriggerType())
                        ? DolphinExecutionMapper.mapTriggerType(local.getTriggerType())
                        : (StringUtils.hasText(row.getTriggerType()) ? row.getTriggerType() : "api");
                items.add(new PortalRunItem(
                        str(row.getRunId()), ObjectRef.of(ObjectRef.RUN, row.getRunId(), row.getSpaceId()),
                        str(row.getSpaceId()), ctx.spaceName(row.getSpaceId()),
                        str(wf.getId()), wf.getWorkflowName(), wf.getWorkflowCode(), "online".equalsIgnoreCase(wf.getStatus()),
                        str(wfOwner), wfOwner == null ? null : ownerNames.get(wfOwner),
                        row.getInstanceId(), local == null ? null : local.getId(),
                        normalizeState(row.getStatus()), trigger, local == null ? "dolphin" : "platform", "run",
                        row.getScheduleTime(), row.getStartTime(), row.getEndTime(), row.getDurationMs(),
                        executionMonitorService.resolveWorkflowDurationSeconds(row.getStartTime(), row.getEndTime(), row.getDurationMs()),
                        local == null ? null : local.getErrorMessage(), false, expandable,
                        expandable && ctx.canWrite(row.getSpaceId()),
                        executionMonitorService.resolveInstanceUrl(wf, row.getInstanceId(), webuiCache),
                        row.getFirstFailedAt(), row.getRecoveredAt(), row.getObservedAt()));
            } else {
                Long durMs = row.getDurationSeconds() == null ? null : row.getDurationSeconds() * 1000L;
                items.add(new PortalRunItem(
                        null, null, str(row.getSpaceId()), ctx.spaceName(row.getSpaceId()),
                        str(wf.getId()), wf.getWorkflowName(), wf.getWorkflowCode(), "online".equalsIgnoreCase(wf.getStatus()),
                        str(wfOwner), wfOwner == null ? null : ownerNames.get(wfOwner),
                        null, row.getLocalLogId(), "failed", DolphinExecutionMapper.mapTriggerType(row.getTriggerType()),
                        "platform", "local", null, row.getStartTime(), row.getEndTime(), durMs, row.getDurationSeconds(),
                        StringUtils.hasText(row.getErrorMessage()) ? row.getErrorMessage() : "提交失败",
                        true, false, false, null, null, null, null));
            }
        }
        return new PortalRunPage(items, counts, total, resolvedPage, resolvedSize, now, coverageStart, unlinkedCount, wfOptions, ownerOptions);
    }

    private Map<String, PortalRunMapper.LocalRunRow> loadPageMatchedLogs(List<PortalRunMapper.UnifiedRunRow> pageRows) {
        Set<Long> pageSpaces = new LinkedHashSet<>();
        Set<String> pageExecIds = new LinkedHashSet<>();
        for (PortalRunMapper.UnifiedRunRow row : pageRows) {
            if (row.getRunId() != null && row.getInstanceId() != null && row.getSpaceId() != null) {
                pageSpaces.add(row.getSpaceId());
                pageExecIds.add(String.valueOf(row.getInstanceId()));
            }
        }
        if (pageExecIds.isEmpty()) return Map.of();
        Map<String, PortalRunMapper.LocalRunRow> map = new HashMap<>();
        for (PortalRunMapper.LocalRunRow row : safeList(portalRunMapper.selectMatchedLocalLogs(pageSpaces, pageExecIds))) {
            if (row.getSpaceId() != null && row.getWorkflowId() != null && StringUtils.hasText(row.getExecutionId())) {
                map.putIfAbsent(row.getSpaceId() + ":" + row.getWorkflowId() + ":" + row.getExecutionId(), row);
            }
        }
        return map;
    }

    private record ScopeContext(String scope, Long singleSpaceId, Set<Long> allowed,
                                Map<Long, String> spaceNames, Map<Long, String> spaceRoles) {
        String spaceName(Long id) { return id == null ? "" : spaceNames.getOrDefault(id, "空间 #" + id); }
        boolean canWrite(Long id) {
            String role = spaceRoles.get(id);
            return "DEVELOPER".equals(role) || "ADMIN".equals(role);
        }
    }

    private ScopeContext resolveScope(String rawScope, Long spaceId, boolean needRoles) {
        String scope = StringUtils.hasText(rawScope) ? rawScope.trim().toLowerCase(Locale.ROOT) : "current";
        if (!"current".equals(scope) && !"all".equals(scope)) throw new IllegalArgumentException("无效范围: " + rawScope);
        Set<Long> allowed;
        Long singleSpaceId = null;
        if ("all".equals(scope)) {
            if (spaceId != null) throw new IllegalArgumentException("all 范围不能指定 spaceId");
            allowed = spaces.readable(null);
        } else {
            if (spaceId == null || spaceId <= 0) throw new IllegalArgumentException("current 范围必须指定正整数 spaceId");
            allowed = spaces.readable(spaceId);
            singleSpaceId = spaceId;
        }
        Map<Long, String> names = new LinkedHashMap<>();
        Map<Long, String> roles = new LinkedHashMap<>();
        if (!allowed.isEmpty()) {
            for (Space s : safeList(spaceMapper.selectList(
                    Wrappers.<Space>lambdaQuery().select(Space::getId, Space::getName).in(Space::getId, allowed)))) {
                if (s != null && s.getId() != null) names.put(s.getId(), s.getName());
            }
            if (needRoles) {
                for (Long sid : allowed) {
                    roles.put(sid, spaces.inSpace(sid, spaces::currentRole));
                }
            }
        }
        return new ScopeContext(scope, singleSpaceId, allowed, names, roles);
    }

    private List<NameCount> buildLayerDistribution(Collection<DataTable> visibleTables) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String layer : STANDARD_LAYERS) counts.put(layer, 0L);
        counts.put("未分层", 0L);
        for (DataTable t : visibleTables) {
            String raw = StringUtils.hasText(t.getLayer()) ? t.getLayer().trim().toUpperCase(Locale.ROOT) : "未分层";
            counts.merge(STANDARD_LAYERS.contains(raw) ? raw : (StringUtils.hasText(t.getLayer()) ? t.getLayer().trim() : "未分层"), 1L, Long::sum);
        }
        return counts.entrySet().stream().map(e -> new NameCount(e.getKey(), e.getValue())).toList();
    }

    private List<NameCount> buildBusinessDomainDistribution(Collection<DataTable> visibleTables) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (DataTable t : visibleTables) {
            counts.merge(StringUtils.hasText(t.getBusinessDomain()) ? t.getBusinessDomain().trim() : "未归类", 1L, Long::sum);
        }
        return counts.entrySet().stream()
                .sorted((a, b) -> {
                    if ("未归类".equals(a.getKey()) != "未归类".equals(b.getKey())) return "未归类".equals(a.getKey()) ? 1 : -1;
                    int cmp = Long.compare(b.getValue(), a.getValue());
                    return cmp != 0 ? cmp : a.getKey().compareTo(b.getKey());
                })
                .map(e -> new NameCount(e.getKey(), e.getValue())).toList();
    }

    private List<TableAccessEntry> mapAccessItems(List<DashboardTableAccessItem> items, Map<Long, Long> firstSpace) {
        return safeList(items).stream().map(i -> new TableAccessEntry(
                str(i.getTableId()), str(firstSpace.get(i.getTableId())), i.getClusterId(),
                i.getDbName(), i.getTableName(), i.getLayer(), i.getOwner(),
                nvl(i.getAccessCount()), i.getLastAccessTime(), i.getDaysSinceLastAccess())).toList();
    }

    private StorageSummary buildStorageSummary(Collection<DataTable> visibleTables, Map<Long, Long> firstSpace, LocalDateTime now) {
        long totalBytes = 0L, totalRows = 0L;
        for (DataTable t : visibleTables) {
            if (t.getStorageSize() != null && t.getStorageSize() > 0) totalBytes += t.getStorageSize();
            if (t.getRowCount() != null && t.getRowCount() > 0) totalRows += t.getRowCount();
        }
        List<StorageTableItem> top = visibleTables.stream()
                .filter(t -> t.getStorageSize() != null && t.getStorageSize() > 0)
                .sorted(Comparator.comparing(DataTable::getStorageSize, Comparator.reverseOrder()).thenComparing(DataTable::getId))
                .limit(10)
                .map(t -> new StorageTableItem(str(t.getId()), str(firstSpace.get(t.getId())), t.getDbName(),
                        TableVisibility.name(t.getDbName(), t.getTableName()), t.getLayer(), t.getStorageSize(), nvl(t.getRowCount())))
                .toList();
        return new StorageSummary(totalBytes, totalRows, top, now);
    }

    private StorageTrend buildStorageTrend(Set<Long> visibleTableIds, LocalDateTime now) {
        if (visibleTableIds.isEmpty()) return new StorageTrend(30, List.of(), now);
        LocalDate today = now.toLocalDate();
        LocalDate startDay = today.minusDays(29);
        LocalDateTime windowStart = startDay.atStartOfDay();
        Map<Long, Long> latest = new HashMap<>();
        for (PortalRunMapper.StorageHistoryRow r : safeList(portalRunMapper.selectLatestStorageBefore(visibleTableIds, windowStart))) {
            if (r.getTableId() != null && r.getDataSize() != null) latest.put(r.getTableId(), r.getDataSize());
        }
        Map<LocalDate, Map<Long, Long>> daily = new HashMap<>();
        for (PortalRunMapper.StorageHistoryRow r : safeList(portalRunMapper.selectTableStorageHistory(visibleTableIds, windowStart, today.plusDays(1).atStartOfDay()))) {
            if (r.getTableId() != null && r.getDataSize() != null && r.getStatisticsTime() != null) {
                daily.computeIfAbsent(r.getStatisticsTime().toLocalDate(), ignored -> new HashMap<>()).put(r.getTableId(), r.getDataSize());
            }
        }
        List<StorageTrendPoint> points = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            LocalDate day = startDay.plusDays(i);
            Map<Long, Long> updates = daily.get(day);
            if (updates != null) latest.putAll(updates);
            if (!latest.isEmpty()) {
                long sum = latest.values().stream().mapToLong(v -> Math.max(0L, v)).sum();
                points.add(new StorageTrendPoint(day.toString(), sum));
            }
        }
        return new StorageTrend(30, points, now);
    }

    private CompletenessSummary buildCompletenessSummary(Collection<DataTable> visibleTables, Map<Long, Long> firstSpace, LocalDateTime now) {
        long total = visibleTables.size(), withComment = 0L, withOwner = 0L, withLayer = 0L;
        List<IncompleteTableItem> incomplete = new ArrayList<>();
        for (DataTable t : visibleTables) {
            List<String> missing = new ArrayList<>(3);
            if (StringUtils.hasText(t.getTableComment())) withComment++; else missing.add("表说明");
            if (StringUtils.hasText(t.getOwner())) withOwner++; else missing.add("负责人");
            if (StringUtils.hasText(t.getLayer())) withLayer++; else missing.add("分层");
            if (!missing.isEmpty()) {
                incomplete.add(new IncompleteTableItem(str(t.getId()), str(firstSpace.get(t.getId())),
                        t.getDbName(), TableVisibility.name(t.getDbName(), t.getTableName()), missing));
            }
        }
        incomplete.sort(Comparator.comparingInt((IncompleteTableItem i) -> i.missingFields().size()).reversed()
                .thenComparing(i -> Long.parseLong(i.tableId())));
        return new CompletenessSummary(total, rate(withComment, total), rate(withOwner, total), rate(withLayer, total),
                incomplete.size() > 10 ? incomplete.subList(0, 10) : incomplete, now);
    }

    private List<CompletionTrendPoint> buildCompletionTrend(List<LocalDateTime> doneTimes, LocalDate today, int currentHour) {
        LocalDate histStart = today.minusDays(7);
        int[] todayByHour = new int[24];
        int[][] histByDayHour = new int[7][24];
        for (LocalDateTime doneAt : safeList(doneTimes)) {
            if (doneAt == null) continue;
            LocalDate d = doneAt.toLocalDate();
            int h = doneAt.getHour();
            if (d.equals(today)) todayByHour[h]++;
            else if (!d.isBefore(histStart) && d.isBefore(today)) histByDayHour[(int) (d.toEpochDay() - histStart.toEpochDay())][h]++;
        }
        List<CompletionTrendPoint> points = new ArrayList<>(24);
        long todayCum = 0L;
        long[] histCum = new long[7];
        for (int h = 0; h < 24; h++) {
            todayCum += todayByHour[h];
            long histSum = 0L;
            for (int d = 0; d < 7; d++) { histCum[d] += histByDayHour[d][h]; histSum += histCum[d]; }
            points.add(new CompletionTrendPoint(h, h <= currentHour ? todayCum : null, Math.round((histSum / 7.0) * 10.0) / 10.0));
        }
        return points;
    }

    private static Map<String, Long> zeroCounts() {
        Map<String, Long> map = new LinkedHashMap<>();
        map.put("all", 0L);
        for (String st : STATUS_ORDER) map.put(st, 0L);
        return map;
    }

    private static String normalizeState(String state) {
        if (!StringUtils.hasText(state)) return "pending";
        String lower = state.trim().toLowerCase(Locale.ROOT);
        return STATUS_ORDER.contains(lower) ? lower : DolphinExecutionMapper.mapStatus(state);
    }

    private static String normalizeStatusFilter(String status) {
        if (!StringUtils.hasText(status)) return null;
        String lower = status.trim().toLowerCase(Locale.ROOT);
        return "all".equals(lower) ? null : lower;
    }

    private static double rate(long part, long total) { return total <= 0 ? 0.0 : Math.round((part * 100.0 / total) * 100.0) / 100.0; }
    private static long nvl(Long v) { return v == null ? 0L : v; }
    private static String str(Long v) { return v == null ? null : String.valueOf(v); }
    private static <T> List<T> safeList(List<T> list) { return list == null ? List.of() : list; }
}
