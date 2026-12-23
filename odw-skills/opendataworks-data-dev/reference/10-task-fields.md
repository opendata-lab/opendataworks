# 任务字段契约（DataTask）

`odw_create_task` / `odw_update_task` 的 `task` 字段对齐平台 `DataTask` 实体。后端 agent 写接口是字段的权威来源；本表用于指导填写。

## 常用字段

| 字段 | 说明 | 示例 |
| --- | --- | --- |
| `taskName` | 任务名（唯一，遵循命名规范） | `dwd_user_order_di` |
| `taskCode` | 任务编码（可选，未填由后端生成） | `task_user_order_001` |
| `taskType` | `batch`（批）或 `stream`（流） | `batch` |
| `engine` | `dolphin` | `dolphin` |
| `dolphinNodeType` | 节点类型：`SQL` / `SEATUNNEL` / `SHELL` / `PYTHON` / `SPARK` / `FLINK` | `SQL` / `SEATUNNEL` |
| `taskSql` | SQL 节点的 SQL 文本（含写操作的 SQL 只进这里） | `INSERT INTO ... SELECT ...` |
| `datasourceName` | SQL 节点必填：**当前空间的数据源名称**（服务端解析为 `spaceDatasourceId` 并写入同步后的 Dolphin 数据源名；`SEATUNNEL` 不使用该字段） | `doris_prod` |
| `datasourceType` | 由服务端按所选空间数据源自动写入（`DORIS` / `MYSQL` / `POSTGRESQL`），客户端传入值将被忽略 | `DORIS` |
| `syncConfig` | `SEATUNNEL` 同步定义对象（使用门户数据源名称与两段表名，不暴露内部 ID；见下方） | `{ source, target, columns?, settings? }` |
| `taskDesc` | 描述 | `用户订单明细每日加工` |
| `taskGroupName` | 任务组（可选） | `etl_user` |
| `priority` | 优先级（数字，可选） | `5` |
| `timeoutSeconds` | 超时（秒，可选） | `3600` |
| `retryTimes` / `retryInterval` | 重试次数 / 间隔（可选） | `3` / `60` |
| `owner` | 负责人（agent 调用时由后端按 operator 审计标注） | — |
| `status` | 创建一律 `draft` | `draft` |

## SeaTunnel 同步定义（`task.syncConfig`）

`dolphinNodeType: "SEATUNNEL"` 任务使用 `task.syncConfig` 描述数据同步。门户表单与代码视图（YAML / JSON）共用同一对象模型，MCP 工具直接接收 JSON 对象；读写均使用**门户数据源名称**与**两段物理表名**（不接受、也不返回内部 `tableId` 或持久化列 `syncConfigJson`）。

```yaml
# 门户代码视图 YAML 示例（等价于 MCP 传入的 task.syncConfig JSON 对象）
source:
  datasource: mysql_order          # 门户数据源名称（须支持 batchSync 且已配置 syncUsername）
  table: shop.orders               # 已采集的两段表名：MySQL/Doris 为 库.表，PG 为 schema.表
  where: "status = 1 AND biz_date = '${biz_date}'"   # 可选，按源库语法原样透传
target:
  datasource: doris_dw
  table: ods.ods_orders            # 已采集的两段表名，须先建好物理表
  writeMode: append                # append | upsert | overwrite
  # partitionColumn: biz_date      # 仅 overwrite 必填
  # primaryKeys: [id]              # 仅 upsert 必填
columns:                           # 可省略：省略时按源/目标同名列交集映射（至少一列）
  - { source: id, target: id }
  - { source: amt, target: amount }
settings:                          # 可省略
  parallelism: 1                   # 正整数，默认 1
  batchSize: 1000                  # 正整数，默认 1000
```

### 校验与写入模式规则（以现行后端实现为准）

- **允许方向**：仅支持 `MySQL / PostgreSQL → Doris` 与 `Doris → MySQL / PostgreSQL`；源表与目标表不能是同一张表，且均须已在平台元数据中采集（`is_synced = 1`、未废弃、未删除），两端数据源均须支持 `batchSync` 且已填 `syncUsername`（PostgreSQL 另须已配置连接库 `databaseName`）。
- **Doris 目标**：支持 `append` 与 `overwrite`，拒绝 `upsert`（请用 Unique Key 表配合 `append`），拒绝 `AGGREGATE` 及未知表模型：
  - `append`：目标表采集模型必须为 `UNIQUE`；不可填写 `partitionColumn` 与 `primaryKeys`。
  - `overwrite`：目标表采集模型必须为 `UNIQUE` 或 `DUPLICATE`（`DUPLICATE` 模型表仅支持 `overwrite`）；必填 `target.partitionColumn`，不可填写 `primaryKeys`；切片列须满足下方通用规则（源/目标同名列映射且两端同为 `DATE` 族或同为字符族），并额外满足：① `UNIQUE` 模型表要求 `partitionColumn` 是该表 Unique Key 列之一（缺少 `keyColumns` 元数据时拒绝并提示重新采集）；② 分区表要求 `partitionColumn` 等于表的单分区列（多列/表达式分区拒绝，非分区表不受限）。
