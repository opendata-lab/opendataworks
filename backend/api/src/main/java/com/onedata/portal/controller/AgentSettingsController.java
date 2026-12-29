package com.onedata.portal.controller;

import static com.onedata.portal.audit.OperationAuditContext.enrich;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.auth.annotation.RequireAuth;
import com.onedata.auth.context.PrincipalContextHolder;
import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.dto.Result;
import com.onedata.portal.service.AgentSettingsService;
import com.onedata.portal.service.OperationAuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 智能助手设置。
 *
 * <p>两项：DataStudio「智能元数据」生成使用哪个助手，以及门户「智能问数」
 * （菜单页与悬浮窗）使用哪个助手。保存非空助手 ID 时由后端向 DataAgent 校验存在性，
 * 不存在或 DataAgent 不可达时返回 HTTP 400 并阻断保存。
 */
@RestController
@RequestMapping("/v1/settings/agent")
@RequiredArgsConstructor
public class AgentSettingsController {

    /** 智能元数据生成使用的助手 ID */
    static final String METADATA_AGENT_ID_KEY = AgentSettingsService.METADATA_AGENT_ID_KEY;

    /** 门户智能问数使用的助手 ID */
    static final String QUERY_AGENT_ID_KEY = AgentSettingsService.QUERY_AGENT_ID_KEY;

    private final AgentSettingsService agentSettingsService;

    @GetMapping
    public Result<Map<String, String>> getSettings() {
        return Result.success(agentSettingsService.getSettings());
    }

    @RequireAuth
    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_SETTINGS, action = "SETTINGS_UPDATE", objectType = "AGENT_SETTINGS")
    @PutMapping
    public Result<Map<String, String>> updateSettings(@RequestBody(required = false) Map<String, String> body) {
        enrich(h -> h.target(null, "智能助手"));
        var saved = agentSettingsService.updateSettings(body, PrincipalContextHolder.getCurrentUsername());
        enrich(h -> h.putSummary("metadataAgentId", saved.get("metadataAgentId"))
                .putSummary("queryAgentId", saved.get("queryAgentId")));
        return Result.success(saved);
    }
}
