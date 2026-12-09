-- Replace doris_cluster.uk_cluster_host_port with an active-only unique index
-- over (source_type, fe_host, fe_port, endpoint_database_name), so soft-deleted
-- datasources do not block re-adding the same endpoint and multiple PostgreSQL
-- databases on one host:port can coexist.
ALTER TABLE `doris_cluster`
    DROP INDEX `uk_cluster_host_port`,
    ADD COLUMN `active_flag` TINYINT
        GENERATED ALWAYS AS (CASE WHEN `deleted` = 0 THEN 1 ELSE NULL END) VIRTUAL NULL
        COMMENT '活跃标记(deleted=0时为1,已删除为NULL),用于仅对未删除数据源生效的唯一索引',
    ADD COLUMN `endpoint_database_name` VARCHAR(255)
        GENERATED ALWAYS AS (
            CASE
                WHEN UPPER(TRIM(`source_type`)) = 'POSTGRESQL' THEN COALESCE(TRIM(`database_name`), '')
                ELSE ''
            END
        ) VIRTUAL NOT NULL
        COMMENT '参与唯一约束的规范化数据库名(仅区分连接数据库的引擎非空)';

ALTER TABLE `doris_cluster`
    ADD UNIQUE KEY `uk_doris_cluster_active_endpoint` (
        `source_type`,
        `fe_host`,
        `fe_port`,
        `endpoint_database_name`,
        `active_flag`
    );
