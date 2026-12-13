package com.onedata.portal.dto;

import java.time.LocalDateTime;
import java.util.List;

/** 只读表详情。不要返回 DDL、审计用户或新鲜度查询 SQL。 */
public record TableDetailResponse(
        String dbName,
        String tableName,
        String tableComment,
        String owner,
        String layer,
        String businessDomain,
        String dataDomain,
        List<Field> fields,
        TableRelatedLineageResponse lineage,
        LocalDateTime maxLoadedAt,
        Long accessCount30d,
        boolean partialAccessStats) {
    public record Field(String fieldName, String fieldType, String fieldComment) {}
}
