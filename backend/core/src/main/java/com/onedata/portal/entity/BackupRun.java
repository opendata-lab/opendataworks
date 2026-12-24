package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("backup_run")
public class BackupRun {
    public static final String TYPE_FULL = "FULL";
    public static final String TYPE_DELTA = "DELTA";
    public static final String TYPE_RESTORE = "RESTORE";
    public static final String TYPE_RECOVER = "RECOVER";

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_SKIPPED = "SKIPPED";
    public static final String STATUS_NEEDS_ATTENTION = "NEEDS_ATTENTION";
    /** 整轮过期后正在删 MinIO 对象；删完复列为空才记 EXPIRED。 */
    public static final String STATUS_DELETING = "DELETING";
    public static final String STATUS_EXPIRED = "EXPIRED";

    public static final String STEP_INIT = "INIT";
    public static final String STEP_SUBMITTING = "SUBMITTING";
    public static final String STEP_POLLING = "POLLING";
    public static final String STEP_VERIFYING = "VERIFYING";
    public static final String STEP_DONE = "DONE";

    public static final String TRIGGER_AUTO = "AUTO";
    public static final String TRIGGER_RETRY = "RETRY";
    /** 平台管理员点「立即备份」，不受夜间窗口限制。 */
    public static final String TRIGGER_MANUAL = "MANUAL";

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long scopeId;
    private Long clusterId;
    private String dbName;
    private Long repoId;
    private LocalDate bizDate;
    private String runType;
    private Integer attempt;
    private Long roundId;
    private String snapshotName;
    private String backupTimestamp;
    private Long dorisJobId;
    private String status;
    private String step;
    private String triggerType;
    private Boolean emptyRun;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private LocalDateTime estimatedEndAt;
    private Long actualBytes;
    private Integer tableCount;
    private Integer partitionCount;
    private String errorMessage;
    private String initiatedBy;
    private Long spaceId;
    private String targetTable;
    private LocalDate targetDate;
    /** 恢复到的那次备份（运行 ID）及其完成时间。 */
    private Long targetRunId;
    private LocalDateTime targetBackupAt;
    private Long originalTableId;
    private String backupTableName;
    private String chainJson;
    private Integer chainIndex;
    /** 本步提交 RESTORE 的应用时钟时间，用来判断作业迟迟不出现。 */
    private LocalDateTime stepSubmittedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
