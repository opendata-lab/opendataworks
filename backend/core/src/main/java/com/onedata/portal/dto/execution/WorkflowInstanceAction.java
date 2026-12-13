package com.onedata.portal.dto.execution;

/** Supported Dolphin executor commands and task scopes. */
public enum WorkflowInstanceAction {
    REPEAT_RUNNING, START_FAILURE_TASK_PROCESS, STOP, TASK_ONLY, TASK_POST;

    public boolean isTaskAction() {
        return this == TASK_ONLY || this == TASK_POST;
    }

    public boolean supports(String status) {
        return switch (this) {
            case STOP -> "running".equals(status);
            case START_FAILURE_TASK_PROCESS -> "failed".equals(status);
            case REPEAT_RUNNING, TASK_ONLY, TASK_POST ->
                    "success".equals(status) || "failed".equals(status) || "killed".equals(status);
        };
    }
}
