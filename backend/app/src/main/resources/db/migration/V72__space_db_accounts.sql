ALTER TABLE space_member_rel
    MODIFY subject_type ENUM('USER','SERVICE','ALL') NOT NULL,
    ADD CONSTRAINT chk_space_member_subject CHECK (
        (subject_type = 'ALL' AND subject_id = 0 AND role = 'VIEWER')
        OR (subject_type IN ('USER','SERVICE') AND subject_id > 0)
    );

UPDATE space_member_rel m JOIN space s ON s.id = m.space_id
SET m.role = 'VIEWER' WHERE s.is_default = 1;
INSERT INTO space_member_rel (space_id, subject_type, subject_id, role)
SELECT id, 'ALL', 0, 'VIEWER' FROM space WHERE is_default = 1;

-- Existing active datasources are queued for default-space import on startup (encrypted by Java cipher).
-- V67 and V69 stay physical.
CREATE TABLE space_datasource (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    space_id BIGINT NOT NULL,
    cluster_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    is_default TINYINT NOT NULL DEFAULT 0,
    default_key TINYINT GENERATED ALWAYS AS (NULLIF(is_default, 0)) STORED,
    status ENUM('active','inactive') NOT NULL DEFAULT 'active',
    connection_options TEXT,
    auto_sync TINYINT NOT NULL DEFAULT 1,
    sync_cron VARCHAR(100) DEFAULT '0 0 2 * * ?',
    last_sync_time DATETIME,
    ro_isolated TINYINT NOT NULL,
    UNIQUE KEY uk_space_source_endpoint (space_id, cluster_id),
    UNIQUE KEY uk_space_source_name (space_id, name),
    UNIQUE KEY uk_space_source_default (space_id, default_key),
    FOREIGN KEY (space_id) REFERENCES space(id),
    FOREIGN KEY (cluster_id) REFERENCES doris_cluster(id)
);

CREATE TABLE space_datasource_account (
    space_datasource_id BIGINT NOT NULL,
    role ENUM('ADMIN','DEVELOPER','VIEWER') NOT NULL,
    username VARCHAR(255) NOT NULL,
    host VARCHAR(255),
    password_cipher TEXT NOT NULL,
    PRIMARY KEY (space_datasource_id, role),
    FOREIGN KEY (space_datasource_id) REFERENCES space_datasource(id) ON DELETE CASCADE
);

CREATE TABLE space_datasource_import_pending (
    cluster_id BIGINT PRIMARY KEY
);
INSERT INTO space_datasource_import_pending (cluster_id)
SELECT id FROM doris_cluster
WHERE deleted = 0
  AND username IS NOT NULL AND TRIM(username) <> ''
  AND EXISTS (SELECT 1 FROM space WHERE is_default = 1);

ALTER TABLE data_query_history ADD space_id BIGINT,
    ADD INDEX idx_query_space_user_time (space_id, executed_by, executed_at);

-- Include soft-deleted endpoints and mappings without a verified identity.
CREATE TABLE legacy_managed_login (
    source_type VARCHAR(20) NOT NULL,
    fe_host VARCHAR(100) NOT NULL,
    fe_port INT NOT NULL,
    database_name VARCHAR(255),
    username VARCHAR(255) NOT NULL,
    host VARCHAR(255),
    status VARCHAR(24)
);
INSERT INTO legacy_managed_login (source_type, fe_host, fe_port, database_name, username, host, status)
SELECT c.source_type, c.fe_host, c.fe_port, c.database_name, a.username,
       CASE WHEN JSON_VALID(m.native_identity)
            THEN JSON_VALUE(m.native_identity, '$.host') END, m.status
FROM datasource_subject_account a
JOIN doris_cluster c ON c.id = a.source_id
LEFT JOIN datasource_access_member m ON m.source_id = a.source_id
    AND m.subject_type = a.subject_type AND m.subject_id = a.subject_id
WHERE a.managed = 1;

-- PR 2 retires the global connections and their readers. Clear credentials then
-- and drop in FK order: datasource_access_member_role, datasource_access_grant,
-- datasource_access_member, datasource_access_role, datasource_subject_account,
-- datasource_permission_manager. Retain datasource_permission_operation.
