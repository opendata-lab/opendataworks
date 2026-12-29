package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Getter;
import lombok.Setter;

@Getter @Setter
@TableName("alert_channel")
public class AlertChannel {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name, type;
    private Boolean enabled, allSpaces;
    private String spaceIds;
    @JsonIgnore private String targetCipher, targetFingerprint;
    private Boolean secretConfigured, headersConfigured;
}
