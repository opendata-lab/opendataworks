-- Scheduler account (4th slot) and Dolphin datasource unification (#591).

ALTER TABLE space_datasource
    ADD COLUMN default_database VARCHAR(255) NULL,
    ADD COLUMN dolphin_datasource_id BIGINT NULL,
    ADD COLUMN dolphin_sync_status VARCHAR(16) NULL,
    ADD COLUMN dolphin_sync_error VARCHAR(500) NULL;

ALTER TABLE space_datasource_account
    MODIFY COLUMN role ENUM('ADMIN','DEVELOPER','VIEWER','SCHEDULER') NOT NULL;

INSERT INTO space_datasource_account (space_datasource_id, role, username, host, password_cipher)
SELECT space_datasource_id, 'SCHEDULER', username, host, password_cipher
FROM space_datasource_account
WHERE role = 'DEVELOPER';

ALTER TABLE data_task
    ADD COLUMN space_datasource_id BIGINT NULL,
    ADD INDEX idx_data_task_space_datasource (space_datasource_id);

CREATE TABLE scheduler_account_migration (
    id TINYINT PRIMARY KEY,
    completed TINYINT NOT NULL DEFAULT 0,
    completed_at DATETIME NULL
);

INSERT INTO scheduler_account_migration (id, completed) VALUES (1, 0);
