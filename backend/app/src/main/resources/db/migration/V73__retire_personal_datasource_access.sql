DROP TABLE datasource_access_member_role;
DROP TABLE datasource_access_grant;
DROP TABLE datasource_access_member;
DROP TABLE datasource_access_role;
DROP TABLE datasource_subject_account;
DROP TABLE datasource_permission_manager;

-- Flyway runs before SpaceDatasourceImportRunner. Preserve only unprocessed rows
-- until the encrypted slots and queue deletion commit together.
ALTER TABLE space_datasource_import_pending
    ADD username VARCHAR(255), ADD password TEXT, ADD connection_options TEXT,
    ADD is_default TINYINT, ADD auto_sync TINYINT, ADD sync_cron VARCHAR(100), ADD last_sync_time DATETIME;
UPDATE space_datasource_import_pending p JOIN doris_cluster c ON c.id = p.cluster_id
SET p.username=c.username, p.password=c.password, p.connection_options=c.connection_options,
    p.is_default=c.is_default, p.auto_sync=c.auto_sync, p.sync_cron=c.sync_cron, p.last_sync_time=c.last_sync_time;

UPDATE doris_cluster SET username='', password='', connection_options=NULL,
    is_default=0, auto_sync=0, sync_cron=NULL, last_sync_time=NULL;
ALTER TABLE doris_cluster ALTER COLUMN auto_sync SET DEFAULT 0, ALTER COLUMN sync_cron SET DEFAULT NULL;

ALTER TABLE metadata_sync_history ADD space_id BIGINT;
ALTER TABLE inspection_record ADD space_id BIGINT;
ALTER TABLE inspection_issue ADD space_id BIGINT;
