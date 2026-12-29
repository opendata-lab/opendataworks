package com.onedata.portal.service;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.auth.exception.ForbiddenException;
import com.onedata.portal.dto.TableLocation;
import com.onedata.portal.dto.TablePartitionInfo;
import com.onedata.portal.dto.TableProfileDtos.*;
import com.onedata.portal.entity.*;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.service.datasource.core.DatasourceAdapterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.*;
import java.util.stream.Collectors;

/**
 * Doris 表字段按需剖析服务。
 * 固定使用当前空间激活数据源的 {@code VIEWER} 只读账号执行权限校验、分区读取与样本统计，
 * 不借用平台、调度或更高角色账号；不写查询历史、审计、日志样本值或共享缓存。
 */
@Service
public class TableProfileService {
    public static final int MAX_COLUMNS = 5, SAMPLE_LIMIT = 10_000, QUERY_TIMEOUT_SECONDS = 20;
    private static final int MAX_QUERY_ID_LENGTH = 128;
    private static final String PREVIEW_NOTE =
            "按当前范围读取引擎返回的前 10,000 行样本（不排序、不随机，不保证多次结果一致）；去重数和分布均为样本内统计。";
    private static final Pattern TYPES_PATTERN = Pattern.compile("types:\\s*\\[([^\\]]*)\\]");
    private static final Pattern KEYS_PATTERN = Pattern.compile("keys:\\s*\\[([^\\]]*)\\]");
    private static final Set<String> DATE_PARTITION_TYPES = Set.of("DATE", "DATEV2", "DATETIME", "DATETIMEV2");

    private final DataTableService dataTableService;
    private final DatasourceSubjectAccessService datasourceAccess;
    private final DorisConnectionService dorisConnectionService;
    private final DorisClusterMapper dorisClusterMapper;
    private final SpaceAccessService spaces;
    private final long maxReadBytes;
    private final Map<ActiveKey, ActiveExecution> activeQueries = new ConcurrentHashMap<>();

    @Autowired
    public TableProfileService(DataTableService dataTableService, DatasourceSubjectAccessService datasourceAccess,
            DorisConnectionService dorisConnectionService, DorisClusterMapper dorisClusterMapper, SpaceAccessService spaces) {
        this(dataTableService, datasourceAccess, dorisConnectionService, dorisClusterMapper, spaces,
                TableProfileStats.DEFAULT_MAX_READ_BYTES);
    }

    TableProfileService(DataTableService dataTableService, DatasourceSubjectAccessService datasourceAccess,
            DorisConnectionService dorisConnectionService, DorisClusterMapper dorisClusterMapper,
            SpaceAccessService spaces, long maxReadBytes) {
        this.dataTableService = dataTableService;
        this.datasourceAccess = datasourceAccess;
        this.dorisConnectionService = dorisConnectionService;
        this.dorisClusterMapper = dorisClusterMapper;
        this.spaces = spaces;
        this.maxReadBytes = maxReadBytes;
    }

    public OptionsResponse options(Long tableId) {
        DataTable table = requireActiveVisibleTable(tableId);
        String sourceType = resolveSourceType(table);
        if (!"DORIS".equalsIgnoreCase(sourceType)) {
            return new OptionsResponse(false, sourceType, "字段剖析目前仅支持 Doris 表",
                    false, null, table.getRowCount(), MAX_COLUMNS, SAMPLE_LIMIT, List.of(), List.of());
        }
        TableLocation loc = dataTableService.requireTableLocation(table);
        List<DataField> visibleFields = dataTableService.visibleFields(table);
        try (Connection conn = datasourceAccess.openViewerConnection(table.getClusterId(), loc.getDatabase())) {
            Set<String> viewerCols = datasourceAccess.readableColumns(
                    table.getClusterId(), conn, loc.getDatabase(), loc.getTableName());
            List<FieldOption> fields = visibleFields.stream().map(f -> {
                ColumnCategory cat = TableProfileStats.classify(f.getFieldType());
                boolean readable = viewerCols.contains(f.getFieldName());
                String reason = !readable ? "无权限" : (cat == ColumnCategory.UNSUPPORTED ? "暂不支持该字段类型" : null);
                return new FieldOption(f.getId(), f.getFieldName(), f.getFieldComment(),
                        f.getFieldType(), cat, readable && cat != ColumnCategory.UNSUPPORTED, reason);
            }).toList();
            PartitionResolution parts = viewerCols.isEmpty()
                    ? new PartitionResolution(false, null, table.getRowCount(), List.of())
                    : resolvePartitionOptions(table, dorisConnectionService.listPartitions(
                            conn, loc.getDatabase(), loc.getTableName(), QUERY_TIMEOUT_SECONDS));
            return new OptionsResponse(true, sourceType, null, parts.partitioned(), parts.defaultPartitionId(),
                    parts.tableEstimatedRows(), MAX_COLUMNS, SAMPLE_LIMIT, fields, parts.options());
        } catch (SQLException e) {
            throw mapSqlException("读取字段剖析选项失败", e);
        }
    }

