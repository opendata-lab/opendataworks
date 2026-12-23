# MCP 智能体空间范围实施计划

[设计](../design/2026-12-22-mcp-agent-space-scope-design.md)

## 实现

1. 在后端 `SpaceAccessService` 计算用户空间与调用服务账号显式空间的交集，有效角色取 VIEWER、DEVELOPER、ADMIN 中的较低者。用户显式角色优先于「所有用户」。
2. 让 `odw_list_my_spaces` 从同一授权结果返回现有字段。核对表、任务和工作流读写经现有空间检查，数据源按有效角色选账号。
3. 更新用户与数据权限手册、待办和变更记录。门户会话和省略用户名头的服务调用沿用原授权路径。

## 验收

| 用例 | 输入与预期结果 |
| --- | --- |
| U1 按库选助手 | 张三有销售与财务权限。两枚令牌分别只列自己的空间，对另一空间的 `odw_search_tables` 和 `odw_query_readonly` 返回 403。 |
| U2 用户权限上限 | 李四只有销售权限，使用财务令牌得到空列表，应拒绝财务调用。销售 ADMIN 张三经销售 VIEWER 令牌使用空间只读数据库账号，表、任务、工作流写操作被拒。 |
| U2b 所有用户 | 财务启用「所有用户」后，财务令牌可代普通用户读取，销售令牌被拒。 |
| U3 Widget | 内网嵌入入口复用 U1、U2 的 ODW 授权验证。 |
| U4 个人客户端 | DataAgent 远程 MCP 入口复用 U1、U2 的 ODW 授权验证。 |
| U5 新用户 | 经财务令牌访问开放财务空间自动建号，查询历史记录新用户。私有时先建号再 403，加入后成功。销售令牌始终无法代表新用户访问财务。 |
| 服务账号回归 | 省略用户名头时，列表和调用都只按服务账号显式成员关系执行。 |

部署规模为管理员配置 2–5 个助手、数十位内网用户每天使用（网页、Widget 或个人客户端）。用单元测试覆盖交集、角色和数据库账号，用 MockMvc 覆盖 `/api/mcp` 与 `/api/mcp/`。先用 Maven Wrapper 离线跑聚焦测试，再离线跑全后端套件和编译。

## 上线与回退

销售与财务使用不同空间，各自的只读数据库账号只读取对应数据库。每个助手拥有独立 ODW 服务账号，以 VIEWER 加入对应空间并持有独立服务令牌。DataAgent 给每个助手配置一条 MCP 记录，使用同一 ODW URL 和各自的令牌。部署前补齐现有助手所需的服务账号成员关系。回退可恢复前一版 ODW 代码，回退后委托调用按旧版用户授权规则执行。

本次范围不含签名身份、令牌绑定字段或界面、独立智能体对象。后端与测试各预计 200–300 行。

## 同类产品

配置的数据范围与用户权限共同约束访问。[Snowflake Restricted Caller’s Rights](https://docs.snowflake.com/en/developer-guide/restricted-callers-rights)、[Databricks Genie](https://docs.databricks.com/aws/en/genie-agents/set-up)、[Fabric data agent](https://learn.microsoft.com/en-us/fabric/data-science/data-agent-sharing)
