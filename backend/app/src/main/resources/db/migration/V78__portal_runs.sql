CREATE TABLE workflow_run (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    space_id BIGINT NOT NULL,
    workflow_id BIGINT NOT NULL,
    dolphin_config_id BIGINT NOT NULL,
    project_code BIGINT NOT NULL,
    workflow_code BIGINT NOT NULL,
    instance_id BIGINT NOT NULL,
    state VARCHAR(32) NOT NULL,
    start_time DATETIME(6) NULL,
    end_time DATETIME(6) NULL,
    schedule_time DATETIME(6) NULL,
    duration_ms BIGINT NULL,
    trigger_type VARCHAR(32) NULL,
    observed_at DATETIME(6) NOT NULL,
    first_failed_at DATETIME(6) NULL,
    recovered_at DATETIME(6) NULL,
    UNIQUE KEY uk_workflow_run_identity (dolphin_config_id, project_code, workflow_id, workflow_code, instance_id),
    KEY idx_workflow_run_space_start (space_id, start_time, id),
    KEY idx_workflow_run_workflow_state (workflow_id, state, recovered_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='可信工作流运行状态';

ALTER TABLE data_workflow
    ADD COLUMN owner_user_id BIGINT NULL COMMENT '责任人用户ID' AFTER created_by,
    ADD INDEX idx_data_workflow_space_owner (space_id, owner_user_id);

-- 用创建人回填存量流程责任人；创建人为占位值、已停用、已不在该空间或无开发权时留空
UPDATE data_workflow w
JOIN sys_user u
  ON u.username = TRIM(w.created_by)
 AND u.account_type = 'USER'
 AND u.enabled = 1
 AND COALESCE(u.deleted, 0) = 0
JOIN space_member_rel m
  ON m.space_id = w.space_id
 AND m.subject_type = 'USER'
 AND m.subject_id = u.id
 AND m.role IN ('DEVELOPER', 'ADMIN')
SET w.owner_user_id = u.id,
    w.updated_at = w.updated_at
WHERE w.owner_user_id IS NULL
  AND w.created_by IS NOT NULL
  AND TRIM(w.created_by) <> ''
  AND LOWER(TRIM(w.created_by)) <> 'portal-ui';

-- 首次升级仅导入能核实原目标（环境、项目、定义编码）的现存缓存实例
INSERT IGNORE INTO workflow_run (
    space_id, workflow_id, dolphin_config_id, project_code, workflow_code, instance_id,
    state, start_time, end_time, schedule_time, duration_ms, trigger_type,
    observed_at, first_failed_at, recovered_at
)
SELECT
    w.space_id,
    w.id,
    COALESCE(w.dolphin_config_id, s.dolphin_config_id),
    CASE
        WHEN w.project_code IS NOT NULL AND w.project_code > 0 THEN w.project_code
        WHEN COALESCE(w.dolphin_config_id, s.dolphin_config_id) = s.dolphin_config_id THEN s.project_code
        ELSE NULL
    END,
    w.workflow_code,
    c.instance_id,
    CASE UPPER(COALESCE(TRIM(c.state), ''))
        WHEN 'SUCCESS' THEN 'success'
        WHEN 'FORCED_SUCCESS' THEN 'success'
        WHEN 'FAILURE' THEN 'failed'
        WHEN 'FAILED' THEN 'failed'
        WHEN 'RUNNING_EXECUTION' THEN 'running'
        WHEN 'RUNNING' THEN 'running'
        WHEN 'SUBMITTED_SUCCESS' THEN 'running'
        WHEN 'DELAY_EXECUTION' THEN 'running'
        WHEN 'STOP' THEN 'killed'
        WHEN 'KILL' THEN 'killed'
        WHEN 'KILLED' THEN 'killed'
        WHEN 'READY_PAUSE' THEN 'paused'
        WHEN 'PAUSE' THEN 'paused'
        ELSE 'pending'
    END,
    c.start_time,
    c.end_time,
    c.schedule_time,
    c.duration_ms,
    CASE
        WHEN UPPER(COALESCE(TRIM(c.trigger_type), '')) LIKE '%COMPLEMENT%'
          OR UPPER(COALESCE(TRIM(c.trigger_type), '')) = 'BACKFILL' THEN 'backfill'
        WHEN UPPER(COALESCE(TRIM(c.trigger_type), '')) LIKE '%SCHEDULER%'
          OR UPPER(COALESCE(TRIM(c.trigger_type), '')) LIKE '%SCHEDULE%' THEN 'schedule'
        WHEN UPPER(COALESCE(TRIM(c.trigger_type), '')) IN ('START_PROCESS', 'MANUAL') THEN 'manual'
        ELSE 'api'
    END,
    COALESCE(c.created_at, CURRENT_TIMESTAMP(6)),
    CASE
        WHEN UPPER(COALESCE(TRIM(c.state), '')) IN ('FAILURE', 'FAILED')
        THEN COALESCE(c.end_time, c.start_time, c.created_at, CURRENT_TIMESTAMP(6))
        ELSE NULL
    END,
    NULL
FROM workflow_instance_cache c
JOIN data_workflow w
  ON w.id = c.workflow_id
 AND w.space_id = c.space_id
 AND COALESCE(w.deleted, 0) = 0
JOIN space s
  ON s.id = w.space_id
WHERE c.instance_id IS NOT NULL AND c.instance_id > 0
  AND w.workflow_code IS NOT NULL AND w.workflow_code > 0
  AND COALESCE(w.dolphin_config_id, s.dolphin_config_id) IS NOT NULL
  AND COALESCE(w.dolphin_config_id, s.dolphin_config_id) > 0
  AND (
      (w.project_code IS NOT NULL AND w.project_code > 0)
      OR (COALESCE(w.dolphin_config_id, s.dolphin_config_id) = s.dolphin_config_id
          AND s.project_code IS NOT NULL AND s.project_code > 0)
  )
ORDER BY c.id DESC;
