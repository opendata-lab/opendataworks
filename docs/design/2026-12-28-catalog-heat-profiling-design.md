# 目录热度排序与字段剖析设计

2026-12-28 · [实施计划](../plans/2026-12-28-catalog-heat-profiling-plan.md)

分析师在约千张表里筛业务域后直接找常用表。开发打开详情，每次挑一到五列看同一批数据的空值、去重数和分布。两项共用现有表权限，无新增表、Flyway 迁移、定时作业或 DataAgent 调用。

## 目录热度

### 现状与口径

[V48__dashboard_access_statistics_summary.sql](../../backend/app/src/main/resources/db/migration/V48__dashboard_access_statistics_summary.sql) 已有 `doris_audit_access_checkpoint` 与 `table_access_daily`。[DorisAuditAccessBatchService.java](../../backend/core/src/main/java/com/onedata/portal/service/audit/DorisAuditAccessBatchService.java) 汇总 Doris 访问。[DorisTableAccessService.java](../../backend/core/src/main/java/com/onedata/portal/service/DorisTableAccessService.java#L245) 对有成功同步记录的源批量取数，[TableAccessDailyMapper.xml](../../backend/core/src/main/resources/mapper/TableAccessDailyMapper.xml#L74) 的 `selectDashboardAggregates` 累加 `total_access_count`。总览只显示前十，不能在其结果上再筛选。[DataTableQueryService.java](../../backend/core/src/main/java/com/onedata/portal/service/DataTableQueryService.java#L294) 的详情已区分无统计和部分统计。

沿用含今天的近 30 个自然日，计查询和任务读写，不计门户页面浏览。

热度排序前先修正计数口径（[待办](../TODO.md)「访问统计把平台账号的系统语句算作读访问」）：备份期间平台后台账号执行的 `SHOW PARTITIONS FROM <库>.<表>` 会被 [DorisAuditAccessSyncService.java](../../backend/core/src/main/java/com/onedata/portal/service/audit/DorisAuditAccessSyncService.java) 记成一次读。同步时跳过以 `SHOW` 开头的语句，与现有 `__internal_schema` 过滤放在同一处。只改之后的同步，不回算历史汇总。沿用现有物理键归一化（计算源、库、物理表名）和检查点状态。

| 状态 | 显示和排序 |
| --- | --- |
| Doris 已成功同步且窗口内有访问 | 千分位次数和相对条。覆盖不足或同步降级仍显示已有计数，提示“仅已同步数据”和覆盖起点 |
| 已有可用汇总，窗口内没有访问行 | 灰色 0，参与数字排序 |
| 非 Doris、无成功同步、DISABLED 或 UNAVAILABLE | `null`，显示“未知”及原因。热度升序、降序均在所有数字之后 |

### 查询顺序与 API

[PortalSearchController.java](../../backend/api/src/main/java/com/onedata/portal/controller/PortalSearchController.java) 的 `GET /v1/portal/catalog/tables` 已接受 `spaceId,sourceId,db,layer,businessDomain,dataDomain,owner,q,page,size`。新增 `favoriteOnly=false` 和 `sort=default|hot_desc|hot_asc|updated_desc|name`，非法枚举拒绝。保持 `/search`、`/catalog/tree` 和总览接口不变。

1. 在 [PortalSearchService.java](../../backend/core/src/main/java/com/onedata/portal/service/PortalSearchService.java#L88) 沿用 `spaces.readable`、逐空间查可见表与字段、按表 ID 合并、`filterTables`。收藏过滤要求同一个可见 `SpaceItem` 同时满足指定来源、搜索命中和本人收藏，详情和星标沿用该空间。无权表或仅靠隐藏列命中的表不计入结果、总数和热度比例。
2. 在分页前，按剩余表 ID 批量取 `DataTable.dorisUpdateTime` 等物理信息，复用 `DorisTableAccessService` 的检查点批读与聚合索引，`hotStart=historyStart=今天−29天`。仅取所需源，映射回已授权的表。空集直接返回。不得逐表调详情或把全源聚合传给前端。
3. 默认沿用相关性和原顺序。热度先按是否未知，再按次数指定方向，最后按数值表 ID 升序。最近更新按采集的物理数据更新时间降序，缺失置底，表名按名称升序，同值均按 ID。排序后才分页。约千张表复用现有内存合并，避免另建榜单。
4. 扩展 [PortalSearchDtos.java](../../backend/core/src/main/java/com/onedata/portal/dto/portal/PortalSearchDtos.java) 的 `CatalogTablesResponse`，保留 `items,total,page,size,facets`，增加按本页表 ID 索引的 `metrics`（`accessCount30d,coverageStart,partialAccessStats,status,updatedAt`）和筛选后全结果的 `maxAccessCount30d`。不改变共享 `SearchItem`。未知与 0 在序列化和前端都显式区分。

### 原型 catalog

在 [DataCatalog.vue](../../frontend/src/views/discovery/DataCatalog.vue) 的 `/catalog` 保留目录树，业务域、数据域下拉与树共用查询参数。关键词、分层、来源、负责人、只看收藏和五项排序在同一筛选区，排序靠右。改条件回第一页，路由保留选择，清空恢复默认。列表按表名与收藏星、说明与库、分层、业务域/数据域、负责人、近 30 天访问、最近更新排列。正值条相对全结果最大值，列头说明来源和窗口，逐行提示覆盖日期。表名跳 `/tables/{id}?spaceId=…`。不改变全局搜索行的展示。

## 字段剖析

### 当前限制与权限

现有 `GET /v1/tables/{id}/column-values` 面向枚举候选。[DataTableQueryService.java](../../backend/core/src/main/java/com/onedata/portal/service/DataTableQueryService.java#L196) 与 [DorisConnectionService.java](../../backend/core/src/main/java/com/onedata/portal/service/DorisConnectionService.java#L685) 限制返回的分组，无法保证输入只取一万行。原接口保持不变。

[DataSpaceAdvice.java](../../backend/api/src/main/java/com/onedata/portal/controller/DataSpaceAdvice.java) 给表控制器绑定唯一 `spaceId`。[DatasourceSubjectAccessService.java](../../backend/core/src/main/java/com/onedata/portal/service/DatasourceSubjectAccessService.java#L55) 的 `openPrincipalConnection(...,true)` 仍按当前角色选账号，开发和管理员可能用写账号。这里明确用**本人有权进入的当前空间中该源的 VIEWER 账号**。现有账号按空间角色配置，没有另一个个人数据库密码。

- 候选、预览、运行均先用 [DataTableService.java](../../backend/core/src/main/java/com/onedata/portal/service/DataTableService.java#L98) 的 `requireVisible`、`visibleFields` 校验本人、空间、有效表和可见列。再从绑定的活动源以 `open(source(clusterId),"VIEWER",database,true)` 取连接，复用元数据 reader 枚举只读账号可读列。只允许两者交集。禁止借用平台、调度、其他空间或权限更高的账号。
- 本人不可见字段不返回名称。本人看得到元数据但 VIEWER 不能读的字段显示“无权限”且禁选。权限无法验证时拒绝，运行重新校验全部列和分区，任一不合格整次拒绝。数据源、库、物理表名均由表 ID 解析。
- 仅支持 Doris 文本、数值和日期时间列。分区候选沿用 [DorisConnectionService.java](../../backend/core/src/main/java/com/onedata/portal/service/DorisConnectionService.java#L789) 的 SHOW PARTITIONS 读取与 [TablePartitionInfo.java](../../backend/core/src/main/java/com/onedata/portal/dto/TablePartitionInfo.java)，在同一只读身份下执行。按可比较的日期分区范围上界标最新并默认选中，无法判定最新时让用户明确选分区或全表，不把名字字典序当日期。非分区表固定全表。

### 请求与计算

同一前缀 `/v1/tables/{id}/profile`，均带 `?spaceId=…`。仅 API 和 Vue 页面使用，不开放 MCP 工具。

| 操作 | 输入和响应 |
| --- | --- |
| `GET /options` | 返回引擎支持状态、字段 ID/名称/说明/类型/可选性、分区 ID/名称/范围及可用估算行数。只查元数据 |
| `POST /preview` | `{fieldIds,partitionId}`，1–5 个不重复字段，显式 null 表示全表。返回将执行的只读 SQL、范围与统计说明，不读样本 |
| `POST /run` | 同上加页面生成的 `queryId`。同步返回 `queryId,scope,sampleRows,limit,estimatedRows,elapsedMs,columns`。每列有空值数/率、非空去重数、类型特征与分布，不返回明细行 |
| `POST /cancel` | `{queryId}`，只取消本人本空间本表的该次查询，返回是否找到并请求取消，不暴露他人执行信息 |

预览和运行共用一个生成器。只接受 ID，按权威元数据引用和转义标识符，禁止传入 SQL、自由条件和 LIMIT。示例按 [Doris SELECT 的显式分区语法](https://doris.apache.org/zh-CN/docs/dev/sql-manual/sql-statements/data-query/SELECT/) 生成，实际版本在实施时验证。

```sql
SELECT `status`, `amount`
FROM `sales`.`orders` PARTITION (`p20261227`)
LIMIT 10000
```

全表省略 PARTITION。一次读取所选列，JDBC 逐行在服务端累加，不把明细传到浏览器。取引擎本次返回的前 10,000 行，不随机、不排序、不保证多次结果一致。LIMIT 限制返回行数，不能承诺底层扫描量。使用实际读取行数 N，不为判断总数多查一行或执行全表 COUNT。达到上限统一标样本，估算总数只作提示。避免对每列分别 LIMIT 导致样本不一致。

| 统计项 | 定义 |
| --- | --- |
| 共同 | NULL 数除以 N，非 NULL 值去重。N 为 0 显示“当前范围无数据”。全 NULL 列空值率 100%、去重数 0、无最值 |
| 文本 | 空串率以 N 为分母。非空值频次降序，同频按值排序取前 10，NULL 另标灰，区别字符串 "NULL"。样本内全部唯一时省略值分布 |
| 数值 | 非空最小、最大、平均，零值占 N 的比例。保留十进制精度，唯一 ID 显示样本内唯一提示 |
| 日期时间 | 非空最早和最晚，沿用字段精度 |

单次查询建议超时 20 秒。按 [DataQueryService.java](../../backend/core/src/main/java/com/onedata/portal/service/DataQueryService.java#L300) 的取消方式，剖析服务仅临时登记 `(subjectId,spaceId,tableId,queryId)` 和取消标记、当前 Statement，重复活动键拒绝。校验前登记，执行前与读行时检查标记，取消调用 `Statement.cancel()`。超时、取消、异常和成功均在 finally 释放连接与登记项。只保留本次聚合所需值，设置累计读取字节上限，超限明确失败，不截取部分值伪造去重数。结果不写查询历史、审计、日志、数据库、共享缓存或浏览器持久存储。

### 原型 profile

[TableDetail.vue](../../frontend/src/views/TableDetail.vue) 目前是连续的概览、血缘、关联任务和字段区块。保留对象头、收藏、编辑与原有链接，按“概览 / 字段 / 字段剖析 / 血缘 / 数据质量”组织，关联任务随血缘，备份留在概览。非 Doris 剖析页签禁用并说明原因。

顶部选范围、提示截取规则、查看 SQL 和开始剖析。左侧搜字段名和说明，按全部/文本/数值/日期过滤，显示已选数和清空。第六列禁选。右侧初始引导，运行时显示 SQL、已用时间及取消，结束后显示范围、样本行数、估算总数、耗时和“样本内”，下接列对照表（字段、类型、空值率进度条、样本内去重数和特征）与分列详情，文本频次用水平条和次数，数值和日期用指标值。空、报错和取消分别展示。切表、切空间、离开或更改选择时取消旧请求、清空结果并忽略迟到响应。不开后台剖析、历史趋势或模型分析。
