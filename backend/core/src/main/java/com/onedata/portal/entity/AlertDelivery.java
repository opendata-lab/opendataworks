package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.onedata.portal.dto.portal.AlertModels.Message;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("alert_delivery")
public class AlertDelivery {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long scopeId, channelId, objectId, summaryId, resendOf, elapsedMs;
    private String channelName, category, objectName, status;
    @JsonIgnore private String ruleIds, intervalKey, occurrenceKey, messageJson;
    private LocalDateTime occurredAt, sentAt;
    private int attempts;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime nextAttemptAt;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer httpStatus, businessCode;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String reason;
    @TableField(exist = false)
    private Message message;
    @TableField(exist = false)
    private String url;
}
