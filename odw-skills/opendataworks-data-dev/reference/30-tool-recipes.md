# 工具配方（调用顺序与参数）

示例中的 `spaceId: 7` 请替换为 `odw_list_my_spaces` 返回的空间 ID。列表可用 `odw_list_workflows { spaceId: 7 }` 或 `odw_list_tasks { spaceId: 7 }` 限定空间。全部工具均须传入正整数 `spaceId`。

全部为 ODW MCP 工具。`default` 权限模式下所有写工具都会触发对话内确认；`acceptEdits` 下草稿写操作自动执行，高危工具（`odw_create_table`、`odw_publish_workflow`、`odw_workflow_schedule_online`）仍触发确认；`bypassPermissions` 下写工具自动执行；deploy/online/schedule-online 执行时重新预检，无后端预览令牌。

## 1. 探查表与 SQL

```
odw_search_tables { spaceId: 7, database?, table?, keyword?, tableLimit?}
odw_get_table_ddl { spaceId: 7, database, table}   # 或 {spaceId: 7, tableId}
odw_analyze_sql   { spaceId: 7, sql, database?, clusterId?}
  -> 返回输入/输出表、操作类型、风险告警
```

## 2. 建表（新目标表）

建表 DDL 规范见 `reference/40-ddl-standards.md`，默认值见 `assets/engine-ddl-rules.json`。先预览、核对，再执行。表名由分层等组件生成，不用手填 `tableName`。

```
# 需要目标 Doris 集群/数据源时，用 odw_resolve_datasource 得到 clusterId
odw_preview_create_table { spaceId: 7,
  dbName, layer, businessDomain?, dataDomain?, customIdentifier?,
  statisticsCycle?, updateType?, tableComment?,
  tableModel?:"DUPLICATE",            # 明细=DUPLICATE(默认)/去重=UNIQUE/聚合=AGGREGATE
  keyColumns?:[...], distributionColumns?:[...], bucketNum?:10, replicaNum?:3,
  partitionColumn?,
  columns:[ { columnName, dataType, typeParams?, nullable?, primaryKey?,
              partitionColumn?, defaultValue?, comment? }, ... ]
}
  -> 返回生成的表名 + 规范化 DDL；把表名/DDL 展示给用户核对

# 用户确认后执行(高危,批准即建表)。执行必须带 dorisClusterId。
odw_create_table { spaceId: 7,
  <同上字段>, dorisClusterId,
  description?:"新建表 <层>_<主题>：<DDL 摘要/字段概览>"
}
```

高级:可直接传 `dorisDdl` 提供完整 Doris CREATE TABLE(表名仍以生成结果为准,避免名称与 DDL 不一致)。建成后进入建任务环节维护血缘。

## 3. 创建任务（draft）

### 3.1 SQL 加工任务

```
odw_create_task {
  spaceId: 7,
  task: { taskName, taskType:"batch", engine:"dolphin",
          dolphinNodeType:"SQL", taskSql, datasourceName:"<本空间数据源名>",
          taskDesc, status:"draft" },
  inputTableIds:  [<来自 analyze>],
  outputTableIds: [<来自 analyze>]
}
```
SQL 节点的 `datasourceName` 必须填**当前空间的数据源名称**（可由 `odw_resolve_datasource` / 空间数据源配置获知），服务端会校验归属、解析为 `spaceDatasourceId` 并自动写入同步后的 Dolphin 数据源名与类型（发布前需确保该数据源已同步到 Dolphin）。非 `SEATUNNEL` 任务创建时显式给出 `inputTableIds`，无输入表时传 `[]`。创建 SQL 任务时至少登记一个输出表。Shell/Python 可以省略 `outputTableIds` 或传 `[]`。

更新：`odw_update_task { spaceId: 7, taskId, task, inputTableIds?, outputTableIds?}`（仅 draft）。

血缘字段是**全量列表**：省略表示保留原值，传数组表示整体替换该侧。只改一侧时省略另一侧，
不要回传不完整的列表——漏掉的表 ID 会被删除。

```
# 只改 SQL，不动血缘
odw_update_task { spaceId: 7, taskId, task: {...} }

# 只重写输入表，输出保持不变
odw_update_task { spaceId: 7, taskId, task: {...}, inputTableIds: [<全部输入>] }
```

SQL 任务保存时后端会校验 `odw_analyze_sql` 的高可信匹配：SQL 中已明确解析出的表
必须出现在最终血缘里，否则保存被拒并列出缺失表，按提示补齐后重试。

### 3.2 SeaTunnel 任务（`dolphinNodeType: "SEATUNNEL"`）

