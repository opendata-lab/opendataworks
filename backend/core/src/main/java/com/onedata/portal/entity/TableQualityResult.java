package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import java.time.LocalDateTime;
import lombok.Data;

@Data
public class TableQualityResult {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long ruleId;
    private Long tableId;
    private String ruleType;
    private String ruleLabel;
    private String strength;
    private String status;
    private String actualValue;
    private String message;
    @TableField("`trigger`")
    private String trigger;
    private Long workflowId;
    private Long workflowInstanceId;
    private Long taskInstanceId;
    private LocalDateTime resolvedAt;
    private LocalDateTime createdAt;
}
