package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("backup_repository")
public class BackupRepository {
    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_READ_ONLY = "READ_ONLY";
    public static final String STATUS_RETIRED = "RETIRED";

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long clusterId;
    private Integer generation;
    private String repoName;
    private Long minioConfigId;
    private String bucket;
    private String basePath;
    private String status;
    private Long usedBytes;
    private LocalDateTime measuredAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
