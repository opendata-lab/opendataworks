package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;



@Data
@TableName("dolphin_config")
public class DolphinConfig {
    @TableId(type = IdType.AUTO)
    private Long id;

    private String configName;

    private String url;

    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String token;

    private String projectName;

    private String projectCode;

    private String tenantCode;

    private String workerGroup;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long seatunnelEnvironmentCode;

    @TableField(exist = false)
    @JsonIgnore
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private boolean seatunnelEnvironmentCodeSpecified;

    private String executionType;

    private String description;

    private Boolean isActive;

    private Integer isDefault;

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private Boolean testOk;

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private LocalDateTime testedAt;

    @TableField(fill = com.baomidou.mybatisplus.annotation.FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = com.baomidou.mybatisplus.annotation.FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;

    public void setSeatunnelEnvironmentCode(Long seatunnelEnvironmentCode) {
        this.seatunnelEnvironmentCode = seatunnelEnvironmentCode;
        this.seatunnelEnvironmentCodeSpecified = true;
    }
}
