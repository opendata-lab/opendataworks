-- 恢复每一步提交 RESTORE 的时间，按应用时钟写入。
-- 判断「提交后多久仍看不到 Doris 作业」不能用 updated_at：它由 MySQL 按会话时区生成，与应用时区不一致时会差出整小时。
ALTER TABLE backup_run ADD COLUMN step_submitted_at DATETIME NULL AFTER chain_index;
