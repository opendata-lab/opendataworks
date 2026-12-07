package com.onedata.portal.dto.workflow.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.Data;



/**
 * Dolphin 运行态任务定义（规范化）
 */
@Data
public class RuntimeTaskDefinition {

    private Long taskCode;

    private Integer taskVersion;

    private String taskName;

    private String description;

    private String nodeType;

    private String sql;

    private Long datasourceId;

    private String datasourceName;

    private String datasourceType;

    private Integer timeoutSeconds;

    private Integer retryTimes;

    private Integer retryInterval;

    private String taskPriority;

    private String taskGroupName;

    private Integer taskGroupId;

    private String flag;

    /**
     * 任务级 Dolphin Environment 编码（SEATUNNEL 使用配置值，其他任务通常为 -1 或 null）
     */
    private Long environmentCode;

    /**
     * 规范化后的 Dolphin taskParams 对象（保留 SEATUNNEL 等任务的完整参数用于比对）
     */
    private Map<String, Object> taskParams;

    /**
     * SQL 推断出的输入表 ID 列表
     */
    private List<Long> inputTableIds = new ArrayList<>();

    /**
     * SQL 推断出的输出表 ID 列表
     */
    private List<Long> outputTableIds = new ArrayList<>();
}
