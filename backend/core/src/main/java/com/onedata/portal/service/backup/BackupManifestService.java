package com.onedata.portal.service.backup;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.TablePartitionInfo;
import com.onedata.portal.dto.backup.DataBackupModels.PartitionEntry;
import com.onedata.portal.entity.BackupItem;
import com.onedata.portal.entity.BackupRun;
import com.onedata.portal.entity.BackupScope;
import com.onedata.portal.mapper.BackupItemMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/** 备份清单计算：范围过滤、表结构哈希、(PartitionId, VisibleVersion) 判变与单条 BACKUP SQL 构造。 */
@Service
@RequiredArgsConstructor
public class BackupManifestService {

    private static final Pattern SIZE_PATTERN = Pattern.compile("^([0-9]+(?:\\.[0-9]+)?)\\s*([A-Za-z]*)$");
    private static final Pattern PARTITION_BY_HEADER =
            Pattern.compile("(?is)(?:AUTO\\s+)?PARTITION\\s+BY\\s+(?:RANGE|LIST)\\s*\\([^)]*\\)");

    private final BackupDorisClient dorisClient;
    private final BackupItemMapper itemMapper;
    private final ObjectMapper objectMapper;
    private final com.onedata.portal.mapper.DataTableMapper dataTableMapper;

    public record Manifest(List<BackupItem> items, int backupTableCount, int backupPartitionCount, String backupSql) {
        public boolean isEmpty() { return backupTableCount == 0; }
    }

    private static final class TableBaseline {
        String schemaHash;
        final Map<String, PartitionEntry> partitions = new LinkedHashMap<>();
    }

