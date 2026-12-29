package com.onedata.portal.mcp;

import com.onedata.auth.context.*;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.audit.OperationAuditContext.RequestMeta;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.*;
import io.modelcontextprotocol.server.transport.WebMvcStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema;

import org.springframework.context.annotation.*;
import org.springframework.web.servlet.function.*;

import java.util.*;

@Configuration
public class McpServerConfiguration {
    @Bean
    public RouterFunction<ServerResponse> mcpRoutes(
            McpToolSchemaRegistry schemas, McpToolHandlers handlers,
            com.onedata.portal.service.McpToolAccessService toolAccess) {
        Map<String, McpSchema.Tool> published = new LinkedHashMap<>();
        // Both concrete paths reach the same handlers without POST redirects.
        RouterFunction<ServerResponse> routes = null;
        for (String path : List.of("/mcp", "/mcp/")) {
            var transport =
                    WebMvcStatelessServerTransport.builder()
                            .messageEndpoint(path)
                            .contextExtractor(
                                    request -> {
                                        CurrentPrincipal principal =
                                                (CurrentPrincipal)
                                                        request.servletRequest()
                                                                .getAttribute(
                                                                        CurrentPrincipal.class
                                                                                .getName());
                                        RequestMeta auditMeta =
                                                (RequestMeta)
                                                        request.servletRequest()
                                                                .getAttribute(
                                                                        OperationAuditContext
                                                                                .REQUEST_META_ATTR);
                                        Map<String, Object> ctx = new HashMap<>();
                                        if (principal != null) ctx.put("principal", principal);
                                        if (auditMeta != null) ctx.put("auditMeta", auditMeta);
                                        return McpTransportContext.create(ctx);
                                    })
                            .build();
            var server = McpServer.sync(transport).serverInfo("opendataworks", "2.4.0");
            for (var definition : schemas.tools()) {
                String name = definition.path("name").asText();
                boolean read = definition.path("readOnly").asBoolean();
                var tool =
                        McpSchema.Tool.builder()
                                .name(name)
                                .title(definition.path("title").asText())
                                .description(definition.path("description").asText())
                                .inputSchema(
                                        McpJsonDefaults.getMapper(),
                                        definition.get("inputSchema").toString())
                                .annotations(
                                        new McpSchema.ToolAnnotations(
                                                name,
                                                read,
                                                definition.path("destructive").asBoolean(),
                                                read,
                                                true,
                                                false))
                                .build();
                published.put(name, tool);
                server.toolCall(
                        tool,
                        (context, request) -> {
                            CurrentPrincipal principal = (CurrentPrincipal) context.get("principal");
                            RequestMeta meta = (RequestMeta) context.get("auditMeta");
                            RequestMeta prev = OperationAuditContext.requestMeta();
                            if (meta != null) OperationAuditContext.setRequestMeta(meta);
                            try {
                                return PrincipalContextHolder.runWith(
                                        principal,
                                        () -> {
                                            // HTTP 过滤器已经挡过一次，这里再兜底，防止绕过过滤器的调用
                                            if (!toolAccess.allows(principal, name)) {
                                                handlers.recordDeniedWriteTool(
                                                        name,
                                                        JSON.valueToTree(request.arguments()),
                                                        principal,
                                                        meta != null ? meta : OperationAuditContext.requestMeta(),
                                                        "TOOL_NOT_GRANTED",
                                                        null,
                                                        null);
                                                throw new com.onedata.auth.exception.ForbiddenException(notGranted(name));
                                            }
                                            return handlers.call(name, request.arguments());
                                        });
                            } finally {
                                OperationAuditContext.setRequestMeta(prev);
                            }
                        });
            }
            server.build();
            var transportRoutes =
                    transport
                            .getRouterFunction()
                            .andRoute(
                                    RequestPredicates.DELETE(path),
                                    request -> ServerResponse.status(405).build());
            routes = routes == null ? transportRoutes : routes.and(transportRoutes);
        }
        return routes.filter((request, next) -> {
            if (request.method() != org.springframework.http.HttpMethod.POST) return next.handle(request);
            byte[] body = request.body(byte[].class);
            var principal = (CurrentPrincipal) request.servletRequest().getAttribute(CurrentPrincipal.class.getName());
            var rpc = readQuietly(body);
            if (rpc != null && "tools/list".equals(rpc.path("method").asText())) {
                // 工具列表只返回这个服务账号开通的工具（null = 全部，交给 SDK 原样返回）
                Set<String> allowed = toolAccess.allowedTools(principal);
                if (allowed != null) {
                    var tools = published.values().stream().filter(t -> allowed.contains(t.name())).toList();
                    var response = new McpSchema.JSONRPCResponse(McpSchema.JSONRPC_VERSION,
                            JSON.convertValue(rpc.get("id"), Object.class), new McpSchema.ListToolsResult(tools, null), null);
                    return ServerResponse.ok().contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .body(McpJsonDefaults.getMapper().writeValueAsString(response));
                }
            }
            RequestMeta auditMeta = (RequestMeta) request.servletRequest()
                    .getAttribute(OperationAuditContext.REQUEST_META_ATTR);
            if (auditMeta == null) auditMeta = OperationAuditContext.requestMeta();
            if (rpc != null && "tools/call".equals(rpc.path("method").asText())) {
                String name = rpc.path("params").path("name").asText();
                if (!toolAccess.allows(principal, name)) {
                    handlers.recordDeniedWriteTool(
                            name, rpc.path("params").path("arguments"), principal, auditMeta,
                            "TOOL_NOT_GRANTED", null, null);
                    return ServerResponse.status(403).body(Map.of("message", notGranted(name)));
                }
            }
            try {
                handlers.checkSpace(body, principal, auditMeta);
            } catch (com.onedata.auth.exception.ForbiddenException denied) {
                return ServerResponse.status(403).body(Map.of("message", denied.getMessage()));
            }
            return next.handle(ServerRequest.from(request).body(body).build());
        });
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    static String notGranted(String tool) {
        return "该服务账号未开通工具 " + tool + "，请联系平台管理员在「账号管理 → 服务账号 → 工具权限」开通";
    }

    private static com.fasterxml.jackson.databind.JsonNode readQuietly(byte[] body) {
        try {
            return body == null || body.length == 0 ? null : JSON.readTree(body);
        } catch (java.io.IOException e) {
            return null; // 格式错误交给 SDK 返回标准报错
        }
    }
}
