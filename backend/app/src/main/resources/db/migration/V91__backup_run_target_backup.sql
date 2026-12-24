-- 恢复按备份点（某一次成功备份）进行，不再按日期：记下目标备份的运行 ID 和它完成的时间，记录页显示「恢复到 某时某分 的备份」。
ALTER TABLE backup_run
    ADD COLUMN target_run_id BIGINT NULL AFTER target_date,
    ADD COLUMN target_backup_at DATETIME NULL AFTER target_run_id;
