package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("notification_preference")
public class NotificationPreference {
    private Long userId;
    private String category;
    private Boolean enabled;
}
