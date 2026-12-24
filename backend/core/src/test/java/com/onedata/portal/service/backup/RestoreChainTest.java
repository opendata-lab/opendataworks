package com.onedata.portal.service.backup;

import static org.junit.jupiter.api.Assertions.*;

import com.onedata.portal.dto.backup.DataBackupModels.PartitionEntry;
import com.onedata.portal.mapper.BackupItemMapper.TableHistoryRow;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;

class RestoreChainTest {
    private static final LocalDate D17 = LocalDate.of(2026, 12, 17);

    private static RestoreChain.ScopeRun run(long id, int day, String type, Long round) {
        return new RestoreChain.ScopeRun(id, D17.plusDays(day - 17), type, round);
    }

    private static TableHistoryRow row(long runId, int day, String kind, long round, String partitionsKey) {
        var r = new TableHistoryRow();
        r.setRunId(runId); r.setBizDate(D17.plusDays(day - 17)); r.setItemKind(kind); r.setRoundId(round);
        r.setSnapshotName("odw_r" + runId); r.setBackupTimestamp("ts" + runId); r.setRepoId(3L);
        r.setPartitionsJson(partitionsKey);
        return r;
    }

    // 分区清单用 key 表示，测试里直接映射成条目
    private static final Map<String, List<PartitionEntry>> PARTS = Map.of(
            "full", List.of(part("p1217", true), part("p1218", true)),
            "d19", List.of(part("p1217", false), part("p1218", false), part("p1219", true)),
            "d20", List.of(part("p1219", true), part("p1220", true)),
            "whole21", List.of(part("p1219", true), part("p1220", true), part("p1221", true)),
            "d22", List.of(part("p1222", true)));

    private static PartitionEntry part(String name, boolean included) {
        return new PartitionEntry(name, null, 1L, 1L, 1024L, 3, included);
    }

    @Test
    void chainStartsFromTheLatestWholeInTheRoundAndAppendsLaterDeltas() {
        // 17 全量；18 空运行；19、20 增量；21 加列后整表；22 增量；23 失败（不在成功列表里）；24 新一轮全量（表已删，没有条目）
        var scopeRuns = List.of(run(1, 17, "FULL", 1L), run(2, 18, "DELTA", 1L), run(3, 19, "DELTA", 1L),
                run(4, 20, "DELTA", 1L), run(5, 21, "DELTA", 1L), run(6, 22, "DELTA", 1L), run(8, 24, "FULL", 8L));
        var rows = List.of(row(1, 17, "WHOLE", 1, "full"), row(3, 19, "PARTITIONS", 1, "d19"),
                row(4, 20, "PARTITIONS", 1, "d20"), row(5, 21, "WHOLE", 1, "whole21"), row(6, 22, "PARTITIONS", 1, "d22"));

        // 20 日：全量 + 19 + 20 两步增量，只回放各自变化的分区
        var c20 = RestoreChain.chainFor(scopeRuns, rows, 4L, PARTS::get).orElseThrow();
        assertEquals(List.of(1L, 3L, 4L), c20.steps().stream().map(RestoreChain.Step::runId).toList());
        assertTrue(c20.steps().get(0).whole());
        assertEquals(List.of("p1219"), c20.steps().get(1).partitions());
        assertEquals(List.of("p1219", "p1220"), c20.steps().get(2).partitions());
        // 回放后四个分区，每个 1 KB × 3 副本
        assertEquals(4 * 1024L * 3, c20.restoreBytes());

        // 18 日空运行：状态沿用 17 日，只有全量一步
        assertEquals(List.of(1L), RestoreChain.chainFor(scopeRuns, rows, 2L, PARTS::get).orElseThrow()
                .steps().stream().map(RestoreChain.Step::runId).toList());

        // 22 日：加列后从 21 日的整表起，不再用 17 日全量
        assertEquals(List.of(5L, 6L), RestoreChain.chainFor(scopeRuns, rows, 6L, PARTS::get).orElseThrow()
                .steps().stream().map(RestoreChain.Step::runId).toList());

        // 24 日新一轮全量里没有这张表：不能恢复到 24 日
        assertTrue(RestoreChain.chainFor(scopeRuns, rows, 8L, PARTS::get).isEmpty());

        // 可选备份点（新到旧）：成功且链完整的那几次；23 日失败、24 日表已不在，都不能选
        assertEquals(List.of(6L, 5L, 4L, 3L, 2L, 1L), RestoreChain.selectablePoints(scopeRuns, rows, D17, PARTS::get));
        // 保留期之外的不列
        assertEquals(List.of(6L, 5L, 4L), RestoreChain.selectablePoints(scopeRuns, rows, D17.plusDays(3), PARTS::get));
        // 不是这个库的成功备份：没有链
        assertTrue(RestoreChain.chainFor(scopeRuns, rows, 7L, PARTS::get).isEmpty());
    }

