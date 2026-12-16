CREATE TABLE space (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    name VARCHAR(100) NOT NULL UNIQUE,
    is_default TINYINT NOT NULL DEFAULT 0,
    default_key TINYINT GENERATED ALWAYS AS (NULLIF(is_default, 0)) STORED UNIQUE,
    dolphin_config_id BIGINT,
    project_name VARCHAR(100),
    project_code BIGINT,
    UNIQUE KEY uk_space_project (dolphin_config_id, project_code)
);

CREATE TABLE space_member_rel (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    space_id BIGINT NOT NULL,
    subject_type ENUM('USER', 'SERVICE') NOT NULL,
    subject_id BIGINT NOT NULL,
    role ENUM('DEVELOPER', 'VIEWER', 'ADMIN') NOT NULL,
    UNIQUE KEY uk_space_member (space_id, subject_type, subject_id),
    KEY idx_member_space (subject_type, subject_id, space_id),
    FOREIGN KEY (space_id) REFERENCES space(id)
);

-- Match V51 even without a configured environment. Zero is an unbound project.
SET @env = (SELECT id FROM dolphin_config WHERE is_active = 1 AND COALESCE(deleted, 0) = 0
            ORDER BY is_default DESC, id DESC LIMIT 1);
INSERT INTO space (name, is_default, dolphin_config_id, project_name, project_code)
SELECT '默认空间', 1, @env, (SELECT project_name FROM dolphin_config WHERE id = @env),
       (SELECT NULLIF(NULLIF(TRIM(project_code), ''), '0') FROM dolphin_config WHERE id = @env);
SET @default_space = LAST_INSERT_ID();
INSERT INTO space_member_rel (space_id, subject_type, subject_id, role)
SELECT @default_space, account_type, id, 'DEVELOPER' FROM sys_user
WHERE deleted = 0 AND account_type IN ('USER', 'SERVICE');

-- All history, including deleted rows and failed syncs without a local parent,
-- predates spaces. Keep original timestamps and all runtime bindings intact.
ALTER TABLE data_workflow ADD space_id BIGINT;
ALTER TABLE data_task ADD space_id BIGINT;
ALTER TABLE workflow_publish_record ADD space_id BIGINT;
ALTER TABLE workflow_runtime_sync_record ADD space_id BIGINT;
ALTER TABLE workflow_instance_cache ADD space_id BIGINT;
ALTER TABLE task_execution_log ADD space_id BIGINT;

UPDATE data_workflow SET space_id = @default_space, updated_at = updated_at;
UPDATE data_task SET space_id = @default_space, updated_at = updated_at;
UPDATE workflow_publish_record SET space_id = @default_space;
UPDATE workflow_runtime_sync_record SET space_id = @default_space;
UPDATE workflow_instance_cache SET space_id = @default_space;
UPDATE task_execution_log SET space_id = @default_space, updated_at = updated_at;

ALTER TABLE data_workflow MODIFY space_id BIGINT NOT NULL, ADD INDEX (space_id, deleted, updated_at);
ALTER TABLE data_task MODIFY space_id BIGINT NOT NULL, ADD INDEX (space_id, deleted, created_at),
    DROP INDEX uk_task_name, ADD UNIQUE KEY uk_task_name (space_id, task_name, deleted);
ALTER TABLE workflow_publish_record MODIFY space_id BIGINT NOT NULL, ADD INDEX (space_id, workflow_id);
ALTER TABLE workflow_runtime_sync_record MODIFY space_id BIGINT NOT NULL, ADD INDEX (space_id, workflow_id);
ALTER TABLE workflow_instance_cache MODIFY space_id BIGINT NOT NULL, ADD INDEX (space_id, workflow_id);
ALTER TABLE task_execution_log MODIFY space_id BIGINT NOT NULL, ADD INDEX (space_id, task_id);
ALTER TABLE table_freshness_result ADD workflow_id BIGINT, ADD INDEX (workflow_id, table_id);
