package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("backup_scope")
public class BackupScope {
    public static final String MODE_ALL = "ALL";
    public static final String MODE_EXCLUDE = "EXCLUDE";
    public static final String MODE_ONLY = "ONLY";

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long clusterId;
    private String dbName;
    private String mode;
    private String tablesJson;
    private Boolean enabled;
    private Long activeRunId;
    private Long usedBytes;
    private LocalDateTime disabledAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
