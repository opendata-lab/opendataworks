# 巡检拆分：表级质量规则、清理候选与集群健康设计

> **范围（2026-12-23 用户决定）**：先做核心功能，即表级强/弱规则（计划 PR 1、PR 2，约 3,000 行）；清理候选、集群健康、删除巡检之后再做。新鲜度「到点检查」和大盘按分层覆盖统计暂不做。
>
> **规模预警**：新增约 4,200 行（生产约 2,950、测试约 1,250），删除约 4,900 行。调研时估算的新增 700～1,000 行不含强规则的检查节点，这部分约占 1,350 行。实施前需用户确认规模。见[执行计划](../plans/2026-12-23-inspection-split-plan.md)。

## 目标与边界

删除「巡检」（`InspectionService`、19 个规则实现、`inspection_record` / `inspection_issue` / `inspection_rule`），把有用的检查按成熟产品的分工放进四处：

- **表级数据质量**：规则配在表上，分强（不通过就阻断下游）、弱（只告警）。
- **运维**：任务失败已有运行失败消息和运行记录，不再重复。
- **数据总览**：新增「清理候选」。
- **集群健康**：仅平台管理员，按计算源现查。

依据为 2026-12-22/23 用户逐条确认的用例页（Claude Docs「ODW 巡检拆分方案」，用例 UC1、UC2、UC4～UC7；UC3 外部源表前置检查已去掉）和已确认的原型。

**不做**：治理评分、人员排行、KPI；跨表规则引擎、模板市场、全表盲扫；调度基线预测；旧巡检记录迁移；外部源表前置检查；不读写表的任务之间排序。

## 现状与接入点

行号基于 `origin/main@0cba319f`。Java 默认相对 `backend/core/src/main/java/com/onedata/portal/`，前端相对 `frontend/src/`。

| 环节 | 现状 | 本设计的处理 |
|---|---|---|
| 新鲜度 | `service/freshness/*` 已有表级契约（`table_freshness_config`，四种取值模式 column / custom_sql / partition / metadata，warn/error 阈值）和结果表（`table_freshness_result`）。`WorkflowFreshnessTrigger` 在工作流成功后检查它写入的表。UI 为 `views/datastudio/components/DataStudioRightPanelFreshness.vue`。 | 新鲜度变成质量规则的一种，复用 `FreshnessCheckService` 的取值逻辑；两张表迁入新表后删除。 |
| 待处理 | `mapper/PendingMapper.java:51-59` 的 `selectOpenQualityIssues` 读 `inspection_issue`。 | 改读 `table_quality_result` 中未解决的失败。 |
| 通知 | `dto/portal/NotificationModels.java:13,20` 已有 `CAT_QUALITY`，描述写的是「巡检规则」。 | 复用分类，改描述为表质量规则。 |
| 部署 | `service/WorkflowDeployService.java:322-515` 逐任务构建 `definitions` 和 `relationPayloads`（`:500-515` 按上游发边）。任务编码由 `DolphinSchedulerService.nextTaskCode()`（`:1481`）本地生成。 | 在同一处追加检查节点和改接边。 |
| 业务日期 | 工作流全局参数 `${biz_date}`（`SeaTunnelConfigRenderer.java:33-34`），部署时检查是否已定义（`WorkflowDeployService.java:669`）。 | 「业务日期分区」取 `${biz_date}` 的值，同样在部署前检查。平台不规定它是哪一天：值由用户在工作流全局参数里填写（常见为 `$[yyyy-MM-dd-1]`，即运行日前一天）。页面一律写「业务日期分区（dt = ${biz_date}）」，不写「当天」。 |
| 运行态同步 / 导入 | `WorkflowRuntimeSyncService` 按 taskCode 匹配 ODW 任务（`:569`）。 | 检查节点的编码在 ODW 有登记，同步和导入按编码跳过。 |
| 访问统计 | `service/audit/DorisAuditAccessSyncService` 把审计日志里的表引用计为访问。 | 跳过带 `/* odw_quality_check */` 标记的语句。 |
| 集群健康 | `service/HealthCheckService.java:257-280` 读 `DiskUsage`、`MemLimit`、`MemUsed`，Doris 2.x 没有这些列（#691）。巡检里有 `DorisNodeResources`、`ReplicaCount`、`TabletCount`、`TabletSize`（默认 1～10 GB，与 Doris 文档一致）、`SlowLargeQuery`、`UnpartitionedLargeTable` 六个处理器。 | 逻辑搬进新的 `ClusterHealthService`，修 #691 的列名。 |
| 数据总览 | `service/PortalOverviewService.java` 已有完整度、缺项 Top10、长期未访问。巡检有 `OrphanTables`、`DeprecatedTables` 处理器。 | 两条判定搬进总览，作为「清理候选」。 |
| 巡检入口 | 菜单 `router/navigation.js` 的「数据质量」指向 `/inspection`；`views/dashboard/OpsOverview.vue:396-430` 有三处跳 `/inspection`。 | 「数据质量」改指向新页面；运维概览的三处改跳新页面或删掉。 |

