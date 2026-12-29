package com.onedata.portal.service;

import static com.onedata.portal.audit.OperationAuditContext.enrich;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 服务账号的 MCP 工具权限：平台管理员给每个服务账号勾选能用的工具，默认全部。
 * 和空间角色无关；调用时仍按调用者在对应空间的角色校验，这里只决定能看到和调用哪些工具。
 */
@Service
@RequiredArgsConstructor
public class McpToolAccessService {
    /** 其他工具都要先用它拿空间 ID，始终开通。 */
    public static final String ALWAYS = "odw_list_my_spaces";

    private final SysUserMapper users;
    private final ObjectMapper mapper;

    public record ToolInfo(String name, String title, String description, String group, boolean readOnly, boolean locked) {}

    private volatile List<ToolInfo> catalog;

    /** MCP 发布的工具清单，读同一份 mcp/tools.json（由 mcp-server 模块打进 classpath）。 */
    public List<ToolInfo> catalog() {
        if (catalog == null) {
            try (var in = new org.springframework.core.io.ClassPathResource("mcp/tools.json").getInputStream()) {
                List<ToolInfo> tools = new ArrayList<>();
                for (var t : mapper.readTree(in)) {
                    String name = t.path("name").asText();
                    tools.add(new ToolInfo(name, t.path("title").asText(), t.path("description").asText(),
                            t.path("group").asText(), t.path("readOnly").asBoolean(), ALWAYS.equals(name)));
                }
                catalog = List.copyOf(tools);
            } catch (java.io.IOException e) {
                throw new IllegalStateException("读取 MCP 工具清单失败", e);
            }
        }
        return catalog;
    }

    /** all=true 表示全部工具（含以后新增的）；否则只能用 tools 里的。 */
    public record Selection(boolean all, List<String> tools) {}

    /** 发起调用的服务账号：代用户调用时是 Token 所属的服务账号，不是被代理的用户。 */
    public static Long serviceAccountOf(CurrentPrincipal principal) {
        if (principal == null) return null;
        if (principal.getCallerServiceAccountId() != null) return principal.getCallerServiceAccountId();
        return principal.getAccountType() == CurrentPrincipal.AccountType.SERVICE ? principal.getSubjectId() : null;
    }

    /** 能用的工具；null 表示全部。非服务账号（理论上不会走到 MCP）也返回 null，不额外限制。 */
    public Set<String> allowedTools(CurrentPrincipal principal) {
        Long account = serviceAccountOf(principal);
        if (account == null) return null;
        SysUser user = users.selectById(account);
        // Token 校验已保证账号存在且启用；这里查不到时不额外限制
        if (user == null || user.getMcpTools() == null) return null;
        return new LinkedHashSet<>(get(account).tools());
    }

    public boolean allows(CurrentPrincipal principal, String tool) {
        Set<String> allowed = allowedTools(principal);
        return allowed == null || allowed.contains(tool);
    }

    public Selection get(Long serviceAccountId) {
        return selectionOf(requireServiceAccount(serviceAccountId));
    }

    private Selection selectionOf(SysUser user) {
        if (user.getMcpTools() == null) return new Selection(true, List.of());
        try {
            List<String> tools = new ArrayList<>(mapper.readValue(user.getMcpTools(), new TypeReference<List<String>>() {}));
            if (!tools.contains(ALWAYS)) tools.add(0, ALWAYS);
            return new Selection(false, tools);
        } catch (Exception e) {
            // 存储内容损坏时按最小权限处理，只留必需的那个工具
            return new Selection(false, List.of(ALWAYS));
        }
    }

    public Selection save(Long serviceAccountId, Selection selection) {
        return save(serviceAccountId, selection, catalog().stream().map(ToolInfo::name).toList());
    }

    /** known = 当前所有工具名，用来拒绝拼错或已下线的工具名。 */
    public Selection save(Long serviceAccountId, Selection selection, Collection<String> known) {
        SysUser user = requireServiceAccount(serviceAccountId);
        PlatformUserManagementService.auditAccount(user);
        String value = null;
        if (!selection.all()) {
            LinkedHashSet<String> tools = new LinkedHashSet<>();
            tools.add(ALWAYS);
            for (String tool : selection.tools() == null ? List.<String>of() : selection.tools()) {
                if (!known.contains(tool)) throw new IllegalArgumentException("未知工具: " + tool);
                tools.add(tool);
            }
            try {
                value = mapper.writeValueAsString(tools);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        users.update(null, new LambdaUpdateWrapper<SysUser>().eq(SysUser::getId, serviceAccountId).set(SysUser::getMcpTools, value));
        var saved = selection.all() ? new Selection(true, List.of()) : new Selection(false, List.copyOf(parse(value)));
        enrich(h -> {
            var before = selectionOf(user);
            h.addChange("toolScope", before.all() ? "ALL" : "SELECTED", saved.all() ? "ALL" : "SELECTED")
                    .addChange("toolCount", String.valueOf(before.all() ? known.size() : before.tools().size()),
                            String.valueOf(saved.all() ? known.size() : saved.tools().size()));
        });
        return saved;
    }

    private List<String> parse(String json) {
        try {
            return mapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private SysUser requireServiceAccount(Long id) {
        SysUser user = id == null ? null : users.selectById(id);
        if (user == null || !user.isServiceAccount()) throw new IllegalArgumentException("服务账号不存在");
        return user;
    }
}
