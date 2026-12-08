package com.onedata.portal.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * SQL 查询结果列元数据
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SqlQueryColumnMeta {

    /**
     * 唯一列键（与 SqlQueryResultSet.columns 及 rows 中的键一致）
     */
    private String key;

    /**
     * 原始列标签（来自 ResultSetMetaData.getColumnLabel，用于表头显示）
     */
    private String label;

    /**
     * 列类型名称（来自 ResultSetMetaData.getColumnTypeName）
     */
    private String typeName;
}
