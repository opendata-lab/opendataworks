package com.onedata.portal.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 独立部署的 DataAgent 后端连接配置，供门户后端在保存智能助手 ID 时校验存在性。
 */
@Data
@Component
@ConfigurationProperties(prefix = "odw.dataagent")
public class DataAgentProperties {

    public static final String DEFAULT_WEBSITE_ID = "opendataworks-portal";

    /** DataAgent 后端基础地址，例如 http://localhost:8900 或 http://dataagent-backend:8900 */
    private String baseUrl = "http://localhost:8900";

    /** 门户在 DataAgent「Widget 接入」中登记的站点标识 */
    private String websiteId = DEFAULT_WEBSITE_ID;

    /** 连接超时（秒） */
    private int connectTimeoutSeconds = 5;

    /** 读取超时（秒） */
    private int readTimeoutSeconds = 10;
}
