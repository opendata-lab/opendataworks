package com.onedata.portal.service;

import com.onedata.portal.config.DataAgentProperties;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.service.dataagent.DataAgentClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 智能助手设置读写与保存期校验。
 *
 * <p>保存非空助手 ID 前由后端向 DataAgent 校验一次，不存在或 DataAgent 不可达时均抛出 {@link BusinessException}
 * 阻断保存；空串表示回退为「未配置」，直接落库而不调用 DataAgent。
 */
@Service
@RequiredArgsConstructor
public class AgentSettingsService {

    /** 智能元数据生成使用的助手 ID */
    public static final String METADATA_AGENT_ID_KEY = "metadata.agent_id";

    private static final String METADATA_AGENT_ID_DESC = "智能元数据生成使用的助手 ID";

    /** 门户智能问数使用的助手 ID */
    public static final String QUERY_AGENT_ID_KEY = "query.agent_id";

    private static final String QUERY_AGENT_ID_DESC = "门户智能问数使用的助手 ID";

    private static final String FIELD_QUERY_AGENT_ID = "queryAgentId";
    private static final String FIELD_METADATA_AGENT_ID = "metadataAgentId";
    private static final String FIELD_WIDGET_SITE_ID = "widgetSiteId";

    private final SysConfigService sysConfigService;
    private final DataAgentClient dataAgentClient;
    private final DataAgentProperties dataAgentProperties;

    public Map<String, String> getSettings() {
        Map<String, String> payload = new HashMap<>();
        payload.put(FIELD_METADATA_AGENT_ID, sysConfigService.get(METADATA_AGENT_ID_KEY));
        payload.put(FIELD_QUERY_AGENT_ID, sysConfigService.get(QUERY_AGENT_ID_KEY));
        payload.put(FIELD_WIDGET_SITE_ID, normalizeValue(dataAgentProperties.getWebsiteId()));
        return payload;
    }

    public Map<String, String> updateSettings(Map<String, String> body, String operatorUsername) {
        if (body == null || body.isEmpty()) {
            return getSettings();
        }

        Map<String, String> updates = new LinkedHashMap<>();
        if (body.containsKey(FIELD_QUERY_AGENT_ID)) {
            updates.put(FIELD_QUERY_AGENT_ID, normalizeValue(body.get(FIELD_QUERY_AGENT_ID)));
        }
        if (body.containsKey(FIELD_METADATA_AGENT_ID)) {
            updates.put(FIELD_METADATA_AGENT_ID, normalizeValue(body.get(FIELD_METADATA_AGENT_ID)));
        }

        // 先对所有非空且去重后的助手 ID 完成校验，再写入 sys_config，避免部分落库
        Set<String> idsToValidate = new LinkedHashSet<>();
        for (String value : updates.values()) {
            if (StringUtils.hasText(value)) {
                idsToValidate.add(value);
            }
        }
        for (String agentId : idsToValidate) {
            validateAssistantExists(agentId, operatorUsername);
        }

        if (updates.containsKey(FIELD_METADATA_AGENT_ID)) {
            sysConfigService.set(
                    METADATA_AGENT_ID_KEY, updates.get(FIELD_METADATA_AGENT_ID), METADATA_AGENT_ID_DESC);
        }
        if (updates.containsKey(FIELD_QUERY_AGENT_ID)) {
            sysConfigService.set(
                    QUERY_AGENT_ID_KEY, updates.get(FIELD_QUERY_AGENT_ID), QUERY_AGENT_ID_DESC);
        }
        return getSettings();
    }

    private void validateAssistantExists(String agentId, String operatorUsername) {
        DataAgentClient.AssistantLookupResult result =
                dataAgentClient.lookupAssistant(agentId, operatorUsername);
        if (result == null) {
            throw new BusinessException("无法连接 DataAgent 服务，请确认服务已启动并检查 ODW_DATAAGENT_BASE_URL 配置");
        }
        switch (result.status()) {
            case FOUND -> {
                // valid
            }
            case NOT_FOUND -> throw new BusinessException("助手 ID 不存在：" + agentId);
            case UNREACHABLE -> {
                String message =
                        StringUtils.hasText(result.detail())
                                ? result.detail()
                                : "无法连接 DataAgent 服务，请确认服务已启动并检查 ODW_DATAAGENT_BASE_URL 配置";
                throw new BusinessException(message);
            }
        }
    }

    private static String normalizeValue(String raw) {
        return raw == null ? "" : raw.trim();
    }
}
