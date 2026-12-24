-- 弱规则的检查时机：产出任务成功后检查（原有行为，默认开），和/或每天定时检查（HH:mm）。
-- space_id 记录保存规则时所在的空间，定时检查用这个空间的账号查数、按它发通知；旧规则为空时取产出工作流的空间。
ALTER TABLE table_quality_rule
    ADD COLUMN check_after_run TINYINT(1) NOT NULL DEFAULT 1 AFTER enabled,
    ADD COLUMN check_daily_at VARCHAR(5) NULL AFTER check_after_run,
    ADD COLUMN space_id BIGINT NULL AFTER check_daily_at;
