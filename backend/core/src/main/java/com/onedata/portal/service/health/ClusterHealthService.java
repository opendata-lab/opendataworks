package com.onedata.portal.service.health;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.onedata.portal.entity.ClusterHealthSetting;
import com.onedata.portal.entity.DataTable;
import com.onedata.portal.entity.DorisCluster;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.mapper.ClusterHealthSettingMapper;
import com.onedata.portal.mapper.DataTableMapper;
import com.onedata.portal.mapper.DorisClusterMapper;
import com.onedata.portal.service.ComputeSourceService;
import com.onedata.portal.service.DatasourceSubjectAccessService;
import com.onedata.portal.service.DorisConnectionService;
import com.onedata.portal.service.TableVisibility;
import com.onedata.portal.service.audit.DorisAuditAccessSyncService;
import com.onedata.portal.service.audit.DorisAuditQueryRecord;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 集群健康（UC7，仅平台管理员）：打开时按计算源现查，不存历史。
 * 每一块单独取数，一块失败只在这一块显示原因，不影响其他块。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClusterHealthService {
    private static final long GB = 1024L * 1024 * 1024;
    private static final int LIMIT = 50;
    private static final Pattern PARTITION_BY = Pattern.compile("PARTITION\\s+BY", Pattern.CASE_INSENSITIVE);

    private final DorisClusterMapper clusters;
    private final DataTableMapper tables;
    private final ClusterHealthSettingMapper settings;
    private final DorisBackends backends;
    private final DatasourceSubjectAccessService access;
    private final DorisConnectionService connections;
    private final DorisAuditAccessSyncService audit;
    private final Clock clock;

    public record Node(String host, boolean alive, Double maxDiskUsedPct, long availBytes, long totalBytes, Long tabletNum) {}
    public record SlowQuery(LocalDateTime startedAt, String user, String database, long durationMs, Long scanRows, String statement) {}
    public record TabletIssue(String target, String problem, String suggestion) {}
    public record LargeTable(String table, long storageBytes, Long rowCount) {}
    public record Section<T>(List<T> items, String error) {
        static <T> Section<T> failed(String error) { return new Section<>(List.of(), error); }
    }
    public record Health(LocalDateTime checkedAt, String clusterName, Section<Node> nodes, Section<SlowQuery> slowQueries,
                         Section<TabletIssue> tabletIssues, Section<LargeTable> unpartitioned, Thresholds thresholds) {}
    public record Thresholds(int maxTabletGb, int smallPartitionGb, int largeUnpartitionedTableGb, int slowQuerySeconds) {}

    public Thresholds thresholds() {
        ClusterHealthSetting s = Optional.ofNullable(settings.selectById(ClusterHealthSetting.SINGLETON_ID))
                .orElseGet(ClusterHealthSetting::defaults);
        return new Thresholds(s.getMaxTabletGb(), s.getSmallPartitionGb(), s.getLargeUnpartitionedTableGb(), s.getSlowQuerySeconds());
    }

    public Thresholds saveThresholds(Thresholds t) {
        if (t == null || t.maxTabletGb() < 1 || t.smallPartitionGb() < 1 || t.largeUnpartitionedTableGb() < 1
                || t.slowQuerySeconds() < 1) {
            throw new IllegalArgumentException("阈值都必须是正整数");
        }
        ClusterHealthSetting s = new ClusterHealthSetting();
        s.setId(ClusterHealthSetting.SINGLETON_ID);
        s.setMaxTabletGb(t.maxTabletGb());
        s.setSmallPartitionGb(t.smallPartitionGb());
        s.setLargeUnpartitionedTableGb(t.largeUnpartitionedTableGb());
        s.setSlowQuerySeconds(t.slowQuerySeconds());
        if (settings.selectById(ClusterHealthSetting.SINGLETON_ID) == null) settings.insert(s);
        else settings.updateById(s);
        return thresholds();
    }

    public Health health(Long clusterId) {
        DorisCluster cluster = clusters.selectById(clusterId);
        if (cluster == null || !ComputeSourceService.isDoris(cluster.getSourceType())) {
            throw new BusinessException("只有 Doris 计算源有集群健康");
        }
        Thresholds t = thresholds();
        List<DataTable> owned = tables.selectList(new LambdaQueryWrapper<DataTable>()
                .eq(DataTable::getClusterId, clusterId).eq(DataTable::getStatus, "active"));
        // 视图和 Doris 自己的系统库（__internal_schema 等）不算：用户改不了它们的分桶和分区
        List<DataTable> olap = owned.stream().filter(x -> x.getTableType() == null
                || !x.getTableType().toUpperCase(Locale.ROOT).contains("VIEW"))
                .filter(x -> x.getDbName() != null && !x.getDbName().startsWith("__")
                        && !Set.of("information_schema", "mysql").contains(x.getDbName().toLowerCase(Locale.ROOT)))
                .toList();
        return new Health(LocalDateTime.now(clock), cluster.getClusterName(),
                section("节点", () -> nodes(clusterId)),
                section("慢查询", () -> slowQueries(clusterId, t)),
                tabletSection(clusterId, olap, t),
                section("未分区大表", () -> unpartitioned(olap, t)),
                t);
    }

    private <T> Section<T> section(String name, java.util.function.Supplier<List<T>> load) {
        try {
            return new Section<>(load.get(), null);
        } catch (RuntimeException e) {
            log.warn("Cluster health section {} failed: {}", name, e.getMessage());
            return Section.failed(name + "读取失败：" + Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName()));
        }
    }

    private List<Node> nodes(Long clusterId) {
        return backends.list(clusterId).stream()
                .map(b -> new Node(b.host(), b.alive(), b.maxDiskUsedPct(), b.availBytes(), b.totalBytes(), b.tabletNum()))
                .toList();
    }

    private List<SlowQuery> slowQueries(Long clusterId, Thresholds t) {
        List<DorisAuditQueryRecord> records = DatasourceSubjectAccessService.platform(clusterId,
                () -> audit.querySlowOrLargeQueries(clusterId, 24, t.slowQuerySeconds() * 1000L, 0L, 0L, 20));
        return Optional.ofNullable(records).orElse(List.of()).stream()
                .filter(r -> r.getQueryTimeMs() != null && r.getQueryTimeMs() > t.slowQuerySeconds() * 1000L)
                .sorted(Comparator.comparing(DorisAuditQueryRecord::getQueryTimeMs).reversed())
                .map(r -> new SlowQuery(r.getEventTime(), r.getUserName(), r.getDatabaseName(), r.getQueryTimeMs(),
                        r.getScanRows(), r.getStatement() == null ? null
                                : r.getStatement().substring(0, Math.min(500, r.getStatement().length()))))
                .toList();
    }

    /** 副本状态读不到时照样列出按表判定的问题，只在这一块注明副本部分失败。 */
    private Section<TabletIssue> tabletSection(Long clusterId, List<DataTable> olap, Thresholds t) {
        List<TabletIssue> replicas = List.of();
        String error = null;
        try {
            replicas = unhealthyReplicas(clusterId);
        } catch (RuntimeException e) {
            log.warn("Cluster health replica status failed: {}", e.getMessage());
            error = "副本状态读取失败：" + Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName());
        }
        Section<TabletIssue> byTable = section("Tablet", () -> tabletIssues(clusterId, olap, t));
        List<TabletIssue> items = new ArrayList<>(replicas);
        items.addAll(byTable.items());
        // 全部判定完再截断，过大的 tablet 排在前面；截断时注明总数
        if (items.size() > LIMIT) {
            String note = "共 " + items.size() + " 条，只显示前 " + LIMIT + " 条";
            items = new ArrayList<>(items.subList(0, LIMIT));
            error = error == null ? note : error + "；" + note;
        }
        String combined = error == null ? byTable.error() : byTable.error() == null ? error : error + "；" + byTable.error();
        return new Section<>(items, combined);
    }

    private List<TabletIssue> tabletIssues(Long clusterId, List<DataTable> olap, Thresholds t) {
        List<TabletIssue> oversized = new ArrayList<>();
        List<TabletIssue> overBucketed = new ArrayList<>();
        // 只有总量超过阈值的表才可能有过大的 tablet；共用一个连接，连不上就整块报错，不逐表等超时
        List<DataTable> large = olap.stream().filter(x -> x.getStorageSize() != null && x.getStorageSize() > t.maxTabletGb() * GB).toList();
        if (!large.isEmpty()) {
            DatasourceSubjectAccessService.platform(clusterId, () -> {
                try (Connection c = access.openSystemConnection(clusterId, null)) {
                    for (DataTable table : large) {
                        var stats = connections.queryTableTabletStats(c, table.getDbName(),
                                TableVisibility.name(table.getDbName(), table.getTableName()));
                        // 按最大的那个 tablet 判，平均值会把单个过大的 tablet 摊平
                        if (stats.isPresent() && stats.get().getMaxTabletSizeBytes() > t.maxTabletGb() * GB) {
                            oversized.add(new TabletIssue(name(table), String.format("最大 tablet %s（> %d GB）",
                                    gb(stats.get().getMaxTabletSizeBytes()), t.maxTabletGb()), "增加分桶数"));
                        }
                    }
                } catch (SQLException e) {
                    throw new IllegalStateException(e.getMessage(), e);
                }
                return null;
            });
        }
        for (DataTable table : olap) {
            long size = table.getStorageSize() == null ? 0L : table.getStorageSize();
            // 整表不到阈值，每个分区必然更小；分桶多于 1 个就算过多
            Integer buckets = table.getBucketNum();
            if (buckets != null && buckets > 1 && table.getStorageSize() != null && size < t.smallPartitionGb() * GB) {
                overBucketed.add(new TabletIssue(name(table), String.format("表仅 %s 却有 %d 个分桶（建议 1 个）", gb(size), buckets), "减少分桶数"));
            }
        }
        List<TabletIssue> out = new ArrayList<>(oversized);
        out.addAll(overBucketed);
        return out;
    }

    /** 按库统计不健康的 tablet（SHOW PROC '/cluster_health/tablet_health'）。 */
    private List<TabletIssue> unhealthyReplicas(Long clusterId) {
        return DatasourceSubjectAccessService.platform(clusterId, () -> {
            try (Connection c = access.openSystemConnection(clusterId, null);
                    Statement st = c.createStatement();
                    ResultSet rs = st.executeQuery("SHOW PROC '/cluster_health/tablet_health'")) {
                List<TabletIssue> out = new ArrayList<>();
                while (rs.next()) {
                    String db = rs.getString("DbName");
                    if (db == null || "Total".equalsIgnoreCase(rs.getString("DbId"))) continue;
                    long bad = rs.getLong("TabletNum") - rs.getLong("HealthyNum");
                    // 副本数据不一致单独计数，不算在「不健康」里
                    long inconsistent = rs.getLong("InconsistentNum");
                    db = db.startsWith("default_cluster:") ? db.substring("default_cluster:".length()) : db;
                    if (bad > 0) {
                        out.add(new TabletIssue("库 " + db, bad + " 个 tablet 副本不健康", "查 ADMIN SHOW REPLICA STATUS"));
                    }
                    if (inconsistent > 0) {
                        out.add(new TabletIssue("库 " + db, inconsistent + " 个 tablet 副本数据不一致", "查 ADMIN SHOW REPLICA STATUS"));
                    }
                }
                return out;
            } catch (SQLException e) {
                throw new IllegalStateException(e.getMessage(), e);
            }
        });
    }

    private List<LargeTable> unpartitioned(List<DataTable> olap, Thresholds t) {
        return olap.stream()
                .filter(x -> x.getStorageSize() != null && x.getStorageSize() > t.largeUnpartitionedTableGb() * GB)
                .filter(x -> !StringUtils.hasText(x.getPartitionColumn())
                        && !(StringUtils.hasText(x.getDorisDdl()) && PARTITION_BY.matcher(x.getDorisDdl()).find()))
                .sorted(Comparator.comparing(DataTable::getStorageSize).reversed())
                .limit(LIMIT)
                .map(x -> new LargeTable(name(x), x.getStorageSize(), x.getRowCount()))
                .toList();
    }

    private static String name(DataTable t) {
        return t.getDbName() + "." + TableVisibility.name(t.getDbName(), t.getTableName());
    }

    private static String gb(long bytes) {
        double g = bytes / (double) GB;
        if (g >= 1) return String.format("%.1f GB", g);
        return bytes < 1048576 ? "不到 1 MB" : String.format("%.0f MB", bytes / 1048576.0);
    }
}
