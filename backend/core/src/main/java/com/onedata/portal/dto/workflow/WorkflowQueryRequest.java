package com.onedata.portal.dto.workflow;

import lombok.Data;


/**
 * 工作流列表查询参数
 */
@Data
public class WorkflowQueryRequest {

    private Long spaceId;

    private Integer pageNum = 1;

    private Integer pageSize = 20;

    private String keyword;

    private String status;

    /** 定时调度：ONLINE 只看开着的；OFFLINE 看关闭或从未设置的 */
    private String scheduleState;
}
