package com.onedata.portal.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 被截断的单元格元信息
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SqlQueryTruncatedCell {

    /**
     * 0-based 行索引（对应 SqlQueryResultSet.rows 中的下标）
     */
    private Integer row;

    /**
     * 唯一列键（对应 SqlQueryResultSet.columns 及 rows 中的键）
     */
    private String key;

    /**
     * 截断前的原始 UTF-8 字节长度
     */
    private Integer bytes;
}
