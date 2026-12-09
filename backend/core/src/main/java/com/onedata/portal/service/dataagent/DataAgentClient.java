package com.onedata.portal.service.dataagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.config.DataAgentProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;

/**
 * 后端调用 DataAgent 查询单个助手的只读客户端。
 *
 * <p>调用 {@code GET {baseUrl}/api/v1/dataagent/agents/{agentId}}，沿用门户已有的 Widget 接入站点与当前门户用户名
 * （服务端调用不带 {@code Origin} 头），由 DataAgent 校验助手是否存在且可见。
 */
@Slf4j
@Component
public class DataAgentClient {

    public static final String HEADER_CLIENT = "X-DataAgent-Client";
    public static final String HEADER_WEBSITE_ID = "X-DataAgent-Website-Id";
    public static final String HEADER_USER_ID = "X-DataAgent-User-Id";
    public static final String CLIENT_WIDGET = "widget";

    private static final String AGENT_PATH_PREFIX = "/api/v1/dataagent/agents/";

    public enum LookupStatus {
        FOUND,
        NOT_FOUND,
        UNREACHABLE
    }

    public record AssistantLookupResult(LookupStatus status, String detail) {
        public static AssistantLookupResult found() {
            return new AssistantLookupResult(LookupStatus.FOUND, "");
        }

        public static AssistantLookupResult notFound() {
            return new AssistantLookupResult(LookupStatus.NOT_FOUND, "");
        }

        public static AssistantLookupResult unreachable(String detail) {
            return new AssistantLookupResult(LookupStatus.UNREACHABLE, detail == null ? "" : detail);
        }
    }

