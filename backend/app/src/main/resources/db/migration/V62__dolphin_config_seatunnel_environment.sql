ALTER TABLE `dolphin_config`
    ADD COLUMN `seatunnel_environment_code` BIGINT NULL COMMENT 'SeaTunnel 任务使用的 Dolphin Environment 编码' AFTER `worker_group`;
