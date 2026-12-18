package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import java.time.LocalDateTime;
import java.util.Map;
import lombok.Data;

@Data
@TableName(value = "space_datasource", autoResultMap = true)
public class SpaceDatasource {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long spaceId;
    private Long clusterId;
    private String name;
    private Integer isDefault;
    private String status;
    @TableField(typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> connectionOptions;
    private Integer autoSync;
    private String syncCron;
    private LocalDateTime lastSyncTime;
    private Boolean roIsolated;
    private LocalDateTime roUnisolatedSince;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String defaultDatabase;
    private Long dolphinDatasourceId;
    private String dolphinSyncStatus;
    private String dolphinSyncError;
    private LocalDateTime syncFailedSince;
}
