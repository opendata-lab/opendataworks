package com.onedata.portal.controller;

import com.onedata.auth.annotation.RequireRole;
import com.onedata.auth.user.SysUser;
import com.onedata.portal.audit.AuditOperation;
import com.onedata.portal.dto.Result;
import com.onedata.portal.service.OperationAuditService;
import com.onedata.portal.service.PlatformUserManagementService;
import com.onedata.portal.service.PlatformUserManagementService.UserRequest;
import com.onedata.portal.service.ServiceAccountTokenService;
import com.onedata.portal.service.permission.SubjectAccessService;

import jakarta.servlet.http.HttpServletResponse;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/users")
@RequiredArgsConstructor
public class PlatformUserManagementController {
    private final PlatformUserManagementService service;
    private final ServiceAccountTokenService tokens;
    private final SubjectAccessService access;
    private final com.onedata.portal.service.McpToolAccessService mcpTools;

    @RequireRole("admin")
    @GetMapping
    public Result<List<SubjectAccessService.UserView>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) String accountType,
            @RequestParam(required = false) String spaceId) {
        return Result.success(access.listUsers(keyword, enabled, accountType, spaceId));
    }

    @RequireRole("admin")
    @GetMapping("/{id}/spaces")
    public Result<List<SubjectAccessService.Access>> spaces(@PathVariable Long id) {
        return Result.success(access.spaces(id));
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_ACCOUNT, action = "USER_CREATE", objectType = "ACCOUNT")
    @PostMapping
    public Result<SysUser> create(@RequestBody UserRequest body) {
        return Result.success(service.create(body));
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_ACCOUNT, action = "USER_UPDATE", objectType = "ACCOUNT")
    @PatchMapping("/{id}")
    public Result<SysUser> update(@PathVariable Long id, @RequestBody UserRequest body) {
        return Result.success(service.update(id, body));
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_ACCOUNT, action = "USER_RESET_PASSWORD", objectType = "ACCOUNT")
    @PostMapping("/{id}/reset-password")
    public Result<Void> resetPassword(@PathVariable Long id, @RequestBody UserRequest body) {
        service.resetPassword(id, body.getPassword());
        return Result.success();
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_ACCOUNT, action = "USER_DELETE", objectType = "ACCOUNT")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return Result.success();
    }

    @RequireRole("admin")
    @GetMapping("/{id}/tokens")
    public Result<List<com.onedata.portal.entity.ServiceAccountToken>> listTokens(
            @PathVariable Long id) {
        return Result.success(tokens.list(id));
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_ACCOUNT, action = "TOKEN_ISSUE", objectType = "ACCOUNT")
    @PostMapping("/{id}/tokens")
    public Result<Map<String, Object>> createToken(
            @PathVariable Long id,
            @RequestBody ServiceAccountTokenService.TokenRequest body,
            HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Pragma", "no-cache");
        return Result.success(tokens.create(id, body));
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_ACCOUNT, action = "TOKEN_REVOKE", objectType = "ACCOUNT")
    @DeleteMapping("/{id}/tokens/{tokenId}")
    public Result<Void> revokeToken(@PathVariable Long id, @PathVariable Long tokenId) {
        tokens.revoke(id, tokenId);
        return Result.success();
    }

    /** 服务账号可选的 MCP 工具清单（分组、只读/写），账号页「工具权限」抽屉用。 */
    @RequireRole("admin")
    @GetMapping("/mcp-tools")
    public Result<List<com.onedata.portal.service.McpToolAccessService.ToolInfo>> mcpToolCatalog() {
        return Result.success(mcpTools.catalog());
    }

    @RequireRole("admin")
    @GetMapping("/{id}/mcp-tools")
    public Result<com.onedata.portal.service.McpToolAccessService.Selection> getMcpTools(@PathVariable Long id) {
        return Result.success(mcpTools.get(id));
    }

    @RequireRole("admin")
    @AuditOperation(category = OperationAuditService.CAT_ACCOUNT, action = "MCP_TOOLS_UPDATE", objectType = "ACCOUNT")
    @PutMapping("/{id}/mcp-tools")
    public Result<com.onedata.portal.service.McpToolAccessService.Selection> saveMcpTools(
            @PathVariable Long id, @RequestBody com.onedata.portal.service.McpToolAccessService.Selection body) {
        return Result.success(mcpTools.save(id, body));
    }
}