## 数据模型

Flyway：备份 PR #698 已在 `origin/main` 占用 V86。表质量规则使用 **`V87__table_quality_rules.sql`**，PR 2 使用 **V88**，删表的 PR 合并前重查尾号。

| 表 | 字段与约束 |
|---|---|
| `table_quality_rule` | id、table_id、rule_type（`ROW_COUNT` / `CUSTOM_SQL` / `FRESHNESS`）、strength（`STRONG` / `WEAK`）、params JSON、enabled、created_by / updated_by / 时间。索引 table_id。规则属于表，不随工作流版本回滚。 |
| `table_quality_result` | id、rule_id、table_id、rule_type、strength、status（`PASS` / `FAIL` / `ERROR`）、actual_value、message、trigger（`NODE` 检查节点 / `AFTER_RUN` 产出后异步 / `DEADLINE` 到点检查 / `MANUAL`）、workflow_id、workflow_instance_id、task_instance_id、resolved_at、created_at。索引 (table_id, created_at)、(rule_id, created_at)、(status, resolved_at)。同一规则后续一次 `PASS` 时，把它之前未解决的 `FAIL` 标记为已解决。 |
| `workflow_quality_check_node` | workflow_id、table_id、producer_task_id、dolphin_task_code、published_rule_hash、updated_at。V88 将主键改为 (workflow_id, table_id, producer_task_id)，同一生产者持续使用同一个检查编码。停用后清空 `published_rule_hash`，保留编码用于历史识别。 |

**params 形状**

- `ROW_COUNT`：`{scope: "BIZ_DATE_PARTITION" | "TABLE", partitionColumn, minRows}`。不分区的表只能选 `TABLE`。`BIZ_DATE_PARTITION` 检查 `partitionColumn = ${biz_date}`；检查节点里由 Dolphin 替换参数，产出后异步检查和立即检查时，平台用该工作流实例实际解析出的 `biz_date` 值（立即检查没有实例时让用户填日期）。
- `CUSTOM_SQL`：`{sql, op: "=" | ">=" | "<=" | ">" | "<", expected}`。sql 必须是一条只读 SELECT，返回一行一列数值，与 DataWorks 一致。
- `FRESHNESS`：现有新鲜度契约的字段（mode、loadedAtField、loadedAtQuery、partitionFormat、filterExpr、errorAfterCount、errorAfterPeriod），加上 `deadline: "HH:mm"`（弱规则按钟点检查用）。选强规则时，mode 只能是 column 或 partition。

**迁移**：V87 把 `table_freshness_config` 每行转成一条 `FRESHNESS / WEAK` 规则（enabled 照搬），把 `table_freshness_result` 转成结果行（pass → `PASS`，warn / error → `FAIL`，runtime_error → `ERROR`）。`data_table.freshness_status` / `freshness_checked_at` 继续维护，现有列表和筛选不用改。旧的两张表在 PR 4 删除。

## 强规则：自动插入的检查节点（UC1、UC4）

强规则不在 ODW 建任务，发布工作流时由部署过程生成只存在于 Dolphin 的派生节点。

1. **找产出任务**。工作流内写某张表的任务（`table_task_relation` 的 write 关系），且这张表有启用的强规则。#696 之后不能再新增多产出者；存量里同一工作流有多个产出者的表，每个产出者后面各插一个检查节点。
2. **生成节点**。每个（工作流、表、产出任务）一个 SQL 节点，名称为「质量检查：库.表」。这张表的多条强规则合成一条语句，每条规则一列：
   - Doris：`SELECT /* odw_quality_check */ non_nullable(IF((<规则取值>) >= 100, 1, NULL)) AS r1, … `，任一列为 NULL 即报错（spike A11 和 12-22 端到端测试已验证）。
   - MySQL：每条规则一个两行标量子查询，不满足时报 ERROR 1242（12-22 已验证）。
   - 其他数据源类型不允许配强规则（保存时拦）。
   - 规则取值：行数下限为 `SELECT COUNT(*) FROM db.t [WHERE <partitionColumn> = '${biz_date}']`；自定义 SQL 为用户的 SELECT；新鲜度为 `SELECT MAX(<字段或分区值>) FROM db.t`，与 `${biz_date}` 比较。
   - **待验证**：Doris 2.1.11 上 `non_nullable(IF((标量子查询) >= N, 1, NULL))` 在多列中报错的行为，作为 PR 2 的端到端锚点。
