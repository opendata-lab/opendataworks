ALTER TABLE doris_cluster
    ADD COLUMN test_ok TINYINT(1) NULL COMMENT '最近一次已保存连接测试结果',
    ADD COLUMN tested_at DATETIME(6) NULL COMMENT '最近一次已保存连接测试时间';

ALTER TABLE dolphin_config
    ADD COLUMN test_ok TINYINT(1) NULL COMMENT '最近一次已保存连接测试结果',
    ADD COLUMN tested_at DATETIME(6) NULL COMMENT '最近一次已保存连接测试时间';
