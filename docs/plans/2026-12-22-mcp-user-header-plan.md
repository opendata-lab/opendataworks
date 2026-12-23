# MCP 调用用户头修正实施计划

请求约定和验证场景见[设计](../design/2026-12-22-mcp-user-header-design.md)。

1. 修改 `backend/app` 的 `HttpAuthenticationFilter`。从 `X-Agent-User-Name` 提取用户名并校验单值，缺省时使用服务账号。沿用 `CurrentPrincipal` 将上报的智能体 ID 交给查询历史。
2. 修改 `backend/core` 的 `McpUserProvisioner`。建号时使用用户名作为昵称，保留已有账号检查、精确匹配和重复键后的重读。
3. 更新 `HttpAuthenticationFilterTest`、`McpSpaceHttpTest` 和 `OAuthUserProvisionerTest` 中的 MCP 建号用例。覆盖 DataAgent 用户名、服务账号回落、非法或重复用户名头，以及管理员用户名仍按普通用户处理。
4. 更新部署说明、运行手册、权限手册、站点架构、两个 Skill、发送这些头的 smoke 脚本和 Unreleased 更新记录。

## 2026-12-22 后续：移除 X-Agent-User-Id

过滤器忽略旧 ID 头，查询历史保留原列供读取旧记录。测试覆盖只带旧 ID 时的服务账号执行，以及新查询审计中的空上报用户 ID。

## 验证

```sh
backend/mvnw -o -f backend/pom.xml -pl app -am test \
  -Dtest='HttpAuthenticationFilterTest,McpSpaceHttpTest,OAuthUserProvisionerTest,DataQueryServiceTest' \
  -Dsurefire.failIfNoSpecifiedTests=false
backend/mvnw -o -f backend/pom.xml -q compile
```

本次验证使用离线测试。真实 HTTP smoke 脚本留给具备运行环境的验收。

## 发布与回退

随常规后端版本发布，同步导入更新过的 Skill。现有 DataAgent 可直接使用修正后的接口。回退时恢复前一版后端和配套说明，无数据库迁移需要回退。
