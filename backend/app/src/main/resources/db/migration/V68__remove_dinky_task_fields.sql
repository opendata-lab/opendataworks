UPDATE `data_task` SET `engine` = 'dolphin' WHERE `engine` = 'dinky';

ALTER TABLE `data_task`
    MODIFY COLUMN `engine` ENUM('dolphin') DEFAULT 'dolphin' COMMENT '执行引擎',
    DROP COLUMN `dinky_job_id`;
