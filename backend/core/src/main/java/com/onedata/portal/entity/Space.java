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
}
