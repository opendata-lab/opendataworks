# 批量同步向导实施计划

2026-12-28 · [设计](../design/2026-12-28-batch-sync-wizard-design.md)

## PR 与前置条件

| PR | 可独立验收的范围 | 生产 / 测试 | 依赖 |
| --- | --- | ---: | --- |
| B1 批量预览与生成 | 候选、预检、事务生成、工作流归属、审计 | 450 / 105 | 同步节点权限变更、[A1](2026-12-28-operation-audit-plan.md) |
| B2 集成页向导 | 四步与结果、字段对比、节点和发布跳转 | 365 / 80 | B1 |

合计约 1,000 行，含测试，文档另计。合并前核对独立权限变更提供的后端 `requireAdmin` 与前端 `isSpaceAdmin`。不在本项实现权限分支的发布判断。不依赖告警或剖析，不新增迁移。

## 任务

**B1** 在 `backend/api` 的 `DataTaskController` 增加三个接口，沿用 `DataSpaceAdvice`。在 `backend/core` 增加 `dto/task` 下的白名单 DTO 和 `BatchSyncWizardService`。按源批取 `DataTable/DataField` 和本空间已读表的 SEATUNNEL 任务关系。复用 `DorisClusterService`、`BatchSyncConfigService`、`WorkflowTableWriterGuard` 和已有任务/工作流创建服务。事务通过 Spring 对外生成方法开启。将预检和生成的映射构造放在同一方法，审核记录放在事务外。更新 [同步与权限说明](../handbook/features/users-and-data-permissions.md)。

- `BatchSyncWizardServiceTest` 固定十对表，覆盖缺表、无同步用户名、源无主键、键不一致、DUPLICATE 追加、切片列错误、未映射列、重复目标、同名节点、跨空间及隐藏字段。验证预览没有写调用，按主键选项生成合法 UNIQUE append，不能向 Doris 下发 upsert。
- `BatchSyncWizardControllerTest` 直调三个端点验证权限、伪造目标与负责人、注入额外配置和改写勾选状态。复用 `BatchSyncConfigServiceTest` 的单表基线。对新增 mapper 查询提取生产 SQL 用 DuckDB 锁定仅本空间、有效节点和 read 关系。
- 在本地 MySQL 实测已有工作流、新建和不绑定。确认第 6 次创建抛错后任务、版本、两类关系及新工作流均无新增，失败审计仍在。确认已有工作流的原节点、负责人和调度不被改写。

**B2** 在 [TaskTable.vue](../../frontend/src/views/tasks/TaskTable.vue) 的集成入口使用空间权限，`views/integration` 新增 `BatchSyncWizard.vue` 与字段对比抽屉，扩展 `api/task.js`。使用 `components/batchSyncDefinition.js` 的能力判断，明确区分向导的按主键选项与落库写入方式。生成后用 `utils/objectLocation.js` 跳任务或工作流。同步手册操作步骤和覆盖写风险。

- `BatchSyncWizard.spec.js` 验证表名粘贴去重和未命中、隐藏已接入项、模板示例、分步返回、过滤不丢勾选、单表修改、重新检查、阻塞项禁选、警告可选、提交中禁重复和切空间清空。按原型 8 张表夹具验证 6 成功、2 跳过，核对逐行原因和链接。没有选择流程时不显示发布入口。
- 回归 `TaskTable.syncAdmin.spec.js`、`WorkflowInstanceTable.spec.js`。使用本地任务预览检查每个节点仅一对源目标，覆盖写缺 `biz_date` 由发布预检明确拒绝。

## 用例锚点

| 锚点 | 入口、输入与预期 | 责任 |
| --- | --- | --- |
| 同1 每周权限复核 | 本空间开发在任务页和 MCP 新建、修改同步节点及发布包含本次同步改动的流程均被拒，提示找空间管理员。纯 SQL 可发布。开发和未加入空间的平台管理员均不能打开向导或直调接口。既有上下线规则按权限依赖回归 | 权限依赖，B1、B2 验证 |
| 同2 每月十表入仓 | `/integration` 勾 10 张 MySQL 表，先缺一个 Doris 目标，预览 10 对、指出缺失名，任务计数不变。另行补表、采集、重新检查后确认，得到 10 个独立草稿、10 条源到目标路径，每个任务各一读一写。核对单条生成审计和未自动发布 | B1、B2 |
| 同3 每日单表重跑 | 管理员配置参数并发布上线，在测试夜批仅令一张目标写入失败。实例中找到失败节点，修正后值守开发选“只跑本节点”。检查请求只含该 taskCode，Dolphin 仅新增该节点执行，另九张的任务执行次数和数据行数均不变 | B2 与现有执行链路 |

用例页中另列的执行环境切换不属于本向导，无对应代码和验收声明。

## 验证、发布与撤回

实施时从根执行 `backend/mvnw -o -f backend/pom.xml -pl core,api,mcp-server -am -Dtest=BatchSyncWizardServiceTest,BatchSyncWizardControllerTest,BatchSyncConfigServiceTest,McpContractTest -Dsurefire.failIfNoSpecifiedTests=false test`。加载 nvm 并从根成功执行 `nvm use` 后运行 `npm --prefix frontend test -- BatchSyncWizard TaskTable.syncAdmin WorkflowInstanceTable --cache=false`。本地联调应用、前端、MySQL 和 Doris，用隔离测试表验证生成和回滚，连接可用的 Dolphin 与 SeaTunnel 验证单跑。PR 逐锚点报告通过、失败或未跑及缺少的环境，静态预览不能证明单跑成功。

部署匹配版本的应用与前端即可。回退先撤 B2 入口再撤 B1 接口。已生成的任务仍能由单表编辑器维护，不自动删除或重跑数据。要撤销误生成的草稿，由空间管理员按结果清单核对任务 ID 后按原流程移除。已发布流程按现有版本操作处理。
