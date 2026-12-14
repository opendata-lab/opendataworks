ALTER TABLE data_table
    DROP INDEX uk_cluster_db_table,
    ADD COLUMN active_flag TINYINT GENERATED ALWAYS AS
        (CASE WHEN deleted = 0 THEN 1 ELSE NULL END) VIRTUAL,
    ADD UNIQUE KEY uk_cluster_db_table (cluster_id, db_name, table_name, active_flag);

ALTER TABLE data_field
    DROP INDEX uk_table_field,
    ADD COLUMN active_flag TINYINT GENERATED ALWAYS AS
        (CASE WHEN deleted = 0 THEN 1 ELSE NULL END) VIRTUAL,
    ADD UNIQUE KEY uk_table_field (table_id, field_name, active_flag);

ALTER TABLE doris_cluster
    ALTER COLUMN auto_sync SET DEFAULT 1,
    ALTER COLUMN sync_cron SET DEFAULT '0 0 2 * * ?';

UPDATE doris_cluster
SET auto_sync = 1,
    sync_cron = COALESCE(NULLIF(TRIM(sync_cron), ''), '0 0 2 * * ?'),
    last_sync_time = COALESCE(last_sync_time, NOW())
WHERE deleted = 0;
