package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** 恢复期间暂停的工作流调度（V86 backup_pause）。行在恢复调度完成后删除；存在即表示该工作流在保护中。 */
@Data
@TableName("backup_pause")
public class BackupPause {
    public static final String PENDING = "PENDING", DONE = "DONE", FAILED = "FAILED";

    private Long runId;
    private Long workflowId;
    private Long dolphinConfigId;
    private Long projectCode;
    private Long workflowCode;
    private Long scheduleId;
    private String originalState;
    private String pauseState;
    private String resumeState;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