    private Set<String> recycledTables(Long clusterId, String dbName) {
        return dataTableMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.onedata.portal.entity.DataTable>()
                        .select(com.onedata.portal.entity.DataTable::getTableName)
                        .eq(com.onedata.portal.entity.DataTable::getClusterId, clusterId)
                        .eq(com.onedata.portal.entity.DataTable::getDbName, dbName)
                        .eq(com.onedata.portal.entity.DataTable::getStatus, "deprecated"))
                .stream().map(com.onedata.portal.entity.DataTable::getTableName).collect(java.util.stream.Collectors.toSet());
    }

    public Manifest computeManifest(
            BackupScope scope, String runType, Long roundId, String repoName, String snapshotName) {
        // 平台记录为已删除（在回收站里）的表不备份：按门户的表记录判断，不按名字猜
        Set<String> recycled = recycledTables(scope.getClusterId(), scope.getDbName());
        List<String> selectedNames = filterScopeTables(
                dorisClient.listOlapTables(scope.getClusterId(), scope.getDbName()).stream()
                        .filter(name -> !recycled.contains(name)).toList(),
                scope.getMode(), parseTableList(scope.getTablesJson()));

        Map<String, TableBaseline> baseline = BackupRun.TYPE_DELTA.equals(runType) && roundId != null
                ? loadRoundBaseline(scope.getId(), roundId)
                : Collections.emptyMap();

        List<BackupItem> items = new ArrayList<>();
        List<String> onClauses = new ArrayList<>();
        int tableCount = 0;
        int partCount = 0;

        for (String table : selectedNames) {
            String ddl = dorisClient.showCreateTable(scope.getClusterId(), scope.getDbName(), table);
            String hash = computeSchemaHash(ddl);
            List<TablePartitionInfo> rawParts = dorisClient.listPartitions(scope.getClusterId(), scope.getDbName(), table);
            boolean partitioned = isPartitioned(ddl, rawParts);
            TableBaseline prev = baseline.get(table);

            boolean forceWhole = BackupRun.TYPE_FULL.equals(runType)
                    || prev == null
                    || !Objects.equals(prev.schemaHash, hash)
                    || (!partitioned && nonPartitionedChanged(prev, rawParts))
                    || (partitioned && (hasDroppedOrRangeChanged(prev, rawParts) || allPartitionsReplaced(prev, rawParts)));

            if (forceWhole) {
                BackupItem item = buildWholeItem(table, hash, rawParts);
                items.add(item);
                onClauses.add("`" + esc(table) + "`");
                tableCount++;
                partCount += item.getPartitionCount();
                continue;
            }
            if (!partitioned) continue;

            List<String> changedNames = new ArrayList<>();
            List<PartitionEntry> entries = new ArrayList<>();
            long tableBytes = 0L, includedBytes = 0L;
            for (TablePartitionInfo p : rawParts) {
                int rep = normalizeRep(p.getReplicationNum());
                long single = singleReplicaBytes(p.getDataSize(), rep);
                tableBytes += single;
                PartitionEntry old = prev.partitions.get(p.getPartitionName());
                boolean changed = old == null
                        || !Objects.equals(old.partitionId(), p.getPartitionId())
                        || !Objects.equals(old.visibleVersion(), p.getVisibleVersion());
                if (changed) {
                    changedNames.add(p.getPartitionName());
                    includedBytes += single;
                }
                entries.add(new PartitionEntry(p.getPartitionName(), p.getRange(), p.getPartitionId(),
                        p.getVisibleVersion(), single, rep, changed));
            }
            if (!changedNames.isEmpty()) {
                BackupItem item = new BackupItem();
                item.setTableName(table);
                item.setItemKind(BackupItem.KIND_PARTITIONS);
                item.setSchemaHash(hash);
                item.setTableBytes(tableBytes);
                item.setIncludedBytes(includedBytes);
                item.setPartitionCount(changedNames.size());
                item.setPartitionsJson(writeJson(entries));
                item.setStatus(BackupItem.STATUS_PENDING);
                items.add(item);
                String plist = String.join(", ", changedNames.stream().map(n -> "`" + esc(n) + "`").toList());
                onClauses.add("`" + esc(table) + "` PARTITION (" + plist + ")");
                tableCount++;
                partCount += changedNames.size();
            }
        }

        Set<String> selectedSet = new LinkedHashSet<>(selectedNames);
        for (String prevTable : baseline.keySet()) {
            if (!selectedSet.contains(prevTable)) {
                BackupItem absent = new BackupItem();
                absent.setTableName(prevTable);
                absent.setItemKind(BackupItem.KIND_ABSENT);
                absent.setTableBytes(0L);
                absent.setIncludedBytes(0L);
                absent.setPartitionCount(0);
                absent.setStatus(BackupItem.STATUS_SUCCESS);
                items.add(absent);
            }
        }

        String sql = onClauses.isEmpty() ? null
                : "BACKUP SNAPSHOT `" + esc(scope.getDbName()) + "`.`" + esc(snapshotName)
                        + "` TO `" + esc(repoName) + "` ON (" + String.join(", ", onClauses) + ")";
        return new Manifest(items, tableCount, partCount, sql);
    }

    public static List<String> filterScopeTables(List<String> live, String mode, List<String> cfgList) {
        Set<String> cfg = cfgList == null ? Collections.emptySet() : new LinkedHashSet<>(cfgList);
        String m = mode == null ? BackupScope.MODE_ALL : mode.trim().toUpperCase(Locale.ROOT);
        return live.stream().filter(t -> switch (m) {
            case BackupScope.MODE_EXCLUDE -> !cfg.contains(t);
            case BackupScope.MODE_ONLY -> cfg.contains(t);
            default -> true;
        }).toList();
    }

    public static String computeSchemaHash(String createTableSql) {
        String s = StringUtils.hasText(createTableSql) ? createTableSql : "";
        int propIdx = s.toUpperCase(Locale.ROOT).lastIndexOf("PROPERTIES");
        if (propIdx > 0) s = s.substring(0, propIdx);
        Matcher m = PARTITION_BY_HEADER.matcher(s);
        if (m.find()) {
            int distIdx = s.toUpperCase(Locale.ROOT).indexOf("DISTRIBUTED BY", m.end());
            if (distIdx > m.end()) s = s.substring(0, m.end()) + " " + s.substring(distIdx);
        }
        String normalized = s.replaceAll("\\s+", " ").trim();
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, TableBaseline> loadRoundBaseline(Long scopeId, Long roundId) {
        Map<String, TableBaseline> map = new LinkedHashMap<>();
        for (BackupItem item : itemMapper.listSuccessItemsInRound(scopeId, roundId)) {
            if (BackupItem.KIND_ABSENT.equals(item.getItemKind())) {
                map.remove(item.getTableName());
                continue;
            }
            List<PartitionEntry> entries = parsePartitions(item.getPartitionsJson());
            TableBaseline tb = BackupItem.KIND_WHOLE.equals(item.getItemKind())
                    ? new TableBaseline()
                    : map.computeIfAbsent(item.getTableName(), k -> new TableBaseline());
            if (StringUtils.hasText(item.getSchemaHash())) tb.schemaHash = item.getSchemaHash();
            for (PartitionEntry e : entries) if (e.included()) tb.partitions.put(e.name(), e);
            map.put(item.getTableName(), tb);
        }
        return map;
    }

    private BackupItem buildWholeItem(String table, String hash, List<TablePartitionInfo> rawParts) {
        List<PartitionEntry> entries = new ArrayList<>();
        long tableBytes = 0L;
        for (TablePartitionInfo p : rawParts) {
            int rep = normalizeRep(p.getReplicationNum());
            long single = singleReplicaBytes(p.getDataSize(), rep);
            tableBytes += single;
            entries.add(new PartitionEntry(p.getPartitionName(), p.getRange(), p.getPartitionId(),
                    p.getVisibleVersion(), single, rep, true));
        }
        BackupItem item = new BackupItem();
        item.setTableName(table);
        item.setItemKind(BackupItem.KIND_WHOLE);
        item.setSchemaHash(hash);
        item.setTableBytes(tableBytes);
        item.setIncludedBytes(tableBytes);
        item.setPartitionCount(entries.size());
        item.setPartitionsJson(writeJson(entries));
        item.setStatus(BackupItem.STATUS_PENDING);
        return item;
    }

    private static boolean isPartitioned(String ddl, List<TablePartitionInfo> parts) {
        return (StringUtils.hasText(ddl) && PARTITION_BY_HEADER.matcher(ddl).find())
                || parts.size() > 1
                || (!parts.isEmpty() && StringUtils.hasText(parts.get(0).getPartitionKey()));
    }

    private static boolean nonPartitionedChanged(TableBaseline prev, List<TablePartitionInfo> cur) {
        if (cur.isEmpty() || prev.partitions.size() != cur.size()) return true;
        for (TablePartitionInfo p : cur) {
            PartitionEntry old = prev.partitions.get(p.getPartitionName());
            if (old == null || !Objects.equals(old.partitionId(), p.getPartitionId())
                    || !Objects.equals(old.visibleVersion(), p.getVisibleVersion())) return true;
        }
        return false;
    }

    private static boolean hasDroppedOrRangeChanged(TableBaseline prev, List<TablePartitionInfo> cur) {
        Map<String, TablePartitionInfo> byName = new HashMap<>();
        for (TablePartitionInfo p : cur) byName.put(p.getPartitionName(), p);
        for (PartitionEntry old : prev.partitions.values()) {
            TablePartitionInfo now = byName.get(old.name());
            if (now == null || !Objects.equals(normRange(old.range()), normRange(now.getRange()))) return true;
        }
        return false;
    }

    private static boolean allPartitionsReplaced(TableBaseline prev, List<TablePartitionInfo> cur) {
        if (prev.partitions.size() < 2) return false;
        Map<String, TablePartitionInfo> byName = new HashMap<>();
        for (TablePartitionInfo p : cur) byName.put(p.getPartitionName(), p);
        for (PartitionEntry old : prev.partitions.values()) {
            TablePartitionInfo now = byName.get(old.name());
            if (now != null && Objects.equals(old.partitionId(), now.getPartitionId())) return false;
        }
        return true;
    }

    private static String normRange(String r) { return r == null ? "" : r.replaceAll("\\s+", " ").trim(); }

    public List<String> parseTableList(String json) {
        if (!StringUtils.hasText(json)) return Collections.emptyList();
        try { return objectMapper.readValue(json, new TypeReference<>() {}); } catch (Exception e) { return Collections.emptyList(); }
    }

    public String writeTableList(List<String> tables) {
        return writeJson(tables == null ? Collections.emptyList() : tables);
    }

    public List<PartitionEntry> parsePartitions(String json) {
        if (!StringUtils.hasText(json)) return Collections.emptyList();
        try { return objectMapper.readValue(json, new TypeReference<>() {}); } catch (Exception e) { return Collections.emptyList(); }
    }

    private String writeJson(Object value) {
        try { return objectMapper.writeValueAsString(value); } catch (Exception e) { throw new IllegalStateException("JSON 序列化失败", e); }
    }

    public static int normalizeRep(Integer rep) { return rep != null && rep > 0 ? rep : 1; }

    public static long singleReplicaBytes(String dataSize, int rep) {
        long total = parseSizeToBytes(dataSize);
        return total <= 0 ? 0L : total / Math.max(1, rep);
    }

    public static long parseSizeToBytes(String raw) {
        if (!StringUtils.hasText(raw)) return 0L;
        Matcher m = SIZE_PATTERN.matcher(raw.trim());
        if (!m.matches()) return 0L;
        double v = Double.parseDouble(m.group(1));
        return Math.round(v * switch (m.group(2).toUpperCase(Locale.ROOT)) {
            case "K", "KB", "KIB" -> 1024.0;
            case "M", "MB", "MIB" -> 1024.0 * 1024.0;
            case "G", "GB", "GIB" -> 1024.0 * 1024.0 * 1024.0;
            case "T", "TB", "TIB" -> 1024.0 * 1024.0 * 1024.0 * 1024.0;
            default -> 1.0;
        });
    }

    private static String esc(String id) { return id == null ? "" : id.replace("`", "``"); }
}
