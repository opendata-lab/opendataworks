package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** 统一操作审计事件记录。 */
@Data
@TableName("operation_audit")
public class OperationAudit {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long actorId, onBehalfId, spaceId;
    private LocalDateTime occurredAt;
    private String requestId, actorType, actorName, onBehalfName, source, toolName, ip, spaceName,
            category, action, objectType, objectId, objectName, result, reasonCode, changes, summary;
}
