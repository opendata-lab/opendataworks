# MCP 调用用户头修正

## 现状

此前 DataAgent 发送 `X-Agent-User-Id: 3`（DataAgent 整数账号 ID）、`X-Agent-User-Name: zhangsan`（登录名）和 `X-Agent-Id: agent_sales`。OpenDataWorks 2.0 把 `3` 当作用户名查找或建号，导致已有空间成员 `zhangsan` 无法按本人权限访问空间。

## 2026-12-22 后续：移除 X-Agent-User-Id

DataAgent 在 opendataagent #222 移除整数账号 ID 头，OpenDataWorks 忽略该头。查询历史保留可空的 `reported_user_id` 列供读取旧记录。

## 请求处理

- 保留 `/api/mcp` 和 `/api/mcp/` 的服务账号 Token 认证。认证通过后，读取单个 `X-Agent-User-Name`，去掉首尾空白，再按 `UserProvisioningSupport.isValidUsername` 校验。用户名头重复或非法时返回 400，错误消息指向 `X-Agent-User-Name`。
- 按该用户名精确匹配 ODW 账号（SSO 的 `preferred_username`），并按本人空间角色执行。查无账号时创建普通用户，昵称取用户名。停用、删除或同名服务账号仍返回 403。经 MCP 委托的用户按平台普通用户处理。
- 缺省 `X-Agent-User-Name` 时使用服务账号自身的显式空间成员关系。`X-Agent-Id` 随查询写入 `reported_agent_id`，新查询的 `reported_user_id` 留空。

## 使用场景与验证

| 场景 | 验证 |
| --- | --- |
| 内网 DataAgent 用户每次调用 MCP 时传一个登录名。 | 在 `/api/mcp` 和 `/api/mcp/` 发送 `X-Agent-User-Name: zhangsan`，使用 `zhangsan` 的空间成员关系，查询历史的上报用户 ID 留空。 |
| 内网集成按计划用单个服务账号调用 MCP，缺省用户名头。 | 服务令牌加旧 `X-Agent-User-Id` 或单独使用服务令牌，均可访问服务账号已显式加入的空间。访问仅有「所有用户」的空间返回 403。 |
| 调用方配置错误时，一次请求发送非法或重复的用户名头。 | 调用 MCP 返回 400，消息包含 `X-Agent-User-Name`，请求停止在认证过滤器。 |

## 兼容性

DataAgent 是唯一已知调用方，其现有请求符合新约定。曾在 `X-Agent-User-Name` 填写显示名的调用方需改传 ODW 登录名，格式不符的显示名返回 400。本次修正新请求的身份解析，数据库沿用现有审计列。

预计代码与测试约 `+150/-60` 行，文档约 120 行。实施步骤见[实施计划](../plans/2026-12-22-mcp-user-header-plan.md)。
