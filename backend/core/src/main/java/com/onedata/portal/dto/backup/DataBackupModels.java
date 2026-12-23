package com.onedata.portal.dto.backup;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 数据备份平台 API 与账表 JSON 模型。
 */
public final class DataBackupModels {

    private DataBackupModels() {}

    public record PartitionEntry(
            String name,
            String range,
            Long partitionId,
            Long visibleVersion,
            long singleReplicaBytes,
            int replicationNum,
            boolean included) {}

    public record SettingsRequest(
            Long minioConfigId,
            String bucket,
            Integer fullWeekday,
            String fullTime,
            String windowStart,
            String windowEnd,
            Integer retentionWeeks,
            Long capBytes) {}

    public record SettingsResponse(
            boolean configured,
            Long minioConfigId,
            String minioConfigName,
            String minioEndpoint,
            String bucket,
            Integer fullWeekday,
            String fullTime,
            String windowStart,
            String windowEnd,
            Integer retentionWeeks,
            long capBytes,
            long usedBytes,
            LocalDateTime measuredAt,
            LocalDateTime warningSince,
            int usagePct,
            boolean overWarning,
            int failedScopeCount,
            List<Long> failedRunIds,
            long estimatedTotalBytes) {}

    public record EstimateRequest(
            Long clusterId,
            String dbName,
            String mode,
            List<String> tables,
            Integer retentionWeeks,
            Long capBytes) {}

    public record TableSizeItem(String tableName, long sizeBytes) {}

    public record EstimateResponse(
            long scopeEstimatedBytes,
            long totalEstimatedBytes,
            long capBytes,
            boolean overCap,
            boolean coldStart,
            List<TableSizeItem> tables) {}

    public record ScopeRequest(
            Long clusterId,
            String dbName,
            String mode,
            List<String> tables) {}

    public record ScopeResponse(
            Long id,
            Long clusterId,
            String clusterName,
            String dbName,
            String mode,
            List<String> tables,
            boolean enabled,
            List<String> visibleSpaces,
            LocalDateTime lastFullAt,
            LocalDateTime lastDeltaAt,
            long usedBytes,
            Long lastRunId,
            String lastRunStatus,
            String lastRunError,
            Long activeRunId) {}

    public record RunResponse(
            Long id,
            Long scopeId,
            Long clusterId,
            String dbName,
            LocalDate bizDate,
            String runType,
            int attempt,
            String status,
            String step,
            String triggerType,
            boolean emptyRun,
            LocalDateTime startedAt,
            LocalDateTime finishedAt,
            long actualBytes,
            int tableCount,
            int partitionCount,
            String errorMessage,
            boolean canRetry) {}

    public record ItemResponse(
            String tableName,
            String itemKind,
            long tableBytes,
            long includedBytes,
            int partitionCount,
            List<PartitionEntry> partitions,
            String status) {}

    public record RunDetailResponse(RunResponse run, List<ItemResponse> items) {}
}
