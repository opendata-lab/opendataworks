# 首页、搜索、目录与消息中心实施计划

2026-12-17 · 配套[设计](../design/2026-12-17-home-search-messages-design.md)，以 12 月 17 日确认的八个验收锚点为准。以下是将来执行的步骤和测试，当前均未运行。设计末尾五项已确认（负责人默认创建人并回填存量）。若口径变化，先改这对文档。

## 分工和依赖

| PR | 可立即开展 | 完成依赖 | 预估后端 / 前端新增行 |
| --- | --- | --- | --- |
| PR0 运行状态与流程负责人 | 从主线独立做业务状态、同步和负责人编辑 | 与 #591 核对工作流保存及目标解析 | 300 / 40 |
| PR1 搜索、目录、个人对象 | 与 PR0 并行，含星标和访问 API、搜索框和结果组件 | 无运行或消息依赖 | 390 / 560 |
| PR2 消息、通知设置与待处理 | 与 PR1、PR3 并行做收件、偏好、其他事件、铃铛和页面 | 消费 PR0 运行状态变更，接 #591 的最终同步写回 | 650 / 470 |
| PR3 调度导航、运行记录、双总览（含设计「概览补充」6 项）、标题 | 与 PR2 并行做侧栏、页面、筛选、数据总览 | 运行统计读 PR0，巡检可见性共用现有服务。合入时保留 #591 的调度账号 UI | 400 / 650 |
| PR4 首页和全站接线 | PR1、PR2 冻结返回格式后用 fixture 开工 | 使用 PR1、2 组件和 PR3 路由及详情，最终联调依赖前三项与 #591 | 210 / 440 |

**避免并行冲突。** PR0 提供运行状态写入、失败变化和读取字段，PR2 只订阅变化，PR3 只读。PR1 提供 ObjectRef、objectLocation、个人 API、SearchItem、GlobalSearch、FavoriteButton、TableResultRow，PR2 以同样的三元组对接。PR3 独占 InspectionView 的外层样式，PR2 负责提取 InspectionService 的可见问题方法和处理 issueId，PR3 先调用已有 getInspectionIssues，按同一规则统计。PR3 独占调度路由、侧栏分组、全局标题和旧页签链接。PR1、PR2 将新路由各自导出为独立路由数组，页面测试用内存路由。PR4 注册这两组路由并统一切换首页、治理默认入口、顶栏、详情星标、demo 与快捷操作，避免中间 PR 的死链接。PR3 暂保留控制台路由可编译，最终删除由 PR4 负责。所有 PR 同版发布，不设过渡开关。

每项从最新主线独立 worktree 或明确的依赖分支开始。先合 #591（V77），再按 V78 → V79 → V80 → 无迁移的 PR3 → V81 合入，禁止让缺较低版本的开发库继续充当升级验收库。并行开发可用各自一次性数据库。堆叠分支在基线合并后重放到最新 main，核对当前 head 的 CI。每个 PR 列 A1–A8 的适用项、通过/失败/未运行及原因，报告实际新增行，接近设计约两倍时停止并汇报。下述文件为主要改动点，新文件按给出的名称创建。

## 执行和测试约定

后端相对 `backend/{core,api}/src/{main,test}/java/com/onedata/portal/`，Flyway 在 `backend/app/src/main/resources/db/migration/`，前端相对 `frontend/src/`。从仓库根目录运行。每个前端命令所在 shell 先成功执行下列初始化，未安装版本先 nvm install 再 nvm use。

```sh
export NVM_DIR="$HOME/.nvm" && [ -s "$NVM_DIR/nvm.sh" ] && . "$NVM_DIR/nvm.sh" && nvm use
```

