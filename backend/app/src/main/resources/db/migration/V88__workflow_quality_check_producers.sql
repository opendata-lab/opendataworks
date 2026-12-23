ALTER TABLE workflow_quality_check_node
    DROP PRIMARY KEY,
    ADD PRIMARY KEY (workflow_id, table_id, producer_task_id),
    ADD UNIQUE INDEX uk_quality_check_task_code (dolphin_task_code);

CREATE TABLE workflow_quality_check_rule_set (
    dolphin_task_code BIGINT NOT NULL,
    rule_hash VARCHAR(64) NOT NULL,
    rules_json JSON NOT NULL,
    PRIMARY KEY (dolphin_task_code, rule_hash)
);

ALTER TABLE table_quality_result
    ADD INDEX idx_quality_result_node (workflow_id, workflow_instance_id, task_instance_id, `trigger`);

ALTER TABLE table_quality_result ADD COLUMN rule_label VARCHAR(255);
