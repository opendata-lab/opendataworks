ALTER TABLE notification_event ADD COLUMN context_json JSON NULL;

CREATE TABLE alert_channel (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    type VARCHAR(16) NOT NULL COMMENT 'FEISHU / WEBHOOK',
    enabled TINYINT(1) NOT NULL,
    all_spaces TINYINT(1) NOT NULL,
    space_ids JSON NOT NULL,
    target_cipher MEDIUMTEXT CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '加密的地址、签名密钥及请求头',
    target_fingerprint CHAR(64) NOT NULL,
    secret_configured TINYINT(1) NOT NULL,
    headers_configured TINYINT(1) NOT NULL,
    UNIQUE KEY uk_alert_channel_target (target_fingerprint)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE alert_rule (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    scope_id BIGINT NOT NULL COMMENT '0 平台，其余为空间 ID',
    default_key VARCHAR(64) NULL COMMENT '自定义规则为空',
    name VARCHAR(128) NOT NULL,
    categories JSON NOT NULL,
    range_type VARCHAR(32) NOT NULL,
    object_ids JSON NULL,
    owner_ids JSON NULL,
    severity VARCHAR(16) NULL,
    channel_ids JSON NOT NULL,
    interval_type VARCHAR(32) NOT NULL,
    enabled TINYINT(1) NOT NULL,
    UNIQUE KEY uk_alert_rule_default (scope_id, default_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE alert_delivery (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    scope_id BIGINT NOT NULL,
    occurrence_key VARCHAR(255) NOT NULL,
    channel_id BIGINT NOT NULL,
    channel_name VARCHAR(128) NOT NULL,
    rule_ids JSON NOT NULL,
    category VARCHAR(32) NOT NULL,
    object_id BIGINT NULL,
    object_name VARCHAR(255) NULL,
    interval_key VARCHAR(255) NULL,
    message_json JSON NULL COMMENT '安全消息快照',
    status VARCHAR(32) NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NULL,
    sent_at DATETIME(6) NULL,
    http_status INT NULL,
    business_code INT NULL,
    elapsed_ms BIGINT NULL,
    reason VARCHAR(255) NULL,
    summary_id BIGINT NULL,
    resend_of BIGINT NULL,
    UNIQUE KEY uk_alert_delivery_event_channel (occurrence_key, channel_id),
    KEY idx_alert_delivery_scope (scope_id, occurred_at, id),
    KEY idx_alert_delivery_channel (channel_id, occurred_at, id),
    KEY idx_alert_delivery_due (status, next_attempt_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
