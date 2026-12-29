package com.onedata.portal.dto.task;

import java.util.List;

/** 向导的 HTTP 白名单。确认只用于比对，不接收任务、SQL、血缘或同步配置。 */
public final class BatchSyncWizard {
    private BatchSyncWizard() {}

    public record Node(Long taskId, String taskName) {}
    public record Candidate(Long sourceTableId, String tableName, String tableComment, int fieldCount,
                            List<String> primaryKeys, Long rowCount, List<Node> existingTasks) {}
    public record TargetOption(Long targetTableId, String tableName) {}

    public record Request(Long sourceId, String db, Long targetSourceId, String targetDb, String template,
                          String mode, String partitionColumn, Integer parallelism, List<Row> rows,
                          Long workflowId, String newWorkflowName, Long ownerUserId, Preview confirmed) {}
    public record Row(Long sourceTableId, Long targetTableId, String mode, Boolean selected) {}

    /** 同名交集及两端落单的列，未映射的一侧为空。 */
    public record Column(String source, String sourceType, String target, String targetType) {}
    public record Mapping(Long sourceTableId, String sourceTable, Long targetTableId, String targetTable,
                          String mode, String partitionColumn, String taskName, List<Column> columns,
                          List<String> primaryKeys, List<String> targetKeys,
                          boolean selected, String status, String reason) {}
    public record Preview(Long sourceId, String db, Long targetSourceId, String targetDb, int parallelism, Long workflowId,
                          String newWorkflowName, Long ownerUserId, List<Mapping> rows,
                          int selectedCount, int skippedCount, String publishHint, List<TargetOption> targets) {}

    public record Outcome(Long sourceTableId, String sourceTable, Long taskId, String taskName, String reason) {}
    public record Generated(Long workflowId, List<Outcome> created, List<Outcome> skipped) {}
}
