# 数据新鲜度（Freshness）检查

## 功能概述

数据新鲜度检查回答一个问题：**这张表的数据，是否在约定的时限内更新了？** 设计对齐 dbt 的 `source freshness`——由用户为表显式声明「用哪个时间字段」和「多久算 warn / 多久算 error」，未配置契约的表不参与检查、不产出结论。

心智模型就是一段契约：

```
表 orders
  时间字段: _etl_loaded_at
  warn_after:  2 小时
  error_after: 4 小时
  filter:      env = 'prod'    # 可选
```

## 为什么不靠元数据更新时间自动判断

一个常见的误解是「看表最后一次被写的时间就行」。实际不行：`information_schema.tables.UPDATE_TIME` 只能**证伪**，不能**证实**——

- 空导入、重跑写入同一批数据、compaction 都会推进它；
- 全量覆盖（`insert overwrite`）把昨天的数据再写一遍，它照样前进。

要判断「新数据到底写没写、还是又是昨天那批」，只有**数据自身携带的时间标记**能做到（业务时间列或分区值），因为 `information_schema` 里根本不包含「这批数据是哪天的」这个信息。因此本功能不做任何从命名规范、调度 cron、行数变化去推断阈值的「猜测」——猜出来的只会是骗人的绿灯。

## 四种取值模式

模式由用户显式选择，没有自动阶梯、没有自动兜底。

| 模式 | 取数方式 | 能发现「写入了旧数据」 | 何时用 |
| --- | --- | --- | --- |
| `column` | `SELECT MAX(\`col\`)` | ✅ | 首选。表有加载时间列或业务时间列（`etl_time` / `order_time` / `event_time`） |
| `custom_sql` | 用户查询包成标量子查询取时间戳 | ✅ | 加载时点需要自定义算法（对齐 dbt 1.10 `loaded_at_query`）。与 `column` 互斥 |
| `partition` | `SHOW PARTITIONS` 解析最新分区业务日期 | ✅ | 大表、按天分区（`ds` / `dt`），`MAX()` 成本高时零扫描 |
| `metadata` | `information_schema.tables.UPDATE_TIME` | ❌ | 兜底档，见下方说明 |

`column` / `custom_sql` 的「快照时间」取自 Doris 侧同一条 SQL 的 `NOW()`，避免门户与 Doris 时钟偏差。

### metadata 模式的局限（重要）

`metadata` 模式**只能发现「没人写了」**（任务挂掉、表被遗弃 → `UPDATE_TIME` 长期不动），**发现不了「写进去的是旧数据」**。选它就意味着接受这个局限。只有当表既没有可用时间列、也没有分区时，才退到这一档；能上其他三种就别用它。

### partition 模式的语义提醒

`partition` 比较的是**分区值解析出的业务日期**（`ds=20260806` → `2026-08-06`），不是分区的物理写入时间。注意它的 age 语义：一张 T+1 日表，正常情况下 `max(ds)` 就是昨天，`age` 恒在 24～48 小时之间。阈值要按「今天几点还没出昨天的数」来设，**不能**照搬「2 小时没更新就告警」的直觉，否则天天误报。`partitionFormat` 应写成匹配分区名数字串的格式，如 `yyyyMMdd`。

## 契约只有表级一层

**每张表各自声明自己的 SLA**（对齐 dbt——每个 source 在 `sources.yml` 里各自写 `freshness`）。没有规则级默认、没有按 layer 兜底、没有继承。

- 新鲜度配置保存在 `table_quality_rule`。每条规则独立配置取值方式、时效阈值和可选过滤条件。
- `enabled = 0` 显式关闭该表检查（等价 dbt 的 `freshness: null`）。
- `warnAfter` 与 `errorAfter` 都没配 → 该表不检查。

> 初版曾设计「表级 + 规则默认」两层逐字段合并（`rule_config.defaults[]` 按 layer/库给一批表兜底阈值）。评审时去掉了——「一次给整个 layer 设 SLA」的便利，抵不上多一层配置存储与继承推理的复杂度；每张表显式声明更符合事件驱动、每表契约的模型。

