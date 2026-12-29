package com.onedata.portal.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import lombok.Data;

import java.util.List;
import java.util.Map;

/** Data Studio 查询结果导出请求 */
@Data
public class SqlExportRequest {

    /** 数据源 / 集群 ID */
    private Long clusterId;

    /** 数据库 / Schema 名称 */
    private String database;

    /** 导出格式：CSV / XLSX / SQL */
    private String format;

    /** 导出模式：ROWS / RERUN */
    private String mode;

    /** ROWS 可选申报来源 db.table，不作为 INSERT 目的地。 */
    private String sourceTable;

    /** RERUN 必填的只读重查语句；ROWS 仅作申报来源，不执行。 */
    private String sql;

    /** RERUN 模式最大导出行数（不超过 10000，默认 10000） */
    private Integer limit;

    /** ROWS 模式列唯一键列表（旧调用回退字段） */
    private List<String> columns;

    /** ROWS 模式列元数据列表（包含 key / label / typeName） */
    private List<SqlQueryColumnMeta> columnMeta;

    /** ROWS 模式数据行（最多 5000 行，按唯一键组织；解析期流式限流） */
    @JsonDeserialize(using = BoundedRowsDeserializer.class)
    private List<Map<String, Object>> rows;

    /** SQL INSERT 模式的目标表名（必填，支持 table / db.table） */
    private String targetTable;

    /** CSV 是否包含表头（默认 true） */
    private Boolean includeHeader;

    /** CSV 是否写入 UTF-8 BOM（默认 true） */
    private Boolean bom;

    /** 期望下载的文件名（不含或含扩展名均可，可选） */
    private String fileName;
}
