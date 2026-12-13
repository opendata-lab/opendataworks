package com.onedata.portal.dto;

import java.util.List;

/** 注释仅在命中时返回。 */
public record TableSearchResult(
        Long tableId, Long clusterId, String clusterName, String dbName, String tableName,
        String layer, String owner, boolean tableNameHit, String tableComment, List<Field> fields) {

    public record Field(String fieldName, boolean fieldNameHit, String fieldComment) {}

    /** SQL 候选行，须经表、列可见性校验后才能组装为搜索结果。 */
    public record Candidate(
            Long tableId, Long clusterId, String clusterName, String dbName, String tableName,
            String layer, String owner, boolean tableNameHit, String tableComment,
            String fieldName, boolean fieldNameHit, String fieldComment) {}
}
