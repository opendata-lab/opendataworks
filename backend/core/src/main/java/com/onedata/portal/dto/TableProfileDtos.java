package com.onedata.portal.dto;

import java.util.List;

/** 表字段按需剖析请求与响应 DTO。 */
public final class TableProfileDtos {
    private TableProfileDtos() {}

    public enum ColumnCategory { TEXT, NUMERIC, DATETIME, UNSUPPORTED }

    public record FieldOption(Long id, String name, String comment, String type,
            ColumnCategory category, boolean selectable, String disabledReason) {}
    public record PartitionOption(Long partitionId, String partitionName, String partitionKey,
            String range, Long estimatedRows, boolean latest) {}
    public record OptionsResponse(boolean supported, String sourceType, String unsupportedReason,
            boolean partitioned, Long defaultPartitionId, Long tableEstimatedRows,
            int maxColumns, int sampleLimit, List<FieldOption> fields, List<PartitionOption> partitions) {}

    public record PreviewRequest(List<Long> fieldIds, Long partitionId) {}
    public record ScopeInfo(String type, Long partitionId, String partitionName, String partitionKey, String range) {}
    public record PreviewResponse(String sql, ScopeInfo scope, int limit, Long estimatedRows, String note) {}

    public record RunRequest(List<Long> fieldIds, Long partitionId, String queryId) {}
    public record ValueCount(String value, long count) {}
    public record ColumnProfile(Long fieldId, String fieldName, String fieldComment, String fieldType,
            ColumnCategory category, long nullCount, Double nullRate, long distinctCount, boolean allUnique,
            Long emptyCount, Double emptyRate, List<ValueCount> topValues,
            String min, String max, String avg, Long zeroCount, Double zeroRate) {}
    public record RunResponse(String queryId, boolean cancelled, ScopeInfo scope, long sampleRows, int limit,
            Long estimatedRows, long elapsedMs, String sql, List<ColumnProfile> columns) {}

    public record CancelRequest(String queryId) {}
    public record CancelResponse(String queryId, boolean cancelled) {}
}
