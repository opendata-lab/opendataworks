-- 巡检下线（质量 PR 4）：功能已拆到表质量规则、数据总览清理候选与计算源集群健康。
-- 旧记录不迁移（2026-12-23 用户确认）。inspection_issue 外键指向 inspection_record，先删它。
DROP TABLE IF EXISTS inspection_issue;
DROP TABLE IF EXISTS inspection_record;
DROP TABLE IF EXISTS inspection_rule;
