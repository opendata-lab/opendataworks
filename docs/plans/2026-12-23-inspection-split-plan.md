# 巡检拆分执行计划

> **规模预警**：新增约 4,200 行（生产约 2,950、测试约 1,250），删除约 4,900 行。调研时估算新增 700～1,000 行，不含强规则检查节点。先确认规模再实施。详见[设计](../design/2026-12-23-inspection-split-design.md)。

## 交付顺序

**2026-12-23 用户决定：先做核心功能**——PR 1、PR 2（表级强/弱规则）。PR 3（清理候选、集群健康）和 PR 4（删除巡检）之后再做，在此之前巡检照常保留。核心部分先不做新鲜度「到点检查」和大盘的按分层覆盖统计，记入 backlog。

拆四个 PR，按顺序合并。新增行数为估计值，测试含前后端。每个 PR 描述逐项写锚点结果、证据和未运行原因。

| PR | 交付 | 后端生产 | 前端生产 | 测试 | 合计 | 锚点 |
|---|---|---:|---:|---:|---:|---|
| 1 | 规则与结果表、新鲜度迁移、弱规则、数据质量面板和「数据质量」三页签、待处理与通知 | 650 | 600 | 350 | 1,600 | UC2、UC4（弱） |
| 2 | 强规则检查节点、需重新发布、发布预览、同步/导入跳过、结果记录、画布标记、运行记录展示、访问统计排除 | 700 | 250 | 450 | 1,400 | UC1、UC4（强） |
| 3 | 数据总览清理候选、集群健康（含 #691）与阈值设置 | 400 | 200 | 300 | 900 | UC6、UC7 |
| 4 | 删除巡检和旧新鲜度表、菜单与运维概览改链接 | 50 | 0 | 50 | 100（另删除约 4,900） | UC5 |
| **合计** | | **1,800** | **1,050** | **1,150** | **4,000**（核心 PR 1+2 约 3,000） | |

## PR 1　规则、弱规则与页面

- [ ] `V87__table_quality_rules.sql`：建 `table_quality_rule`、`table_quality_result`、`workflow_quality_check_node`、`cluster_health_setting`；迁移 `table_freshness_config` / `table_freshness_result`。合并前重查尾号。
- [ ] 新增 `service/quality/`：规则增删改（校验数据源类型、新鲜度强规则的模式、自定义 SQL 只读单语句）、取值查询（行数、自定义 SQL、新鲜度复用 `FreshnessCheckService`）、结果写入与解决、`QualityAfterRunTrigger`（取代 `WorkflowFreshnessTrigger`）。
- [ ] 新增 `QualityController`、`TableQualityController`（接口见设计）。`PendingMapper.selectOpenQualityIssues` 改读结果表；`NotificationModels` 的 `CAT_QUALITY` 改描述；通知收件人按强/弱区分。
- [ ] 前端：`DataStudioRightPanelFreshness.vue` 改为 `DataStudioRightPanelQuality.vue`（规则列表、抽屉、立即检查）；新增 `views/quality/QualityView.vue`（质量大盘、规则配置、运行记录）、`api/quality.js`；路由 `/quality`，菜单「数据质量」指向它；`TableDetail.vue` 加只读摘要；`HomeView` 待处理文案。
- [ ] **UC2** 给表配「新鲜度（弱）」：工作流成功后自动检查（trigger=AFTER_RUN），数据过期时写 FAIL，表负责人收到消息并进待处理，下游照常运行；之后产出并检查通过，待处理消失。
- [ ] **UC4（弱）** 自定义 SQL `SELECT COUNT(*) … WHERE amount < 0`、期望 = 0：有负数时 FAIL 并写实际值；试运行返回值正确；含写语句或多语句的 SQL 保存被拒。
- [ ] 迁移：PR 1 不删 `PendingMapper` 对 `inspection_issue` 的读取以外的巡检代码；质量待处理改读结果表后，巡检自身的问题仍在巡检页查看。迁移前已有的新鲜度配置和结果迁移后条数一致，`data_table.freshness_status` 继续更新。DuckDB 锁住结果查询和大盘统计 SQL。

## PR 2　强规则检查节点

V88 扩展登记主键以支持存量多产出者，按检查编码与规则哈希保存已发布快照。详情接口附带画布信息，待重新发布状态同时出现在工作流列表。运行记录复用实例的展开表格。

- [x] `WorkflowDeployService`：构建定义后追加检查节点（Doris / MySQL 两种写法、数据源选择、`${biz_date}` 检查），改接依赖，登记编码。`WorkflowPublishService` 的比较加「质量检查」一类，`published_rule_hash` 决定「需重新发布」。
- [x] `WorkflowRuntimeSyncService`、`WorkflowDefinitionLifecycleService`：登记的编码跳过。`DorisAuditAccessSyncService`：跳过带 `/* odw_quality_check */` 的语句。
- [x] 执行监控：检查节点任务实例结束后逐条计算实际值写结果（trigger=NODE），失败时通知表负责人和工作流负责人。
- [x] 前端：工作流详情「需重新发布」提示和发布预览一节；画布任务小标记；运行记录子行，「从产出任务重跑」「重跑检查」。
- [ ] **UC1**（本地 Dolphin 3.2.2 + Doris 2.1.11 端到端）：dws 表配「行数下限 100（强，业务日期分区，biz_date = $[yyyy-MM-dd-1]）」→ 工作流显示需重新发布 → 发布预览列出新增节点 → 发布 → 产出任务写 50 行，检查节点 FAILURE、下游无实例，结果表有实际值 50，待处理和消息到达；补数写够后「从产出任务重跑」通过，待处理消失。再改规则，节点编码不变。
- [ ] **UC4（强）** 一张表两条强规则（行数下限 + 自定义 SQL）合成一个节点；只有一条不通过时节点失败，结果表逐条正确。Doris 多列 `non_nullable(IF((标量子查询)…))` 报错行为在此实测。MySQL 目标表（SeaTunnel 导出）的强规则同样阻断。
- [ ] 运行态同步：Dolphin 侧有检查节点的工作流同步回 ODW，不产生新任务、不报差异；访问统计不计检查 SQL。

