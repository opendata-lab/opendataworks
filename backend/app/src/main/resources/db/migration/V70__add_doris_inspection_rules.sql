-- Add Doris table/query/metadata inspection rules (disabled by default, following V22)
INSERT INTO inspection_rule (rule_code, rule_name, rule_type, severity, description, rule_config, enabled)
VALUES
('UNPARTITIONED_LARGE_TABLE_CHECK', '无分区大表检查', 'unpartitioned_large_table', 'high',
 '检查超过阈值大小（默认 50 GB）且未配置分区的表',
 '{"maxSizeGb": 50}', 0),
('MISSING_RETENTION_POLICY_CHECK', '表过期策略检查', 'missing_retention_policy', 'medium',
 '检查日志、明细类表是否配置动态分区或自动分区保留期',
 '{"targetTableModels": ["DUPLICATE"], "targetLayers": ["ODS", "DWD"], "nameKeywords": ["log", "event", "detail", "trace", "audit"]}', 0),
('SLOW_LARGE_QUERY_CHECK', '慢查询和大查询检查', 'slow_large_query', 'high',
 '基于 Doris 审计日志检查慢查询（默认 >30s）和大扫描查询（默认 >1亿行 或 >50GB）',
 '{"maxDurationSeconds": 30, "maxScanRows": 100000000, "maxScanGb": 50, "lookbackHours": 24, "maxIssuesPerCluster": 50}', 0),
('ZOMBIE_TABLES_CHECK', '僵尸表检查', 'zombie_tables', 'medium',
 '基于审计访问统计检查长期无读写（默认 60 天告警、90 天高危）的在用表',
 '{"inactiveDays": 60, "highSeverityDays": 90}', 0),
('COLUMN_COMMENT_CHECK', '列注释检查', 'column_comment', 'low',
 '检查表字段是否缺少注释说明',
 '{"minMissingCount": 1, "maxMissingRatio": 0.0}', 0)
ON DUPLICATE KEY UPDATE
    rule_name = VALUES(rule_name),
    rule_type = VALUES(rule_type),
    severity = VALUES(severity),
    description = VALUES(description),
    rule_config = VALUES(rule_config);
