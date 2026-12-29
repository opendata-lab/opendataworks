# 批量同步向导设计

2026-12-28 · [实施计划](../plans/2026-12-28-batch-sync-wizard-plan.md)

空间管理员每月把同一 MySQL 库的约 10 张表接入一个 Doris 库。向导批量生成相互独立的单表草稿，确认前没有写入。夜批若只有一张失败，值守开发在运行实例中只跑该节点。向导聚焦上述入仓方向，已有单表编辑器的支持范围不变。

## 现状与决定

- [DataIntegration.vue](../../frontend/src/views/integration/DataIntegration.vue) 复用 [TaskTable.vue](../../frontend/src/views/tasks/TaskTable.vue) 的 SEATUNNEL 列表。[TaskEditDrawer.vue](../../frontend/src/components/TaskEditDrawer.vue) 和 [batchSyncDefinition.js](../../frontend/src/components/batchSyncDefinition.js) 面向单个任务。
- [BatchSyncConfig.java](../../backend/core/src/main/java/com/onedata/portal/dto/task/BatchSyncConfig.java) 只有一组源和目标，[BatchSyncConfigService.java](../../backend/core/src/main/java/com/onedata/portal/service/BatchSyncConfigService.java#L74) 从本空间源名和两段表名解析已采集物理表，检查能力、同步用户名、列、写入方式和并行度。[V63__data_task_sync_config.sql](../../backend/app/src/main/resources/db/migration/V63__data_task_sync_config.sql) 已有 `data_task.sync_config_json` 保存规范配置。
- [DataTaskService.java](../../backend/core/src/main/java/com/onedata/portal/service/DataTaskService.java#L222) 建草稿、校验名称并从配置推导输入输出，[TaskLineageWriteService.java](../../backend/core/src/main/java/com/onedata/portal/service/lineage/TaskLineageWriteService.java#L53) 每个任务写一条 input 和一条 output，同时维护 read/write 表任务关系。界面“一条血缘”指一条源表经任务到目标表的路径。不能把两端当成一行，也不用向导另写一遍。
- [WorkflowDeployService.java](../../backend/core/src/main/java/com/onedata/portal/service/WorkflowDeployService.java#L244) 与 [SeaTunnelConfigRenderer.java](../../backend/core/src/main/java/com/onedata/portal/service/SeaTunnelConfigRenderer.java) 继续逐节点生成 BATCH 配置。保留[单表同步设计](2026-11-30-seatunnel-batch-sync-design.md)的发布、凭据与执行路径。无需新表、迁移或批次运行时对象，草稿只存现有任务、工作流和关系。代价是发布后仍有 N 个调度节点，换来逐表定位和重跑。
- 不做 CDC、自动建目标表、单作业多表、转换表达式或执行引擎适配。保持现有运行方式，向导不发布、不上线、不改定时调度，不新增 MCP 工具。

## 权限与边界

依赖独立同步节点权限变更 `feat/sync-node-space-admin`。在 `/integration` 当前空间用其 `isSpaceAdmin` 显示入口。所有向导请求由 [DataSpaceAdvice.java](../../backend/api/src/main/java/com/onedata/portal/controller/DataSpaceAdvice.java) 绑定明确的 `spaceId`，服务端先调用依赖提供的 `SpaceAccessService.requireAdmin(spaceId)`。平台管理员也须为本空间 ADMIN。候选、预览和生成均按当前空间活动数据源及表、字段可见范围查询，不能拿其他空间的源、工作流、任务或负责人 ID。导入后沿用依赖对任务编辑、绑定和涉及同步节点改动的发布校验，向导不改变其他发布、上下线或执行权限。

不得仅依赖前端隐藏或名称解析。通过 [DorisClusterService.java](../../backend/core/src/main/java/com/onedata/portal/service/DorisClusterService.java#L60) 获取本空间源，按源 ID、库与物理表 ID 核对解析结果。校验两端 `requireVisibleSchema`，字段看不全时拒绝生成，避免默认同名映射把隐藏列带入。凭据、内部配置 JSON、渲染脚本均不进入预览。

## 原型 batch 与 API

在数据开发 → 数据集成筛选行右端保留单建，增加“批量同步”。同页四步和结果页共用一个 Vue 状态，切换空间即丢弃。后端在 [DataTaskController.java](../../backend/api/src/main/java/com/onedata/portal/controller/DataTaskController.java) 下新增 `/v1/tasks/batch-sync` 子路径，均带查询参数 `spaceId`，沿用 Result 包装。

| 步骤 | 行为与契约 |
| --- | --- |
| 1 选源表 | `GET /candidates?sourceId=…&db=…` 返回本库可选表 ID、名称、说明、字段数、主键列、估算行数、已有同步任务 ID/名。用本空间 SEATUNNEL 任务的 read 关系批量关联。源与库用现有选项，连接状态取实际检查，未知不标正常。按名过滤、全选当前结果、隐藏已有节点、勾选计数。粘贴支持换行与逗号，去重并列出未匹配项。空选禁下一步 |
| 2 目标与默认规则 | 选择活动 Doris 源、库。表名模板仅展开 `{源库}`、`{源表}`，默认 `ods_{源库}_{源表}`，显示首行示例。默认按业务日期覆盖、切片列 dt，并行度 1，可选 2/4。显示目标必须已建且已采集。按下一节解释写入选项 |
| 3 预览映射 | `POST /preview` 接收 `sourceId,db,targetSourceId,targetDb,template,mode,partitionColumn,parallelism,rows[]`。每行提交 `sourceTableId`、可选覆盖 `targetTableId,mode` 和勾选状态。服务端展开默认名、逐行校验，返回源、目标、实际写入模式、节点名、列对比、状态与原因。目标下拉只列本库可见已采集表。修改目标或方式后重算，重新检查重新读元数据，不发起采集 |
| 4 生成 | 选择已有工作流、新建工作流名或暂不绑定，选择节点负责人。`/preview` 加入 `workflowId` 或 `newWorkflowName`（均空为不绑定）及 `ownerUserId` 再校验，显示生成、跳过数和发布提示。`POST /generate` 提交同一份选择和预览确认的映射（含目标 ID、节点名和列对）。只接收已选的有效行作为创建集合，拒绝伪造或变化的映射 |
| 结果 | 返回 `workflowId,created[],skipped[]`。按原选择列出源表、节点链接、已生成或跳过原因。保留结果直至继续批量接入或去工作流发布，未绑定时不提供发布跳转。数量和原因来自实际响应 |

### 写入方式与预检

[BatchSyncConfigService.java](../../backend/core/src/main/java/com/onedata/portal/service/BatchSyncConfigService.java#L516) 拒绝 Doris 的字面 `upsert`。保留原型的按主键意图，向导只在下列条件下生成现有合法配置，并在预览显示实际语义。

| 用户选择 | 校验和落地 |
| --- | --- |
| 按业务日期覆盖 | `overwrite`，Doris UNIQUE 或 DUPLICATE，切片列必须在两侧同名映射中且类型满足现有规则。UNIQUE 键和分区定义沿用现有校验。预览提示发布前需配置工作流全局参数 `biz_date`，不擅自填写日期。保留发布预检。覆盖先删后写，运行失败须核对并重跑该切片 |
| 按主键更新 | 源无主键即阻塞。必须是 Doris UNIQUE 且目标键与源主键按同名映射一致，缺元数据或不匹配则阻塞。生成现有合法的 `append`（UNIQUE 表同键覆盖即按主键更新），不传 `primaryKeys`，不放宽单表校验。原型里的「Upsert」和「追加」在 Doris UNIQUE 上落地相同，合并为这一项；DUPLICATE 表只能选按业务日期覆盖 |

- 状态筛选为全部、可以生成、有警告、有问题，支持搜索。统计基于全部选择，筛选不改变勾选。字段抽屉按两侧名称和类型列出同名映射及未映射列。默认取同名交集，目标缺普通列提示“不自动同步该列”，没有交集、缺关键列或现有校验失败则阻塞。
- 缺目标明确表名和建好后采集的要求。已有同步节点提示会再建一个，绝不覆盖原任务。节点名默认 `sync_目标表`，本空间已占用时按稳定顺序追加可用数字后缀并显示实际名称。选择集合内重复目标、无法形成合法唯一名称、已有流程内同目标写入冲突均阻塞，跨流程已有写入按 [WorkflowTableWriterGuard.java](../../backend/core/src/main/java/com/onedata/portal/service/WorkflowTableWriterGuard.java) 提示。阻塞行默认不选且禁选，可以修改后重新检查。有效或警告行可取消，至少留一行才可生成。

## 确认与单表重跑

1. 新增 core `BatchSyncWizardService`，候选和预览只读。生成接口用一个事务重新解析已选源、目标、模式、字段、名称、负责人和工作流。仅信任服务端的 `resolveAndValidate`，不信客户端状态、SQL、输入输出表数组或任务对象。已选项发生变化则整批拒绝，带原因回预览。未勾选和阻塞行只用于跳过说明。
2. 节点负责人从 `SpaceAccessService.ownerOptions` 选择，默认当前管理员，选择的 ID 由 `SpaceAccessService.requireValidOwner` 校验后按现有任务 owner 字段写入。已有流程核对空间，保留原节点、参数与调度。新建时用 [WorkflowService.java](../../backend/core/src/main/java/com/onedata/portal/service/WorkflowService.java#L77) 的 `createWorkflow` 建草稿，继承空间环境。暂不绑定时工作流 ID 为空。
3. 按行构造 `DataTask`（batch、dolphin、SEATUNNEL、syncConfig、可空 workflowId），调用 `DataTaskService.create`，复用任务编码、写表冲突、工作流关系及快照更新。对约 10 行接受现有逐任务刷新开销。任一创建失败抛出异常，撤回本次新增草稿、关系、血缘和新工作流，不能报部分成功。生成按钮提交中禁用。用 [A1](2026-12-28-operation-audit-design.md) 记一条批量生成事件，包含已选数量、生成任务 ID、工作流和结果，不记配置。
4. 空间管理员按原流程检查和发布。失败时从 [WorkflowInstanceTable.vue](../../frontend/src/components/WorkflowInstanceTable.vue) 选“只跑本节点”，由 [TaskExecutionController.java](../../backend/api/src/main/java/com/onedata/portal/controller/TaskExecutionController.java#L51) 以工作流、实例、`action=TASK_ONLY` 与该节点的 `taskCode` 执行。保留上线、可写及恢复保护，不用整流程重跑。
