package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("backup_policy")
public class BackupPolicy {
    public static final Long SINGLETON_ID = 1L;

    @TableId(type = IdType.INPUT)
    private Long id;
    private Long minioConfigId;
    private String bucket;
    private Integer fullWeekday;
    private String fullTime;
    private String windowStart;
    private String windowEnd;
    private Integer retentionWeeks;
    private Long capBytes;
    private Long usedBytes;
    private LocalDateTime measuredAt;
    private LocalDateTime warningSince;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