    @Test
    void twoBackupsOnTheSameDayRestoreToExactlyTheChosenOne() {
        // 17 日夜里全量，同一天白天手动又备了一次（p1218 有变化），18 日夜里增量
        var scopeRuns = List.of(run(1, 17, "FULL", 1L), run(2, 17, "DELTA", 1L), run(3, 18, "DELTA", 1L));
        var rows = List.of(row(1, 17, "WHOLE", 1, "full"), row(2, 17, "PARTITIONS", 1, "d19"), row(3, 18, "PARTITIONS", 1, "d20"));
        assertEquals(List.of(1L), RestoreChain.chainFor(scopeRuns, rows, 1L, PARTS::get).orElseThrow()
                .steps().stream().map(RestoreChain.Step::runId).toList());
        assertEquals(List.of(1L, 2L), RestoreChain.chainFor(scopeRuns, rows, 2L, PARTS::get).orElseThrow()
                .steps().stream().map(RestoreChain.Step::runId).toList());
        assertEquals(List.of(3L, 2L, 1L), RestoreChain.selectablePoints(scopeRuns, rows, D17, PARTS::get));
    }

    @Test
    void anEmptyFullHasNoRoundAndNeverFallsBackToAnOlderRound() {
        // 复审发现：范围改成不备任何表后，下一次全量成功但为空（没有轮号），不能借用上一轮把表恢复回来
        var scopeRuns = List.of(run(1, 17, "FULL", 1L), run(2, 18, "DELTA", 1L), run(3, 19, "FULL", null));
        var rows = List.of(row(1, 17, "WHOLE", 1, "full"));
        assertTrue(RestoreChain.chainFor(scopeRuns, rows, 3L, PARTS::get).isEmpty());
        assertEquals(List.of(1L), RestoreChain.chainFor(scopeRuns, rows, 2L, PARTS::get).orElseThrow()
                .steps().stream().map(RestoreChain.Step::runId).toList());
        assertEquals(1L, RestoreChain.earliestRetainedRound(scopeRuns, D17.plusDays(1)));
        assertNull(RestoreChain.earliestRetainedRound(scopeRuns, D17.plusDays(2)));
    }

    @Test
    void tableMovedOutOfScopeOrMissingWholeHasNoChain() {
        var scopeRuns = List.of(run(1, 17, "FULL", 1L), run(2, 18, "DELTA", 1L));
        var absent = List.of(row(1, 17, "WHOLE", 1, "full"), row(2, 18, "ABSENT", 1, null));
        assertTrue(RestoreChain.chainFor(scopeRuns, absent, 2L, PARTS::get).isEmpty());
        assertTrue(RestoreChain.chainFor(scopeRuns, absent, 1L, PARTS::get).isPresent());
        var noWhole = List.of(row(2, 18, "PARTITIONS", 1, "d19"));
        assertTrue(RestoreChain.chainFor(scopeRuns, noWhole, 2L, PARTS::get).isEmpty());
    }
}
