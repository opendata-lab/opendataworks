package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

@Data
@TableName("notification_event")
public class NotificationEvent {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String category;
    private String objectType;
    private Long objectId;
    private Long spaceId;
    private String occurrenceKey;
    private LocalDateTime occurredAt;
    private String detailCode;
    private Long historyId;
    private String contextJson;
}
