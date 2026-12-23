package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("backup_item")
public class BackupItem {
    public static final String KIND_WHOLE = "WHOLE";
    public static final String KIND_PARTITIONS = "PARTITIONS";
    public static final String KIND_ABSENT = "ABSENT";

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";

    private Long runId;
    private String tableName;
    private Long tableId;
    private String itemKind;
    private String schemaHash;
    private Long tableBytes;
    private Long includedBytes;
    private Integer partitionCount;
    private String partitionsJson;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
