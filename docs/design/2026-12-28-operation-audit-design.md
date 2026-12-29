# 操作审计设计

2026-12-28 · [实施计划](../plans/2026-12-28-operation-audit-plan.md)

管理员要从一个地方回答三个问题。谁以什么身份操作了哪个对象，操作有没有成功，哪些值变了。审计覆盖门户和内置 MCP 发起的下列命令，以及回收站到期清理。列表可查近 180 天，导出的文件也留下记录。

## 现状与取舍

- [V55__users_and_datasource_roles.sql](../../backend/app/src/main/resources/db/migration/V55__users_and_datasource_roles.sql) 的 `platform_user_operation` 和 [PlatformUserManagementService.java](../../backend/core/src/main/java/com/onedata/portal/service/PlatformUserManagementService.java) 只覆盖部分账号操作。V80 的消息按收件人组织，成员变更缺操作人。[WorkflowPublishService.java](../../backend/core/src/main/java/com/onedata/portal/service/WorkflowPublishService.java#L176) 在事务中使用 `request.operator`，失败可随事务回滚。保留原有业务记录，另写统一事件，不回填历史。
- [DataQueryController.java](../../backend/api/src/main/java/com/onedata/portal/controller/DataQueryController.java#L80) 经 [DataExportService.java](../../backend/core/src/main/java/com/onedata/portal/service/DataExportService.java#L81) 支持提交现有结果（ROWS）和只读重查（RERUN）。两者都返回 `ExportMetadata`。查询历史不能证明文件已写出。
- [DataTableService.java](../../backend/core/src/main/java/com/onedata/portal/service/DataTableService.java#L727) 把原名保存在 `originTableName`，物理表改名，清理后不能再依赖表记录。按操作时的名称检索，避免对象删除或重名影响调查。
- 不记录普通查询、预览、只读 SQL、字段剖析、直连数据库操作。不采集请求或响应原文，不接外部日志系统。

## 一次操作对应一个结果

新增 core `OperationAuditService`。在已认证的命令入口建立一次记录，业务层只补充白名单字段。HTTP 在角色及空间校验前识别受审计命令，使用请求属性传递上下文，在 [AuthorizationAspect.java](../../backend/core/src/main/java/com/onedata/auth/aspect/AuthorizationAspect.java) 和空间校验的拒绝出口、业务返回或异常处理处完成。MCP 和定时任务显式传入上下文。相同调用只允许完成一次，内层服务不再写第二条。

1. 以 [CurrentPrincipal.java](../../backend/core/src/main/java/com/onedata/auth/context/CurrentPrincipal.java) 和 `PrincipalContextHolder` 为准。会话取登录人。服务令牌取 `callerServiceAccountId` 对应账号，若主体为 USER，再记解析后的 `subjectId` 和用户名，显示“服务账号 代 用户”。代办用户名由调用方声明并经平台解析，不能证明用户本人登录。忽略 body 的 `operator` 及自报 ID。仅显式系统任务可写“系统”。请求 ID 由服务端生成，IP 经受信代理时取转发的客户端地址，否则取对端地址，系统任务留空。
2. [McpServerConfiguration.java](../../backend/mcp-server/src/main/java/com/onedata/portal/mcp/McpServerConfiguration.java#L63) 的 HTTP 工具授权、空间预检和 SDK 工具授权都有提前拒绝出口。按工具注册信息识别写工具，在拦截点记录拒绝，放行后由 [McpToolHandlers.java](../../backend/mcp-server/src/main/java/com/onedata/portal/mcp/McpToolHandlers.java#L80) 在异常转为工具结果前记录。复用同一请求 ID，记录工具名和业务动作。没有验证对象归属时只记安全 ID，无法验证空间的拒绝仅平台可见，不能按任意入参向别的空间写记录。
3. 在事务代理外取得最终结果。业务提交且返回成功才记 `SUCCESS`，显式失败结果（含 HTTP 200 下的 `Result.fail` 及发布记录 `failed`）、异常或回滚记 `FAILED`，权限拒绝记 `DENIED`。有外层事务时在完成回调处理提交或回滚。以独立事务追加，失败不覆盖业务响应，日志只报请求 ID 和错误码。此方式允许进程在提交与追加间退出时丢失记录，不保证原子交付。
4. 导出以服务端写流完成为准，断流记失败，不推断客户端下载结果。异步备份恢复记提交动作、受理状态和运行 ID，最终恢复状态仍查备份记录。清理按表记，`purgeIfDue` 返回 false 的跳过项不记。自动清理从同表最近一次成功软删事件取得原空间，不能确认时记平台级，不猜测当前所属空间。

## 动作与允许保存的内容

| 类别 | 入口和动作 | 摘要 |
| --- | --- | --- |
| 导出 | `POST /v1/data-query/export`、审计导出 | 模式、格式、实际导出行数、行截断、单元格截断数、表或 SQL 摘要。失败显示安全原因，不把未知行数写成 0 |
| 删表与恢复 | 表目录删除、`soft-delete`、`restore`、`purge-now`、[DataTableAutoPurgeTask.java](../../backend/core/src/main/java/com/onedata/portal/scheduled/DataTableAutoPurgeTask.java)、`SpaceBackupController` 恢复 | 原库表名、去向、恢复名、立即或到期清理、保留期。清理前取快照 |
| 成员与角色、空间管理 | `SpaceAccessService.saveMember/removeMember`、`SpaceProjectService.create`、`SpaceLifecycleService` 改名、删除、恢复 | 成员、角色前后值，空间 ID 与名称前后值 |
| 数据源与计算源 | `SpaceDatasourceService`、`ComputeSourceService` 增删改 | 名称、引擎、主机和端口变更。凭据只写“凭据已变更”，不保存连接串、选项或密文 |
| 工作流发布与上下线 | `/v1/workflows/{id}/publish` 的 deploy、online、offline，工作流删除 | 工作流名、版本、动作、结果码。MCP 其他写工具按对象归类，含建改表、任务、流程、调度写入及启停。[批量生成节点](2026-12-28-batch-sync-wizard-design.md)按本空间工作流相关操作记数量和生成的任务 ID |
| 账号、令牌与工具权限 | [PlatformUserManagementController.java](../../backend/api/src/main/java/com/onedata/portal/controller/PlatformUserManagementController.java)、`ServiceAccountTokenService`、`McpToolAccessService` | 用户与服务账号增改删、重置密码、签发撤销、V94 工具授权范围和数量变化，不存令牌值 |
| 平台设置 | 调度引擎、MinIO、回收站、助手、备份设置及[告警配置](2026-12-28-alert-channels-design.md) | 设置名和可公开的开关、天数、绑定名称等。空间告警规则带所属空间 |

ROWS 的 [SqlExportRequest.java](../../backend/core/src/main/java/com/onedata/portal/dto/SqlExportRequest.java) 没有可靠的源表或语句，`targetTable` 是 INSERT 目的地。由 [exportRequest.js](../../frontend/src/views/datastudio/components/exportRequest.js) 随 ROWS 补可选 `sourceTable` 或当前执行语句 `sql`，只作申报上下文，后端不执行。能核对的源表按可见元数据取名，否则用 SQL 解析器提取可见表标识生成 `SELECT … FROM …`，无可验证来源标“来源未提供”，禁用原文截取。RERUN 从实际语句生成同格式摘要。ROWS 截断指本次写文件，不推断上游结果是否完整。只保存固定原因码和安全译文，不存异常文本、参数值或任何结果行。

## 存储与读取

基线 [V94__service_account_mcp_tools.sql](../../backend/app/src/main/resources/db/migration/V94__service_account_mcp_tools.sql)。新增 `V95__operation_audit.sql`，单表 `operation_audit`，无业务外键。

| 字段组 | MySQL 约定 |
| --- | --- |
| 标识 | `id BIGINT` 主键、`request_id VARCHAR(64)`、`occurred_at DATETIME(6)`。对外 ID 为字符串 |
| 主体 | `actor_type`（USER/SERVICE/SYSTEM）、`actor_id/name`、可空 `on_behalf_id/name`、`source`（PORTAL/MCP/SYSTEM）、`tool_name`、`ip` |
| 范围 | 可空 `space_id/name`、`category/action`、`object_type/id/name`，对象 ID 按字符串保存，名称为操作时快照 |
| 结果 | `result`、`reason_code`、`changes JSON`（白名单项、之前、之后）、`summary JSON`（按上表限定） |

索引 `(occurred_at,id)`、`(space_id,occurred_at,id)`、`(actor_id,occurred_at)`、`(request_id)`。每天按同一时钟分批删除早于 now − 180 天的行。所有读取独立施加时间下界，清理延迟不扩大可见窗口。清理审计表本身不产生递归事件。

## API 与原型 audit

共用 [ConfigurationManagement.vue](../../frontend/src/views/settings/ConfigurationManagement.vue) 下的操作审计组件。[navigation.js](../../frontend/src/router/navigation.js) 登记平台设置 `tab=audit` 和空间设置 `tab=space-audit`。以真实权限选入口，去掉原型演示身份切换。

- 平台 `/v1/operation-audits` 要求平台管理员。空间 `/v1/spaces/{spaceId}/operation-audits` 要求该空间有效 ADMIN，强制按路径过滤。两者仅登录用户可读。角色变化后重新校验，跨域详情同不存在。空间视图无空间列、空间筛选或导出。
- `GET` 集合支持 `from,to`（左闭右开，默认近 7 天，快捷 24 小时、30/180 天及自定义）、`actor,category,result,source,q`（对象原名或请求 ID）、平台专用 `spaceId`（含平台级选项）、`quick=all|bad|mine`、`page`。按时间和 ID 倒序，每页 20 条。返回 `items,total,counts{all,bad,mine}`，计数在权限和普通筛选后、快捷过滤前计算。bad 含失败和被拒绝，mine 匹配本人或代本人执行。
- 表格显示时间、操作人及代办、来源及工具、空间、动作、对象和结果。点行 `GET /{id}` 打开右侧抽屉，补事件 ID 复制、请求 ID、IP、失败或拒绝原因、变更对比和可展开的脱敏 JSON。已清理对象保留原名并标“已不存在”，不要求当前对象仍可加载。
- 仅平台 `POST /export` 接受同一筛选及 `format=CSV|JSON`。确认框默认 CSV，显示范围、命中数及 50,000 条上限，超限提示缩小范围，后端重查并在写出前拒绝超限。导出同一脱敏投影，CSV 正确转义并防公式执行。完成后记录本次审计导出，刷新列表。
