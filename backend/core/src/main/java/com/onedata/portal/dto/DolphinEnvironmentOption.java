package com.onedata.portal.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import lombok.Data;

/**
 * DolphinScheduler 环境选项
 */
@Data
public class DolphinEnvironmentOption {

    private Long code;

    private String name;

    private List<String> workerGroups;

    /**
     * 十进制字符串形式的编码，供前端在编码超出 JavaScript 安全整数范围时无损回传。
     * 保留 {@link #code} 为数值类型，避免破坏既有调度 Environment 选择器。
     */
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public String getCodeStr() {
        return code == null ? null : Long.toString(code);
    }
}

