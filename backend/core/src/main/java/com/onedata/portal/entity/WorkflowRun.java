package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("workflow_run")
public class WorkflowRun {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long spaceId;
    private Long workflowId;
    private Long dolphinConfigId;
    private Long projectCode;
    private Long workflowCode;
    private Long instanceId;
    private String state;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private LocalDateTime scheduleTime;
    private Long durationMs;
    private String triggerType;
    private LocalDateTime observedAt;
    private LocalDateTime firstFailedAt;
    private LocalDateTime recoveredAt;
}