SeaTunnel 任务使用 `task.syncConfig`（数据源名称 + 两段表名，不传内部表 ID）；血缘由后端从 `syncConfig` 自动推导，**创建与更新均可省略 `inputTableIds` / `outputTableIds`**（若显式传入且与推导结果冲突会被拒绝）。

```json
// 示例 1：入仓（MySQL -> Doris UNIQUE 表，append）
// 若 source.where 引用了 ${biz_date}，工作流 globalParams 必须定义 biz_date
{
  "spaceId": 7,
  "task": {
    "taskName": "ods_orders_sync_di",
    "taskType": "batch",
    "engine": "dolphin",
    "dolphinNodeType": "SEATUNNEL",
    "taskDesc": "订单表每日入仓同步",
    "status": "draft",
    "syncConfig": {
      "source": {
        "datasource": "mysql_order",
        "table": "shop.orders",
        "where": "status = 1 AND biz_date = '${biz_date}'"
      },
      "target": {
        "datasource": "doris_dw",
        "table": "ods.ods_orders",
        "writeMode": "append"
      },
      "columns": [
        { "source": "id", "target": "id" },
        { "source": "biz_date", "target": "biz_date" },
        { "source": "amt", "target": "amount" }
      ],
      "settings": {
        "parallelism": 1,
        "batchSize": 1000
      }
    }
  }
}
```

```json
// 示例 2：入仓按业务日期覆盖（MySQL -> Doris DUPLICATE / UNIQUE 表，overwrite；DUPLICATE 表仅支持 overwrite）
// partitionColumn 须在源/目标同名列映射中且两端同为 DATE 族或同为字符族；UNIQUE 表要求其在 Unique Key 列中，分区表要求其等于单分区列；工作流须定义 biz_date
{
  "spaceId": 7,
  "task": {
    "taskName": "ods_events_sync_di",
    "taskType": "batch",
    "engine": "dolphin",
    "dolphinNodeType": "SEATUNNEL",
    "taskDesc": "明细事件表按业务日期覆盖入仓",
    "status": "draft",
    "syncConfig": {
      "source": {
        "datasource": "mysql_order",
        "table": "shop.events",
        "where": "status = 1"
      },
      "target": {
        "datasource": "doris_dw",
        "table": "ods.ods_events_dup",
        "writeMode": "overwrite",
        "partitionColumn": "biz_date"
      },
      "columns": [
        { "source": "id", "target": "id" },
        { "source": "biz_date", "target": "biz_date" },
        { "source": "event_type", "target": "event_type" }
      ]
    }
  }
}
```

```json
// 示例 3：出仓按业务日期覆盖（Doris -> PostgreSQL 非 public schema，overwrite）
// partitionColumn 须在源/目标同名列映射中且两端同为 DATE 族或同为字符族，工作流须定义 biz_date
{
  "spaceId": 7,
  "task": {
    "taskName": "ads_orders_export_pg_di",
    "taskType": "batch",
    "engine": "dolphin",
    "dolphinNodeType": "SEATUNNEL",
    "status": "draft",
    "syncConfig": {
      "source": {
        "datasource": "doris_dw",
        "table": "ads.ads_order_summary"
      },
      "target": {
        "datasource": "pg_app",
        "table": "app_schema.ads_order_summary",
        "writeMode": "overwrite",
        "partitionColumn": "biz_date"
      }
    }
  }
}
```

```
# 更新 SeaTunnel 同步定义（省略血缘数组时也会自动按新 syncConfig 刷新血缘）
odw_update_task { spaceId: 7, taskId, task: { syncConfig: {...} } }

# 仅改任务描述等元数据（省略 syncConfig 时沿用已有定义）
odw_update_task { spaceId: 7, taskId, task: { taskDesc: "..." } }
```

> 注：Doris 目标支持 `UNIQUE` 表 `append` / `overwrite`（`overwrite` 切片列须在 Unique Key 列中）与 `DUPLICATE` 表 `overwrite`（分区表切片列须等于单分区列；不支持 `upsert` 及 `AGGREGATE` 表）；MySQL / PostgreSQL 目标支持 `append`、`upsert`（必填 `target.primaryKeys`，且主键列须在目标映射列中）与 `overwrite`；`columns` 省略时按源/目标同名列交集映射。

## 4. 组装工作流（draft）

```
odw_create_workflow { spaceId: 7, workflow: { workflowName, tasks:[...], definitionJson:"<包含 nodes/edges 的工作流 JSON>", globalParams? } }
odw_update_workflow { spaceId: 7, workflowId, workflow: {...} }
```
含 `overwrite` 模式或在 `source.where` 等处引用 `${biz_date}` 的 SeaTunnel 工作流，必须在 `workflow.globalParams` 中定义 `biz_date`。注意：MCP schema 中 `workflow.globalParams` 的类型是 **JSON 字符串**（序列化后的 Dolphin 3.2.2 Property 数组字符串，而非 JSON 数组）：

