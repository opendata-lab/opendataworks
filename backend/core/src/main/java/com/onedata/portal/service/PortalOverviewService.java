package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.onedata.portal.dto.DashboardTableAccessItem;
import com.onedata.portal.dto.DashboardTableAccessSummary;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DataTask;
import com.onedata.portal.entity.DataWorkflow;
import com.onedata.portal.entity.InspectionIssue;
import com.onedata.portal.entity.WorkflowRun;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DataTaskMapper;
import com.onedata.portal.mapper.DataWorkflowMapper;
import com.onedata.portal.mapper.PortalRunMapper;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 门户数据总览、运维概览与统一运行记录查询服务。
 */
@Service
public class PortalOverviewService {

    private static final List<String> STANDARD_LAYERS = List.of("ODS", "DWD", "DIM", "DWS", "ADS");
    private static final List<String> STATUS_ORDER = List.of("success", "failed", "running", "killed", "paused", "pending");

    private final SpaceAccessService spaces;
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
    public PortalOverviewService(SpaceAccessService spaces,
                                 DataTableService tables,
                                 DataTableMapper dataTableMapper,
                                 DataTaskMapper dataTaskMapper,
                                 DataWorkflowMapper dataWorkflowMapper,
                                 InspectionService inspectionService,
                                 DorisTableAccessService dorisTableAccessService,
                                 PortalRunMapper portalRunMapper,
                                 WorkflowExecutionMonitorService executionMonitorService) {
        this(spaces, tables, dataTableMapper, dataTaskMapper, dataWorkflowMapper,
                inspectionService, dorisTableAccessService, portalRunMapper, executionMonitorService,
                Clock.systemDefaultZone());
    }

    PortalOverviewService(SpaceAccessService spaces,
                          DataTableService tables,
                          DataTableMapper dataTableMapper,
                          DataTaskMapper dataTaskMapper,
                          DataWorkflowMapper dataWorkflowMapper,
                          InspectionService inspectionService,
                          DorisTableAccessService dorisTableAccessService,
                          PortalRunMapper portalRunMapper,
                          WorkflowExecutionMonitorService executionMonitorService,
                          Clock clock) {
        this.spaces = spaces;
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

    // ---- Response Models ----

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
    public record CompletenessSummary(long totalTables, long withCommentCount, double withCommentRate,
                                      long withOwnerCount, double withOwnerRate, long withLayerCount, double withLayerRate,
                                      List<IncompleteTableItem> leastCompleteTables, LocalDateTime asOf) {}

    public record DataOverview(LocalDateTime asOf, String assetAsOfNote, int sourceCount, long totalTables,
                               int totalDomains, List<NameCount> layerDistribution,
                               List<NameCount> businessDomainDistribution,
                               Integer hotWindowDays, Integer coldWindowDays,
                               List<TableAccessEntry> hotTables, List<TableAccessEntry> longUnusedTables,
                               Boolean dorisAuditEnabled, String dorisAuditSource, String tableAccessSyncStatus,
                               LocalDateTime tableAccessCoverageStart, Boolean tableAccessCoverageComplete,
                               LocalDateTime tableAccessLastSyncedAt, String tableAccessNote,
                               StorageSummary storage, StorageTrend storageTrend, CompletenessSummary completeness) {}

    public record SpaceCount(String spaceId, String spaceName, long count) {}
    public record SpaceIssueCount(String spaceId, String spaceName, long openCount, long criticalCount) {}
    public record CompletionTrendPoint(int hour, Long todayCompleted, double avg7dCompleted) {}
    public record SlowestRunItem(String runId, String spaceId, String spaceName, String workflowId, String workflowName,
                                 Long instanceId, String status, long durationMs, Integer durationSeconds,
                                 LocalDateTime startTime) {}
    public record TopFailedWorkflowItem(String workflowId, String workflowName, String spaceId, String spaceName,
                                        long failedCount, String latestFailedRunId, LocalDateTime latestFailedAt) {}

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
                              List<CompletionTrendPoint> completionTrend,
                              List<SlowestRunItem> slowestRuns,
                              List<TopFailedWorkflowItem> topFailedWorkflows) {}