    private final DataAgentProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public DataAgentClient(
            DataAgentProperties properties,
            ObjectMapper objectMapper,
            @Qualifier("dataAgentRestClient") RestClient restClient) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.restClient = restClient;
    }

    public AssistantLookupResult lookupAssistant(String agentId, String operatorUsername) {
        String normalizedAgentId = agentId == null ? "" : agentId.trim();
        if (!StringUtils.hasText(normalizedAgentId) || hasInvalidPathCharacters(normalizedAgentId)) {
            return AssistantLookupResult.notFound();
        }

        String baseUrl = normalizeBaseUrl(properties.getBaseUrl());
        if (!StringUtils.hasText(baseUrl)) {
            return AssistantLookupResult.unreachable(
                    "未配置 DataAgent 服务地址，无法校验助手 ID（请配置 ODW_DATAAGENT_BASE_URL）");
        }

        String websiteId = properties.getWebsiteId() == null ? "" : properties.getWebsiteId().trim();
        if (!StringUtils.hasText(websiteId)) {
            return AssistantLookupResult.unreachable(
                    "未配置 DataAgent Widget 站点标识，无法校验助手 ID（请配置 ODW_DATAAGENT_WEBSITE_ID）");
        }

        String normalizedUsername = operatorUsername == null ? "" : operatorUsername.trim();
        if (!StringUtils.hasText(normalizedUsername)) {
            return AssistantLookupResult.unreachable("缺少当前登录用户身份，无法向 DataAgent 校验助手 ID");
        }

        URI uri = buildAgentUri(baseUrl, normalizedAgentId);
        if (uri == null) {
            return AssistantLookupResult.unreachable(
                    "DataAgent 服务地址配置无效，请检查 ODW_DATAAGENT_BASE_URL 配置");
        }

        try {
            ResponseEntity<String> response =
                    restClient
                            .get()
                            .uri(uri)
                            .header(HEADER_CLIENT, CLIENT_WIDGET)
                            .header(HEADER_WEBSITE_ID, websiteId)
                            .header(HEADER_USER_ID, normalizedUsername)
                            .retrieve()
                            .toEntity(String.class);

            return interpretSuccessBody(response.getBody(), normalizedAgentId);
        } catch (RestClientResponseException e) {
            return interpretErrorResponse(e, uri, normalizedAgentId);
        } catch (RestClientException e) {
            log.warn(
                    "Failed to reach DataAgent at {} while validating agentId={}: {}",
                    uri,
                    normalizedAgentId,
                    e.getMessage());
            return AssistantLookupResult.unreachable(
                    "无法连接 DataAgent 服务，请确认服务已启动并检查 ODW_DATAAGENT_BASE_URL 配置");
        }
    }

    private AssistantLookupResult interpretSuccessBody(String body, String expectedAgentId) {
        if (!StringUtils.hasText(body)) {
            return AssistantLookupResult.unreachable(
                    "DataAgent 返回了无效响应，请检查 ODW_DATAAGENT_BASE_URL 配置");
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            if (root == null || !root.isObject()) {
                return AssistantLookupResult.unreachable(
                        "DataAgent 返回了无效响应，请检查 ODW_DATAAGENT_BASE_URL 配置");
            }
            String returnedAgentId = root.path("agent_id").asText("").trim();
            if (!StringUtils.hasText(returnedAgentId)) {
                return AssistantLookupResult.unreachable(
                        "DataAgent 返回了无效响应，请检查 ODW_DATAAGENT_BASE_URL 配置");
            }
            return expectedAgentId.equals(returnedAgentId)
                    ? AssistantLookupResult.found()
                    : AssistantLookupResult.notFound();
        } catch (Exception e) {
            log.warn("Invalid JSON response from DataAgent while validating agentId={}: {}", expectedAgentId, e.getMessage());
            return AssistantLookupResult.unreachable(
                    "DataAgent 返回了无效响应，请检查 ODW_DATAAGENT_BASE_URL 配置");
        }
    }

    private AssistantLookupResult interpretErrorResponse(
            RestClientResponseException e, URI uri, String agentId) {
        int status = e.getStatusCode().value();
        String body = e.getResponseBodyAsString();
        String detail = extractDetail(body);

        if (status == 404) {
            if (!StringUtils.hasText(body) || "agent not found".equalsIgnoreCase(detail)) {
                return AssistantLookupResult.notFound();
            }
            log.warn("DataAgent returned unexpected 404 at {} (detail={})", uri, detail);
            return AssistantLookupResult.unreachable(
                    "无法访问 DataAgent 助手校验接口（HTTP 404），请检查 ODW_DATAAGENT_BASE_URL 配置");
        }

        if (status == 401 || status == 403) {
            log.warn("DataAgent rejected validation request for agentId={} with HTTP {} (detail={})", agentId, status, detail);
            String suffix = StringUtils.hasText(detail) ? "：" + detail : "";
            return AssistantLookupResult.unreachable(
                    "无法连接 DataAgent 校验助手 ID（HTTP " + status + suffix + "），请检查 DataAgent 的 Widget 接入站点配置");
        }

        log.warn("DataAgent returned HTTP {} while validating agentId={} (detail={})", status, agentId, detail);
        String suffix = StringUtils.hasText(detail) ? "：" + detail : "";
        return AssistantLookupResult.unreachable(
                "DataAgent 服务暂不可用（HTTP " + status + suffix + "），请稍后重试");
    }

    private String extractDetail(String body) {
        if (!StringUtils.hasText(body)) {
            return "";
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            if (root == null || !root.isObject()) {
                return "";
            }
            JsonNode detail = root.get("detail");
            if (detail == null || detail.isNull()) {
                return "";
            }
            if (detail.isTextual()) {
                return detail.asText("").trim();
            }
            if (detail.isObject()) {
                String message = detail.path("message").asText("").trim();
                if (StringUtils.hasText(message)) {
                    return message;
                }
                return detail.path("msg").asText("").trim();
            }
            return "";
        } catch (Exception ignored) {
            return "";
        }
    }

    private URI buildAgentUri(String baseUrl, String agentId) {
        try {
            URI uri =
                    UriComponentsBuilder.fromUriString(baseUrl)
                            .path(AGENT_PATH_PREFIX)
                            .pathSegment(agentId)
                            .build()
                            .encode()
                            .toUri();
            String scheme = uri.getScheme();
            if ((!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                    || !StringUtils.hasText(uri.getHost())) {
                return null;
            }
            return uri;
        } catch (IllegalArgumentException e) {
            log.warn("Invalid DataAgent baseUrl={} for agentId={}: {}", baseUrl, agentId, e.getMessage());
            return null;
        }
    }

    private static String normalizeBaseUrl(String raw) {
        String baseUrl = raw == null ? "" : raw.trim();
        while (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        return baseUrl;
    }

    private static boolean hasInvalidPathCharacters(String agentId) {
        if (".".equals(agentId) || "..".equals(agentId)) {
            return true;
        }
        for (int i = 0; i < agentId.length(); i++) {
            char ch = agentId.charAt(i);
            if (ch == '/' || ch == '\\' || ch == '?' || ch == '#' || Character.isISOControl(ch)) {
                return true;
            }
        }
        return false;
    }
}
