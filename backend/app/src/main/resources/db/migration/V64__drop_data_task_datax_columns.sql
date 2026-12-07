-- Drop legacy V7 DataX columns from data_task after SeaTunnel batch sync cutover,
-- and allow NULL task_sql so SEATUNNEL tasks without SQL persist cleanly.
ALTER TABLE `data_task`
    DROP COLUMN `target_datasource_name`,
    DROP COLUMN `source_table`,
    DROP COLUMN `target_table`,
    DROP COLUMN `column_mapping`,
    MODIFY COLUMN `task_sql` TEXT NULL COMMENT '任务SQL';
