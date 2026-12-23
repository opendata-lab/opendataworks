package com.onedata.portal.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.onedata.portal.dto.DashboardTableAccessItem;
import com.onedata.portal.dto.DashboardTableAccessSummary;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.mapper.CleanupCandidateMapper;
import com.onedata.portal.mapper.DataTableMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 数据总览「清理候选」（UC6），只算当前用户在各空间里看得到的表：
 * 孤立表 = 无上下游血缘、无产出任务、建表满 30 天且 90 天没有访问；
 * 已废弃仍有下游 = 状态为废弃，但还有任务在读它。
 */
@Service
@RequiredArgsConstructor
public class CleanupCandidateService {
    static final int IDLE_DAYS = 90;
    static final int MIN_AGE_DAYS = 30;
    static final int LIMIT = 50;

    private final SpaceAccessService spaces;
    private final DataTableService tables;
    private final DataTableMapper tableMapper;
    private final CleanupCandidateMapper mapper;
    private final DorisTableAccessService access;
    private Clock clock = Clock.systemDefaultZone();

    public record OrphanTable(String tableId, String spaceId, String dbName, String tableName, String layer,
                              long storageSize, LocalDateTime lastAccessTime) {}
    public record Reader(String taskId, String taskName, String workflowName, String spaceId) {}
    public record DeprecatedTable(String tableId, String spaceId, String dbName, String tableName,
                                  LocalDateTime deprecatedAt, List<Reader> readers, int otherSpaceReaders) {}
    public record Candidates(List<OrphanTable> orphans, List<DeprecatedTable> deprecated, String orphanNote) {}

    public Candidates candidates() {
        Set<Long> allowed = spaces.readable(null);
        if (allowed.isEmpty()) return new Candidates(List.of(), List.of(), null);
        List<DataTable> all = tableMapper.selectList(new QueryWrapper<DataTable>().select("id", "cluster_id", "db_name",
                "table_name", "table_type", "layer", "owner", "storage_size", "status", "created_at", "updated_at",
                "doris_create_time"));
        Map<Long, DataTable> visible = new LinkedHashMap<>();
        Map<Long, Long> firstSpace = new HashMap<>();
        for (Long sid : allowed) {
            for (DataTable t : spaces.inSpace(sid, () -> all.stream().filter(x -> x != null && x.getId() != null)
                    .filter(tables::isVisible).toList())) {
                visible.putIfAbsent(t.getId(), t);
                firstSpace.putIfAbsent(t.getId(), sid);
            }
        }
        Orphans orphans = orphans(visible, firstSpace);
        return new Candidates(orphans.tables(), deprecated(visible, firstSpace, allowed), orphans.note());
    }

    // 访问统计未就绪时孤立表无法判定，给出说明而不是空列表
    private record Orphans(List<OrphanTable> tables, String note) {}

    private Orphans orphans(Map<Long, DataTable> visible, Map<Long, Long> firstSpace) {
        LocalDateTime minCreated = LocalDateTime.now(clock).minusDays(MIN_AGE_DAYS);
        List<DataTable> pool = visible.values().stream()
                // 审计库和系统库的访问不进访问统计，「没有访问记录」不代表没人用
                .filter(t -> !"deprecated".equalsIgnoreCase(t.getStatus()) && !isView(t)
                        && !com.onedata.portal.service.audit.DorisAuditSqlTableParser.isSystemSchema(t.getDbName()))
                .filter(t -> created(t) != null && created(t).isBefore(minCreated)).toList();
        if (pool.isEmpty()) return new Orphans(List.of(), null);
        Set<Long> related = new HashSet<>(mapper.selectTablesWithRelations(pool.stream().map(DataTable::getId).toList()));
        List<Long> isolated = pool.stream().map(DataTable::getId).filter(id -> !related.contains(id)).toList();
        if (isolated.isEmpty()) return new Orphans(List.of(), null);
        DashboardTableAccessSummary summary = access.getDashboardAccessSummary(null, isolated, 1, 1, IDLE_DAYS, LIMIT);
        if (!"READY".equalsIgnoreCase(summary.getTableAccessSyncStatus())
                || !Boolean.TRUE.equals(summary.getTableAccessCoverageComplete())) {
            return new Orphans(List.of(), StringUtils.hasText(summary.getNote()) ? summary.getNote()
                    : "访问统计尚未覆盖 " + IDLE_DAYS + " 天，暂不能判定孤立表");
        }
        List<OrphanTable> out = new ArrayList<>();
        for (DashboardTableAccessItem item : Optional.ofNullable(summary.getLongUnusedTables()).orElse(List.of())) {
            DataTable t = visible.get(item.getTableId());
            if (t == null) continue;
            out.add(new OrphanTable(String.valueOf(t.getId()), String.valueOf(firstSpace.get(t.getId())), t.getDbName(),
                    t.getTableName(), t.getLayer(), t.getStorageSize() == null ? 0L : t.getStorageSize(), item.getLastAccessTime()));
        }
        out.sort(Comparator.comparingLong(OrphanTable::storageSize).reversed());
        return new Orphans(out, null);
    }

    private List<DeprecatedTable> deprecated(Map<Long, DataTable> visible, Map<Long, Long> firstSpace, Set<Long> allowed) {
        List<DataTable> pool = visible.values().stream().filter(t -> "deprecated".equalsIgnoreCase(t.getStatus())).toList();
        if (pool.isEmpty()) return List.of();
        Map<Long, List<CleanupCandidateMapper.Reader>> readers = new LinkedHashMap<>();
        for (var r : mapper.selectReaders(pool.stream().map(DataTable::getId).toList())) {
            readers.computeIfAbsent(r.getTableId(), k -> new ArrayList<>()).add(r);
        }
        List<DeprecatedTable> out = new ArrayList<>();
        for (DataTable t : pool) {
            List<CleanupCandidateMapper.Reader> rs = readers.getOrDefault(t.getId(), List.of());
            if (rs.isEmpty()) continue;
            // 别的空间的任务只计数，不显示名字
            List<Reader> mine = rs.stream().filter(r -> allowed.contains(r.getSpaceId()))
                    .map(r -> new Reader(String.valueOf(r.getTaskId()), r.getTaskName(), r.getWorkflowName(),
                            String.valueOf(r.getSpaceId()))).toList();
            out.add(new DeprecatedTable(String.valueOf(t.getId()), String.valueOf(firstSpace.get(t.getId())), t.getDbName(),
                    t.getTableName(), t.getUpdatedAt(), mine, rs.size() - mine.size()));
            if (out.size() >= LIMIT) break;
        }
        return out;
    }

    private static boolean isView(DataTable t) {
        return t.getTableType() != null && t.getTableType().toUpperCase(Locale.ROOT).contains("VIEW");
    }

    private static LocalDateTime created(DataTable t) {
        return t.getDorisCreateTime() != null ? t.getDorisCreateTime() : t.getCreatedAt();
    }

    void setClock(Clock clock) { this.clock = clock; }
}
