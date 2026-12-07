ALTER TABLE `task_execution_log`
    MODIFY COLUMN `trigger_type` VARCHAR(20) NULL DEFAULT 'schedule' COMMENT '触发方式';
