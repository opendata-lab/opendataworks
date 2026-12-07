-- Add sync_config_json column for SeaTunnel batch sync definitions.
-- V7 DataX columns remain in place until Task 9 (V64) drops them.
ALTER TABLE data_task
ADD COLUMN sync_config_json TEXT NULL COMMENT 'SeaTunnel batch sync canonical JSON definition';