运行期参数（不是契约、是运维旋钮）在 `application.yml`：

```yaml
freshness:
  check:
    enabled: true                     # 工作流完成后触发检查的开关
    query-timeout-seconds: 30
```

## 状态判定

```
age = snapshotted_at - max_loaded_at

max_loaded_at 为空          -> error        (reason = never_loaded)
age >  errorAfter           -> error
age >  warnAfter            -> warn
否则                        -> pass
SQL 失败 / 超时 / 列不存在  -> runtime_error
```

- 比较用**严格大于**：`age` 恰好等于阈值判 `pass`（对齐 dbt `Time.exceeded`）。先判 error 后判 warn。
- 「从未加载」显式判 `error` 且带 `reason = never_loaded`，问题描述直接说「该表从未产出过数据」，而非甩一个天文数字延迟。
- `runtime_error` 独立于 `pass`：检查没跑成功不等于数据新鲜。

## 配置和查看表质量规则

在 Data Studio 打开表的「数据质量」页签。空间管理员可添加行数下限、数据新鲜度和自定义 SQL 规则。规则列表显示强弱、最近结果和最近七次检查。

- 弱新鲜度使用上面的时效阈值。写表工作流成功后，平台通过该空间的只读数据源账号异步检查。未通过时通知可见该表的负责人，并进入首页「弱规则」待处理。同一规则后续检查通过后，早先的未通过记录会标记为已解决。
- 强新鲜度比较时间字段或最新分区是否到达业务日期。强规则配置用于发布工作流时生成检查节点。
- 行数下限可检查整表。分区表还可检查「业务日期分区（dt = ${biz_date}）」。业务日期取工作流实例的全局参数 `biz_date`，例如在工作流中配置 `$[yyyy-MM-dd-1]`。没有实例时，「立即检查」会提示输入业务日期。
- 自定义 SQL 使用一条只读 SELECT，返回一行一列数值。例如用 `SELECT COUNT(*) FROM orders WHERE amount < 0` 和期望值 `= 0` 检查负金额。可在规则抽屉试运行，预览实际值。

数据治理 → 数据质量提供「质量大盘」「规则配置」和「运行记录」。表详情提供只读摘要，工作流详情继续提供与该工作流关联的新鲜度历史。新鲜度仍维护表列表使用的 `freshness_status` 和 `freshness_checked_at`。

## 缺少可判定字段的表怎么办

全量覆盖、没有任何时间列、也没有分区的表，当前**无法可靠判定新鲜度**。对这类表，正确做法不是编一个假的 `pass`，而是：

- 面板上它就是「未纳入新鲜度管理」，不给假绿灯；
- 推动补一列写入时间戳（如 `etl_time DATETIME`），一次 DDL 换永久可检。这也是 dbt 生态里 `_etl_loaded_at` 成为惯例的原因。

## REST 接口

表规则使用 `/v1/tables/{id}/quality-rules` 增删改查，使用 `/v1/tables/{id}/quality-rules/{ruleId}/check` 立即检查。旧新鲜度配置接口读写该表第一条弱新鲜度规则，旧新鲜度历史接口继续用于工作流与表详情。当前质量结果存入 `table_quality_result`。

## 常见故障排查

- **结果一直 `runtime_error`**：检查契约的时间字段/分区格式/自定义查询是否正确、检查账号是否有该表读取权限、Doris 连通性与表是否存在。
- **`partition` 模式总是 error**：确认 `partitionFormat` 匹配分区名中的数字串，以及阈值是否按 T+1 的 age 语义设置（日表 age 恒 ≥ 24h）。
- **`metadata` 模式看着正常但数据其实是旧的**：这是该模式的固有局限，换用 `column` / `custom_sql` / `partition`。
- **配了契约却不检查**：确认 `enabled` 未被置为关闭、且至少配置了一档阈值（warn 或 error），否则视为未配置。