按各 PR 给出的测试类、spec 名运行。新增名称即该 PR 要提交的测试。Java 17，使用 Maven Wrapper，Vitest 用 `--cache=false`。不连接付费模型。业务单测 mock Dolphin、数据库账号和外部探测。每个新手写 Mapper 查询/更新都在 core 的 `mapper/*SqlTest.java` 执行生产 SQL，参照 TableTaskRelationMapperWriteTablesSqlTest。用现有 DuckDB JDBC 0.10.x、`jdbc:duckdb:` 和 BIGINT/VARCHAR/INTEGER 等便携 DDL，反射取 @Select/@Update，将占位符按出现顺序绑定为 ?；动态 SQL 先由 MyBatis BoundSql 展开空集合和多值分支。严禁另写一份等价 SQL。MySQL 特有写法和 Flyway 升级另用一次性 MySQL 8 验证，不用修改测试 SQL 来伪造通过。

### PR0 · 可信运行状态（A5、A7）

1. 新建 `V78__portal_runs.sql`、`entity/WorkflowRun.java`、`mapper/WorkflowRunMapper.java`、`service/WorkflowRunService.java`。按真实目标、项目、流程、定义编码、实例写一个状态。保留时间、调度周期、时长以及归属核验所需 workflowCode。相同观测幂等，拒绝旧响应覆盖更新状态。首次失败或恢复后复发才发出带失败起点的业务变化。
2. 接 `scheduled/WorkflowExecutionSyncJob.java`、`service/WorkflowInstanceCacheService.java` 和 `DolphinSchedulerService.java`。缓存替换只影响原缓存。窗口外未结实例按原绑定补查，保留原新鲜度触发条件。核对旧流程环境与空间默认值不同的场景。手工动作后走同一核验与写入路径。
3. 在 `entity/DataWorkflow.java`、`controller/WorkflowController.java`、`service/SpaceAccessService.java`、`views/workflows/WorkflowDetail.vue`、`api/workflow.js` 补负责人读取和独立按列更新。候选仅暴露本空间启用的开发/管理员 ID 和显示名，避免为下拉框开放全平台账号列表。原流程保存及 #591 发布不能覆盖负责人。

```sh
backend/mvnw -o -f backend/pom.xml -pl api -am -Dtest=WorkflowRunServiceTest,WorkflowRunMapperSqlTest,WorkflowExecutionSyncJobTest,WorkflowOwnerControllerTest,SpaceAccessServiceTest -Dsurefire.failIfNoSpecifiedTests=false test
npm --prefix frontend test -- --cache=false WorkflowOwner.spec.js WorkflowDetail.smoke.spec.js
```

断言两环境同 instanceId 不串，重复失败只发一次变化，重跑中或无关成功不清，原实例成功清，缓存清空、乱序和目标核验失败都不能假恢复。测试负责人为空、无效、只读、跨空间、可移交。

### PR1 · 搜索、目录、个人对象（A1–A4、A8）

1. `V79__personal_objects.sql`、`dto/portal/ObjectRef.java`、`controller/PortalSearchController.java`、`service/PortalSearchService.java`。复用 `DataTableQueryService.java`、`DataTableMapper.java` 的候选和逐列校验，补空词目录投影、流程/任务名称查询。验证先鉴权、后合并、再分页，树和列表用同一批表。保持旧接口测试。
2. 新增 `controller/PersonalObjectController.java`、`service/PersonalObjectService.java`、`mapper/UserObjectMapper.java`。在 `DataQueryService.java` 两处保存成功后只记有当前用户及原空间的历史 ID。恢复按本人、当前权限查询。访问写入不得改变查询执行结果。
3. 新建 `api/portalSearch.js`、`api/personalObjects.js`、`router/discovery.js`、`utils/objectLocation.js`、`components/{GlobalSearch,FavoriteButton,TableResultRow}.vue` 和 `views/discovery/{SearchResults,DataCatalog}.vue`。测试路由和组件，原顶栏保留到最终接线。统一 IME、空态、键盘、结果范围、树筛选与地址栏恢复。

