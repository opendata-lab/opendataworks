-- 保留每个指纹下 ID 最大的待处理问题。HEX 使名称按字节比较，与 Java 指纹一致。
DELETE FROM inspection_issue
WHERE id IN (
    SELECT id
    FROM (
        SELECT id, ROW_NUMBER() OVER (
            PARTITION BY issue_type,
                         COALESCE(cluster_id, 0),
                         HEX(COALESCE(TRIM(db_name), '')),
                         resource_type,
                         CASE WHEN resource_id IS NOT NULL THEN CONCAT('id:', resource_id)
                              ELSE CONCAT('name:', HEX(COALESCE(TRIM(resource_name), ''))) END,
                         CASE WHEN issue_type = 'doris_node_resources' AND issue_description LIKE '%磁盘%' THEN 'disk'
                              WHEN issue_type = 'doris_node_resources' AND issue_description LIKE '%内存%' THEN 'memory'
                              ELSE '' END
            ORDER BY id DESC
        ) AS duplicate_rank
        FROM inspection_issue
        WHERE status IN ('open', 'acknowledged')
    ) AS ranked
    WHERE duplicate_rank > 1
);

CREATE INDEX idx_inspection_issue_type_status ON inspection_issue (issue_type, status);
