# 操作审计实施计划

2026-12-28 · [设计](../design/2026-12-28-operation-audit-design.md)

## 合并顺序

估算为新增或修改行数，不含文档。每个 PR 自带所列测试、接口说明和对应的 [权限手册](../handbook/features/users-and-data-permissions.md) 更新。按依赖合并，前一项不依赖后一项，无开关或双写过渡。

| PR | 可独立验收的范围 | 生产 / 测试 | 依赖 |
| --- | --- | ---: | --- |
| A1 审计存储与查询 | V95、单次写入、角色变更实例、查询和清理 | 390 / 90 | V94 |
| A2 导出与管理操作 | Studio 导出、空间、源、账号与平台设置 | 395 / 100 | A1 |
| A3 工作流与表操作 | 发布、MCP 写操作、回收站和恢复 | 410 / 110 | A1 |
| A4 管理中心审计 | 两级入口、详情、筛选和 CSV/JSON 导出 | 350 / 90 | A1 |

合计约 1,935 行。A2–A4 可分别接入 A1。告警与向导使用 A1 的显式记录接口，分别在自己的 PR 注册动作和脱敏字段。同步权限改动独立合并，A3 的拒绝测试直接模拟权限拒绝，合并后再用实际权限复核。

## 实施与验收

- **A1** 在 `backend/app/src/main/resources/db/migration` 增加 V95。core 增加 `OperationAudit`、`OperationAuditMapper`、`OperationAuditService`、每日清理任务，api 增加 `OperationAuditController`。在 app `HttpAuthenticationFilter` 已设置身份后捕获请求 ID 与主体，接入 MVC 拒绝和异常处理，MCP 由 A3 单独处理。以 [SpaceAccessService.java](../../backend/core/src/main/java/com/onedata/portal/service/SpaceAccessService.java#L346) 保存、移除成员走通前后值。`OperationAuditServiceTest` 验证提交、回滚、拒绝、写日志异常、仅写一次。固定时钟插入恰好 180 天及早 1 秒的两行，验证列表、详情和日清。`OperationAuditMapperTest` 从生产 mapper 取 SQL 在 DuckDB 验证空间过滤、计数、同秒排序。
- **A2** 在 `DataQueryController` 捕获读请求失败与写出结果，改 `SqlExportRequest`、`exportRequest.js` 传 ROWS 来源。接入 `SpaceProjectService/SpaceLifecycleService`、`SpaceDatasourceService/ComputeSourceService`、`PlatformUserManagementController` 及 `DolphinConfigController/MinioConfigController/RecycleBinSettingsController/AgentSettingsController/DataBackupController` 对应写入口。用 `DataExportServiceTest`、`exportRequest.spec.js` 和命令参数化测试逐类核对动作和敏感哨兵。禁止序列化完整 DTO。
- **A3** 接入 `WorkflowController/WorkflowPublishService`、`McpServerConfiguration/McpToolHandlers`、`DataTableController/DataTableService`、`DataTableAutoPurgeTask` 和 `SpaceBackupController`。在工具清单测试中核对每个写工具都有映射。`McpContractTest` 覆盖工具未授权、预检拒绝、服务拒绝、成功和只读排除，`WorkflowPublishServiceTest` 覆盖异常及返回 failed，`DataTableServiceTest` 覆盖清理跳过。工具参数不变。
- **A4** 后端复用 A1 的过滤与投影，增加导出和自审计。前端改 `router/navigation.js`、`views/settings/ConfigurationManagement.vue`，新增 `api/operationAudit.js` 与 `views/settings/OperationAudit.vue`。`OperationAudit.spec.js` 验证切空间清空详情、快捷计数、复制和确认框，接口测试直调越权、50,000/50,001、CSV 转义、JSON 脱敏、断流及导出不含自身。

| 用例锚点 | 本地端到端输入与可观察结果 | 负责 |
| --- | --- | --- |
| 审1 每月抽查 | Studio 同一人一周内导出选区 3 行、重查 11 行限 10 行，再制造一次超时。平台按人查到 3 条，分别为 3 未截断、10 截断和失败原因。检查库、抽屉、两种文件无结果值及 SQL 字面量，审计下载自身各记一次 | A2、A4 |
| 审2 每月复查 | 管理员把成员从开发改为只读，改本空间源密码。查到双方、前后角色和“凭据已变更”。换空间 ID 或详情 ID 均读不到，空间管理员直调全局导出被拒 | A1、A2、A4 |
| 审3 每周排障 | 门户伪造 operator，MCP 以服务账号及代办用户分别执行 deploy、online、offline，并拒绝一次。按流程名查每次仅一行，显示认证调用者、代办、工具及结果，拒绝和事务回滚后记录仍在 | A3、A4 |
| 审4 每季度核对 | 两张测试表分别软删后立即清理、到期清理，重跑清理。按原名各得软删与清理各一条，到期清理显示“系统”且无重复。另验回收站恢复和备份恢复提交 | A3、A4 |

## 验证、发布与撤回

实施时从仓库根按 PR 跑 `backend/mvnw -o -f backend/pom.xml -pl core,api,app -am -Dtest=OperationAuditServiceTest,OperationAuditMapperTest -Dsurefire.failIfNoSpecifiedTests=false test`，按上表换测试名，A3 包含 `mcp-server`。前端先加载 nvm 并在根目录成功执行 `nvm use`，再 `npm --prefix frontend test -- OperationAudit exportRequest --cache=false`。在本地 MySQL 从 V94 升级，启动应用与前端，跑上表，MCP 用本地直调。每个 PR 按锚点报告通过、失败或未跑及原因，不用单测代替端到端。

部署前复核迁移号，备份门户库，应用启动迁移后发布匹配前端。回退先按依赖逆序撤销使用方及 UI，再回退写入和清理逻辑。保留 V95 和已存审计行，确保 Flyway 历史可校验，恢复清理时先核对截止线。不得为回退删除审计证据。
