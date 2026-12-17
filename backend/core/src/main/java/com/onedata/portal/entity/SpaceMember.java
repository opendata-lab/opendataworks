package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("space_member_rel")
public class SpaceMember {
    public static final String ALL = "ALL";
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long spaceId;
    private String subjectType;
    private Long subjectId;
    private String role;
}
