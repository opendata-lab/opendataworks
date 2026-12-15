package com.onedata.portal.dto.workflow;

import lombok.Data;


/**
 * 工作流发布请求
 */
@Data
public class WorkflowPublishRequest {

    private Long spaceId;

    /**
     * deploy / online / offline
     */
    private String operation;

    private Long versionId;

    private String operator;

    /**
     * 发布前差异确认标记（仅 deploy 生效）
     */
    private Boolean confirmDiff;
}