```sh
backend/mvnw -o -f backend/pom.xml -pl api -am -Dtest=GlobalTableSearchTest,PortalSearchServiceTest,PortalSearchControllerTest,PortalSearchMapperSqlTest,PersonalObjectServiceTest,UserObjectMapperSqlTest,DataQueryServiceTest -Dsurefire.failIfNoSpecifiedTests=false test
npm --prefix frontend test -- --cache=false GlobalSearch.spec.js SearchResults.spec.js DataCatalog.spec.js TableResultRow.spec.js FavoriteButton.spec.js objectLocation.spec.js
```

覆盖跨空间同表不同别名、隐藏字段单独命中、同名异源、空域、空范围、源不可用、无成员平台管理员、跨页去重、伪造 ID、取消收藏不删访问、只收藏未访问、查询越权和删除。模拟 compositionend 紧接 input 及 Enter/229，断言只提交一次，过期响应不能重开下拉。

### PR2 · 消息和待处理（A5、A6、A8）

1. `V80__portal_notifications.sql`、`controller/NotificationController.java`、`service/{NotificationService,PendingService}.java`、`mapper/{NotificationMapper,PendingMapper}.java`。实现设计的事件、收件、偏好和查询。按业务键投递，先验责任人和权限再计算未读或分页。只读请求不得补发。启动时只为存量未隔离源按固定起点幂等补通知。
2. 在 PR0 的失败变化、`service/inspection/InspectionSupport.java`、`InspectionService.java`、`controller/InspectionController.java` 接入规则 ID、可选负责人和问题定位。其余生产点是 `MetadataSyncHistoryService.java`、`SpaceDatasourceService.java`、`SpaceDatasourceImportRunner.java`、#591 的 `DolphinDatasourceSyncService.java`、`SpaceAccessService.java`。核对 #591 首启迁移及重新保存路径。不要在列表渲染、投递回调中重跑同步或重新核验账号。
3. 新增 `api/notifications.js`、`router/notifications.js`、`components/NotificationBell.vue`、`views/notifications/{MessageCenter,NotificationSettings,PendingList}.vue`。更新 `views/inspection/InspectionView.vue`、`views/settings/{MetadataSync,DataSourceManagement}.vue` 的带参定位。限定空间和源后再选行，切换用户、失权或关闭页面时清空旧详情与定时器。

```sh
backend/mvnw -o -f backend/pom.xml -pl api -am -Dtest=NotificationServiceTest,NotificationControllerTest,NotificationMapperSqlTest,PendingMapperSqlTest,PendingServiceTest,InspectionNotificationTest,MetadataSyncHistoryServiceTest,SpaceDatasourceServiceTest,SpaceDatasourceImportRunnerTest,DolphinDatasourceSyncServiceTest,SpaceAccessServiceTest -Dsurefire.failIfNoSpecifiedTests=false test
npm --prefix frontend test -- --cache=false NotificationBell.spec.js MessageCenter.spec.js NotificationSettings.spec.js PendingList.spec.js NotificationTargets.spec.js MetadataSync.spaceAdmin.spec.js DataSourceManagement.spec.js
```

逐类断言收件集合与去重。加测关类别后新事件无收件而业务待处理仍在，已读不清问题，恢复不改已读，冒用他人事件 ID 被拒，撤权后详情和未读同步消失。巡检 open→acknowledged→resolved/ignored、不同源同端点、PARTIAL→SUCCESS、inventory 与表采集、历史清理、重复保存和再失隔离、ALL 只读回退、SERVICE、移除与降级均有用例。假时钟验证轮询启停，备份无生产者。

### PR3 · 导航、运行记录、总览和清理（A2、A5、A7）

