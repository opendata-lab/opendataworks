# MCP 调用用户头修正

## 现状

DataAgent 发送 `X-Agent-User-Id: 3`（DataAgent 整数账号 ID）、`X-Agent-User-Name: zhangsan`（登录名）和 `X-Agent-Id: agent_sales`。OpenDataWorks 2.0 把 `3` 当作用户名查找或建号，导致已有空间成员 `zhangsan` 无法按本人权限访问空间。

## 请求处理

- 保留 `/api/mcp` 和 `/api/mcp/` 的服务账号 Token 认证。认证通过后，读取单个 `X-Agent-User-Name`，去掉首尾空白，再按 `UserProvisioningSupport.isValidUsername` 校验。重复头、非法用户名和仅提供 `X-Agent-User-Id` 的请求返回 400，错误消息指向 `X-Agent-User-Name`。
- 按该用户名精确匹配 ODW 账号（SSO 的 `preferred_username`），并按本人空间角色执行。查无账号时创建普通用户，昵称取用户名。停用、删除或同名服务账号仍返回 403。经 MCP 委托的用户按平台普通用户处理。
- 两个用户头均缺省时使用服务账号自身的空间成员关系。`X-Agent-User-Id` 和 `X-Agent-Id` 随查询分别写入 `reported_user_id` 和 `reported_agent_id`，供审计使用。

## 使用场景与验证

| 场景 | 验证 |
| --- | --- |
| 内网 DataAgent 用户每次调用 MCP 时传一个登录名和一个整数账号 ID。 | 在 `/mcp` 和 `/mcp/` 发送 `Id=3`、`Name=zhangsan`，使用 `zhangsan` 的空间成员关系，审计字段中的上报用户 ID 为 `3`。 |
| 内网集成按计划用单个服务账号调用 MCP，两个用户头均缺省。 | 仅携带服务令牌，调用服务账号已加入的空间成功，访问仅有「所有用户」的空间返回 403。 |
| 调用方配置错误时，一次请求只带 ID，或发送非法或重复的用户名头。 | 调用 MCP 返回 400，消息包含 `X-Agent-User-Name`，请求停止在认证过滤器。 |

## 兼容性

DataAgent 是唯一已知调用方，其现有请求符合新约定。曾在 `X-Agent-User-Name` 填写显示名的调用方需改传 ODW 登录名，格式不符的显示名返回 400。本次修正新请求的身份解析，数据库沿用现有审计列。

预计代码与测试约 `+150/-60` 行，文档约 120 行。实施步骤见[实施计划](../plans/2026-12-22-mcp-user-header-plan.md)。