    public PreviewResponse preview(Long tableId, PreviewRequest request) {
        if (request == null) throw new IllegalArgumentException("请求参数不能为空");
        List<Long> fieldIds = validateFieldIds(request.fieldIds());
        DataTable table = requireDorisTable(tableId);
        TableLocation loc = dataTableService.requireTableLocation(table);
        List<SelectedField> selected = resolveVisibleSelectedFields(table, fieldIds);
        try (Connection conn = datasourceAccess.openViewerConnection(table.getClusterId(), loc.getDatabase())) {
            ExecutionPlan plan = buildExecutionPlan(table, loc, selected, request.partitionId(), conn);
            return new PreviewResponse(plan.sql(), plan.scope(), SAMPLE_LIMIT, plan.estimatedRows(), PREVIEW_NOTE);
        } catch (SQLException e) {
            throw mapSqlException("生成剖析 SQL 预览失败", e);
        }
    }

    public RunResponse run(Long tableId, RunRequest request) {
        if (request == null) throw new IllegalArgumentException("请求参数不能为空");
        String queryId = normalizeQueryId(request.queryId());
        ActiveKey key = currentActiveKey(tableId, queryId);
        ActiveExecution active = new ActiveExecution();
        if (activeQueries.putIfAbsent(key, active) != null) throw new IllegalArgumentException("相同查询 ID 正在执行中，请勿重复提交");
        long startNanos = System.nanoTime();
        ExecutionPlan plan = null;
        try {
            active.checkCancelled();
            List<Long> fieldIds = validateFieldIds(request.fieldIds());
            DataTable table = requireDorisTable(tableId);
            TableLocation loc = dataTableService.requireTableLocation(table);
            List<SelectedField> selected = resolveVisibleSelectedFields(table, fieldIds);
            active.checkCancelled();

            try (Connection conn = datasourceAccess.openViewerConnection(table.getClusterId(), loc.getDatabase())) {
                active.checkCancelled();
                plan = buildExecutionPlan(table, loc, selected, request.partitionId(), conn);
                active.checkCancelled();
                try (Statement stmt = conn.createStatement()) {
                    active.attach(stmt);
                    active.checkCancelled();
                    try { stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS); } catch (SQLException ignored) {}
                    try { stmt.setMaxRows(SAMPLE_LIMIT); } catch (SQLException ignored) {}
                    try (ResultSet rs = stmt.executeQuery(plan.sql())) {
                        var budget = new TableProfileStats.ReadBudget(maxReadBytes);
                        List<TableProfileStats.ColumnAccumulator> accs = selected.stream()
                                .map(s -> new TableProfileStats.ColumnAccumulator(s.field(), s.category(), budget)).toList();
                        long sampleRows = 0;
                        while (sampleRows < SAMPLE_LIMIT) {
                            active.checkCancelled();
                            if (!rs.next()) break;
                            sampleRows++;
                            for (int i = 0; i < accs.size(); i++) {
                                var acc = accs.get(i);
                                acc.add(acc.category() == ColumnCategory.TEXT ? rs.getString(i + 1) : rs.getObject(i + 1));
                            }
                        }
                        active.checkCancelled();
                        return new RunResponse(queryId, false, plan.scope(), sampleRows, SAMPLE_LIMIT, plan.estimatedRows(),
                                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos), plan.sql(),
                                accs.stream().map(TableProfileStats.ColumnAccumulator::finish).toList());
                    }
                }
            } catch (SQLException e) {
                if (active.isCancelled()) throw CancelledSignal.INSTANCE;
                throw mapSqlException("字段剖析查询失败", e);
            }
        } catch (CancelledSignal cancelled) {
            return new RunResponse(queryId, true, plan == null ? null : plan.scope(), 0L, SAMPLE_LIMIT,
                    plan == null ? null : plan.estimatedRows(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos),
                    plan == null ? null : plan.sql(), List.of());
        } finally {
            activeQueries.remove(key, active);
        }
    }

    public CancelResponse cancel(Long tableId, CancelRequest request) {
        if (request == null) throw new IllegalArgumentException("请求参数不能为空");
        String queryId = normalizeQueryId(request.queryId());
        ActiveExecution active = activeQueries.get(currentActiveKey(tableId, queryId));
        if (active == null) return new CancelResponse(queryId, false);
        active.cancel();
        return new CancelResponse(queryId, true);
    }

    int activeQueryCount() { return activeQueries.size(); }

    private ExecutionPlan buildExecutionPlan(DataTable table, TableLocation loc, List<SelectedField> selected,
            Long partitionId, Connection conn) throws SQLException {
        Set<String> viewerCols = datasourceAccess.readableColumns(
                table.getClusterId(), conn, loc.getDatabase(), loc.getTableName());
        for (SelectedField item : selected) {
            if (!viewerCols.contains(item.field().getFieldName())) {
                throw new ForbiddenException("只读账号无权读取字段：" + item.field().getFieldName());
            }
        }
        ScopeInfo scope;
        String partitionName = null;
        Long estimatedRows;
        if (partitionId == null) {
            scope = new ScopeInfo("FULL_TABLE", null, null, null, null);
            estimatedRows = table.getRowCount();
        } else {
            List<TablePartitionInfo> raw = dorisConnectionService.listPartitions(
                    conn, loc.getDatabase(), loc.getTableName(), QUERY_TIMEOUT_SECONDS);
            if (!isPartitionedTable(table, raw)) throw new IllegalArgumentException("非分区表不支持指定分区");
            TablePartitionInfo matched = raw.stream()
                    .filter(p -> partitionId.equals(p.getPartitionId()) && StringUtils.hasText(p.getPartitionName()))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("分区不存在或不可用"));
            partitionName = matched.getPartitionName();
            scope = new ScopeInfo("PARTITION", matched.getPartitionId(), partitionName,
                    matched.getPartitionKey(), matched.getRange());
            estimatedRows = matched.getRowCount();
        }
        List<String> colNames = selected.stream().map(s -> s.field().getFieldName()).toList();
        return new ExecutionPlan(buildProfileSql(loc.getDatabase(), loc.getTableName(), colNames, partitionName),
                scope, estimatedRows);
    }

    static String buildProfileSql(String database, String tableName, List<String> columnNames, String partitionName) {
        String cols = columnNames.stream().map(DorisConnectionService::quoteBacktick).collect(Collectors.joining(", "));
        StringBuilder sql = new StringBuilder("SELECT ").append(cols).append("\nFROM ")
                .append(DorisConnectionService.quoteBacktick(database)).append('.')
                .append(DorisConnectionService.quoteBacktick(tableName));
        if (StringUtils.hasText(partitionName)) {
            sql.append(" PARTITION (").append(DorisConnectionService.quoteBacktick(partitionName)).append(')');
        }
        return sql.append("\nLIMIT ").append(SAMPLE_LIMIT).toString();
    }

    static PartitionResolution resolvePartitionOptions(DataTable table, List<TablePartitionInfo> raw) {
        Long summed = sumPartitionRows(raw);
        Long totalEst = summed != null ? summed : table.getRowCount();
        if (!isPartitionedTable(table, raw)) return new PartitionResolution(false, null, totalEst, List.of());

        List<TablePartitionInfo> valid = raw.stream()
                .filter(p -> p.getPartitionId() != null && StringUtils.hasText(p.getPartitionName())).toList();
        if (valid.isEmpty()) return new PartitionResolution(true, null, totalEst, List.of());

        Map<Long, LocalDateTime> upperBounds = new LinkedHashMap<>();
        boolean allComparable = true;
        for (TablePartitionInfo p : valid) {
            LocalDateTime upper = parseDateRangeUpperBound(p.getRange());
            if (upper == null) { allComparable = false; break; }
            upperBounds.put(p.getPartitionId(), upper);
        }
        Long defaultId = null;
        List<TablePartitionInfo> ordered = valid;
        if (allComparable) {
            ordered = valid.stream()
                    .sorted(Comparator.comparing((TablePartitionInfo p) -> upperBounds.get(p.getPartitionId())).reversed()
                            .thenComparing(TablePartitionInfo::getPartitionId)).toList();
            LocalDateTime maxUpper = upperBounds.get(ordered.get(0).getPartitionId());
            if (upperBounds.values().stream().filter(t -> t.equals(maxUpper)).count() == 1) {
                defaultId = ordered.get(0).getPartitionId();
            }
        }
        Long latestId = defaultId;
        List<PartitionOption> opts = ordered.stream()
                .map(p -> new PartitionOption(p.getPartitionId(), p.getPartitionName(), p.getPartitionKey(),
                        p.getRange(), p.getRowCount(), latestId != null && latestId.equals(p.getPartitionId())))
                .toList();
        return new PartitionResolution(true, defaultId, totalEst, opts);
    }

    /** 解析 Doris 单列日期/时间范围分区的上界；含 MAXVALUE、非日期类型或复合分区键返回 null。 */
    static LocalDateTime parseDateRangeUpperBound(String range) {
        if (!StringUtils.hasText(range)) return null;
        int sep = range.indexOf("..");
        if (sep < 0) return null;
        String upper = range.substring(sep + 2);
        Matcher tm = TYPES_PATTERN.matcher(upper), km = KEYS_PATTERN.matcher(upper);
        if (!tm.find() || !km.find()) return null;
        String typeRaw = tm.group(1).trim(), keyRaw = km.group(1).trim();
        if (typeRaw.isEmpty() || keyRaw.isEmpty() || typeRaw.contains(",") || keyRaw.contains(",")) return null;
        String baseType = TableProfileStats.baseType(typeRaw);
        if (baseType == null || !DATE_PARTITION_TYPES.contains(baseType)) return null;
        String upperKey = keyRaw.toUpperCase(Locale.ROOT);
        if ("MAXVALUE".equals(upperKey) || "MINVALUE".equals(upperKey)) return null;
        try {
            if (keyRaw.length() == 10) return LocalDate.parse(keyRaw).atStartOfDay();
            return LocalDateTime.parse(keyRaw.indexOf(' ') == 10 ? keyRaw.substring(0, 10) + "T" + keyRaw.substring(11) : keyRaw);
        } catch (RuntimeException e) { return null; }
    }

    private static boolean isPartitionedTable(DataTable table, List<TablePartitionInfo> partitions) {
        return partitions != null && !partitions.isEmpty() && (partitions.size() > 1
                || StringUtils.hasText(partitions.get(0).getPartitionKey())
                || StringUtils.hasText(table.getPartitionColumn()));
    }

    private static Long sumPartitionRows(List<TablePartitionInfo> partitions) {
        if (partitions == null || partitions.isEmpty()) return null;
        long sum = 0L;
        for (TablePartitionInfo p : partitions) {
            if (p.getRowCount() == null) return null;
            sum += p.getRowCount();
        }
        return sum;
    }

    private DataTable requireActiveVisibleTable(Long tableId) {
        DataTable table = dataTableService.requireVisible(tableId, null);
        if ("deprecated".equalsIgnoreCase(table.getStatus())) throw new ForbiddenException("待删除表不支持字段剖析");
        return table;
    }

    private DataTable requireDorisTable(Long tableId) {
        DataTable table = requireActiveVisibleTable(tableId);
        if (!"DORIS".equalsIgnoreCase(resolveSourceType(table))) throw new IllegalArgumentException("字段剖析目前仅支持 Doris 表");
        return table;
    }

    private String resolveSourceType(DataTable table) {
        DorisCluster cluster = table.getClusterId() == null ? null : dorisClusterMapper.selectById(table.getClusterId());
        return cluster == null ? null : DatasourceAdapterRegistry.normalize(cluster.getSourceType());
    }

    private List<SelectedField> resolveVisibleSelectedFields(DataTable table, List<Long> fieldIds) {
        Map<Long, DataField> visibleById = new LinkedHashMap<>();
        for (DataField f : dataTableService.visibleFields(table)) {
            if (f != null && f.getId() != null) visibleById.put(f.getId(), f);
        }
        List<SelectedField> selected = new ArrayList<>(fieldIds.size());
        for (Long id : fieldIds) {
            DataField field = visibleById.get(id);
            if (field == null) throw new ForbiddenException("无权访问指定字段");
            ColumnCategory cat = TableProfileStats.classify(field.getFieldType());
            if (cat == ColumnCategory.UNSUPPORTED) throw new IllegalArgumentException("暂不支持剖析字段：" + field.getFieldName());
            selected.add(new SelectedField(field, cat));
        }
        return selected;
    }

    private static List<Long> validateFieldIds(List<Long> fieldIds) {
        if (fieldIds == null || fieldIds.isEmpty()) throw new IllegalArgumentException("请至少选择 1 个字段");
        if (fieldIds.size() > MAX_COLUMNS) throw new IllegalArgumentException("单次最多选择 " + MAX_COLUMNS + " 个字段");
        Set<Long> seen = new LinkedHashSet<>();
        for (Long id : fieldIds) {
            if (id == null || id <= 0) throw new IllegalArgumentException("字段 ID 无效");
            if (!seen.add(id)) throw new IllegalArgumentException("字段 ID 不能重复");
        }
        return List.copyOf(seen);
    }

    private static String normalizeQueryId(String queryId) {
        if (!StringUtils.hasText(queryId)) throw new IllegalArgumentException("queryId 不能为空");
        String trimmed = queryId.trim();
        if (trimmed.length() > MAX_QUERY_ID_LENGTH) throw new IllegalArgumentException("queryId 长度超出限制");
        return trimmed;
    }

    private ActiveKey currentActiveKey(Long tableId, String queryId) {
        if (tableId == null || tableId <= 0) throw new IllegalArgumentException("表 ID 无效");
        CurrentPrincipal p = PrincipalContextHolder.require();
        return new ActiveKey(p.getAccountType(), p.getSubjectId(), spaces.current(), tableId, queryId);
    }

    private static RuntimeException mapSqlException(String prefix, SQLException e) {
        if (DataQueryService.isPermissionDenied(e)) return new ForbiddenException(DataQueryService.permissionMessage(e));
        if (e instanceof SQLTimeoutException) {
            return new IllegalStateException("字段剖析查询超时（超过 " + QUERY_TIMEOUT_SECONDS + " 秒），请缩小分区或减少字段后重试", e);
        }
        return new IllegalStateException(DataQueryService.sqlErrorMessage(prefix, e), e);
    }

    private record SelectedField(DataField field, ColumnCategory category) {}
    private record ExecutionPlan(String sql, ScopeInfo scope, Long estimatedRows) {}
    record PartitionResolution(boolean partitioned, Long defaultPartitionId, Long tableEstimatedRows, List<PartitionOption> options) {}
    private record ActiveKey(CurrentPrincipal.AccountType accountType, Long subjectId, Long spaceId, Long tableId, String queryId) {}

    private static final class CancelledSignal extends RuntimeException {
        static final CancelledSignal INSTANCE = new CancelledSignal();
        private CancelledSignal() { super(null, null, false, false); }
    }

    private static final class ActiveExecution {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private volatile Statement statement;

        boolean isCancelled() { return cancelled.get(); }
        void checkCancelled() { if (cancelled.get()) throw CancelledSignal.INSTANCE; }
        void attach(Statement stmt) { this.statement = stmt; if (cancelled.get()) cancelStatement(stmt); }
        void cancel() { cancelled.set(true); cancelStatement(this.statement); }
        private static void cancelStatement(Statement stmt) {
            if (stmt != null) try { stmt.cancel(); } catch (SQLException ignored) {}
        }
    }
}
