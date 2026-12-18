# 调度账号与数据源统一（#591）设计

2026-12-17 用户确认用例页。基线：main `604584a6`（v1.9.0 候选，含[空间数据源账号](2026-12-16-space-db-accounts-design.md)）。计划见[实施计划](../plans/2026-12-17-scheduler-account-plan.md)。

## 现状与问题

- SQL 节点保存 `data_task.datasource_name` / `datasource_type`，指向 Dolphin 中手工建的数据源；发布时按名称在目标 Dolphin 环境解析 `datasourceId`（`WorkflowDeployService.java:296–307`，`DolphinRuntimeDefinitionService.java:473–478`）。门户数据源（空间数据源）与 Dolphin 数据源各维护一份，调度执行账号不受空间隔离。
- 对标：Dataphin 用「生产账号」运行提交到生产的任务；DataWorks 数据源带开发与生产两套连接，任务只选一次。

## 用例与锚点

1. 空间管理员保存数据源时填**调度账号**（第四个访问账号，必填，可与其他账号同一登录）→ 本空间 Dolphin 环境中出现或更新 `odw_s<空间ID>_ds<数据源ID>`，用户名为调度账号。
2. SQL 节点只有一个「数据源」下拉，只列本空间数据源 → 发布后 Dolphin 任务引用上述数据源 → 运行时执行账号为调度账号。
3. A 空间任务不能用 B 空间数据源（下拉不显示，接口强传被拒）；调度账号无权的库在 Dolphin 中被数据库拒绝。
4. 改调度账号密码或用户名 → 同一 Dolphin 数据源原地更新（id 不变）→ 已发布流程不重发，下次运行生效。
5. 升级一次迁移：存量 SQL 任务自动改指本空间数据源；匹配不上的在启动日志打印一次并保持原样。已上线流程照常运行，运维按需**手动**重新发布后改用调度账号。不做清单页。
6. 保存数据源时 Dolphin 同步失败 → 数据源照常保存，列表标「调度未同步」，不自动重试（重新保存即再次同步）；发布引用它的流程 → 失败并提示「数据源未同步到 Dolphin，请在数据源页重新保存」。

不做：批同步（SeaTunnel）凭据仍用 Worker 密码文件；不删除、不接管 Dolphin 中手工建的数据源；一个空间只同步到它绑定的 Dolphin 环境；不隔离 Shell/Python 节点自带连接；调度账号权限只警告不拦截。

## 方案

### 账号与同步状态

- `space_datasource_account.role` 增加 `SCHEDULER`，保存时与另外三位一样逐个连通并核验身份，权限检查沿用 `SpaceAccountGrants`（标签「调度账号」，期望档位同开发）。
- `space_datasource` 新增 `dolphin_datasource_id BIGINT`、`dolphin_sync_status VARCHAR(16)`（`SYNCED` / `FAILED`）、`dolphin_sync_error VARCHAR(500)`。
- 保存事务提交后同步到该空间 `dolphin_config_id` 指向的 Dolphin 环境：按 `dolphin_datasource_id` 更新，没有则按固定名称查找，再没有就创建；写回 id 与状态。失败只写状态和错误，不回滚数据源。删除空间数据源时不删 Dolphin 数据源（可能仍被已上线流程引用）。
- 名称用稳定 ID：`odw_s<spaceId>_ds<spaceDatasourceId>`（中文名会被替换成同样的下划线，不能用名称）。首次同步只按这个名称查找；已存在但不是平台建的（无法确认归属）记为同步失败「Dolphin 中已有同名数据源」，不接管。之后一律按保存的 `dolphin_datasource_id` 更新。连接参数取空间数据源端点（Doris 取计算源地址），类型映射 Doris→`DORIS`、MySQL→`MYSQL`、PostgreSQL→`POSTGRESQL`。

### 任务

