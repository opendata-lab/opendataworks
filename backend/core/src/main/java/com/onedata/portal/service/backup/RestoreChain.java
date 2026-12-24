package com.onedata.portal.service.backup;

import com.onedata.portal.dto.backup.DataBackupModels.PartitionEntry;
import com.onedata.portal.entity.BackupItem;
import com.onedata.portal.mapper.BackupItemMapper.TableHistoryRow;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;

/**
 * 按账表算一张表恢复到某个备份点（一次成功的备份运行）要回放的快照链（不扫 MinIO）：
 * 取这次备份及以前最近一次成功全量所在的轮，在轮内找该表最近一份整表，再按备份先后接上它之后、到这次为止的增量分区。
 * 同一天有多次备份时，晚于所选备份的那几次不回放。这次备份时表已移出/消失（ABSENT）、轮内没有整表，都算不能恢复。
 */
public final class RestoreChain {
    private RestoreChain() {}

    /** 库的一次成功备份（含空运行）：日期、类型、轮号。 */
    public record ScopeRun(Long runId, LocalDate bizDate, String runType, Long roundId) {}

    public record Step(Long runId, LocalDate bizDate, String snapshotName, String backupTimestamp, Long repoId,
                       boolean whole, List<String> partitions) {}

    public record Chain(Long targetRunId, Long roundId, List<Step> steps, long restoreBytes) {}

    /** 运行 ID 按提交先后递增，同一天多次备份也按它排先后。 */
    public static Optional<Chain> chainFor(List<ScopeRun> scopeRuns, List<TableHistoryRow> tableRows, Long targetRunId,
                                           Function<String, List<PartitionEntry>> partitions) {
        // 以所选备份自己的轮为准：全量的轮号是它自己，增量是它的基准全量；空的全量没有轮号，不能恢复，也不往前找旧轮
        Long round = scopeRuns.stream().filter(r -> r.runId().equals(targetRunId)).findFirst()
                .map(ScopeRun::roundId).orElse(null);
        if (targetRunId == null || round == null) return Optional.empty();
        List<TableHistoryRow> inRound = tableRows.stream()
                .filter(r -> round.equals(r.getRoundId()) && r.getRunId() <= targetRunId)
                .sorted(Comparator.comparing(TableHistoryRow::getRunId)).toList();
        if (inRound.isEmpty() || BackupItem.KIND_ABSENT.equals(inRound.get(inRound.size() - 1).getItemKind())) {
            return Optional.empty();
        }
        int whole = -1;
        for (int i = 0; i < inRound.size(); i++) {
            if (BackupItem.KIND_WHOLE.equals(inRound.get(i).getItemKind())) whole = i;
        }
        if (whole < 0) return Optional.empty();
        List<Step> steps = new ArrayList<>();
        // 回放后每个分区的单副本字节 × 副本数，取最后一次出现的值，估算恢复后新增占用
        Map<String, Long> bytesByPartition = new LinkedHashMap<>();
        for (int i = whole; i < inRound.size(); i++) {
            TableHistoryRow row = inRound.get(i);
            if (!BackupItem.KIND_WHOLE.equals(row.getItemKind()) && !BackupItem.KIND_PARTITIONS.equals(row.getItemKind())) continue;
            List<PartitionEntry> parts = Optional.ofNullable(partitions.apply(row.getPartitionsJson())).orElse(List.of());
            boolean isWhole = BackupItem.KIND_WHOLE.equals(row.getItemKind());
            List<String> included = isWhole ? List.of()
                    : parts.stream().filter(PartitionEntry::included).map(PartitionEntry::name).toList();
            if (!isWhole && included.isEmpty()) continue;
            if (isWhole) bytesByPartition.clear();
            for (PartitionEntry p : parts) {
                if (isWhole || p.included()) {
                    bytesByPartition.put(p.name() == null ? "" : p.name(),
                            p.singleReplicaBytes() * Math.max(1, p.replicationNum()));
                }
            }
            if (isWhole && parts.isEmpty() && row.getTableBytes() != null) bytesByPartition.put("", row.getTableBytes());
            steps.add(new Step(row.getRunId(), row.getBizDate(), row.getSnapshotName(), row.getBackupTimestamp(),
                    row.getRepoId(), isWhole, included));
        }
        long bytes = bytesByPartition.values().stream().mapToLong(Long::longValue).sum();
        return Optional.of(new Chain(targetRunId, round, steps, bytes));
    }

    /**
     * 保留期内最早那次成功备份所在的轮：这一轮及以后都要留着（恢复要用），更早的轮才能清理。
     * 保留期内一次成功备份都没有时返回 null，由调用方决定（清理时至少留最近一轮作增量基准）。
     */
    public static Long earliestRetainedRound(List<ScopeRun> scopeRuns, LocalDate earliest) {
        return scopeRuns.stream().filter(r -> r.roundId() != null && !r.bizDate().isBefore(earliest))
                .map(ScopeRun::roundId).min(Comparator.naturalOrder()).orElse(null);
    }

    /** 保留期内能选的备份点（新到旧）：库的一次成功备份（含空运行），且这张表到这次为止有完整的链。 */
    public static List<Long> selectablePoints(List<ScopeRun> scopeRuns, List<TableHistoryRow> tableRows, LocalDate earliest,
                                              Function<String, List<PartitionEntry>> partitions) {
        return scopeRuns.stream().filter(r -> !r.bizDate().isBefore(earliest))
                .sorted(Comparator.comparing(ScopeRun::runId).reversed()).map(ScopeRun::runId)
                .filter(id -> chainFor(scopeRuns, tableRows, id, partitions).isPresent()).toList();
    }
}
