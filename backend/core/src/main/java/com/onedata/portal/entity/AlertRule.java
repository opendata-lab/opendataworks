package com.onedata.portal.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import java.util.List;
import lombok.Data;

@Data
@TableName(value = "alert_rule", autoResultMap = true)
public class AlertRule {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long scopeId;
    private String defaultKey, name, rangeType, severity, intervalType;
    private Boolean enabled;
    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> categories;
    @TableField(typeHandler = IdList.class)
    private List<Long> objectIds;
    @TableField(typeHandler = IdList.class)
    private List<Long> ownerIds;
    @TableField(typeHandler = IdList.class)
    private List<Long> channelIds;
    @TableField(exist = false)
    private long triggered7d, suppressed7d;

    // MyBatis-Plus 3.5.5 只把 List.class 传给默认处理器，小 ID 会被读成 Integer。
    public static class IdList extends JacksonTypeHandler {
        public IdList() { super(Long[].class); }
        @Override protected Object parse(String value) { return List.of((Long[]) super.parse(value)); }
    }

    public String getKey() { return defaultKey == null ? String.valueOf(id) : defaultKey; }
    public String getRecipient() {
        if (scopeId == 0) return "平台管理员";
        return switch (categories.get(0)) {
            case "SCHEMA_CHANGED" -> "下游表负责人";
            case "METADATA", "SOURCE_SYNC" -> "空间管理员";
            case "QUALITY" -> "负责人，无有效负责人时通知可见的空间管理员";
            default -> "工作流负责人";
        };
    }
}
