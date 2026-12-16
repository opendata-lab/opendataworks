package com.onedata.portal.dto.workflow;

import lombok.Data;


/**
 * 发布元数据修复请求
 */
@Data
public class WorkflowPublishRepairRequest {

    private Long spaceId;

    private String operator;
}

