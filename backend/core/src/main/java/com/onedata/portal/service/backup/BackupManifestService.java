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
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 备份清单计算：范围过滤、表结构哈希、(PartitionId, VisibleVersion) 分区判变与单条 BACKUP SQL 构造。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BackupManifestService {

    private static final Pattern SIZE_PATTERN =
            Pattern.compile("^([0-9]+(?:\\.[0-9]+)?)\\s*([A-Za-z]*)$");
    private static final Pattern PARTITION_BY_HEADER =
            Pattern.compile("(?is)(?:AUTO\\s+)?PARTITION\\s+BY\\s+(?:RANGE|LIST)\\s*\\([^)]*\\)");

    private final BackupDorisClient dorisClient;
    private final BackupItemMapper itemMapper;
    private final ObjectMapper objectMapper;

    public record Manifest(
            List<BackupItem> items,
            int backupTableCount,
            int backupPartitionCount,
            String backupSql) {
        public boolean isEmpty() {
            return backupTableCount == 0;
        }
    }

    private static final class TableBaseline {
        String schemaHash;
        final Map<String, PartitionEntry> partitions = new LinkedHashMap<>();
    }

    public Manifest computeManifest(
            BackupScope scope,
            String runType,
            Long roundId,
            String repoName,
            String snapshotName) {
        List<BackupDorisClient.DorisTableInfo> liveTables =
                dorisClient.listOlapTables(scope.getClusterId(), scope.getDbName());
        List<String> selectedNames = filterScopeTables(
                liveTables.stream().map(BackupDorisClient.DorisTableInfo::tableName).toList(),
                scope.getMode(),
                parseTableList(scope.getTablesJson()));

        Map<String, TableBaseline> baseline =
                BackupRun.TYPE_DELTA.equals(runType) && roundId != null
                        ? loadRoundBaseline(scope.getId(), roundId)
                        : Collections.emptyMap();

        List<BackupItem> items = new ArrayList<>();
        List<String> onClauses = new ArrayList<>();
        int backupTableCount = 0;
        int backupPartitionCount = 0;

        for (String tableName : selectedNames) {
            String ddl = dorisClient.showCreateTable(scope.getClusterId(), scope.getDbName(), tableName);
            String schemaHash = computeSchemaHash(ddl);
            List<TablePartitionInfo> rawPartitions =
                    dorisClient.listPartitions(scope.getClusterId(), scope.getDbName(), tableName);
            boolean partitioned = isPartitionedTable(ddl, rawPartitions);

            if (BackupRun.TYPE_FULL.equals(runType)) {
                BackupItem item = buildWholeItem(tableName, schemaHash, rawPartitions);
                items.add(item);
                onClauses.add("`" + escapeBackticks(tableName) + "`");
                backupTableCount++;
                backupPartitionCount += item.getPartitionCount();
                continue;
            }

            TableBaseline prev = baseline.get(tableName);
            if (prev == null || !Objects.equals(prev.schemaHash, schemaHash)) {
                BackupItem item = buildWholeItem(tableName, schemaHash, rawPartitions);
                items.add(item);
                onClauses.add("`" + escapeBackticks(tableName) + "`");
                backupTableCount++;
                backupPartitionCount += item.getPartitionCount();
                continue;
            }

            if (!partitioned) {
                if (nonPartitionedChanged(prev, rawPartitions)) {
                    BackupItem item = buildWholeItem(tableName, schemaHash, rawPartitions);
                    items.add(item);
                    onClauses.add("`" + escapeBackticks(tableName) + "`");
                    backupTableCount++;
                    backupPartitionCount += item.getPartitionCount();
                }
                continue;
            }

            if (hasDroppedOrRangeChangedPartition(prev, rawPartitions)
                    || allExistingPartitionsReplaced(prev, rawPartitions)) {
                BackupItem item = buildWholeItem(tableName, schemaHash, rawPartitions);
                items.add(item);
                onClauses.add("`" + escapeBackticks(tableName) + "`");
                backupTableCount++;
                backupPartitionCount += item.getPartitionCount();
                continue;
            }

            List<String> changedPartNames = new ArrayList<>();
            List<PartitionEntry> entries = new ArrayList<>();
            long tableBytes = 0L;
            long includedBytes = 0L;
            for (TablePartitionInfo p : rawPartitions) {
                int rep = normalizeReplication(p.getReplicationNum());
                long singleBytes = singleReplicaBytes(p.getDataSize(), rep);
                tableBytes += singleBytes;
                PartitionEntry prevEntry = prev.partitions.get(p.getPartitionName());
                boolean changed = prevEntry == null
                        || !Objects.equals(prevEntry.partitionId(), p.getPartitionId())
                        || !Objects.equals(prevEntry.visibleVersion(), p.getVisibleVersion());
                if (changed) {
                    changedPartNames.add(p.getPartitionName());
                    includedBytes += singleBytes;
                }
                entries.add(new PartitionEntry(
                        p.getPartitionName(),
                        p.getRange(),
                        p.getPartitionId(),
                        p.getVisibleVersion(),
                        singleBytes,
                        rep,
                        changed));
            }
            if (!changedPartNames.isEmpty()) {
                BackupItem item = new BackupItem();
                item.setTableName(tableName);
                item.setItemKind(BackupItem.KIND_PARTITIONS);
                item.setSchemaHash(schemaHash);
                item.setTableBytes(tableBytes);
                item.setIncludedBytes(includedBytes);
                item.setPartitionCount(changedPartNames.size());
                item.setPartitionsJson(writePartitions(entries));
                item.setStatus(BackupItem.STATUS_PENDING);
                items.add(item);

                String partList = changedPartNames.stream()
                        .map(n -> "`" + escapeBackticks(n) + "`")
                        .reduce((a, b) -> a + ", " + b)
                        .orElse("");
                onClauses.add("`" + escapeBackticks(tableName) + "` PARTITION (" + partList + ")");
                backupTableCount++;
                backupPartitionCount += changedPartNames.size();
            }
        }

        // Record ABSENT boundaries for tables previously present in the round but now gone/excluded.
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

        String sql = null;
        if (!onClauses.isEmpty()) {
            sql = "BACKUP SNAPSHOT `" + escapeBackticks(scope.getDbName()) + "`.`"
                    + escapeBackticks(snapshotName) + "` TO `" + escapeBackticks(repoName)
                    + "` ON (" + String.join(", ", onClauses) + ")";
        }
        return new Manifest(items, backupTableCount, backupPartitionCount, sql);
    }

    public static List<String> filterScopeTables(
            List<String> liveTables, String mode, List<String> configuredTables) {
        Set<String> cfg = configuredTables == null
                ? Collections.emptySet()
                : new LinkedHashSet<>(configuredTables);
        String normalizedMode = mode == null ? BackupScope.MODE_ALL : mode.trim().toUpperCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String table : liveTables) {
            if (BackupScope.MODE_EXCLUDE.equals(normalizedMode)) {
                if (!cfg.contains(table)) result.add(table);
            } else if (BackupScope.MODE_ONLY.equals(normalizedMode)) {
                if (cfg.contains(table)) result.add(table);
            } else {
                result.add(table);
            }
        }
        return result;
    }

    /**
     * 计算表结构哈希：覆盖列、引擎、键、分区定义和分桶，剔除具体分区枚举与 PROPERTIES，
     * 避免动态新增分区或属性调整触发整表重备，同时准确捕获 ADD/DROP/MODIFY COLUMN 等 DDL 变更。
     */
    public static String computeSchemaHash(String createTableSql) {
        String normalized = normalizeDdlForHash(createTableSql);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String normalizeDdlForHash(String ddl) {
        if (!StringUtils.hasText(ddl)) {
            return "";
        }
        String s = ddl;
        // Strip PROPERTIES (...) at the tail
        int propIdx = lastIndexOfIgnoreCase(s, "PROPERTIES");
        if (propIdx > 0) {
            s = s.substring(0, propIdx);
        }
        // Strip concrete (PARTITION p1 ..., PARTITION p2 ...) block between PARTITION BY ...(...) and DISTRIBUTED BY.
        // Note: Doris range intervals use half-open `[('a'), ('b'))` so parentheses are not balanced inside ranges.
        Matcher m = PARTITION_BY_HEADER.matcher(s);
        if (m.find()) {
            int afterHeader = m.end();
            int distIdx = indexOfIgnoreCase(s, "DISTRIBUTED BY", afterHeader);
            if (distIdx > afterHeader) {
                s = s.substring(0, afterHeader) + " " + s.substring(distIdx);
            }
        }
        return s.replaceAll("\\s+", " ").trim();
    }

    private static int indexOfIgnoreCase(String s, String token, int fromIndex) {
        return s.toUpperCase(Locale.ROOT).indexOf(token.toUpperCase(Locale.ROOT), fromIndex);
    }

    private static int lastIndexOfIgnoreCase(String s, String token) {
        return s.toUpperCase(Locale.ROOT).lastIndexOf(token.toUpperCase(Locale.ROOT));
    }

    private Map<String, TableBaseline> loadRoundBaseline(Long scopeId, Long roundId) {
        Map<String, TableBaseline> map = new LinkedHashMap<>();
        List<BackupItem> history = itemMapper.listSuccessItemsInRound(scopeId, roundId);
        for (BackupItem item : history) {
            if (BackupItem.KIND_ABSENT.equals(item.getItemKind())) {
                map.remove(item.getTableName());
                continue;
            }
            List<PartitionEntry> entries = parsePartitions(item.getPartitionsJson());
            if (BackupItem.KIND_WHOLE.equals(item.getItemKind())) {
                TableBaseline tb = new TableBaseline();
                tb.schemaHash = item.getSchemaHash();
                for (PartitionEntry entry : entries) {
                    if (entry.included()) {
                        tb.partitions.put(entry.name(), entry);
                    }
                }
                map.put(item.getTableName(), tb);
            } else if (BackupItem.KIND_PARTITIONS.equals(item.getItemKind())) {
                TableBaseline tb = map.computeIfAbsent(item.getTableName(), k -> new TableBaseline());
                if (StringUtils.hasText(item.getSchemaHash())) {
                    tb.schemaHash = item.getSchemaHash();
                }
                for (PartitionEntry entry : entries) {
                    if (entry.included()) {
                        tb.partitions.put(entry.name(), entry);
                    }
                }
            }
        }
        return map;
    }

    private BackupItem buildWholeItem(
            String tableName, String schemaHash, List<TablePartitionInfo> rawPartitions) {
        List<PartitionEntry> entries = new ArrayList<>();
        long tableBytes = 0L;
        for (TablePartitionInfo p : rawPartitions) {
            int rep = normalizeReplication(p.getReplicationNum());
            long singleBytes = singleReplicaBytes(p.getDataSize(), rep);
            tableBytes += singleBytes;
            entries.add(new PartitionEntry(
                    p.getPartitionName(),
                    p.getRange(),
                    p.getPartitionId(),
                    p.getVisibleVersion(),
                    singleBytes,
                    rep,
                    true));
        }
        BackupItem item = new BackupItem();
        item.setTableName(tableName);
        item.setItemKind(BackupItem.KIND_WHOLE);
        item.setSchemaHash(schemaHash);
        item.setTableBytes(tableBytes);
        item.setIncludedBytes(tableBytes);
        item.setPartitionCount(entries.size());
        item.setPartitionsJson(writePartitions(entries));
        item.setStatus(BackupItem.STATUS_PENDING);
        return item;
    }

    private boolean isPartitionedTable(String ddl, List<TablePartitionInfo> rawPartitions) {
        if (StringUtils.hasText(ddl) && PARTITION_BY_HEADER.matcher(ddl).find()) {
            return true;
        }
        if (rawPartitions.size() > 1) {
            return true;
        }
        return !rawPartitions.isEmpty() && StringUtils.hasText(rawPartitions.get(0).getPartitionKey());
    }

    private boolean nonPartitionedChanged(TableBaseline prev, List<TablePartitionInfo> current) {
        if (current.isEmpty() || prev.partitions.size() != current.size()) {
            return true;
        }
        for (TablePartitionInfo p : current) {
            PartitionEntry prevEntry = prev.partitions.get(p.getPartitionName());
            if (prevEntry == null
                    || !Objects.equals(prevEntry.partitionId(), p.getPartitionId())
                    || !Objects.equals(prevEntry.visibleVersion(), p.getVisibleVersion())) {
                return true;
            }
        }
        return false;
    }

    private boolean hasDroppedOrRangeChangedPartition(
            TableBaseline prev, List<TablePartitionInfo> current) {
        Map<String, TablePartitionInfo> byName = new HashMap<>();
        for (TablePartitionInfo p : current) {
            byName.put(p.getPartitionName(), p);
        }
        for (PartitionEntry old : prev.partitions.values()) {
            TablePartitionInfo now = byName.get(old.name());
            if (now == null) {
                return true; // dropped partition -> whole table
            }
            if (!Objects.equals(normalizeRange(old.range()), normalizeRange(now.getRange()))) {
                return true; // partition range changed -> whole table
            }
        }
        return false;
    }

    private boolean allExistingPartitionsReplaced(
            TableBaseline prev, List<TablePartitionInfo> current) {
        if (prev.partitions.size() < 2) {
            return false;
        }
        Map<String, TablePartitionInfo> byName = new HashMap<>();
        for (TablePartitionInfo p : current) {
            byName.put(p.getPartitionName(), p);
        }
        for (PartitionEntry old : prev.partitions.values()) {
            TablePartitionInfo now = byName.get(old.name());
            if (now != null && Objects.equals(old.partitionId(), now.getPartitionId())) {
                return false;
            }
        }
        return true; // Every single partition got a new PartitionId (e.g., table dropped and recreated)
    }

    private String normalizeRange(String range) {
        return range == null ? "" : range.replaceAll("\\s+", " ").trim();
    }

    public List<String> parseTableList(String tablesJson) {
        if (!StringUtils.hasText(tablesJson)) {
            return Collections.emptyList();
        }
        try {
            return objectMapper.readValue(tablesJson, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    public String writeTableList(List<String> tables) {
        if (tables == null || tables.isEmpty()) {
            return "[]";
        }
        try {
            return objectMapper.writeValueAsString(tables);
        } catch (Exception e) {
            throw new IllegalStateException("序列化表清单失败", e);
        }
    }

    public List<PartitionEntry> parsePartitions(String partitionsJson) {
        if (!StringUtils.hasText(partitionsJson)) {
            return Collections.emptyList();
        }
        try {
            return objectMapper.readValue(partitionsJson, new TypeReference<List<PartitionEntry>>() {});
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private String writePartitions(List<PartitionEntry> entries) {
        try {
            return objectMapper.writeValueAsString(entries);
        } catch (Exception e) {
            throw new IllegalStateException("序列化分区信息失败", e);
        }
    }

    public static int normalizeReplication(Integer rep) {
        return rep != null && rep > 0 ? rep : 1;
    }

    public static long singleReplicaBytes(String dataSize, int replicationNum) {
        long total = parseSizeToBytes(dataSize);
        return total <= 0 ? 0L : total / Math.max(1, replicationNum);
    }

    public static long parseSizeToBytes(String raw) {
        if (!StringUtils.hasText(raw)) {
            return 0L;
        }
        Matcher m = SIZE_PATTERN.matcher(raw.trim());
        if (!m.matches()) {
            return 0L;
        }
        double value = Double.parseDouble(m.group(1));
        String unit = m.group(2).toUpperCase(Locale.ROOT);
        double factor = switch (unit) {
            case "", "B", "BYTE", "BYTES" -> 1.0;
            case "K", "KB", "KIB" -> 1024.0;
            case "M", "MB", "MIB" -> 1024.0 * 1024.0;
            case "G", "GB", "GIB" -> 1024.0 * 1024.0 * 1024.0;
            case "T", "TB", "TIB" -> 1024.0 * 1024.0 * 1024.0 * 1024.0;
            case "P", "PB", "PIB" -> 1024.0 * 1024.0 * 1024.0 * 1024.0 * 1024.0;
            default -> 1.0;
        };
        return Math.round(value * factor);
    }

    private static String escapeBackticks(String id) {
        return id == null ? "" : id.replace("`", "``");
    }
}
