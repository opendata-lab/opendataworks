-- Existing endpoint history cannot reliably be attributed to a space datasource.
ALTER TABLE metadata_sync_history
    ADD COLUMN space_datasource_id BIGINT NULL AFTER cluster_id,
    ADD INDEX idx_sync_history_space_source (space_datasource_id, cluster_id, started_at, id);