3. **数据源**。所有产出类型均使用该表所在空间数据源已同步的 `dolphin_datasource_id`。SQL 产出任务在同一数据源执行时，两者使用相同的数据源编号。找不到数据源时发布前报错。
4. **改接依赖**。在 `relationPayloads` 里加 P → C，并把所有前驱为 P 的边改为前驱 C；P 有多张带强规则的表时，每个下游都依赖全部检查节点。ODW 自己的依赖图、成环检查、单产出者检查都不包含检查节点。
5. **编码稳定**。从 `workflow_quality_check_node` 取已有编码，没有就用 `nextTaskCode()` 生成并登记。规则全部删除或停用后，下次发布去掉节点并将登记行标为停用。重新启用同一个产出任务和表时沿用原编码。
6. **需重新发布**。对规则集合做 hash，与 `published_rule_hash` 比较，不一致就在工作流列表、详情和画布上显示「需重新发布」。这个状态现算，不存字段。发布预览增加「质量检查」一节，列出节点的新增、修改、删除（`WorkflowPublishService` 的比较结果加一类）。
7. **结果记录**。执行监控同步到检查节点的任务实例结束后，平台对这张表的每条强规则执行一次取值查询（不报错的版本），逐条写 `table_quality_result`（trigger=`NODE`），实际值和通过与否由平台计算，节点失败与否以 Dolphin 为准。同步任务在最近运行窗口内按任务实例读取 Dolphin 的已执行 SQL，从标记定位已发布的规则快照。取值在节点结束后进行，可能与节点执行时有差异。
8. **跳过**。运行态同步和导入时，编码登记在 `workflow_quality_check_node` 里的节点不当作 ODW 任务。血缘一致性检查天然不涉及它（没有 ODW 任务行）。访问统计跳过带标记的语句。
9. **展示**。画布在产出任务上显示「质量检查 N」小标记（N = 强规则条数），点开列出规则；运行记录里，检查节点作为子行挂在产出任务下，写明规则和实际值。提供「从产出任务重跑」（Dolphin `startNodeList` + `TASK_POST`，见 `service/dolphin/DolphinOpenApiClient.java:845-846`）和「重跑检查」（只跑检查节点）。

## 弱规则（UC2、UC4）

- **产出后异步检查**。把 `WorkflowFreshnessTrigger` 推广为 `QualityAfterRunTrigger`：工作流成功后，对它写入的表执行全部弱规则（trigger=`AFTER_RUN`）。每 5 分钟同步时，把近 24 小时内结束的成功实例都交给它，按「规则 + 实例号」在结果表里去重（不和运行记录缓存比较：打开工作流详情也会刷新缓存）。补数实例只跑与业务日期相关的规则，不跑新鲜度。自定义 SQL 里业务日期必须写成带引号的 `'${biz_date}'`。旧接口 `POST /tables/{id}/freshness/check` 已无页面调用，删除。
- **到点检查**。新鲜度弱规则设了 `deadline` 时，分钟级任务找出今天已过截止时间、且今天还没有通过记录的规则，执行一次（trigger=`DEADLINE`）。到点仍是旧数据就写 `FAIL`。
- 同一规则同一天的到点检查只做一次，靠「今天是否已有该规则 trigger=DEADLINE 的结果」判断。

## 待处理与通知

- `PendingMapper.selectOpenQualityIssues` 改为查 `table_quality_result` 里 status 为 `FAIL` 且未解决的记录，按规则只取最近一条。可见性沿用 `PendingService` 现有的空间过滤。
- 收件人：强规则发表负责人和工作流负责人（同一人只发一次），弱规则发表负责人。复用 `NotificationService` 的偏好和去重。
- 解决：同一规则后续一次 `PASS` 时写 resolved_at，待处理项随之消失。

## 接口与页面

路径相对 `/api/v1`。权限沿用表的可见性和写权限：能写表的人能配规则，能看表的人能看结果。

| 接口 | 用途 |
|---|---|
| `GET/POST/PUT/DELETE /tables/{id}/quality-rules[/{ruleId}]` | 表上的规则增删改。保存强规则时校验数据源类型；新鲜度强规则只允许 column / partition 模式；`CUSTOM_SQL` 只允许一条只读 SELECT。返回受影响的工作流。 |
| `POST /tables/{id}/quality-rules/{ruleId}/check` | 立即检查（trigger=`MANUAL`），也用作自定义 SQL 的「试运行」。 |
| `GET /quality/summary` | 质量大盘：今天检查次数、未通过（强/弱）、近 7 天通过率、有规则的表 / 表总数、近 7 天问题最多的表（含负责人）、按分层的规则覆盖。 |
| `GET /quality/rules` | 规则配置页：按表名、强弱筛选，分页。 |
| `GET /quality/results` | 运行记录页：按表名、结果、时间筛选，分页；带任务实例链接。 |
| `GET /tables/{id}/quality-summary` | 表详情只读摘要。 |
| `GET /workflows/{id}` | `qualityChecks` 字段提供画布小标记和「需重新发布」状态。 |