## PR 3　清理候选与集群健康

- [x] 清理候选放在新的 `CleanupCandidateService`（接口 `GET /portal/overview/cleanup`，`DataOverview.vue` 新区块 `CleanupCandidates.vue`），不改总览主接口。孤立表 = 无上下游血缘、无产出任务、建表满 30 天、90 天无访问（复用 `DorisTableAccessService` 的冷表判定，访问统计未就绪时不判定并显示原因）；已废弃仍有下游 = 状态废弃且有读任务，别的空间的任务只计数不显示名字。
- [x] `ClusterHealthService` + `ClusterHealthController`（`GET /compute-sources/{id}/health`、`GET/PUT /compute-sources/health-thresholds`，平台管理员）。节点用新的 `DorisBackends`（JDBC `SHOW BACKENDS`，读 MaxDiskUsedPct / AvailCapacity / TotalCapacity / TabletNum，内存不可用）；`HealthCheckService.checkDorisNodeResources` 改用它（#691）。副本按库读 `SHOW PROC '/cluster_health/tablet_health'`；tablet 过大只对总量超过阈值的表逐表查；分桶过多 = 整表不到小分区阈值却多于 1 个分桶；未分区大表按目录大小；视图和 Doris 系统库不参与表级判定。每块单独取数，失败只在该块显示原因。前端 `ClusterHealthDrawer.vue`，计算源「更多 → 集群健康」。
- [x] **UC6**（2026-12-23 本地实测，PR 构建 + MySQL 8 空库 + Doris 2.0.15，两个空间）：无血缘、无产出任务、建表 200 天且审计覆盖 120 天内无访问的 `q3_a.tmp_order_fix` 出现在孤立表；有写入任务的 `q3_a.dwd_order` 不出现；废弃且被 `ads_refund_report_load` 读取的表出现在第二个页签；空间 B 只看到自己的 `q3_b.fin_orphan`，空间 A 看不到它。审计同步把检查点标为 DEGRADED 后孤立表暂停判定并显示原因。
- [x] **UC7**：平台管理员打开集群健康：1/1 BE 在线、最高单盘 27%、内存「不可用」、`__internal_schema` 14 个 tablet 副本不健康、`q3_a.dim_city` 不到 1 MB 却有 8 个分桶；慢查询阈值改为 30 秒后刷新即生效。空间管理员和开发在计算源页看不到入口，调用健康与阈值接口均返回 403。未验证：本地 Doris 2.0.15 没有审计表，慢查询列表为空（未显示「审计未开启」）；未分区大表与 tablet 过大需要大表，本地未造数据，由单元测试覆盖。

## PR 4　删除巡检

- [x] 删除巡检后端（`InspectionController`、`InspectionService`、`service/inspection/*`、`InspectionScheduledTask`、三个实体与 mapper、只服务巡检的 `HealthCheckService` 与 `DashboardIssueStatistics`）和前端（`InspectionView.vue`、`api/inspection.js`）。通知不再处理巡检问题，历史 ISSUE 消息不显示；运维概览删除「待解决问题」卡片及跳转；`/inspection` 旧链接转到 `/quality`；`inspection_fix` 历史值显示为「巡检修复（已下线）」。`V89__drop_inspection.sql` 删除三张巡检表。
- [x] **范围调整**：旧新鲜度表 `table_freshness_config` / `table_freshness_result` 仍被新鲜度检查和历史读取使用，本 PR 不删，记入 `docs/TODO.md`（2026-12-23）。
- [x] **UC5**：任务失败只走运行失败消息（巡检的 `task_failure` 规则随巡检删除），运维概览和运行记录不变。全仓 `inspection` 引用剩：历史迁移、`inspection_fix` 历史值显示、`/inspection` 旧链接跳转，以及与巡检无关的同名用词（表/血缘「inspect」接口、Doris 适配器的 `tabletInspection` 能力、权限检查脚本）。本地用空库启动到 V89，三张表已删除。

## 验证、上线与回退

- 每个 PR：后端 `backend/mvnw -f backend/pom.xml test`（列出因需要本地 MySQL 而排除的集成测试），前端 `nvm use` 后全量 vitest 和 `npm --prefix frontend run build`。Mapper SQL 用 DuckDB 锁生产注解。
- PR 2 必须有本地 Dolphin + Doris 端到端；环境不可用时如实写未运行，不合并。
- **上线**：顺序部署 PR 1～4。PR 1 上线后新鲜度在新面板里照常工作；PR 2 上线后已有工作流在下次发布时才出现检查节点（显示需重新发布）。
- **回退**：PR 2 回退前先删掉所有强规则并重新发布相关工作流，让 Dolphin 里的检查节点消失；PR 4 的删表不可回退，旧巡检数据不保留（用户已确认）。
