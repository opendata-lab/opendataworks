package com.onedata.portal.dto.backup;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 数据备份平台 API 与账表 JSON 模型。 */
public final class DataBackupModels {

    private DataBackupModels() {}

    public record PartitionEntry(
            String name, String range, Long partitionId, Long visibleVersion,
            long singleReplicaBytes, int replicationNum, boolean included) {}

    public record SettingsRequest(
            Long minioConfigId, String bucket, Integer fullWeekday, String fullTime,
            String windowStart, String windowEnd, Integer retentionWeeks, Long capBytes) {}

    public record SettingsResponse(
            boolean configured, boolean storageLocked, Long minioConfigId, String minioConfigName,
            String minioEndpoint, String bucket, Integer fullWeekday, String fullTime,
            String windowStart, String windowEnd, Integer retentionWeeks, long capBytes,
            long usedBytes, LocalDateTime measuredAt, LocalDateTime warningSince, int usagePct,
            boolean overWarning, boolean overCap, int failedScopeCount, List<Long> failedRunIds) {}

    public record ScopeRequest(Long clusterId, String dbName, String mode, List<String> tables) {}

    public record ScopeResponse(
            Long id, Long clusterId, String clusterName, String dbName, String mode,
            List<String> tables, boolean enabled, List<String> visibleSpaces,
            LocalDateTime lastFullAt, LocalDateTime lastDeltaAt, long usedBytes,
            Long lastRunId, String lastRunStatus, String lastRunError, Long activeRunId) {}

    public record RunResponse(
            Long id, Long scopeId, Long clusterId, String dbName, LocalDate bizDate,
            String runType, int attempt, String status, String step, String triggerType,
            boolean emptyRun, LocalDateTime startedAt, LocalDateTime finishedAt, long actualBytes,
            int tableCount, int partitionCount, String errorMessage, boolean canRetry,
            String targetTable, LocalDateTime targetBackupAt, String backupTableName) {}

    public record ItemResponse(
            String tableName, String itemKind, long tableBytes, long includedBytes,
            int partitionCount, List<PartitionEntry> partitions, String status) {}

    public record RunDetailResponse(RunResponse run, List<ItemResponse> items) {}

    /** 空间备份记录页顶部：平台统一的用量与周期，只读。 */
    public record SpaceSummaryResponse(
            boolean configured, long capBytes, long usedBytes, int usagePct, boolean overWarning,
            Integer fullWeekday, String fullTime, Integer retentionWeeks, LocalDateTime measuredAt) {}

    /** 表详情的备份状态，所有能看到这张表的人都可读，不含操作。 */
    public record TableBackupStatus(String state, LocalDateTime lastBackupAt, String lastRunType) {
        public static final String BACKED_UP = "BACKED_UP", PENDING_FIRST = "PENDING_FIRST", NOT_IN_SCOPE = "NOT_IN_SCOPE";
    }

    // ===== 恢复（PR 3）=====

    /** 恢复弹窗的候选表：空间能看到的备份库里，保留期内出现过的表（含已删除）。 */
    public record RestoreTable(Long clusterId, String dbName, String tableName, boolean exists) {}

    /** 可选的备份点（新到旧）：一次成功的备份，带完成时间和恢复后预计占用（单副本 × 副本数）。 */
    public record RestorePoint(Long runId, LocalDate bizDate, LocalDateTime backupAt, String runType, long restoreBytes) {}

    public record RestorePoints(List<RestorePoint> points, LocalDate earliest) {}

    /** mode = RESTORE（恢复到某次备份）或 RECOVER（回收站直接找回）；历史恢复必须 confirmed=true。 */
    public record RestoreRequest(Long clusterId, String dbName, String tableName, Long targetRunId,
                                 String mode, Boolean confirmed) {}

    public record AffectedWorkflow(String workflowName, boolean otherSpace, List<String> writers, List<String> readers,
                                   boolean scheduleOnline) {}

    public record RecycleOption(boolean available, LocalDateTime droppedAt, Long remainingSeconds) {}

    public record RestorePreview(boolean tableExists, LocalDateTime targetBackupAt, int stepCount, List<LocalDate> stepDates,
                                 long restoreBytes, int estimatedMinutes, String backupTableName,
                                 List<AffectedWorkflow> workflows, List<String> blockers, RecycleOption recycle,
                                 Double availableAfterPct, Double maxDiskUsedPct, LocalDateTime occupiedUntil) {}

    public record ManualSql(String sql) {}
}