页面（以原型为准）：

- Data Studio 右侧面板的「数据新鲜度」页签改为「数据质量」：规则列表（强/弱、最近 7 次）、立即检查、添加/编辑抽屉。抽屉选规则类型；新鲜度的强/弱切换时，检查方式随之变化（弱：截止时间；强：最新分区或时间字段 ≥ 业务日期）；显示保存后需重新发布的工作流。
- 表详情：只读一行「N 条规则 · 最近结果」。
- 数据治理 →「数据质量」（路由 `/quality`，取代 `/inspection`）：三个页签，质量大盘、规则配置（添加时可选表，与表面板共用同一个抽屉）、运行记录。
- 工作流：顶部「需重新发布」提示，任务上的小标记，发布预览中的「质量检查」一节。
- 运行记录：检查节点子行和两种重跑。
- 首页待处理：「强规则 / 弱规则」两类取代原「质量」项。

## 清理候选（UC6）

在 `PortalOverviewService` 增加 `cleanupCandidates`，按当前空间可见的表计算两类：

- **孤立表**：没有上下游血缘、没有产出任务，且 90 天没有访问。判定搬自 `OrphanTablesRuleHandler`（无血缘、存在超过 30 天）和 `ZombieTablesRuleHandler`（长期无访问，原默认 60 天，按原型改为 90 天）。
- **已废弃仍有下游**：表状态为废弃，但仍有任务读它。判定搬自 `DeprecatedTablesRuleHandler`。

前端在 `views/dashboard/DataOverview.vue` 增加「清理候选」区块，两个页签，点击跳表详情。

## 集群健康（UC7）

- 新增 `ClusterHealthService`，接口 `GET /compute-sources/{id}/health`（`@RequireRole("admin")`，仅 Doris）。打开时现查，不存历史：
  - 节点：`SHOW BACKENDS` 读 Alive、MaxDiskUsedPct、AvailCapacity、TotalCapacity、TabletNum；内存显示「不可用」（修 #691，同一解析给备份恢复的容量检查复用）。
  - 近 24 小时慢查询前 20：搬自 `SlowLargeQueryRuleHandler`。
  - 副本异常、tablet 过大 / 过多、未分区大表：搬自对应处理器。
- 阈值：单 tablet > 10 GB 过大；分区 < 1 GB 却有多个分桶算过多；未分区且 > 200 GB 算大表；慢查询 > 60 秒。默认取 [Doris 分桶文档](https://doris.apache.org/docs/4.x/table-design/data-partitioning/data-bucketing/)。平台管理员可修改，存一张单行设置表 `cluster_health_setting`（V87 一起建）。
- 前端：`views/settings/DataSourceManagement.vue` 的计算源行「更多 → 集群健康」打开抽屉，顶部有「阈值设置」和「刷新」。

## 删除巡检

- 后端：`InspectionService`、`service/inspection/*`（19 个处理器和支撑类）、`InspectionController`、`scheduled/InspectionScheduledTask`、实体 `InspectionRecord` / `InspectionIssue` / `InspectionRule` 和 mapper。`TableMetadataVersionService.TRIGGER_INSPECTION_FIX`（`:46`）不再产生，历史版本里的这个值原样保留、界面显示为「巡检修复（已下线）」。
- 前端：`views/inspection/InspectionView.vue`、`api/inspection.js`、路由、菜单，`OpsOverview.vue`、`objectLocation.js`、`spaceScope.js`、`demo/mockServer.js` 中的引用，新鲜度面板里的「巡检」触发类型文字。
- PR 4 删除 `inspection_record`、`inspection_issue`、`inspection_rule`（V89）。旧记录不迁移（用户已确认）。`table_freshness_config`、`table_freshness_result` 仍被新鲜度检查与历史读取使用，2026-12-23 实施时调整为后续再删，见 `docs/TODO.md`。

## 取舍

- **新鲜度并入规则表**，而不是两套表并存：质量大盘和运行记录只查一张结果表，代价是一次数据迁移。新鲜度的四种取值模式原样保留。
- **结果由平台重算**，而不是解析 Dolphin 任务日志：日志格式随版本变，重算只多一次轻量查询。
- **检查节点编码登记表**，而不是在节点名称或描述里打标记：同步和导入只认一个来源，用户在 Dolphin 改名也不会误判。
