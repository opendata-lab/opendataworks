-- 空间删除先进入 14 天回收期（deleted_at），期满后清理开发内容并记 purged_at；空间行保留，历史记录仍能显示空间名。
-- 名称只在未删除的空间之间唯一：已删除空间保留原名，新空间可以同名。
ALTER TABLE space
    ADD COLUMN deleted_at DATETIME NULL,
    ADD COLUMN deleted_by VARCHAR(64) NULL,
    ADD COLUMN purged_at DATETIME NULL,
    -- 删除时停用的空间数据源 ID、下线的定时调度（JSON），恢复时据此重新启用数据源
    ADD COLUMN deleted_snapshot TEXT NULL;

ALTER TABLE space DROP INDEX name;
ALTER TABLE space
    ADD COLUMN active_name VARCHAR(100) GENERATED ALWAYS AS (IF(deleted_at IS NULL, name, NULL)) STORED,
    ADD UNIQUE KEY uk_space_active_name (active_name);