- `data_task` 新增 `space_datasource_id BIGINT`。SQL 节点保存时必填，必须属于任务所在空间；`datasource_name` / `datasource_type` 由服务端按同步后的 Dolphin 名称与类型写入，客户端传入的值忽略。
- 发布：SQL 节点有 `space_datasource_id` 时，要求该源 `SYNCED` 且有 `dolphin_datasource_id`，直接用它作为 `datasourceId`，不再按名称解析；否则报用例 6 的错误。没有 `space_datasource_id` 的存量任务沿用按名称解析（升级后迁移不上的那部分）。
- MCP `odw_create_task` / `odw_update_task` 的 `datasourceName` 改为本空间数据源名称，服务端解析为 `space_datasource_id`；同步技能文档与契约测试。

### 升级

- Flyway（下一个空号）：加列；为已有空间数据源复制 DEVELOPER 行生成 SCHEDULER 行（密文直接复制）；建一次性标记表。
- 启动迁移器（一次性，标记表控制）：先为全部空间数据源同步一次 Dolphin（失败记状态）；再遍历 `space_datasource_id` 为空的 SQL 任务：取任务输入输出表（`table_task_relation`）的 `cluster_id`，在任务所在空间中找 `cluster_id` 相同的空间数据源，唯一即写入；没有表关联时，若本空间恰有一个同类型数据源则用它；其余在日志 WARN 打印一次（任务 ID、名称、空间、原 Dolphin 数据源名），保持原样。不改动已上线流程的 Dolphin 定义。

### 评审补充（2026-12-17，Astra 产品评审，已采纳）

- **环境一致**：迁移时比较任务所在工作流的实际 Dolphin 环境与空间绑定的环境，不一致或无法确定的任务保持旧路径（按名称），并写进一次性日志的原因。发布时再校验一次：工作流目标环境与数据源同步环境不同则报错，不得把 A 环境的数据源 ID 用到 B 环境。默认空间未绑定调度环境时，同步状态写「尚未绑定调度环境」，与普通同步失败区分。只有一个同类型数据源的兜底匹配只在该任务没有任何表关联且该空间只有这一个源时使用。
- **开发者可用的数据源选项**：新增成员可用的精简接口 `GET /v1/spaces/{spaceId}/datasources/options`（本空间成员即可），返回 `id`（空间数据源 ID）、`clusterId`、名称、引擎、`schedulable`（已同步）与同步失败原因，不含账号信息。任务编辑和「存为任务」用它，预选与当前 Studio 数据源对应的空间数据源；下拉旁显示「使用调度账号运行」。同步失败时对开发者提示「数据源 X 未同步到 Dolphin，请联系空间管理员」，对空间管理员给出数据源页链接。保存草稿不要求已同步，发布时才要求。
- **全生命周期**：`space_datasource_id` 是托管 SQL 任务的权威绑定：写入新版本快照、回滚时恢复、导入时在目标空间解析、发布预检与部署用同一套解析；删除空间数据源或修改其端点时，也检查直接引用它的任务（不只看表关联）。没有表关联的 SQL 任务（如 `SELECT 1`）同样适用。

### 默认数据库（用户 2026-12-17 确认）

- 空间数据源新增可选「默认数据库」（同 DataWorks 数据源的数据库字段），同步到 Dolphin 时作为数据源的 database；为空时用 `information_schema`。原因：旧 Dolphin 数据源多由人工填了业务库，旧 SQL 只写表名；平台建的数据源若连 `information_schema`，重新发布后这类 SQL 会报表不存在。
- 一次性升级迁移：对每个空间数据源，看迁移绑定到它的存量 SQL 任务原来使用的 Dolphin 数据源（按名称在其 Dolphin 环境中查得 database）；若都指向同一个库，自动填为默认数据库；若不一致或查不到，启动日志列出候选库，由空间管理员在数据源页选定。
- 数据源列表与编辑弹窗显示默认数据库；改动后同 Dolphin 数据源原地更新，已上线流程下次运行生效。
- 发布版本：#591 与首页一起发布。

### 页面

- 数据源弹窗第四行「调度」（必填），说明「Dolphin 定时运行使用」。列表在同步失败时标「调度未同步」，悬停显示错误。
- 任务编辑：SQL 节点只保留一个「数据源」下拉（本空间数据源，`/v1/spaces/{spaceId}/datasources` 的精简选项），去掉 Dolphin 数据源选择。

## 规模

后端约 +600–900 行，前端约 +250–350 行，合计约 900–1,250 行。超过约两倍停下汇报。
