CREATE TABLE notification_event (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    category VARCHAR(32) NOT NULL COMMENT 'RUN_FAILED/QUALITY/SOURCE_SYNC/METADATA/RO_ISOLATION/MEMBERSHIP/BACKUP',
    object_type VARCHAR(32) NOT NULL COMMENT 'RUN/ISSUE/SPACE_SOURCE/COMPUTE_SOURCE/SPACE',
    object_id BIGINT NOT NULL,
    space_id BIGINT NULL,
    occurrence_key VARCHAR(255) NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    detail_code VARCHAR(64) NULL COMMENT '成员变更码等轻量上下文',
    history_id BIGINT NULL COMMENT '元数据采集首条异常历史ID',
    UNIQUE KEY uk_notification_event_occurrence (occurrence_key),
    KEY idx_notification_event_occurred (occurred_at, id),
    KEY idx_notification_event_history (history_id),
    KEY idx_notification_event_category_obj (category, object_type, object_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='站内消息事件';

CREATE TABLE notification_recipient_rel (
    event_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    read_at DATETIME(6) NULL,
    PRIMARY KEY (event_id, user_id),
    KEY idx_notification_recipient_user_read (user_id, read_at, event_id),
    CONSTRAINT fk_notification_recipient_event FOREIGN KEY (event_id)
        REFERENCES notification_event(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='站内消息收件关系';

CREATE TABLE notification_preference (
    user_id BIGINT NOT NULL,
    category VARCHAR(32) NOT NULL,
    enabled TINYINT(1) NOT NULL DEFAULT 1,
    PRIMARY KEY (user_id, category)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='个人通知偏好设置';

ALTER TABLE inspection_rule
    ADD COLUMN owner_user_id BIGINT NULL COMMENT '责任人用户ID' AFTER created_by,
    ADD INDEX idx_inspection_rule_owner (owner_user_id);

-- 用创建人回填存量巡检规则责任人；创建人已停用或非普通用户时留空
UPDATE inspection_rule r
JOIN sys_user u
  ON u.username = TRIM(r.created_by)
 AND u.account_type = 'USER'
 AND u.enabled = 1
 AND COALESCE(u.deleted, 0) = 0
SET r.owner_user_id = u.id,
    r.updated_time = r.updated_time
WHERE r.owner_user_id IS NULL
  AND r.created_by IS NOT NULL
  AND TRIM(r.created_by) <> '';

ALTER TABLE inspection_issue
    ADD COLUMN rule_id BIGINT NULL COMMENT '巡检规则ID' AFTER record_id,
    ADD INDEX idx_inspection_issue_rule (rule_id);

ALTER TABLE space_datasource
    ADD COLUMN ro_unisolated_since DATETIME(6) NULL COMMENT '本轮只读未隔离起点',
    ADD COLUMN sync_failed_since DATETIME(6) NULL COMMENT '本轮调度同步失败起点';

-- 存量未隔离空间源初始化同一固定起点，供启动时按业务键幂等补发一次通知
SET @v80_ro_unisolated_baseline = CURRENT_TIMESTAMP(6);
UPDATE space_datasource
SET ro_unisolated_since = @v80_ro_unisolated_baseline
WHERE ro_isolated = 0
  AND ro_unisolated_since IS NULL;