- **MySQL / PostgreSQL 目标**：支持 `append`、`upsert`、`overwrite`：
  - `upsert`：必填非空且无重复的 `target.primaryKeys`，所有主键列必须包含在目标映射列中；不可填写 `partitionColumn`。
  - `overwrite`：必填 `target.partitionColumn`，不可填写 `primaryKeys`。切片列必须存在于源表与目标表的**同名列映射**中，且两端字段类型必须同属 `DATE` 类型族（`DATE`/`DATEV1`/`DATEV2`）或同属字符类型族（`CHAR`/`VARCHAR`/`STRING`/`TEXT`/`CHARACTER`/`CHARACTER VARYING`/`BPCHAR` 等），**不支持** `DATETIME`/`TIMESTAMP` 或跨类型族。
  - `append`：不可填写 `partitionColumn` 与 `primaryKeys`。
- **`source.where` 过滤条件**：按源库语法原样透传执行，不做 SQL 语法校验；保存时拒绝 `${ODW_*}` 保留参数引用及 Doris 源双引号（字符串字面量用单引号）；渲染/发布时参数引用仅允许 `${biz_date}`，拒绝其他 `${...}` 与 Dolphin `$[...]` 时间表达式。
- **`biz_date` 与保留参数约束**：
  - 使用 `overwrite` 模式，或在 `source.where` 等任意位置引用 `${biz_date}` 时，所属工作流必须在 `globalParams` 中定义 `biz_date`，否则发布预检拒绝。MCP `odw_create_workflow` / `odw_update_workflow` 中 `workflow.globalParams` 为序列化后的 **JSON 字符串**（Dolphin 3.2.2 Property 数组格式），例如 `"globalParams": "[{\"prop\":\"biz_date\",\"direct\":\"IN\",\"type\":\"VARCHAR\",\"value\":\"$[yyyy-MM-dd-1]\"}]"`。
  - 工作流全局参数名（保存与发布预检）与任务本地参数名 `localParams`（发布预检）均禁止使用以 `ODW_`（不区分大小写）开头的参数名。

## 血缘字段（与 task 平级）

- `inputTableIds`: 输入表 ID 列表（SQL 任务来自 `odw_analyze_sql` 的输入表）。
- `outputTableIds`: 输出表 ID 列表（SQL 任务来自 analyze 的输出表）。

用 `odw_search_tables` 把表名解析为表 ID。

### 非 `SEATUNNEL` 任务（如 SQL）：全量列表语义

这两个字段是**全量列表，不是增量**。后端按传入内容整体替换该侧血缘。

| 传法 | `odw_create_task` | `odw_update_task` |
| --- | --- | --- |
| 省略字段 | 输入必须显式提供；仅 SQL 输出必填 | 保留该侧原有血缘 |
| `[]` | 输入可以为 `[]`；Shell/Python 输出也可以为 `[]` | 清空该侧；SQL 输出至少保留一个 |
| 非空数组 | 全量写入 | 全量替换该侧 |

要点：

- **只想改一侧就省略另一侧**，不要为了凑参数而回传一个不完整的列表——漏掉的表 ID 会被删除。
- **不确定该侧现有血缘时，一律省略该字段。** `odw_get_task` 返回的是任务本身，不含血缘列表，读不到现状；只有在本次能给出该侧完整表 ID 的前提下才传数组。
- SQL 任务保存时后端会用 `odw_analyze_sql` 的高可信匹配结果做校验：SQL 里已明确解析出的表如果不在最终血缘中，保存会被拒绝并列出缺失的表。按提示补齐后重试即可。
- 未匹配（unmatched）和歧义（ambiguous）的表不会阻断保存，只在发布预检里提示。

### `SEATUNNEL` 任务：自动推导血缘

- 创建与更新时**均可省略** `inputTableIds` / `outputTableIds`：后端根据 `syncConfig` 的源表与目标表自动写入 `read` / `write` 血缘，并在绑定工作流后刷新 DAG 边。
- 更新 `syncConfig` 时，即使省略血缘数组，后端也会按新定义刷新血缘；部分更新省略 `syncConfig` 时沿用已有存储定义。
- 若调用方显式传入了 `inputTableIds` 或 `outputTableIds`，后端会核对是否与 `syncConfig` 推导出的源/目标表 ID 一致；**一旦冲突立即拒绝写入（零写入）**。

## 本期范围

- 本期 playbook 覆盖 `dolphinNodeType: SQL` 加工任务与 `dolphinNodeType: SEATUNNEL` 任务的完整开发流；其他节点类型接口可用，但参数细节请向用户确认或参考平台文档。
