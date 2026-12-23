-- V84: Doris 数据备份与按日恢复账表，并删除旧 schema_backup_config 表

CREATE TABLE IF NOT EXISTS backup_policy (
    id BIGINT NOT NULL PRIMARY KEY,
    minio_config_id BIGINT NULL COMMENT '关联 MinIO 环境配置 ID',
    bucket VARCHAR(128) NULL COMMENT 'MinIO bucket 名称（管理员手动创建）',
    full_weekday TINYINT NOT NULL DEFAULT 7 COMMENT '全量备份星期（ISO 1=周一..7=周日）',
    full_time VARCHAR(5) NOT NULL DEFAULT '01:00' COMMENT '全量备份时刻 HH:mm',
    window_start VARCHAR(5) NOT NULL DEFAULT '01:00' COMMENT '备份窗口开始 HH:mm',
    window_end VARCHAR(5) NOT NULL DEFAULT '06:00' COMMENT '备份窗口结束 HH:mm（允许跨零点）',
    retention_weeks INT NOT NULL DEFAULT 2 COMMENT '保留周数',
    cap_bytes BIGINT NOT NULL DEFAULT 0 COMMENT '平台总容量上限（字节）',
    used_bytes BIGINT NOT NULL DEFAULT 0 COMMENT '实测总已用（字节）',
    measured_at DATETIME NULL COMMENT '最近容量采样时间',
    warning_since DATETIME NULL COMMENT '首次达到 80% 预警线时间',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台统一数据备份策略（单行 id=1）';

CREATE TABLE IF NOT EXISTS backup_repository (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    cluster_id BIGINT NOT NULL COMMENT 'Doris 计算源 ID',
    generation INT NOT NULL DEFAULT 1 COMMENT '仓库代次（换存储递增）',
    repo_name VARCHAR(128) COLLATE utf8mb4_bin NOT NULL COMMENT 'Doris 仓库名',
    minio_config_id BIGINT NOT NULL COMMENT '关联 MinIO 环境配置 ID',
    bucket VARCHAR(128) NOT NULL COMMENT 'MinIO bucket',
    base_path VARCHAR(255) NOT NULL COMMENT '仓库在 bucket 下的前缀路径',
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / READ_ONLY / RETIRED',
    used_bytes BIGINT NOT NULL DEFAULT 0 COMMENT '实测前缀对象总字节数',
    measured_at DATETIME NULL COMMENT '最近容量采样时间',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_backup_repo_cluster_name (cluster_id, repo_name),
    KEY idx_backup_repo_cluster_status (cluster_id, status),
    KEY idx_backup_repo_minio (minio_config_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Doris 数据备份仓库账表';

CREATE TABLE IF NOT EXISTS backup_scope (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    cluster_id BIGINT NOT NULL COMMENT 'Doris 计算源 ID',
    db_name VARCHAR(128) COLLATE utf8mb4_bin NOT NULL COMMENT '数据库物理名（大小写敏感）',
    mode VARCHAR(16) NOT NULL DEFAULT 'ALL' COMMENT 'ALL / EXCLUDE / ONLY',
    tables_json TEXT NULL COMMENT '排除或指定表名列表 JSON',
    enabled TINYINT(1) NOT NULL DEFAULT 1 COMMENT '1=纳入自动备份，0=已移出（保留历史互斥）',
    active_run_id BIGINT NULL COMMENT '当前占用该库的运行 ID（BACKUP/RESTORE/RECOVER 互斥）',
    used_bytes BIGINT NOT NULL DEFAULT 0 COMMENT '该库留存快照实测字节数',
    disabled_at DATETIME NULL COMMENT '移出备份范围时间',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_backup_scope_cluster_db (cluster_id, db_name),
    KEY idx_backup_scope_enabled (enabled, cluster_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='计算源数据库备份范围配置';

CREATE TABLE IF NOT EXISTS backup_run (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    scope_id BIGINT NOT NULL COMMENT '关联 backup_scope.id',
    cluster_id BIGINT NOT NULL COMMENT 'Doris 计算源 ID',
    db_name VARCHAR(128) COLLATE utf8mb4_bin NOT NULL COMMENT '数据库物理名',
    repo_id BIGINT NULL COMMENT '关联 backup_repository.id',
    biz_date DATE NOT NULL COMMENT '业务日（以备份窗口开始日为准）',
    run_type VARCHAR(16) NOT NULL COMMENT 'FULL / DELTA / RESTORE / RECOVER',
    attempt INT NOT NULL DEFAULT 1 COMMENT '同日尝试序号',
    round_id BIGINT NULL COMMENT '所属轮号（该轮成功 FULL 的 run.id）',
    snapshot_name VARCHAR(128) COLLATE utf8mb4_bin NULL COMMENT 'Doris 快照名称',
    backup_timestamp VARCHAR(64) NULL COMMENT 'SHOW SNAPSHOT 返回的真实 Timestamp',
    doris_job_id BIGINT NULL COMMENT 'SHOW BACKUP / SHOW RESTORE 的 JobId',
    status VARCHAR(32) NOT NULL COMMENT 'PENDING / WAITING / RUNNING / SUCCESS / FAILED / SKIPPED / DELETING / EXPIRED / NEEDS_ATTENTION',
    step VARCHAR(32) NULL COMMENT '状态机步骤',
    trigger_type VARCHAR(16) NOT NULL DEFAULT 'AUTO' COMMENT 'AUTO / RETRY / MANUAL',
    empty_run TINYINT(1) NOT NULL DEFAULT 0 COMMENT '1=无变化空运行（未造快照）',
    started_at DATETIME NULL,
    finished_at DATETIME NULL,
    estimated_end_at DATETIME NULL,
    actual_bytes BIGINT NOT NULL DEFAULT 0 COMMENT '实测对象字节数',
    table_count INT NOT NULL DEFAULT 0 COMMENT '本次涉及表数',
    partition_count INT NOT NULL DEFAULT 0 COMMENT '本次涉及分区数',
    error_message VARCHAR(1000) NULL COMMENT '脱敏失败原因',
    initiated_by VARCHAR(64) NULL COMMENT '恢复/找回发起人',
    space_id BIGINT NULL COMMENT '恢复/找回所属空间 ID',
    target_table VARCHAR(128) COLLATE utf8mb4_bin NULL COMMENT '恢复目标表名',
    target_date DATE NULL COMMENT '恢复目标业务日',
    original_table_id BIGINT NULL COMMENT '恢复前原表物理 ID',
    backup_table_name VARCHAR(128) COLLATE utf8mb4_bin NULL COMMENT '原表保留名 t_bak_yyyyMMdd',
    chain_json TEXT NULL COMMENT '恢复快照链 JSON',
    chain_index INT NULL COMMENT '当前恢复链位置',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_backup_run_scope_date (scope_id, biz_date, run_type, attempt),
    KEY idx_backup_run_round (round_id),
    KEY idx_backup_run_status (status, run_type),
    KEY idx_backup_run_cluster_db (cluster_id, db_name, biz_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='数据备份与恢复运行记录';

CREATE TABLE IF NOT EXISTS backup_item (
    run_id BIGINT NOT NULL COMMENT '关联 backup_run.id',
    table_name VARCHAR(128) COLLATE utf8mb4_bin NOT NULL COMMENT '表物理名',
    table_id BIGINT NULL COMMENT '门户或源端表 ID',
    item_kind VARCHAR(16) NOT NULL COMMENT 'WHOLE / PARTITIONS / ABSENT',
    schema_hash VARCHAR(64) NULL COMMENT '剔除具体分区枚举后的表结构哈希',
    table_bytes BIGINT NOT NULL DEFAULT 0 COMMENT '当日整表单副本字节数',
    included_bytes BIGINT NOT NULL DEFAULT 0 COMMENT '本次入选备份的单副本字节数',
    partition_count INT NOT NULL DEFAULT 0 COMMENT '本次入选分区数',
    partitions_json MEDIUMTEXT NULL COMMENT '分区采样与入选明细 JSON',
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / SUCCESS / FAILED',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (run_id, table_name),
    KEY idx_backup_item_table (table_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='备份运行表与分区清单';

CREATE TABLE IF NOT EXISTS backup_pause (
    run_id BIGINT NOT NULL COMMENT '关联恢复 backup_run.id',
    workflow_id BIGINT NOT NULL COMMENT '被保护的工作流 ID',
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