```json
// odw_create_workflow（带 biz_date 全局参数的 SeaTunnel 工作流示例）
{
  "spaceId": 7,
  "workflow": {
    "workflowName": "wf_orders_batch_sync",
    "tasks": [
      { "taskId": 101 }
    ],
    "definitionJson": "{\"nodes\":[],\"edges\":[]}",
    "globalParams": "[{\"prop\":\"biz_date\",\"direct\":\"IN\",\"type\":\"VARCHAR\",\"value\":\"$[yyyy-MM-dd-1]\"}]"
  }
}
```

工作流全局参数名（保存及发布预检）与任务本地参数名（发布预检）均禁止以 `ODW_` 开头。
绑定后向用户复述 DAG，确认后进入发布。

## 5. 发布与上线（强制顺序）

```
odw_preview_publish { spaceId: 7, workflowId }
  -> 展示 diffSummary / errors / warnings；有 error 则停止
  -> 接受差异后明确传 confirmDiff:true；缺省 false

# 把操作目标与差异摘要放进 description，便于确认卡片展示
odw_publish_workflow { spaceId: 7,
  workflowId, operation:"deploy", confirmDiff:true,
  description?:"发布工作流 #<id>：<diff 摘要>"
}
# 成功后
odw_publish_workflow { spaceId: 7, workflowId, operation:"online" }
```
下线：`odw_publish_workflow { spaceId: 7, workflowId, operation:"offline" }`。

## 6. 调度

```
odw_upsert_schedule { spaceId: 7, workflowId, schedule: { scheduleCron, scheduleTimezone, ... } }
odw_workflow_schedule_online  { spaceId: 7, workflowId }   # 高危
odw_workflow_schedule_offline { spaceId: 7, workflowId }
```

## 7. 完善已有表的元数据（批量扫描 + 逐个完善）

给一张**已存在**的表补齐元数据：表描述、字段注释、受控属性（分层/业务域/数据域）、数据新鲜度契约。写工具是 `odw_update_table_metadata`（草稿级，`default` 下触发确认）。这不是建表——建新表仍走第 2 节。

批量扫描找缺口（复用读工具，无专门扫描接口）：

```
odw_search_tables  { spaceId: 7, database, tableLimit }          # 或 odw_export_metadata { spaceId: 7, kind:"tables", database }
  -> 据「表注释为空 / 与表名相同、字段注释缺失」挑出元数据薄弱的表，排出待完善清单
```

逐表完善：

```
odw_get_table_ddl { spaceId: 7, database, table }   # 或 { spaceId: 7, tableId }  -> 字段清单、现有注释、DDL
# 基于 DDL/字段/血缘提案。受控值只能取平台清单内编码；时间列必须是真实字段
odw_update_table_metadata { spaceId: 7,
  tableId,                                                  # 或 database + table
  tableComment?,
  attributes?: { layer?, businessDomain?, dataDomain? },   # 清单外的编码服务端一律丢弃
  fields?: [ { fieldName, comment }, ... ],                 # fieldName 必须是真实字段
  freshness?: {                                              # 数据新鲜度契约，mode 默认 column
    mode?:"column", loadedAtField,                         # loadedAtField 必须是真实时间列
    warnAfterCount?:1, warnAfterPeriod?:"day",           # 默认 T-1：预警/过期各 1 天
    errorAfterCount?:1, errorAfterPeriod?:"day"
  },
  description?:"完善元数据 <库>.<表>：<本次补了哪些>"
}
  -> 返回逐段 applied / skipped / failed；skipped 多为「值不在平台清单」或「字段不存在」
```

要点：

- 逐个完善 = 对清单里的表逐张调用，一张一确认，不要指望一次把整批自动写完。
- 受控属性与时间列都在**服务端硬校验**：编造的编码/列会被丢弃并写进 `skipped`，据此纠正后只重试该表。
- `dataDomain` 必须归属所选 `businessDomain`，否则被丢弃（业务域被丢时数据域一并丢）。
- 枚举取值本工具不写；`fields[].comment` 只写字段业务含义。
- 缺 `layer` 时服务端回落到表上已有分层；表本身也没有分层则该段进 `skipped`，需一并给出 `attributes.layer`。

## 失败恢复

- `odw_create_table` 失败 → 读取报错(表已存在/字段或类型非法/集群不可达);回 `40-ddl-standards.md` 修正后重新预览,不要盲目重试同一请求。
- `odw_publish_workflow` 失败 → 读取返回报错；结构问题回 draft 改后重走 preview；引擎问题提示检查 DolphinScheduler 配置。
- preview 的 `errors` 非空 → 不发布，逐条转成修复建议。
