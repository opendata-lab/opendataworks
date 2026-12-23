package com.onedata.portal.dto.execution;

import java.time.LocalDateTime;
import java.util.List;
import lombok.Builder;
import lombok.Data;



/**
 * Task-instance row displayed when a workflow execution is expanded.
 */
@Data
@Builder
public class WorkflowTaskInstanceExecution {

    private Long platformTaskId;
    private Long dolphinTaskCode;
    private Long taskInstanceId;
    private String flag;
    private String taskName;
    private String taskType;
    private String status;
    private String dolphinState;
    private String host;
    private Integer retryTimes;
    private String executorName;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private Integer durationSeconds;
    private Long qualityProducerTaskId;
    private Long qualityProducerTaskCode;
    private Boolean qualityNodeActive;
    private List<RuleResult> qualityResults;

    public record RuleResult(String rule, String status, String actualValue, String message) {}
}
