package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.onedata.portal.dto.task.BatchSyncConfig;
import java.time.LocalDateTime;
import java.util.List;
import lombok.Data;


/**
 * 任务定义实体
 */
@Data
@TableName("data_task")
public class DataTask {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long spaceId;

    private String taskName;

    private String taskCode;

    private String taskType; // batch, stream

    private String engine; // dolphin

    private String dolphinNodeType; // SHELL, SQL, PYTHON, SPARK, FLINK, SEATUNNEL

    private Long spaceDatasourceId; // space_datasource.id for SQL node

    private String datasourceName; // datasource name for SQL node

    private String datasourceType; // datasource type: MYSQL, DORIS, etc.

    private String taskGroupName; // Dolphin task group name (null = inherit workflow default)

    @TableField("sync_config_json")
    @JsonIgnore
    private String syncConfigJson; // canonical JSON definition for SEATUNNEL batch sync

    @TableField(exist = false)
    private BatchSyncConfig syncConfig; // external name-based definition for SEATUNNEL batch sync

    // clusterId and database removed during rollback

    @TableField("task_sql")
    private String taskSql;

    private Integer lineageManual;

    private String taskDesc;

    private String scheduleCron;

    private Integer priority;

    private Integer timeoutSeconds;

    private Integer retryTimes;

    private Integer retryInterval;

    private String owner;

    private String status; // draft, published, running, paused, failed

    private Long dolphinProcessCode;

    private Long dolphinScheduleId;

    private Long dolphinTaskCode;

    private Integer dolphinTaskVersion;

    private String dolphinFlag;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;

    @TableField(exist = false)
    private Long workflowId;

    @TableField(exist = false)
    private String workflowName;

    @TableField(exist = false)
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private List<String> warnings;

    @TableField(exist = false)
    private Integer upstreamTaskCount;

    @TableField(exist = false)
    private Integer downstreamTaskCount;

    @TableField(exist = false)
    private com.onedata.portal.dto.TaskExecutionStatus executionStatus;
}
