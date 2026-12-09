-- 为运行态同步记录补充 Dolphin 环境 ID，隔离跨环境基线查询
ALTER TABLE `workflow_runtime_sync_record`
    ADD COLUMN `dolphin_config_id` BIGINT DEFAULT NULL COMMENT 'Dolphin 环境ID' AFTER `workflow_id`;

CREATE INDEX `idx_sync_record_workflow_dolphin_created`
    ON `workflow_runtime_sync_record` (`workflow_id`, `dolphin_config_id`, `created_at`);

CREATE INDEX `idx_sync_record_dolphin_project_workflow_created`
    ON `workflow_runtime_sync_record` (`dolphin_config_id`, `project_code`, `workflow_code`, `created_at`);

-- 仅当存量记录关联的工作流当前绑定仍与该记录的 (project_code, workflow_code) 一致且存在明确 dolphin_config_id 时回填；
-- 已切换环境、已解绑或无法推导归属的历史记录保留 NULL，基线查询严格按 dolphin_config_id = ? 过滤，不会跨环境命中 NULL 行。
UPDATE `workflow_runtime_sync_record` r
INNER JOIN `data_workflow` w ON w.`id` = r.`workflow_id`
SET r.`dolphin_config_id` = w.`dolphin_config_id`
WHERE r.`dolphin_config_id` IS NULL
  AND w.`dolphin_config_id` IS NOT NULL
  AND r.`project_code` = w.`project_code`
  AND r.`workflow_code` = w.`workflow_code`;