    public record RunRef(String type, String id, String spaceId) {}
    public record WorkflowOption(String id, String name, String spaceId, String spaceName) {}
    public record OwnerOption(String id, String displayName) {}
    public record PortalRunItem(String id, RunRef ref, String spaceId, String spaceName,
                                String workflowId, String workflowName, Long workflowCode, boolean workflowOnline,
                                String ownerId, String ownerName,
                                Long instanceId, Long localExecutionLogId,
                                String status, String triggerType, String source, String executionSource,
                                LocalDateTime scheduleTime, LocalDateTime startTime, LocalDateTime endTime,
                                Long durationMs, Integer durationSeconds, String errorMessage,
                                boolean submitFailed, boolean expandable, boolean canOperate,
                                String dolphinInstanceUrl, LocalDateTime firstFailedAt, LocalDateTime recoveredAt,
                                LocalDateTime observedAt) {}
    public record PortalRunPage(List<PortalRunItem> records, Map<String, Long> counts, long total, int page, int size,
                                LocalDateTime updatedAt, LocalDateTime coverageStart, long unlinkedLocalLogCount,
                                List<WorkflowOption> workflowOptions, List<OwnerOption> ownerOptions) {}

    // ---- 1. Data Overview ----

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
            List<DataTable> activeCandidates = candidates.stream()
                    .filter(t -> t != null && t.getId() != null && !"deprecated".equalsIgnoreCase(t.getStatus()))
                    .toList();
            for (Long sid : allowed) {
                List<DataTable> inSpace = spaces.inSpace(sid,
                        () -> activeCandidates.stream().filter(tables::isVisible).toList());
                for (DataTable table : inSpace) {
                    visibleById.putIfAbsent(table.getId(), table);
                    firstSpaceByTable.putIfAbsent(table.getId(), sid);
                }
            }
        }

        Collection<DataTable> visibleTables = visibleById.values();
        int sourceCount = (int) visibleTables.stream()
                .map(DataTable::getClusterId).filter(Objects::nonNull).distinct().count();
        int totalDomains = (int) visibleTables.stream()
                .map(DataTable::getDataDomain).filter(StringUtils::hasText).map(String::trim).distinct().count();

        List<NameCount> layerDist = buildLayerDistribution(visibleTables);
        List<NameCount> bizDist = buildBusinessDomainDistribution(visibleTables);

        DashboardTableAccessSummary access = dorisTableAccessService.getDashboardAccessSummary(
                null, visibleById.keySet(), 30, 10, 90, 10);
        List<TableAccessEntry> hotTables = mapAccessItems(access.getHotTables(), firstSpaceByTable);
        List<TableAccessEntry> coldTables = mapAccessItems(access.getLongUnusedTables(), firstSpaceByTable);

        StorageSummary storage = buildStorageSummary(visibleTables, firstSpaceByTable, now);
        StorageTrend storageTrend = buildStorageTrend(visibleById.keySet(), now);
        CompletenessSummary completeness = buildCompletenessSummary(visibleTables, firstSpaceByTable, now);

        return new DataOverview(
                now, "截至本次查询", sourceCount, visibleTables.size(), totalDomains,
                layerDist, bizDist,
                access.getHotWindowDays(), access.getColdWindowDays(), hotTables, coldTables,
                access.getDorisAuditEnabled(), access.getDorisAuditSource(), access.getTableAccessSyncStatus(),
                access.getTableAccessCoverageStart(), access.getTableAccessCoverageComplete(),
                access.getTableAccessLastSyncedAt(), access.getNote(),
                storage, storageTrend, completeness);
    }

    // ---- 2. Ops Overview ----

    public OpsOverview getOpsOverview(String scope, Long spaceId) {
        ScopeContext ctx = resolveScope(scope, spaceId);
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        LocalDateTime todayStart = today.atStartOfDay();
        LocalDateTime tomorrowStart = todayStart.plusDays(1);
        LocalDateTime recent7dStart = today.minusDays(6).atStartOfDay();

        // Tasks per space
        long totalTasks = 0L;
        List<SpaceCount> tasksBySpace = new ArrayList<>();
        if (!ctx.allowed.isEmpty()) {
            List<DataTask> tasks = dataTaskMapper.selectList(
                    Wrappers.<DataTask>lambdaQuery().select(DataTask::getId, DataTask::getSpaceId)
                            .in(DataTask::getSpaceId, ctx.allowed));
            Map<Long, Long> taskCounts = tasks.stream()
                    .filter(t -> t.getSpaceId() != null)
                    .collect(Collectors.groupingBy(DataTask::getSpaceId, Collectors.counting()));
            totalTasks = tasks.size();
            for (Long sid : ctx.allowed) {
                tasksBySpace.add(new SpaceCount(String.valueOf(sid), ctx.spaceName(sid), taskCounts.getOrDefault(sid, 0L)));
            }
        }

        // Open issues per space using existing InspectionService visibility
        Map<Long, InspectionIssue> dedupIssues = new LinkedHashMap<>();
        List<SpaceIssueCount> issuesBySpace = new ArrayList<>();
        for (Long sid : ctx.allowed) {
            List<InspectionIssue> spaceOpen = spaces.inSpace(sid,
                    () -> inspectionService.getInspectionIssues(null, "open", null));
            long spaceOpenCount = 0L;
            long spaceCriticalCount = 0L;
            if (spaceOpen != null) {
                for (InspectionIssue issue : spaceOpen) {
                    if (issue == null || issue.getId() == null) continue;
                    spaceOpenCount++;
                    if ("critical".equalsIgnoreCase(issue.getSeverity())) spaceCriticalCount++;
                    dedupIssues.putIfAbsent(issue.getId(), issue);
                }
            }
            issuesBySpace.add(new SpaceIssueCount(String.valueOf(sid), ctx.spaceName(sid), spaceOpenCount, spaceCriticalCount));
        }
        long openIssues = dedupIssues.size();
        long criticalIssues = dedupIssues.values().stream()
                .filter(i -> "critical".equalsIgnoreCase(i.getSeverity())).count();

        // Runs from the exact same query set as GET /runs
        RunQueryResult allRunsResult = queryUnifiedRuns(ctx, null, null, null, null, null, false);
        List<PortalRunItem> allRuns = allRunsResult.items;
        Map<String, Long> totalCounts = countByStatus(allRuns);
        long totalExec = totalCounts.get("all");
        long totalSuccess = totalCounts.get("success");
        long totalFailed = totalCounts.get("failed");
        long totalRunning = totalCounts.get("running");
        long totalKilled = totalCounts.get("killed");

        List<PortalRunItem> todayRuns = filterByTime(allRuns, todayStart, tomorrowStart);
        Map<String, Long> todayCounts = countByStatus(todayRuns);
        List<PortalRunItem> recent7dRuns = filterByTime(allRuns, recent7dStart, tomorrowStart);
        Map<String, Long> r7dCounts = countByStatus(recent7dRuns);

        List<CompletionTrendPoint> trend = buildCompletionTrend(allRuns, today, now.getHour());
        List<SlowestRunItem> slowest = recent7dRuns.stream()
                .filter(r -> r.id() != null && r.durationMs() != null && r.durationMs() > 0)
                .sorted(Comparator.comparing(PortalRunItem::durationMs).reversed()
                        .thenComparing(r -> parseLongSafe(r.id()), Comparator.reverseOrder()))
                .limit(10)
                .map(r -> new SlowestRunItem(r.id(), r.spaceId(), r.spaceName(), r.workflowId(), r.workflowName(),
                        r.instanceId(), r.status(), r.durationMs(), r.durationSeconds(), r.startTime()))
                .toList();

        List<TopFailedWorkflowItem> topFailed = buildTopFailedWorkflows(recent7dRuns);

        return new OpsOverview(
                ctx.scope, ctx.singleSpaceId == null ? null : String.valueOf(ctx.singleSpaceId),
                now, allRunsResult.maxObservedAt, allRunsResult.coverageStart,
                allRunsResult.unlinkedLocalLogCount, allRunsResult.hasRunData,
                todayStart, tomorrowStart, recent7dStart, tomorrowStart,
                totalTasks, tasksBySpace, openIssues, criticalIssues, issuesBySpace,
                totalExec, totalRunning, totalSuccess, totalFailed, totalKilled, rate(totalSuccess, totalExec),
                todayCounts.get("all"), todayCounts.get("success"), todayCounts.get("failed"),
                todayCounts.get("running"), todayCounts.get("killed"), rate(todayCounts.get("success"), todayCounts.get("all")),
                r7dCounts.get("all"), r7dCounts.get("success"), r7dCounts.get("failed"),
                r7dCounts.get("running"), r7dCounts.get("killed"), rate(r7dCounts.get("success"), r7dCounts.get("all")),
                trend, slowest, topFailed);
    }

    // ---- 3. Unified Runs List ----

    public PortalRunPage listRuns(String scope, Long spaceId, Long workflowId, String status,
                                  LocalDateTime from, LocalDateTime to, Long ownerId, Long runId,
                                  int page, int size) {
        ScopeContext ctx = resolveScope(scope, spaceId);
        int resolvedPage = Math.max(page, 1);
        int resolvedSize = Math.min(Math.max(size, 1), 100);
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime effectiveFrom = runId != null ? null : from;
        LocalDateTime effectiveTo = runId != null ? null : to;

        RunQueryResult result = queryUnifiedRuns(ctx, workflowId, ownerId, effectiveFrom, effectiveTo, runId, true);
        Map<String, Long> counts = countByStatus(result.items);

        String normalizedStatus = normalizeStatusFilter(status);
        List<PortalRunItem> filtered = normalizedStatus == null
                ? result.items
                : result.items.stream().filter(r -> normalizedStatus.equals(r.status())).toList();

        int fromIdx = Math.min((resolvedPage - 1) * resolvedSize, filtered.size());
        int toIdx = Math.min(fromIdx + resolvedSize, filtered.size());
        List<PortalRunItem> pageRecords = new ArrayList<>(filtered.subList(fromIdx, toIdx));

        return new PortalRunPage(pageRecords, counts, filtered.size(), resolvedPage, resolvedSize,
                now, result.coverageStart, result.unlinkedLocalLogCount,
                result.workflowOptions, result.ownerOptions);
    }

    // ---- Internal Shared Logic ----

    private record ScopeContext(String scope, Long singleSpaceId, Set<Long> allowed,
                                Map<Long, String> spaceNames, Map<Long, String> spaceRoles) {
        String spaceName(Long id) {
            return id == null ? "" : spaceNames.getOrDefault(id, "空间 #" + id);
        }

        boolean canWrite(Long id) {
            String role = spaceRoles.get(id);
            return "DEVELOPER".equals(role) || "ADMIN".equals(role);
        }
    }

    private ScopeContext resolveScope(String rawScope, Long spaceId) {
        String scope = StringUtils.hasText(rawScope) ? rawScope.trim().toLowerCase(Locale.ROOT) : "current";
        if (!"current".equals(scope) && !"all".equals(scope)) {
            throw new IllegalArgumentException("无效范围: " + rawScope);
        }
        Set<Long> allowed;
        Long singleSpaceId = null;
        if ("all".equals(scope)) {
            if (spaceId != null) {
                throw new IllegalArgumentException("all 范围不能指定 spaceId");
            }
            allowed = spaces.readable(null);
        } else {
            if (spaceId == null || spaceId <= 0) {
                throw new IllegalArgumentException("current 范围必须指定正整数 spaceId");
            }
            allowed = spaces.readable(spaceId);
            singleSpaceId = spaceId;
        }
        Map<Long, String> names = new LinkedHashMap<>();
        Map<Long, String> roles = new LinkedHashMap<>();
        List<SpaceAccessService.Summary> summaries = spaces.list();
        if (summaries != null) {
            for (SpaceAccessService.Summary s : summaries) {
                if (s != null && s.id() != null) {
                    names.put(s.id(), s.name());
                    roles.put(s.id(), s.role());
                }
            }
        }
        return new ScopeContext(scope, singleSpaceId, allowed, names, roles);
    }

    private record RunQueryResult(List<PortalRunItem> items, LocalDateTime coverageStart, LocalDateTime maxObservedAt,
                                  long unlinkedLocalLogCount, boolean hasRunData,
                                  List<WorkflowOption> workflowOptions, List<OwnerOption> ownerOptions) {}

    private RunQueryResult queryUnifiedRuns(ScopeContext ctx, Long workflowId, Long ownerId,
                                            LocalDateTime from, LocalDateTime to, Long runId,
                                            boolean includeUrlAndOptions) {
        if (ctx.allowed.isEmpty()) {
            return new RunQueryResult(List.of(), null, null, 0L, false, List.of(), List.of());
        }
        List<DataWorkflow> workflows = dataWorkflowMapper.selectList(
                Wrappers.<DataWorkflow>lambdaQuery().in(DataWorkflow::getSpaceId, ctx.allowed)
                        .orderByAsc(DataWorkflow::getSpaceId).orderByAsc(DataWorkflow::getId));
        Map<Long, DataWorkflow> workflowById = workflows.stream()
                .filter(w -> w != null && w.getId() != null)
                .collect(Collectors.toMap(DataWorkflow::getId, w -> w, (a, b) -> a, LinkedHashMap::new));

        Set<Long> ownerIds = workflows.stream()
                .map(DataWorkflow::getOwnerUserId).filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, String> ownerNames = ownerIds.isEmpty() ? Map.of() : spaces.resolveUserDisplayNames(ownerIds);

        List<WorkflowOption> wfOptions = includeUrlAndOptions
                ? workflows.stream().map(w -> new WorkflowOption(String.valueOf(w.getId()), w.getWorkflowName(),
                        String.valueOf(w.getSpaceId()), ctx.spaceName(w.getSpaceId()))).toList()
                : List.of();
        List<OwnerOption> ownerOptions = includeUrlAndOptions
                ? ownerIds.stream().map(id -> new OwnerOption(String.valueOf(id),
                        ownerNames.getOrDefault(id, "用户 #" + id))).toList()
                : List.of();

        PortalRunMapper.RunCoverage coverage = portalRunMapper.selectRunCoverage(ctx.allowed);
        LocalDateTime coverageStart = coverage == null ? null : coverage.getMinStartTime();
        LocalDateTime maxObservedAt = coverage == null ? null : coverage.getMaxObservedAt();
        Long unlinkedCountObj = portalRunMapper.countUnlinkedLocalLogs(ctx.allowed);
        long unlinkedCount = unlinkedCountObj == null ? 0L : unlinkedCountObj;

        List<WorkflowRun> syncedRuns = portalRunMapper.selectRuns(ctx.allowed, workflowId, ownerId, from, to, runId);
        List<PortalRunMapper.LocalRunRow> preSubmitFailures = runId != null
                ? List.of()
                : portalRunMapper.selectPreSubmitFailures(ctx.allowed, workflowId, ownerId, from, to);

        Map<String, PortalRunMapper.LocalRunRow> matchedLocalByKey = new HashMap<>();
        if (includeUrlAndOptions && !syncedRuns.isEmpty()) {
            Set<String> execIds = syncedRuns.stream()
                    .map(WorkflowRun::getInstanceId).filter(Objects::nonNull).map(String::valueOf)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            if (!execIds.isEmpty()) {
                List<PortalRunMapper.LocalRunRow> matched = portalRunMapper.selectMatchedLocalLogs(ctx.allowed, execIds);
                if (matched != null) {
                    for (PortalRunMapper.LocalRunRow row : matched) {
                        if (row.getSpaceId() == null || row.getWorkflowId() == null || !StringUtils.hasText(row.getExecutionId())) {
                            continue;
                        }
                        matchedLocalByKey.putIfAbsent(
                                row.getSpaceId() + ":" + row.getWorkflowId() + ":" + row.getExecutionId(), row);
                    }
                }
            }
        }

        Map<Long, String> webuiBaseUrlCache = new HashMap<>();
        List<PortalRunItem> items = new ArrayList<>();
        for (WorkflowRun run : syncedRuns) {
            DataWorkflow wf = workflowById.get(run.getWorkflowId());
            if (wf == null) continue;
            PortalRunMapper.LocalRunRow local = run.getInstanceId() == null ? null
                    : matchedLocalByKey.get(run.getSpaceId() + ":" + run.getWorkflowId() + ":" + run.getInstanceId());
            boolean expandable = run.getInstanceId() != null && wf.getWorkflowCode() != null && wf.getWorkflowCode() > 0;
            boolean canOperate = expandable && ctx.canWrite(run.getSpaceId());
            String trigger = local != null && StringUtils.hasText(local.getTriggerType())
                    ? DolphinExecutionMapper.mapTriggerType(local.getTriggerType())
                    : (StringUtils.hasText(run.getTriggerType()) ? run.getTriggerType() : "api");
            Integer durationSec = executionMonitorService.resolveWorkflowDurationSeconds(
                    run.getStartTime(), run.getEndTime(), run.getDurationMs());
            String url = includeUrlAndOptions
                    ? executionMonitorService.resolveInstanceUrl(wf, run.getInstanceId(), webuiBaseUrlCache)
                    : null;
            Long wfOwnerId = wf.getOwnerUserId();
            items.add(new PortalRunItem(
                    String.valueOf(run.getId()),
                    new RunRef("RUN", String.valueOf(run.getId()), String.valueOf(run.getSpaceId())),
                    String.valueOf(run.getSpaceId()), ctx.spaceName(run.getSpaceId()),
                    String.valueOf(wf.getId()), wf.getWorkflowName(), wf.getWorkflowCode(),
                    "online".equalsIgnoreCase(wf.getStatus()),
                    wfOwnerId == null ? null : String.valueOf(wfOwnerId),
                    wfOwnerId == null ? null : ownerNames.get(wfOwnerId),
                    run.getInstanceId(), local == null ? null : local.getId(),
                    normalizeState(run.getState()), trigger,
                    local == null ? "dolphin" : "platform", "run",
                    run.getScheduleTime(), run.getStartTime(), run.getEndTime(),
                    run.getDurationMs(), durationSec,
                    local == null ? null : local.getErrorMessage(),
                    false, expandable, canOperate, url,
                    run.getFirstFailedAt(), run.getRecoveredAt(), run.getObservedAt()));
        }

        Set<Long> seenLocalIds = new LinkedHashSet<>();
        for (PortalRunMapper.LocalRunRow fail : preSubmitFailures) {
            if (fail.getId() == null || !seenLocalIds.add(fail.getId())) continue;
            DataWorkflow wf = workflowById.get(fail.getWorkflowId());
            if (wf == null) continue;
            Long wfOwnerId = wf.getOwnerUserId();
            Long durMs = fail.getDurationSeconds() == null ? null : fail.getDurationSeconds() * 1000L;
            items.add(new PortalRunItem(
                    null, null,
                    String.valueOf(fail.getSpaceId()), ctx.spaceName(fail.getSpaceId()),
                    String.valueOf(wf.getId()), wf.getWorkflowName(), wf.getWorkflowCode(),
                    "online".equalsIgnoreCase(wf.getStatus()),
                    wfOwnerId == null ? null : String.valueOf(wfOwnerId),
                    wfOwnerId == null ? null : ownerNames.get(wfOwnerId),
                    null, fail.getId(),
                    "failed", DolphinExecutionMapper.mapTriggerType(fail.getTriggerType()),
                    "platform", "local",
                    null, fail.getStartTime(), fail.getEndTime(),
                    durMs, fail.getDurationSeconds(),
                    StringUtils.hasText(fail.getErrorMessage()) ? fail.getErrorMessage() : "提交失败",
                    true, false, false, null, null, null, null));
        }

        items.sort(Comparator.comparing(PortalRunItem::startTime, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(item -> item.id() != null ? parseLongSafe(item.id()) : (item.localExecutionLogId() == null ? 0L : item.localExecutionLogId()),
                        Comparator.reverseOrder()));
        boolean hasRunData = (coverage != null && coverage.getRunCount() != null && coverage.getRunCount() > 0)
                || !preSubmitFailures.isEmpty();
        return new RunQueryResult(items, coverageStart, maxObservedAt, unlinkedCount, hasRunData, wfOptions, ownerOptions);
    }

    private List<NameCount> buildLayerDistribution(Collection<DataTable> visibleTables) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String layer : STANDARD_LAYERS) counts.put(layer, 0L);
        counts.put("未分层", 0L);
        for (DataTable t : visibleTables) {
            String raw = StringUtils.hasText(t.getLayer()) ? t.getLayer().trim().toUpperCase(Locale.ROOT) : "未分层";
            counts.merge(STANDARD_LAYERS.contains(raw) ? raw : (StringUtils.hasText(t.getLayer()) ? t.getLayer().trim() : "未分层"),
                    1L, Long::sum);
        }
        return counts.entrySet().stream().map(e -> new NameCount(e.getKey(), e.getValue())).toList();
    }

    private List<NameCount> buildBusinessDomainDistribution(Collection<DataTable> visibleTables) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (DataTable t : visibleTables) {
            String key = StringUtils.hasText(t.getBusinessDomain()) ? t.getBusinessDomain().trim() : "未归类";
            counts.merge(key, 1L, Long::sum);
        }
        return counts.entrySet().stream()
                .sorted((a, b) -> {
                    if ("未归类".equals(a.getKey()) && !"未归类".equals(b.getKey())) return 1;
                    if (!"未归类".equals(a.getKey()) && "未归类".equals(b.getKey())) return -1;
                    int cmp = Long.compare(b.getValue(), a.getValue());
                    return cmp != 0 ? cmp : a.getKey().compareTo(b.getKey());
                })
                .map(e -> new NameCount(e.getKey(), e.getValue()))
                .toList();
    }

    private List<TableAccessEntry> mapAccessItems(List<DashboardTableAccessItem> items, Map<Long, Long> firstSpaceByTable) {
        if (items == null || items.isEmpty()) return List.of();
        return items.stream().map(item -> {
            Long sid = firstSpaceByTable.get(item.getTableId());
            return new TableAccessEntry(
                    item.getTableId() == null ? null : String.valueOf(item.getTableId()),
                    sid == null ? null : String.valueOf(sid),
                    item.getClusterId(), item.getDbName(), item.getTableName(), item.getLayer(), item.getOwner(),
                    item.getAccessCount() == null ? 0L : item.getAccessCount(),
                    item.getLastAccessTime(), item.getDaysSinceLastAccess());
        }).toList();
    }

    private StorageSummary buildStorageSummary(Collection<DataTable> visibleTables,
                                               Map<Long, Long> firstSpaceByTable,
                                               LocalDateTime now) {
        long totalBytes = 0L;
        long totalRows = 0L;
        for (DataTable t : visibleTables) {
            if (t.getStorageSize() != null && t.getStorageSize() > 0) totalBytes += t.getStorageSize();
            if (t.getRowCount() != null && t.getRowCount() > 0) totalRows += t.getRowCount();
        }
        List<StorageTableItem> topTables = visibleTables.stream()
                .filter(t -> t.getStorageSize() != null && t.getStorageSize() > 0)
                .sorted(Comparator.comparing(DataTable::getStorageSize, Comparator.reverseOrder())
                        .thenComparing(DataTable::getId))
                .limit(10)
                .map(t -> new StorageTableItem(
                        String.valueOf(t.getId()),
                        firstSpaceByTable.get(t.getId()) == null ? null : String.valueOf(firstSpaceByTable.get(t.getId())),
                        t.getDbName(), stripDbPrefix(t.getTableName()), t.getLayer(),
                        t.getStorageSize(), t.getRowCount() == null ? 0L : t.getRowCount()))
                .toList();
        return new StorageSummary(totalBytes, totalRows, topTables, now);
    }

    private StorageTrend buildStorageTrend(Set<Long> visibleTableIds, LocalDateTime now) {
        if (visibleTableIds.isEmpty()) return new StorageTrend(30, List.of(), now);
        LocalDate today = now.toLocalDate();
        LocalDate startDay = today.minusDays(29);
        LocalDateTime windowStart = startDay.atStartOfDay();
        LocalDateTime windowEnd = today.plusDays(1).atStartOfDay();

        Map<Long, Long> latestByTable = new HashMap<>();
        List<PortalRunMapper.StorageHistoryRow> beforeRows = portalRunMapper.selectLatestStorageBefore(visibleTableIds, windowStart);
        if (beforeRows != null) {
            for (PortalRunMapper.StorageHistoryRow row : beforeRows) {
                if (row.getTableId() != null && row.getDataSize() != null) {
                    latestByTable.put(row.getTableId(), row.getDataSize());
                }
            }
        }
        Map<LocalDate, Map<Long, Long>> dailyLatest = new HashMap<>();
        List<PortalRunMapper.StorageHistoryRow> windowRows = portalRunMapper.selectTableStorageHistory(visibleTableIds, windowStart, windowEnd);
        if (windowRows != null) {
            for (PortalRunMapper.StorageHistoryRow row : windowRows) {
                if (row.getTableId() == null || row.getDataSize() == null || row.getStatisticsTime() == null) continue;
                dailyLatest.computeIfAbsent(row.getStatisticsTime().toLocalDate(), ignored -> new HashMap<>())
                        .put(row.getTableId(), row.getDataSize());
            }
        }

        List<StorageTrendPoint> points = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            LocalDate day = startDay.plusDays(i);
            Map<Long, Long> updates = dailyLatest.get(day);
            if (updates != null) latestByTable.putAll(updates);
            if (!latestByTable.isEmpty()) {
                long sum = 0L;
                for (Long v : latestByTable.values()) sum += Math.max(0L, v);
                points.add(new StorageTrendPoint(day.toString(), sum));
            }
        }
        return new StorageTrend(30, points, now);
    }

    private CompletenessSummary buildCompletenessSummary(Collection<DataTable> visibleTables,
                                                         Map<Long, Long> firstSpaceByTable,
                                                         LocalDateTime now) {
        long total = visibleTables.size();
        long withComment = 0L;
        long withOwner = 0L;
        long withLayer = 0L;
        List<IncompleteTableItem> incomplete = new ArrayList<>();
        for (DataTable t : visibleTables) {
            List<String> missing = new ArrayList<>(3);
            if (StringUtils.hasText(t.getTableComment())) withComment++; else missing.add("表说明");
            if (StringUtils.hasText(t.getOwner())) withOwner++; else missing.add("负责人");
            if (StringUtils.hasText(t.getLayer())) withLayer++; else missing.add("分层");
            if (!missing.isEmpty()) {
                Long sid = firstSpaceByTable.get(t.getId());
                incomplete.add(new IncompleteTableItem(String.valueOf(t.getId()),
                        sid == null ? null : String.valueOf(sid),
                        t.getDbName(), stripDbPrefix(t.getTableName()), missing));
            }
        }
        incomplete.sort(Comparator.comparingInt((IncompleteTableItem item) -> item.missingFields().size()).reversed()
                .thenComparing(item -> parseLongSafe(item.tableId())));
        List<IncompleteTableItem> topIncomplete = incomplete.size() > 10 ? incomplete.subList(0, 10) : incomplete;
        return new CompletenessSummary(total, withComment, rate(withComment, total),
                withOwner, rate(withOwner, total), withLayer, rate(withLayer, total), topIncomplete, now);
    }

    private List<CompletionTrendPoint> buildCompletionTrend(List<PortalRunItem> allRuns, LocalDate today, int currentHour) {
        LocalDate histStart = today.minusDays(7);
        int[] todayByHour = new int[24];
        int[][] histByDayHour = new int[7][24];
        for (PortalRunItem run : allRuns) {
            if (!isCompleted(run.status())) continue;
            LocalDateTime doneAt = run.endTime() != null ? run.endTime() : run.startTime();
            if (doneAt == null) continue;
            LocalDate d = doneAt.toLocalDate();
            int hour = doneAt.getHour();
            if (d.equals(today)) {
                todayByHour[hour]++;
            } else if (!d.isBefore(histStart) && d.isBefore(today)) {
                int dayIdx = (int) (d.toEpochDay() - histStart.toEpochDay());
                if (dayIdx >= 0 && dayIdx < 7) histByDayHour[dayIdx][hour]++;
            }
        }
        List<CompletionTrendPoint> points = new ArrayList<>(24);
        long todayCum = 0L;
        long[] histCum = new long[7];
        for (int h = 0; h < 24; h++) {
            todayCum += todayByHour[h];
            long histSum = 0L;
            for (int d = 0; d < 7; d++) {
                histCum[d] += histByDayHour[d][h];
                histSum += histCum[d];
            }
            double avg = Math.round((histSum / 7.0) * 10.0) / 10.0;
            points.add(new CompletionTrendPoint(h, h <= currentHour ? todayCum : null, avg));
        }
        return points;
    }

    private List<TopFailedWorkflowItem> buildTopFailedWorkflows(List<PortalRunItem> recent7dRuns) {
        Map<String, List<PortalRunItem>> failedByWf = new LinkedHashMap<>();
        for (PortalRunItem r : recent7dRuns) {
            if (!"failed".equals(r.status()) || r.workflowId() == null) continue;
            failedByWf.computeIfAbsent(r.workflowId(), ignored -> new ArrayList<>()).add(r);
        }
        return failedByWf.entrySet().stream()
                .map(e -> {
                    List<PortalRunItem> list = e.getValue();
                    PortalRunItem latest = list.get(0);
                    return new TopFailedWorkflowItem(latest.workflowId(), latest.workflowName(),
                            latest.spaceId(), latest.spaceName(), list.size(), latest.id(), latest.startTime());
                })
                .sorted(Comparator.comparingLong(TopFailedWorkflowItem::failedCount).reversed()
                        .thenComparing(item -> parseLongSafe(item.workflowId())))
                .limit(5)
                .toList();
    }

    private static List<PortalRunItem> filterByTime(List<PortalRunItem> runs, LocalDateTime from, LocalDateTime to) {
        return runs.stream()
                .filter(r -> r.startTime() != null && !r.startTime().isBefore(from) && r.startTime().isBefore(to))
                .toList();
    }

    private static Map<String, Long> countByStatus(List<PortalRunItem> runs) {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("all", (long) runs.size());
        for (String st : STATUS_ORDER) counts.put(st, 0L);
        for (PortalRunItem r : runs) {
            String st = normalizeState(r.status());
            counts.merge(st, 1L, Long::sum);
        }
        return counts;
    }

    private static boolean isCompleted(String status) {
        return "success".equals(status) || "failed".equals(status) || "killed".equals(status);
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

    private static double rate(long part, long total) {
        if (total <= 0) return 0.0;
        return Math.round((part * 100.0 / total) * 100.0) / 100.0;
    }

    private static long parseLongSafe(String raw) {
        if (!StringUtils.hasText(raw)) return 0L;
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    private static String stripDbPrefix(String tableName) {
        if (!StringUtils.hasText(tableName)) return tableName;
        int idx = tableName.indexOf('.');
        return idx >= 0 && idx < tableName.length() - 1 ? tableName.substring(idx + 1) : tableName;
    }
}
