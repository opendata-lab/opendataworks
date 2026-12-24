package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("space")
public class Space {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private Boolean isDefault;
    private Long dolphinConfigId;
    private String projectName;
    @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = com.fasterxml.jackson.databind.ser.std.ToStringSerializer.class)
    private Long projectCode;
    /** 删除进入回收期的时间；为空表示未删除。 */
    private java.time.LocalDateTime deletedAt;
    private String deletedBy;
    /** 回收期满后清理完成的时间。 */
    private java.time.LocalDateTime purgedAt;
    /** 删除时停用的数据源和下线的调度（JSON），恢复时用。 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String deletedSnapshot;
}
