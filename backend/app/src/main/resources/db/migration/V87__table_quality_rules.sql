CREATE TABLE table_quality_rule (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    table_id BIGINT NOT NULL,
    rule_type VARCHAR(16) NOT NULL,
    strength VARCHAR(8) NOT NULL,
    params JSON NOT NULL,
    enabled TINYINT(1) NOT NULL DEFAULT 1,
    created_by VARCHAR(50),
    updated_by VARCHAR(50),
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    INDEX idx_quality_rule_table (table_id)
);

CREATE TABLE table_quality_result (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    rule_id BIGINT,
    table_id BIGINT NOT NULL,
    rule_type VARCHAR(16) NOT NULL,
    strength VARCHAR(8) NOT NULL,
    status VARCHAR(8) NOT NULL,
    actual_value VARCHAR(128),
    message VARCHAR(512),
    `trigger` VARCHAR(16) NOT NULL,
    workflow_id BIGINT,
    workflow_instance_id BIGINT,
    task_instance_id BIGINT,
    resolved_at DATETIME(6),
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX idx_quality_result_table (table_id, created_at),
    INDEX idx_quality_result_rule (rule_id, created_at),
    INDEX idx_quality_result_open (status, resolved_at)
);

CREATE TABLE workflow_quality_check_node (
    workflow_id BIGINT NOT NULL,
    table_id BIGINT NOT NULL,
    producer_task_id BIGINT NOT NULL,
    dolphin_task_code BIGINT NOT NULL,
    published_rule_hash VARCHAR(64),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (workflow_id, table_id)
);

CREATE TABLE cluster_health_setting (
    id BIGINT PRIMARY KEY,
    max_tablet_gb INT NOT NULL DEFAULT 10,
    small_partition_gb INT NOT NULL DEFAULT 1,
    large_unpartitioned_table_gb INT NOT NULL DEFAULT 200,
    slow_query_seconds INT NOT NULL DEFAULT 60
);

INSERT INTO table_quality_rule
    (id, table_id, rule_type, strength, params, enabled, created_by, updated_by, created_at, updated_at)
SELECT id, table_id, 'FRESHNESS', 'WEAK',
    JSON_OBJECT('mode', mode, 'loadedAtField', loaded_at_field, 'loadedAtQuery', loaded_at_query,
        'partitionFormat', partition_format, 'filterExpr', filter_expr,
        'warnAfterCount', warn_after_count, 'warnAfterPeriod', warn_after_period,
        'errorAfterCount', error_after_count, 'errorAfterPeriod', error_after_period),
    enabled, created_by, updated_by, COALESCE(created_at, CURRENT_TIMESTAMP), COALESCE(updated_at, CURRENT_TIMESTAMP)
FROM table_freshness_config;

INSERT INTO table_quality_result
    (id, rule_id, table_id, rule_type, strength, status, actual_value, message, `trigger`,
     workflow_id, workflow_instance_id, resolved_at, created_at)
SELECT f.id, q.id, f.table_id, 'FRESHNESS', 'WEAK',
    CASE f.status WHEN 'pass' THEN 'PASS' WHEN 'warn' THEN 'FAIL' WHEN 'error' THEN 'FAIL' ELSE 'ERROR' END,
    CAST(f.age_seconds AS CHAR), COALESCE(f.error_message, f.reason),
    CASE f.trigger_type WHEN 'workflow' THEN 'AFTER_RUN' WHEN 'schedule' THEN 'SCHEDULE'
        WHEN 'inspection' THEN 'INSPECTION' ELSE 'MANUAL' END,
    f.workflow_id, f.workflow_instance_id,
    CASE WHEN f.status IN ('warn', 'error') AND q.id IS NOT NULL THEN
        (SELECT MIN(COALESCE(p.created_at, CURRENT_TIMESTAMP)) FROM table_freshness_result p
         WHERE p.table_id = f.table_id AND p.status = 'pass'
           AND (p.created_at > f.created_at OR (p.created_at = f.created_at AND p.id > f.id))) END,
    COALESCE(f.created_at, CURRENT_TIMESTAMP)
FROM table_freshness_result f
-- 只挂到当时就存在的配置上；配置删除重建前的旧结果保留为无规则的历史，不进待处理
LEFT JOIN table_freshness_config c ON c.table_id = f.table_id
    AND (f.created_at IS NULL OR c.created_at IS NULL OR f.created_at >= c.created_at)
LEFT JOIN table_quality_rule q ON q.id = c.id;
