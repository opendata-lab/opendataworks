-- V86: Doris 数据备份与按日恢复账表，并删除旧 schema_backup_config 表

CREATE TABLE IF NOT EXISTS backup_policy (
    id BIGINT NOT NULL PRIMARY KEY,
    minio_config_id BIGINT NULL,
    bucket VARCHAR(128) NULL,
    full_weekday TINYINT NOT NULL DEFAULT 7,
    full_time VARCHAR(5) NOT NULL DEFAULT '01:00',
    window_start VARCHAR(5) NOT NULL DEFAULT '01:00',
    window_end VARCHAR(5) NOT NULL DEFAULT '06:00',
    retention_weeks INT NOT NULL DEFAULT 2,
    cap_bytes BIGINT NOT NULL DEFAULT 0,
    used_bytes BIGINT NOT NULL DEFAULT 0,
    measured_at DATETIME NULL,
    warning_since DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台统一数据备份策略（单行 id=1）';

CREATE TABLE IF NOT EXISTS backup_repository (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    cluster_id BIGINT NOT NULL,
    repo_name VARCHAR(128) COLLATE utf8mb4_bin NOT NULL,
    minio_config_id BIGINT NOT NULL,
    bucket VARCHAR(128) NOT NULL,
    base_path VARCHAR(255) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    used_bytes BIGINT NOT NULL DEFAULT 0,
    measured_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_backup_repo_cluster_name (cluster_id, repo_name),
    KEY idx_backup_repo_cluster_status (cluster_id, status),
    KEY idx_backup_repo_minio (minio_config_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Doris 数据备份仓库账表';

CREATE TABLE IF NOT EXISTS backup_scope (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    cluster_id BIGINT NOT NULL,
    db_name VARCHAR(128) COLLATE utf8mb4_bin NOT NULL,
    mode VARCHAR(16) NOT NULL DEFAULT 'ALL',
    tables_json TEXT NULL,
    enabled TINYINT(1) NOT NULL DEFAULT 1,
    active_run_id BIGINT NULL,
    used_bytes BIGINT NOT NULL DEFAULT 0,
    disabled_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_backup_scope_cluster_db (cluster_id, db_name),
    KEY idx_backup_scope_enabled (enabled, cluster_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='计算源数据库备份范围配置';

CREATE TABLE IF NOT EXISTS backup_run (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    scope_id BIGINT NOT NULL,
    cluster_id BIGINT NOT NULL,
    db_name VARCHAR(128) COLLATE utf8mb4_bin NOT NULL,
    repo_id BIGINT NULL,
    biz_date DATE NOT NULL,
    run_type VARCHAR(16) NOT NULL,
    attempt INT NOT NULL DEFAULT 1,
    round_id BIGINT NULL,
    snapshot_name VARCHAR(128) COLLATE utf8mb4_bin NULL,
    backup_timestamp VARCHAR(64) NULL,
    doris_job_id BIGINT NULL,
    status VARCHAR(32) NOT NULL,
    step VARCHAR(32) NULL,
    trigger_type VARCHAR(16) NOT NULL DEFAULT 'AUTO',
    empty_run TINYINT(1) NOT NULL DEFAULT 0,
    started_at DATETIME NULL,
    finished_at DATETIME NULL,
    estimated_end_at DATETIME NULL,
    actual_bytes BIGINT NOT NULL DEFAULT 0,
    table_count INT NOT NULL DEFAULT 0,
    partition_count INT NOT NULL DEFAULT 0,
    error_message VARCHAR(1000) NULL,
    initiated_by VARCHAR(64) NULL,
    space_id BIGINT NULL,
    target_table VARCHAR(128) COLLATE utf8mb4_bin NULL,
    target_date DATE NULL,
    original_table_id BIGINT NULL,
    backup_table_name VARCHAR(128) COLLATE utf8mb4_bin NULL,
    chain_json TEXT NULL,
    chain_index INT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_backup_run_scope_date (scope_id, biz_date, run_type, attempt),
    KEY idx_backup_run_round (round_id),
    KEY idx_backup_run_status (status, run_type),
    KEY idx_backup_run_cluster_db (cluster_id, db_name, biz_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='数据备份与恢复运行记录';

CREATE TABLE IF NOT EXISTS backup_item (
    run_id BIGINT NOT NULL,
    table_name VARCHAR(128) COLLATE utf8mb4_bin NOT NULL,
    table_id BIGINT NULL,
    item_kind VARCHAR(16) NOT NULL,
    schema_hash VARCHAR(64) NULL,
    table_bytes BIGINT NOT NULL DEFAULT 0,
    included_bytes BIGINT NOT NULL DEFAULT 0,
    partition_count INT NOT NULL DEFAULT 0,
    partitions_json MEDIUMTEXT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (run_id, table_name),
    KEY idx_backup_item_table (table_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='备份运行表与分区清单';

CREATE TABLE IF NOT EXISTS backup_pause (
    run_id BIGINT NOT NULL,
    workflow_id BIGINT NOT NULL,
    dolphin_config_id BIGINT NULL,
    project_code BIGINT NULL,
    workflow_code BIGINT NULL,
    schedule_id BIGINT NULL,
    original_state VARCHAR(32) NULL,
    pause_state VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    resume_state VARCHAR(32) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (run_id, workflow_id),
    UNIQUE KEY uk_backup_pause_workflow (workflow_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='恢复期间工作流调度保护记录';

DROP TABLE IF EXISTS schema_backup_config;
