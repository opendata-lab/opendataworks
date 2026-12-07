# SeaTunnel 批同步（入仓 / 出仓）设计

日期：2026-11-30。2026-12-01 修订四次：先按代码核对改写；再按 [Neon 评审](#附评审记录) 和用户的回答修改；再按 Codex 评审和用户决定，把同步定义改成参照 DataWorks 的 YAML / JSON，覆盖写只按一个切片列；最后按[编码前实测](../reports/2026-12-01-seatunnel-batch-sync-precode-checks.md)和[实施计划](../plans/2026-12-01-seatunnel-batch-sync-plan.md)核对代码时的发现修改。
状态：设计已评审，编码前实测已完成，实施计划见 [plans](../plans/2026-12-01-seatunnel-batch-sync-plan.md)。执行层已在本机 Docker Compose 环境实测（DolphinScheduler 3.2.2 + SeaTunnel 2.3.13 + Doris 2.0.15 ↔ MySQL 8.0 / PostgreSQL 16），见[实测报告](../reports/2026-11-30-seatunnel-batch-sync-demo.md)。
涉及：后端（core / api / app 迁移 / mcp-server）、前端（任务编辑、数据集成页、数据源、调度配置）、部署（Dolphin Worker 安装 SeaTunnel）。

关联文档：
- [产品演进路线](../handbook/roadmap.md)：产品定位、能力分级与前台编辑边界（本设计只讲批同步）
- [数据源适配器架构设计](2026-10-22-datasource-adapter-design.md)
- [DataX 数据集成设计（被本设计取代）](2026-06-10-datax-data-integration-design.md)
- [待办清单](../TODO.md)

---

## 1. 现状

- **数据集成只是占位**：节点类型 `DATAX` 从没在执行层验证过；它的源和目标是 **DolphinScheduler 里另外登记的数据源名**（`datasourceName` / `targetDatasourceName`），和门户 `doris_cluster` 是两套。用户确认（2026-12-01）现网没有 `DATAX` 任务。
- **Doris → MySQL 导出跑在一套独立的 Dinky 平台上**，大约 4–5 个批作业，和 Dolphin 上的数仓 DAG 割裂。本平台从来没有过 Dinky 任务，代码里的 `data_task.engine` 的 `dinky` 值和 `dinky_job_id`（V1）只是建表时留下的，和这些外部作业无关。
- **发布主链路**：`WorkflowController` / `McpToolHandlers` → `WorkflowPublishService.publish` → `WorkflowDeployService.deploy`。`WorkflowDeployService.java:149-154` 只区分 SQL 节点和「其他一律包成 Shell 脚本」。`DataTaskService.publish` 里有 DATAX 分支，但只有测试在用。部署链路现有两个问题，由独立的修复 PR 先行处理（见 4.8）：① 部署先自动保存当前定义，但请求带的 `versionId` 会覆盖记录的版本（`WorkflowPublishService.java:585`），而下发的始终是当前任务表；② 部署确定了工作流绑定的 Dolphin 配置，构造任务定义时却又取默认配置（`DolphinSchedulerService.java:1628`），平台支持多套 Dolphin 配置时 Worker 组会取错。
- **任务级 `environmentCode` 写死 `-1`**（`DolphinSchedulerService.java:1856`）。工作流的定时调度另有自己的 environmentCode（`scheduleEnvironmentCode`），两者不是一回事。Environment 列表接口已经有了：`GET /v1/dolphin/environments`（`DolphinMetaController.java:45`）。
- **业务日期已经有了**：工作流详情页可编辑全局参数（`WorkflowDetail.vue`），存在 `data_workflow.global_params`，发布时原样写进 Dolphin 工作流定义（`WorkflowDefinitionAssembler.java:590`）。定义 `biz_date = $[yyyy-MM-dd-1]` 这类时间表达式后，Dolphin 按每个实例的调度时间求值，补数时每天各取各的。
- **DAG 的边由表级血缘推导**：`WorkflowDefinitionAssembler.inferTaskEdges` 只在「上游写的表 ∩ 下游读的表」不为空时连边，没有上游的任务都挂到入口。部署前有环检测（`WorkflowDeployService` 约 L417、L520），成环拒绝发布。
- **运行态同步和导入只认 SQL 节点**：`WorkflowRuntimeSyncService.java:473` 报 `UNSUPPORTED_NODE_TYPE`，同步落库时按运行态重建任务（约 L893）；工作流导入 `WorkflowDefinitionLifecycleService.java:566` 报「仅支持 SQL 节点导入」。
- **同步账号**：生产同步用的是 Dolphin 上为同步配置的账号，用户确认它就是同步专用账号。

## 2. 目标与非目标

**目标**

1. 平台内配置批同步任务，引用门户数据源和已采集的表，不再在 Dolphin 另登记业务库数据源。
2. 同步任务是工作流里的 `SEATUNNEL` 节点，和 Doris SQL 加工在同一个 DAG：依赖、重试、补数（工作流全局参数 `biz_date`）统一。
3. 和 DataWorks 离线同步一致：同一个节点既能用表单配置，也能直接编辑 YAML / JSON 定义；两者改的是同一份定义，可以随时切换。
4. 保存时写两头的表级血缘，DAG 边和血缘图自动贯通。
5. Dolphin 任务定义和任务日志里没有明文密码。
6. 同一个变更里删除 `DATAX`。

**非目标**

- 实时 CDC、流计算（独立 Flink 集群）。
- 自研同步引擎、独立 Zeta 集群（起步 `--deploy-mode local`）。
- 直接编辑 SeaTunnel HOCON、多表作业、编辑期 HOCON 预览。需要 SeaTunnel 特殊参数时，以后在定义里加透传字段。
- 平台向 Worker 动态下发密码。
- 同步节点的权限控制（首版不做，2026-12-01 用户决定，见第 8 节）。
- 独立 Dinky 平台上作业的迁移、平台代码里 Dinky 残留字段的清理（见第 8 节）。

## 3. 选型

| 方案 | 结论 | 理由 |
| --- | --- | --- |
| **SeaTunnel 2.3.x（Zeta local）+ Dolphin `SEATUNNEL` 节点** | **采用** | 入仓 Jdbc Source → Doris Sink（Stream Load）；出仓 Doris Source（直读 BE）→ Jdbc Sink（Upsert / 先删后插在同一个节点内）。执行层已实测 |
| Doris JDBC Catalog + SQL 节点 | 不采用 | ① Doris 2.0 不能对外部 Catalog 执行 DELETE（`DeleteStmt.java:221`），出仓重跑只能拆成「MySQL 删」「Doris 插」两个节点，而 DAG 边按读写表推导，这两个节点之间没有边，删除节点会成为入口提前执行；② 共享的 Doris 调度账号需要 Catalog 读写权限，能写 SQL 任务的人都能经 Doris 读写业务库；③ MySQL 删除节点仍需 Dolphin 数据源，加上 Catalog 共三套连接；④ 血缘解析不认三段表名 |
| 加固 DataX | 不采用 | Dolphin 3.2 向导不支持 `doriswriter`；读 Doris 只能经 FE 9030 单连接 |
| 继续用 Dinky | 迁出后下线 | 多运维 Flink + Dinky，和 DAG 割裂 |

## 4. 方案

```mermaid
flowchart LR
  UI["任务编辑：表单 ⇄ YAML / JSON（同一份定义）"] --> API["后端：解析、校验、写血缘；发布时翻译成 HOCON"]
  API --> DS["Dolphin 工作流\nSEATUNNEL → SQL → SEATUNNEL"]
  DS --> W["Worker：Environment 提供 SEATUNNEL_HOME 和密码变量\nseatunnel.sh --deploy-mode local"]
  W --> SRC["业务库 MySQL / PG"]
  W --> DW["Doris FE 8030 / 9030、BE 8040 / 9060"]
```

Dolphin 3.2.2 的 `SEATUNNEL` 节点原生只接受一段 `rawScript`：SeaTunnel 的 HOCON 配置原文，运行时写成 `.conf` 文件交给 `seatunnel.sh`。用户不接触 HOCON：平台只维护一份精简的同步定义，发布时由后端翻译。这和 DataWorks 一致：它的脚本模式也是平台自己的 reader / writer 格式，按数据源名称引用连接，底层引擎配置由平台生成。

### 4.1 数据源

不改 `doris_cluster` 表结构，利用 V53 的 `connection_options`：

- `DorisAdapter` 增加连接字段 `feHttpPort`（数字，默认 8030）。Doris Sink 的 `query-port` 复用已有的 `fePort`（9030）。
- Doris / MySQL / PostgreSQL 适配器增加连接字段 `syncUsername`（文本）：填 Dolphin 上已经给同步用的那个账号。同步**只**用它，不退回源配置账号；没填的数据源不能被选作同步的源或目标。
- `DatasourceCapabilities` 增加 `batchSync`，三个内置引擎都支持。
- 支持的组合只有：MySQL / PG → Doris，Doris → MySQL / PG。其他组合保存时拒绝。

为什么不退回源配置账号：源配置账号在很多部署里权限很高，退回就等于让能编辑任务的人借这个账号操作任意库。

### 4.2 Dolphin Environment

- `dolphin_config` 新增 `seatunnel_environment_code BIGINT NULL`（Flyway）。调度引擎配置页用现有的 `GET /v1/dolphin/environments` 做下拉框。
- 只有 `SEATUNNEL` 任务的任务级 `environmentCode` 取这个值，从本次部署选定的 `dolphinConfigId` 读取；没配置时拒绝发布并提示去哪里配。其他任务保持 `-1`；工作流定时调度的 `scheduleEnvironmentCode` 不受影响。
- Environment 内容由运维维护：`JAVA_HOME`、`SEATUNNEL_HOME`、`TZ`（与 Doris 的 `time_zone` 一致）、`source /etc/odw-sync-secrets.env`。
- 调度引擎配置页的 Environment 下拉框要先保存配置、再按该配置 ID 加载（现有 `GET /v1/dolphin/environments` 按 `dolphinConfigId` 查询）。

### 4.3 同步定义

`dolphin_node_type` 增加 `SEATUNNEL`。一个同步节点只有一份定义，表单和代码编辑器改的都是它：

```yaml
source:
  datasource: mysql_order          # 门户数据源名称
  table: shop.orders               # 已采集的表；MySQL / Doris 为 库.表，PG 为 schema.表
  where: "status = 1"              # 可选，单个过滤条件
target:
  datasource: doris_dw
  table: ods.ods_orders            # 已采集的表；先用 DDL 建好
  writeMode: overwrite             # append | upsert | overwrite
  partitionColumn: biz_date        # overwrite 必填（不可与 upsert 的 primaryKeys 同用）
columns:                           # 可省略：省略时按同名列映射
  - { source: id, target: id }
  - { source: biz_date, target: biz_date }
  - { source: amt, target: amount }
settings:                          # 可省略
  parallelism: 1
  batchSize: 1000
```

- **格式**：代码编辑器显示 YAML，也接受粘贴 JSON（同一个数据模型）。保存时解析成对象并校验，YAML 注释不保留。
- **存储**：`data_task` 新增 `sync_config_json TEXT NULL`，存规范化后的 JSON。源表、目标表存 `data_table.id`；接口读写时与「数据源名称 + 表名」互转。这样数据源或表改名后定义仍然有效，YAML 里也看不到内部 ID。名称解析到多个数据源时拒绝保存并提示。
- 配套 Flyway 迁移已按顺序落地：`V62` 为 `dolphin_config` 增加 `seatunnel_environment_code`，`V63` 为 `data_task` 增加 `sync_config_json`，`V64` 删除 V7 的 `target_datasource_name` / `source_table` / `target_table` / `column_mapping` 并将 `data_task.task_sql` 放宽为 `TEXT NULL`（兼容无 SQL 的 `SEATUNNEL` 任务持久化）。
- **写入模式**：

| `writeMode` | 场景 | 目标是 MySQL / PG（Jdbc Sink） | 目标是 Doris（Doris Sink） |
| --- | --- | --- | --- |
| `append` | 纯追加 | `enable_upsert = false` | 直接 Stream Load。**只允许 Unique Key 表**（引擎按主键覆盖，重跑不会重复） |
| `upsert` | 出仓回写 | `enable_upsert = true`、`primary_keys` | 不提供（用 Unique Key 表 + `append`） |
| `overwrite` | 按业务日期整片重跑；Doris Duplicate Key 表必须用它 | `data_save_mode = "CUSTOM_PROCESSING"`，`custom_sql` 由后端生成 | 同左，Doris Sink 的 `custom_sql`（2026-12-01 实测通过，Duplicate Key / Unique Key 都可以） |

- **覆盖写只按一个切片列**：`overwrite` 只填 `partitionColumn`，后端用它和 `${biz_date}` 同时生成源端过滤 `<partitionColumn> = '${biz_date}'`（与 `where` 用 AND 连接）和目标端删除 `DELETE FROM <目标表> WHERE <partitionColumn> = '${biz_date}'`。删除范围和回填范围由同一处生成，不会对不上。没有单独的删除条件，也不接受任意 preSql。
- **业务日期**：`${biz_date}` 来自工作流全局参数（第 1 节），由 Dolphin 在运行时替换。工作流没有定义 `biz_date` 时，含 `overwrite` 节点的工作流拒绝发布。
- **已知限制**：删除和写入不在一个事务里。删除后写入失败，这一天在目标表里是空的或残缺的，靠 Dolphin 重试或重跑恢复。同一张目标表的同一天不要并发跑两个实例（例如补数和例行调度重叠）。

### 4.4 校验

保存时（表单和 YAML 走同一套）：

- 源、目标数据源支持 `batchSync`、配了 `syncUsername`，组合在 4.1 的范围内；两张表都已采集且属于对应数据源。
- 按 2026-12-07 的用户决定，`source.where` 去除首尾空白后透传，空白值视为未填写。后端不校验 SQL 表达式，由源端使用同步账号的权限执行。Doris 源拒绝双引号，以免发送给 Doris FE 的过滤条件生成无效 JSON。保留 `${ODW_...}` 参数引用限制。
- 列映射里的列都存在于对应表；省略时两表同名列至少一列。`partitionColumn`、`primaryKeys` 必须在目标表的映射列里，`partitionColumn` 也必须在源表的映射列里。
- Doris 目标：`append` 只允许 Unique Key 表；`overwrite` 允许 Unique Key 与 Duplicate Key 表（Duplicate Key 表仅允许 `overwrite`，`AGGREGATE` 及未知模型表拒绝）；不允许 `upsert`。Doris `UNIQUE` 表使用 `overwrite` 时，`partitionColumn` 必须是该表的 Unique Key 列之一（缺 `keyColumns` 元数据时拒绝并提示重新采集），防止同主键写入覆盖其他业务日期；Doris 分区表使用 `overwrite` 时，`partitionColumn` 必须与表的单分区列一致（多列/表达式分区拒绝，非分区表不受限）。

### 4.5 翻译成 HOCON

按（源引擎，目标引擎）注册渲染器，发布前预检和部署调用同一个渲染器：

1. **MySQL / PG 源（Jdbc Source）**：`query = "SELECT <列> FROM <库表> [WHERE <条件>]"`。PG 的库表写成带引号的 `"<schema>"."<table>"`，MySQL 用反引号。MySQL URL **不加** `serverTimezone`：实测它与 Worker JVM 时区不同时，连 `DATETIME` 也会静默偏移。PG `TIMESTAMPTZ` 按 Worker 时区（Environment 的 `TZ`）转成本地时间写入 Doris `DATETIME`。
2. **Doris 目标（Doris Sink）**：`fenodes = "<feHost>:<feHttpPort>"`、`query-port = <fePort>`、`sink.label-prefix = "odw_<taskId>"`、`sink.enable-2pc = "false"`、`doris.config { format = "json", read_json_by_line = "true" }`。
3. **Doris 源（Doris Source）**：`doris.read.field = "<列>"`、`doris.filter.query = "<条件>"`。
4. **列名不同**时插入 `transform { FieldMapper { ... } }`。
5. **MySQL / PG 目标（Jdbc Sink）**：必须写 `generate_sink_sql = true`；`enable_upsert` 按写入模式显式输出（SeaTunnel 2.3.13 默认是 `true`）；MySQL URL 加 `rewriteBatchedStatements=true`；PG 写 `table = "<schema>.<table>"`。
6. **两类 Sink 都显式输出** `schema_save_mode = "ERROR_WHEN_SCHEMA_NOT_EXIST"`（默认会自动建表），非覆盖写时 `data_save_mode = "APPEND_DATA"`。
7. **转义**：用户填的值一律按 HOCON 双引号字符串转义后放进引号。
8. **密码**：固定输出不带引号的 `password = ${ODW_DS_<clusterId>_SYNC_PWD}`。保存和发布时检查工作流全局参数和任务本地参数，不能以 `ODW_` 开头。手动触发时在 Dolphin 界面临时传入的启动参数平台管不到，在部署文档里写明。

### 4.6 凭据

Dolphin 3.2.2 会把 `rawScript` 全文打进任务日志，所以 HOCON 里不能有明文密码。`SEATUNNEL` 节点的参数里也没有引用 Dolphin 数据源的字段，所以同步账号虽然已登记在 Dolphin，密码仍要另行提供：

- 每台跑同步的 Worker 维护 `/etc/odw-sync-secrets.env`（`600`，属主为 Dolphin 运行用户），每个数据源一行 `export ODW_DS_<clusterId>_SYNC_PWD=...`，由 Environment `source` 进来。
- 数据源页显示这一行模板，可以一键复制。
- 平台无法提前检查 Worker 上的文件；漏配或改密码没同步时，运行时报认证失败。
- Worker 还要能连通 Doris FE 的 HTTP 端口和查询端口、BE 的 8040 / 9060。
- 2026-12-01 实测：Doris Source / Sink 和 Jdbc 两端都按此方式取密码，成功和失败运行的全部任务日志里都没有明文。

### 4.7 血缘与 DAG

保存 `SEATUNNEL` 任务时调用 `taskLineageWriteService.replaceTaskLineage`：源表写 `read`，目标表写 `write`，随后按现有路径刷新工作流定义和 DAG。DAG 边由现有的 `inferTaskEdges` 推导。SQL 血缘解析跳过非 SQL 节点；血缘一致性检查的定义漂移部分（`TaskLineageConsistencyChecker` 约 L157）对所有任务都生效，所以保存后必须刷新。

约束：同一个工作流里，如果入仓节点读的业务表又被出仓节点写回，推导出的边会成环，现有环检测会拒绝发布。这类作业要拆成两个工作流。迁移 Dinky 作业前先核对。

### 4.8 发布、快照与运行态同步

| 位置 | 改动 |
| --- | --- |
| `WorkflowDeployService`（`~L149`） | 增加 `SEATUNNEL` 分支：用 `sync_config_json` 渲染 HOCON，取 `seatunnel_environment_code` |
| `DolphinSchedulerService.buildTaskDefinition*` | 接收任务级 `environmentCode`；增加 `SEATUNNEL` 的 `taskParams`：`{ localParams: [], resourceList: [], startupScript: "seatunnel.sh", useCustom: true, rawScript, deployMode: "local", others: "" }`；删除 DATAX 分支 |
| `WorkflowDefinitionAssembler` | 版本快照里，`SEATUNNEL` 任务记下 `syncConfig`、当次下发的 `rawScript` 和 `environmentCode`；回滚按快照恢复 `syncConfig` |
| `DolphinRuntimeDefinitionService` | 解析 Dolphin 任务的 `environmentCode`，以及 `SEATUNNEL` 的整份 `taskParams` |
| `WorkflowRuntimeDiffService` | 比对 `taskParams`（`rawScript`、`useCustom`、`startupScript`、`deployMode`）和 `environmentCode` |
| `WorkflowRuntimeSyncService` | `SEATUNNEL` 节点按 taskCode 找到平台任务后，和**已发布版本快照**比较：一致就通过，不一致报「Dolphin 侧被手工修改」。只比较，**不改写**平台任务和血缘；平台里没有对应任务的 `SEATUNNEL` 节点仍然拒绝，不做 HOCON 反解析 |
| 工作流导入 | 新建式导入仍只支持 SQL 节点；含 `SEATUNNEL` 的工作流在平台内创建 |

以已发布快照为基线，是为了区分两种情况：平台改了配置但还没重新发布（显示为待发布），以及有人在 Dolphin 里手工改了。

第 1 节的两个部署问题由独立修复 PR 先行处理，批同步基于修好的链路实现：① 部署一律下发当前定义，版本就是自动保存的那个，请求带了不同的 `versionId` 直接拒绝（要部署历史版本先回滚；用户 2026-12-01 确认没有直接调 REST 部署接口并传 `versionId` 的调用方）；② 整次部署使用同一个已确定的 Dolphin 配置构造任务定义，`SEATUNNEL` 的 Worker 组和 Environment 都来自它。

运行态同步服务（`WorkflowRuntimeSyncService`）目前没有 REST / MCP 入口，只在后端内部调用；批同步的对账在该服务内实现和测试，匹配时加上 Dolphin 配置条件。

### 4.9 前端

- 任务编辑抽屉：节点类型「批同步」，两种视图可切换：
  - **表单**：源数据源（只列出 `batchSync` 可用且配了 `syncUsername` 的数据源）→ 源表 → 过滤条件 → 目标数据源 → 目标表 → 写入模式（覆盖写选切片列，Upsert 选主键）→ 列映射（默认同名自动配对）→ 并行度、批大小。
  - **代码**：CodeMirror 编辑 YAML，可粘贴 JSON。切回表单时按同一模型回填；解析失败时停留在代码视图并提示错误位置。
- `DataIntegration.vue` 改为按 `SEATUNNEL` 过滤的任务列表。
- 数据源：`feHttpPort`、`syncUsername`，以及密码变量模板行。
- 调度引擎配置：SeaTunnel Environment 下拉框。
- 删除 `TaskEditDrawer.vue` 里的整段 DataX 表单和校验。

## 5. 接口与迁移

| 接口 | 变更 |
| --- | --- |
| 调度引擎配置的保存 / 读取 | 增加 `seatunnelEnvironmentCode` |
| 任务的创建 / 更新 / 详情（`TaskDefinitionRequest` 等） | 增加 `syncConfig`（4.3 的对象，数据源和表用名称）；删除 DataX 字段 |
| MCP 任务工具（`tools.json` 两处任务 schema） | 删除 `targetDatasourceName` / `sourceTable` / `targetTable` / `columnMapping`，增加 `syncConfig` |
| 数据源描述符 | `connectionFields` 增加 `feHttpPort`（Doris）、`syncUsername`；capabilities 增加 `batchSync` |

前端代码视图提交的 YAML 由前端解析成对象再发给接口，接口只收 JSON。

迁移（均已落地，V7 本身不改）：`V62` 新增 `dolphin_config.seatunnel_environment_code`；`V63` 新增 `data_task.sync_config_json`；`V64` 删除 V7 的四列并将 `data_task.task_sql` 改为可空。用户已确认现网没有 `DATAX` 任务；发版前仍要在生产库执行 `SELECT COUNT(*) FROM data_task WHERE dolphin_node_type = 'DATAX'` 确认为 0（Flyway 迁移在启动时执行，无法中途询问）。

DataX 要清理的位置：`TaskEditDrawer.vue`（L78、L220、L501、L1103 附近）、`taskEditForm.js`（L30–34 的四个字段）、`DataIntegration.vue`、`DataTask` 实体和 DTO、`DataTaskService`（DATAX 分支和校验）、`DolphinSchedulerService`（`buildDataxParams` 及相关方法）、`DolphinSchedulerDataxParamsTest` 和其他测试里的 DataX 用例、`scripts/setup-readme-demo.sql`（插入 `source_table` / `target_table` 的列和值）、`backend/mcp-server/src/main/resources/mcp/tools.json`、`deploy/README.md` 的「DataX Sync Prerequisites」一节（改为 SeaTunnel Worker 准备）、`odw-skills/opendataworks-business-knowledge/reference/30-ontology.md` 和 `assets/ontology.json`（约 L471、L1510）的 DataX 说明、`docs/handbook/features/metadata-collection.md` 第 3 行「数据集成只保留 DataX」。

## 6. 取舍

- **SeaTunnel 而不是 Doris JDBC Catalog**：多装一个包、多维护一份 Worker 密码文件，换来出仓 Upsert 和先删后插都能在单个节点内完成，DAG 顺序不出错，也不需要给共享的调度账号开放业务库权限。
- **平台自己的精简定义，而不是让用户写 HOCON**：和 DataWorks 一样，定义只描述「从哪张表到哪张表、怎么写」，连接、账号、密码变量由平台补；血缘直接从定义读出，不用解析 HOCON。代价是 SeaTunnel 的特殊参数暂时配不了。
- **覆盖写只按一个切片列**：少一个配置项，删除和回填不会对不上；代价是不支持按任意条件覆盖。
- **只用同步专用账号**：沿用 Dolphin 上已有的同步账号，不退回高权限的源配置账号。
- **密码只放在 Worker 文件里**：平台不存同步密码；代价是改密码要改文件，平台也无法提前校验。
- **源表和目标表必须已采集**：换来血缘和 DAG 边一定正确。
- **只允许 Unique Key 表追加写**：Duplicate Key 表追加写，重跑会悄悄产生重复数据，所以 Duplicate Key 表必须用 `overwrite`。

## 7. 验证

**编码前**（2026-12-01 已完成，见[编码前实测](../reports/2026-12-01-seatunnel-batch-sync-precode-checks.md)）：
1. Doris 一侧经 `${ODW_DS_<id>_SYNC_PWD}` 传密码：通过。
2. MySQL / PG 时间类型不做格式转换直接写入 Doris：Worker 时区与库一致时通过；`serverTimezone` 不一致和 PG `TIMESTAMPTZ` 会偏移，已写入 4.2、4.5。
3. Doris Sink `CUSTOM_PROCESSING` 先删后写：通过；删除后写入失败时当天为空、其他日期完好。
4. Sink 默认值（`ERROR_WHEN_SCHEMA_NOT_EXIST`、`enable_upsert = false`、`query-port`）：通过。

**编码时**：
- 定义解析：同一份定义的 YAML 和 JSON 解析结果相同；名称与 ID 互转；第 4.4 节每条校验各有拒绝用例。
- 渲染器单元测试：每个（源，目标）× 写入模式组合，锁住以下约束：MySQL URL 没有 `serverTimezone`、密码引用不带引号、Jdbc Sink 有 `generate_sink_sql = true` 且 `enable_upsert` 显式输出、两类 Sink 都有 `ERROR_WHEN_SCHEMA_NOT_EXIST`、覆盖写的过滤条件和删除条件来自同一个切片列、用户输入已转义、没有明文密码。
- 发布：`SEATUNNEL` 任务的 taskParams 和任务级 `environmentCode` 正确；其他任务仍为 `-1`；工作流缺 `biz_date` 时含覆盖写节点的发布被拒绝。
- 血缘与 DAG：读写关系正确，推导出的边正确；入仓读、出仓写同一张表时被环检测拒绝。
- 运行态同步：未改动时通过；在 Dolphin 里改过 `rawScript` 或 `deployMode` 时报手工修改，且不改写平台任务；只改了平台配置时显示为待发布，不误报。

**端到端**：由平台创建数据源和工作流（一次用表单、一次用 YAML），发布并运行，复现 V1–V6；再用工作流全局参数 `biz_date = $[yyyy-MM-dd-1]` 跑两天补数和同日重跑。

**尚未覆盖**：千万级大表的 Worker 内存和限速。

## 8. 后续（记入 TODO）

- 上线后把独立 Dinky 平台上的 4–5 个批作业，用批同步节点重建到对应工作流里，并行核对结果后停掉 Dinky。这是运维动作，不改代码。
- 平台代码里 Dinky 残留的清理，不依赖上面的迁移，随时可以做：删除 `dinky_job_id`；`data_task.engine` 只剩 `dolphin` 一个值，是删掉整个字段还是只收窄取值，要另外决定。注意几个集成测试（`WorkflowLifecycleFullTest`、`WorkflowLifecycleIntegrationTest`）借 `engine = "dinky"` 来隐藏库里已有的任务，要换一种做法。
- 同步节点的权限控制，首版不做（2026-12-01 用户决定）：同步账号不按提交人身份校验，后续限定只有管理员能创建、修改同步节点，以及发布、部署含同步节点的工作流。
- 平台向 Worker 按任务动态下发密码，替代手工维护文件。
- 定义里透传 SeaTunnel 特殊参数、多表作业。
- 数据量增大后切换到 `deployMode = "cluster"`。

## 附：评审记录

- 2026-12-01 Gemini 4 Neon 只读评审了本设计和 JDBC Catalog 备选方案，12 条发现经 Claude 对照代码和 Doris branch-2.0 源码核实后全部采纳。记录在 `~/.agents/handoffs/2026-12-01-neon-batch-sync-design-review/`。
- 2026-12-01 用户确认：现网没有 DataX 任务；Dinky 约 4–5 个批作业，跑在独立的 Dinky 平台上，本平台从未有过 Dinky 任务；同步用 Dolphin 上配置的专用账号；入仓和出仓都是必须的功能。
- 2026-12-01 Codex 只读评审 PR #527，10 条发现经 Claude 核实：权限控制按用户决定首版不做（记入 TODO）；补数日期按用户指出改用已有的工作流全局参数；覆盖写改为单一切片列；Sink 默认值、发布快照、运行态同步、成环约束、DataX 清理清单已写入本版。用户同时决定同步定义参照 DataWorks，表单与 YAML / JSON 编辑同一份定义。记录在 `~/.agents/handoffs/2026-12-01-codex-pr527-docs-review/`。
- 2026-12-01 Neon 完成编码前实测（[报告](../reports/2026-12-01-seatunnel-batch-sync-precode-checks.md)），Claude 抽查日志后采纳。Codex 起草实施计划时核对代码，发现部署链路两个现有问题（版本、Dolphin 配置）及 DataX 清单遗漏，已写入本版；部署链路问题单独修复。记录在 `~/.agents/handoffs/2026-12-01-neon-batch-sync-precode-checks/`、`~/.agents/handoffs/2026-12-01-codex-batch-sync-plan-draft/`。