1. `controller/PortalOverviewController.java`、`service/{PortalOverviewService,WorkflowExecutionMonitorService,DorisTableAccessService}.java`、`mapper/PortalRunMapper.java`。沿用 DashboardController 的指标清单，杜绝越权计数和共享缓存泄漏。用 PR0 已观测实例及可核实本地提交失败构造同一查询集，按范围、时间、负责人和流程聚合，状态筛选最后应用。保留单空间 TaskExecutionController 的动作与日志契约。
2. 在 `router/{index,navigation}.js`、`stores/spaces.js`、`views/{Layout,spaces/TaskLink}.vue`、`components/TaskEditDrawer.vue` 和任务入口统一独立路径。删除 WorkflowManagement 的页签壳。更新 `views/executions/{ExecutionMonitor.vue,executionMonitorModel.js}`、新增 RunsPanel，改 `components/WorkflowInstanceTable.vue`、`views/workflows/WorkflowDetail.vue` 和 `api/execution.js`，包括任务展开与日志请求的行空间。保留原操作限制和快捷创建任务时的内存草稿。
3. 拆出 `views/dashboard/{DataOverview,OpsOverview}.vue`、`api/overview.js`。按[设计逐文件清单](../design/2026-12-17-home-search-messages-design.md#页面标题清理)处理 DataSourceManagement、DomainManagement、InspectionView、LineageView、MonitorView、WorkflowList、TaskList、TaskTable、Layout、详情及两个抽屉/对话框检查项。协调 PR2 只改规则表单、问题定位和消息跳转逻辑，合并后重查。同步根 `AGENTS.md` 的视觉规则，保留助手按钮。更新 `demo/mockServer.js` 与旧导航断言。

```sh
backend/mvnw -o -f backend/pom.xml -pl api -am -Dtest=PortalOverviewControllerTest,PortalOverviewServiceTest,PortalRunMapperSqlTest,DorisTableAccessServiceTest,WorkflowExecutionMonitorServiceTest,TaskExecutionControllerTest -Dsurefire.failIfNoSpecifiedTests=false test
npm --prefix frontend test -- --cache=false navigation.spec.js Layout.navigation.spec.js spaces.spec.js executionMonitorModel.spec.js ExecutionMonitor.demo.spec.js RunsPanel.spec.js WorkflowInstanceTable.spec.js WorkflowDetail.smoke.spec.js DataOverview.spec.js OpsOverview.spec.js DataSourceManagement.spec.js
```

覆盖两空间同实例号、超过 50 条、今日边界、分页前计数、清空筛选、全部空间行权限与日志参数、工作流锁定、旧链接、浏览器返回。让不可见表占满原全局 Top10，仍须得到本人的可见榜单。交替请求两个用户，验证覆盖、冷表、域、问题严重数和缓存隔离。对照设计逐项断言旧统计无遗漏。

### PR4 · 首页、平台状态与最终接线（A1–A8）

1. `V81__portal_connection_checks.sql`，补 `entity/{DorisCluster,DolphinConfig}.java` 和保存、测试路径 `service/{ComputeSourceService,DolphinConfigService,DolphinSchedulerService}.java`，由 PortalOverviewController 提供平台摘要。仅记录已保存目标的实测，拒绝非平台管理员，连接配置改变清空旧值。备份读取配置和最后提交时间，首页不触发外部测试。
2. 新建 `views/home/HomeView.vue`，接 PR1 个人对象、PR2 待处理和空间计数、平台状态。在 `views/Layout.vue`、`router/{index,navigation}.js` 一次注册所有目标，改 Logo、登录默认、空空间出口、治理目标、搜索快捷键和铃铛。移除 GlobalTableSearch 和旧 Dashboard 页面及未再引用的前端封装，旧组件测试迁移相应断言。保留外部仍使用的后端契约。检查 `views/LoginView.vue` 回跳、`demo/mockServer.js` 和 demo 白名单。
3. `views/TableDetail.vue`、`views/workflows/{WorkflowDetail,WorkflowList}.vue`、`views/tasks/TaskTable.vue`、`components/TaskEditDrawer.vue` 接星标、访问及创建参数。更新 `views/datastudio/DataStudioNew.vue` 与 `composables/{useQueryExecution,useTabPersistence}.js`，保留离开刷盘，等待工作区恢复完成再追加 SQL。两个入口都不得替换活动编辑器里的草稿。
4. 更新 `docs/handbook/features/users-and-data-permissions.md` 的跨空间可见性、角色收件和数据时效说明。验收后把 `docs/TODO.md` 中首页、目录、已解决标题与控制台项移至已完成并链接结果。保留未涉及的子项，新增确认的缺口与未验证项写明日期、来源和链接。

```sh
backend/mvnw -o -f backend/pom.xml -pl api -am -Dtest=PlatformStatusServiceTest,PortalOverviewControllerTest,PersonalObjectServiceTest,SchemaBackupServiceTest -Dsurefire.failIfNoSpecifiedTests=false test
npm --prefix frontend test -- --cache=false HomeView.spec.js Layout.spec.js Layout.navigation.spec.js Layout.demo.spec.js LoginView.spec.js routerLazyViews.spec.js navigation.spec.js GlobalSearch.spec.js PersonalObjectEntry.spec.js HistoryDeepLink.spec.js useTabPersistence.spec.js useQueryExecution.spec.js WorkflowDetail.smoke.spec.js
npm --prefix frontend run build
npm --prefix frontend run build:demo
```

验证 0/1/多空间、只读、开发、双管理员、请求失败、快捷操作、两列与取消、切用户、过期路由、返回草稿和旧控制台回跳。实测无记录、失败、成功、配置变化四态，备份只展示可证实信息。每条测试命令核对实际执行类和用例数量，不能用零测试结果验收。

## 联合冒烟

由协调者在隔离的本地同版前后端、MySQL 8 和测试 Dolphin 环境完成。准备空间 A、B 和不可见的 C，A/B 共享表“订单”，别名不同，敏感字段仅 B 可见，C 有独占表，另有不同业务域及同名异源表。准备分析师、开发负责人、空间管理员、只读成员、无成员资格的平台管理员及无空间新用户。新用户不能命中 ALL。用测试账号和合成数据，无需模型。每条记录实际 URL、角色与空间、观察值和通过/失败/未运行，按下表复核。

| 锚点 | 操作和可观察结果 |
| --- | --- |
| A1 | 分析师登录，在首页用中文输入法输入“订单”，确认组合回车不跳转、字符不重复。无选中回车进入结果，A/B 同一表一行，C 不出现，同名异源分开。按全部/表/工作流/任务及当前/指定空间切换，敏感字段只在 B 命中。选 B 后详情和顶栏均为 B，撤权后重放深链和 API 无详情。 |
| A2 | Studio 写一段未运行、尚未等到防抖保存的草稿，焦点在编辑器，按 ⌘K 或 Ctrl+K。顶栏获焦变宽，空词见最近词和访问。试 Esc、点外部、↑↓、回车选另一空间的表。浏览器返回原空间，原标签、文本仍在，无查询执行。 |
| A3 | 首页“浏览数据目录”和顶栏“数据治理”均到目录。选业务域→数据域，表数和列表一起缩小，点表进详情，后退保留选择。再查源/库和分层，不露 C 节点、隐藏计数、工作流或任务。 |
| A4 | 用昨日本人已执行历史和工作流访问记录，在搜索结果给表加星。回首页左右分别为最近和收藏，逐个点开核对空间、查询新标签和无自动执行。详情取消星标后首页消失，访问还在。另验流程、任务抽屉双向星标及他人 historyId 拒绝。 |
| A5 | 让开发负责的测试流程出现一次失败，重复同步，负责人铃铛仅 +1，首页待处理一条，只读成员没有。打开并读消息，未读 −1，待处理不变；点进原运行，查看日志并从失败处重跑。受理、运行中及别的周期成功均不清。核验原实例成功后待处理消失、原消息标已恢复。再测无负责人回退管理员及另一空间只读行不能重跑或停止。记录 Dolphin 实际 ID。 |
| A6 | 用隔离环境中可复现未隔离告警的账号保存空间源，连续保存两次及重启后管理员仍只有一条，读完待处理保留。外部修复后先模拟核验失败，仍保留；重新保存核验为 true 后解除。再次引入问题产生新的一条。 |
| A7 | 无项目成员资格的平台管理员核对最近连通测试、采集、调度、备份四个入口，进入对应管理页，但搜索与资产统计没有其他空间数据。加入测试空间后对照旧指标清单，检查 30/90 天、覆盖不足提示、数据时间、任务与巡检数。准备今天 A 失败 2、B 失败 1 和昨日失败，当前 A 与全部分别点“今日失败”，列表与失败计数应为 2、3。核对负责人、时间、详情固定筛选和各路径高亮。 |
| A8 | 无空间普通用户从登录、根路径、旧控制台分别进入首页，见联系空间管理员提示。搜索可聚焦、无建议对象，结果与目录空，铃铛可开且未读 0。无空间管理入口、无自动跳转循环。 |

补测 A5/A6 的其他来源。制造可见表巡检问题，验证规则负责人、无负责人回退、确认与解决。分别使 #591 空间源同步、空间采集、平台计算源采集失败再成功，检查各自接收人、同源同范围恢复及相互不抵消。变更本人角色、撤销资格、关闭类别后再触发，核对单条/全部已读、空间/类型筛选和低频刷新。以 6 个未解决项核对首页只见 5 条及查看全部。按桌面和窄窗逐页看标题清单，核对助手、列表操作、空间列、状态数量、无重叠下拉和各兄弟页一致性。缺少真实 Dolphin 或授权数据源时如实记录对应锚点未运行，不以 mock 代替端到端结果。

## 同版发布与回退

1. 核对 #591 最终 SHA、V77、四账号保存及一次性同步路径，重点合并 SpaceDatasourceService、DolphinDatasourceSyncService、DataSourceManagement、TaskEditDrawer 和流程编辑冲突。门户自身不改 MCP 工具、Skill 或独立 DataAgent。#591 改了任务数据源参数语义，联合版复核其 `McpContractTest`、`odw-skills/tests/test_mcp_contract.py` 和配套文档，在已验证依赖的 Python ≥3.10 专用虚拟环境运行。

   ```sh
   backend/mvnw -o -f backend/pom.xml -pl mcp-server -am -Dtest=McpContractTest -Dsurefire.failIfNoSpecifiedTests=false test
   python -c 'import sys, pytest; assert sys.version_info >= (3, 10)'
   python -m pytest -q odw-skills/tests/test_mcp_contract.py
   ```

2. 一次性 MySQL 8 分别做空库建库和带 V76 数据升级。用联合版启动，查 flyway_schema_history 中 V77–V81 顺序、校验和及 success，核对存量账号、工作流、访问记录主键、收件唯一键和重复启动不发重。测试 #591 的保存同步、发布及旧绑定，跑上述八条。确认备份可恢复、记录旧镜像与静态资源版本、Dolphin 目标和已有绑定。CI 必须对应当前 PR 头提交。
3. 同一维护窗口暂停写入和相关调度同步，备份数据库及配置，部署包含 #591 和本功能的后端并完成迁移，核实调度账号迁移结果后切换同版前端，再恢复作业。检查登录、历史地址、角色隔离、实例状态及通知去重。无独立灰度、外部服务或新增环境变量。
4. 若失败，暂停写入及自动同步，保留失败现场。联合版回退使用配套旧前后端和发布前数据库备份，先核对窗口内新增数据，防止覆盖有效业务写入。按 #591 的回退步骤逐项核对 Dolphin 已创建或更新的映射与上线定义，数据库恢复不能撤销外部变更，保留平台已建的 odw_s* 数据源，不删除手工源。核验旧登录、旧控制台、查询和原调度可用后再放开。不得手改 Flyway 历史、直接删表或单独回退前端来处理数据口径错误。
