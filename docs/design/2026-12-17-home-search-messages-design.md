# 首页、全局搜索、数据目录与消息中心设计

2026-12-17 · 设计稿，未实施。依据同日已确认的八项用例，随 #591 一次发布。见[实施计划](../plans/2026-12-17-home-search-messages-plan.md)、[待办](../TODO.md)第 33–34、96 行及[原门户分组设计](2026-10-29-portal-information-architecture-design.md)。下文保留验收锚点，便于脱离交接目录阅读。页面布局、交互和文案以用户确认的可点击原型（第五轮）为准；数据、接口、权限和迁移以本设计为准。原型中的旧控制台地址、模拟恢复和演示数据不作为接口约定。

首页解决“找对象、继续昨天的工作、处理我的问题”。数据治理负责浏览和资产统计，任务调度负责运行和处置。消息记录当时通知了谁，待处理反映今天还有什么没解决。涉及 Vue 3、Java 17 的 api/core、app 中的 MySQL 8 迁移及现有 Dolphin 同步作业。沿用现有部署与认证。

## 现状与约束

行号取自工作树 `27777149`。前端相对 `frontend/src/`，后端相对 `backend/{api,core}/src/main/java/com/onedata/portal/`。#591 另按本地分支 `c43ca364` 核对。

| 位置 | 影响 |
| --- | --- |
| `router/index.js:7–32,45–105,189–216`、`router/navigation.js:2–35,58–76`、`views/Layout.vue:5,31–55,84–103,165–173` | 登录和 Logo 指向控制台，治理默认血缘。无空间时控制台和搜索被挡住。全局标题还挂了助手按钮。 |
| `stores/spaces.js:75–125`、`utils/spaceScope.js:1–13,47–64`、`views/spaces/DevelopmentScope.vue:11–48`、`controller/DataSpaceAdvice.java:10–24` | 空间页自动补空间，开发请求固定空间。现有表、任务、运行等控制器强制单一 spaceId。任务详情已有 taskId 抽屉入口。 |
| `components/GlobalTableSearch.vue:1–46,68–109`、`service/DataTableQueryService.java:332–369`、`mapper/DataTableMapper.java:19–36` | 单空间查表名、注释、字段，前端过滤分页，空词无结果。源别名来自空间关系，表 ID 属于物理表。 |
| `service/SpaceAccessService.java:28–100,120–144,169–181`、`service/DataTableService.java:86–110`、`service/DatasourceSubjectAccessService.java:240–269` | 成员资格和平台管理范围不同。列清单按空间、源、角色在请求内缓存，账号不可用时不可见。 |
| `entity/DataQueryHistory.java:17–59`、`mapper/DataQueryHistoryMapper.java:15–27`、`service/DataQueryService.java:1225–1237,1458–1480`、`views/datastudio/DataStudioNew.vue:851–870,1013–1027,1064–1092` | 历史带执行人、空间和 SQL，已有本人历史分页。草稿按用户在本地保存，卸载时会刷盘。 |
| `views/workflows/WorkflowManagement.vue:1–52`、`WorkflowDetail.vue:453–473`、`views/executions/ExecutionMonitor.vue:3–68`、`executionMonitorModel.js:3–18` | 三个列表合在页签里。详情仅共用实例表，分页另写。监控另有标题、四卡和少量筛选。 |
| `views/dashboard/Dashboard.vue:3–256`、`controller/DashboardController.java:54–93,118–163`、`service/DorisTableAccessService.java:75–88,185–262` | 表按可见 ID 合并，但域取全局、巡检只限制任务，冷热榜先截断再鉴权。执行数来自 task_execution_log。 |
| `service/WorkflowExecutionMonitorService.java:52–118,193–225,284–333`、`scheduled/WorkflowExecutionSyncJob.java:39–58`、`service/WorkflowInstanceCacheService.java:34–46` | 监控全局最近 50、指定流程至多 100，先选状态再统计。每五分钟在线流程取最近 10 条并整批替换缓存。离开窗口无法证明恢复。 |
| `entity/DataWorkflow.java:22–52`、`entity/InspectionRule.java:17–57`、`entity/InspectionIssue.java:17–85`、`service/InspectionService.java:55–86,160–211` | 流程和规则只有创建人。巡检按平台执行，问题无 spaceId、ruleId，读取时按任务、表、账号等判可见。 |
| `service/MetadataSyncHistoryService.java:43–92,121–130`、`service/SpaceDatasourceService.java:136–199`、`service/SpaceAccessService.java:206–237` | 采集有作用域、结果和清理期限。只读隔离在保存核验时落库。成员增改删未生成个人消息。 |

## 页面与路由

路径在同一版本切换，使用 Vue Router history。顶部顺序为首页、数据开发、数据治理、智能问数、管理中心，沿用管理菜单权限。Logo、登录默认目标和 `/` 落到 `/home`，合法登录回跳优先。`/dashboard` 仅重定向。个人页面不新增一级菜单。

| 功能 | 固定路由与入口 |
| --- | --- |
| 1 首页 | `/home`，待处理“查看全部”到 `/me/pending`。 |
| 2 搜索 | `/search?q=订单&type=all&scope=all`，类型 all/table/workflow/task。范围 all、current、space，后两者携带 spaceId。 |
| 3 数据目录 | `/catalog`，数据治理默认入口。数据地图依次为数据目录、数据总览、元数据采集、数据血缘，数据质量留在组外。 |
| 4 收藏和最近 | 首页左右两列，复用对象原地址，星标原地切换。 |
| 5 消息 | `/notifications`、`/notifications/settings`，铃铛浮层进入。 |
| 6 数据总览 | `/data-overview`，所有可见数据，无筛选。 |
| 7 运维概览与运行记录 | 数据开发下“任务调度”改可展开组，依次为 `/ops-overview`、`/workflows`、`/tasks`、`/runs`。前后两页默认 scope=current，可切 all。 |
| 8 标题清理 | 入口由高亮、展开组和浏览器标题定位。取消全局页头，保留助手能力。 |

工作流和任务列表、对象详情继续用 `meta.space`。跨空间页走 Layout 全局出口，单独显示所需范围控件，避免自动注入 spaceId。当前空间取已验证的 store 选择，链接中带实际 ID 以便刷新还原。all 不带 spaceId，切换前先清除不适用的筛选。旧 `/monitor`、`/workflows?tab=monitor` 转运行记录，`?tab=tasks` 转任务，`?tab=workflows` 去掉 tab，保留 spaceId、taskId、createTask 等有效参数。更新所有生成链接处，删除旧页签容器。刷新、前进后退、详情高亮和 demo 白名单同步调整，演示模式沿用本地 mock，无真实个人写入。

## 通用对象与权限

统一 `ref={type,id,spaceId}`，API 中 ID 使用十进制字符串，数据库使用 BIGINT。每个 ref 代表一个确定的打开上下文。平台对象才允许 spaceId 为 null。名称、别名、可执行操作由服务端现场解析，不落 URL、SQL、日志或对象快照。前端 `objectLocation(ref)` 只生成下表中的站内目标。

| type 与 id | 目标 |
| --- | --- |
| TABLE / data_table.id | `/tables/:id?spaceId=S`，行内 Studio 和血缘辅助操作沿用同一 S |
| WORKFLOW / data_workflow.id | `/workflows/:id?spaceId=S` |
| TASK / data_task.id | `/tasks?spaceId=S&taskId=I`，由 DevelopmentScope 打开 TaskEditDrawer，消费一次参数。同页再次选择也响应 |
| QUERY_HISTORY / data_query_history.id | `/datastudio?spaceId=S&historyId=I`，只恢复本人 SQL 到新标签 |
| RUN / 本地运行主键 | `/runs?scope=current&spaceId=S&runId=I`，点查并高亮，清掉默认时间限制 |
| ISSUE / inspection_issue.id | `/inspection?spaceId=S&issueId=I`，读取获准的问题并打开所在巡检记录的问题弹窗 |
| SPACE_SOURCE / space_datasource.id | 隔离与调度同步到 `/settings?tab=datasource&spaceId=S&sourceId=I`，采集到 `/metadata-sync?spaceId=S&spaceDatasourceId=I`，定位空间源行 |
| COMPUTE_SOURCE / doris_cluster.id | `/metadata-sync?sourceId=I&tab=history`，仅平台管理员 |
| SPACE / space.id | 本人角色通知，仍是成员时到 `/workflows?spaceId=S`，失去资格只显示通用变更提示，无链接、名称或空间 ID |

**统一读写边界。** 下文新 API 统一以 `/v1/portal` 为前缀，使用现有 Result 包装和登录主体，个人接口取 USER 的 subjectId，不接受代填 userId。控制器独立于强制单空间的 DataSpaceAdvice，调用不经开发页固定空间的 client。全范围取未绑定请求的 `spaces.readable(null)`，含 ALL 赋予的有效只读资格。单空间用 `readable(S)` 校验，缺失、矛盾或伪造范围拒绝，不自动放大。无成员空间返回空集合。平台管理用 isAdmin，空间管理消息要求该空间 ADMIN，禁止用 manageable() 扩大数据范围。

按空间分组进入 `spaces.inSpace(S,...)`，表读走 `isVisible`，字段再走 `isColumnVisible`，整表 DDL 保留 requireVisibleSchema。流程、任务、运行核对归属与角色，日志和操作保留原服务端校验。巡检抽出可复用的 visibleIssues，包括 query 的 ownsLogin。列表、建议、树、计数、标签、星标读写、历史恢复、消息、已读、待处理、总览和点击后的业务端点均执行当前授权。先过滤再计数、排序、分页。对象删失或撤权时剔除，直接请求不返回名称或存在性细节。切用户、切空间和路由离开中止旧请求，拒收迟到响应。无权限与服务加载失败分开展示。

## 首页、搜索、目录和收藏

**首页。** HomeView 顶部放大搜索框及“浏览数据目录、新建查询、创建工作流”。后两项选择有资格的空间，优先当前空间，多空间且当前不可用时由用户选择。分别带 `newQuery=1`、`createWorkflow=1` 到 Studio、工作流列表，初始化后打开新标签或已有创建抽屉并 replace 消费。仅开发或 ADMIN 能创建流程。左最近访问、右我的收藏并排，窄屏顺序折行。开发和空间管理员看本人待处理前五条及查看全部。空间卡复用 `GET /v1/spaces`，列名称、我的角色、数据开发、工作流、仅 ADMIN 的空间设置（members）和本空间未解决数。平台问题在平台状态展示，避免重复。无空间时提示联系空间管理员，保留搜索、铃铛，隐藏不可执行快捷项。加载失败给重试，不能当成未加入。

**一个 GlobalSearch。** 替换 GlobalTableSearch。首页挂大框，其余页面挂顶栏真输入框，结果页复用顶栏并回填 q。Layout 只注册一次 ⌘K/Ctrl+K，聚焦当前实例，Studio 编辑器内同样生效。获焦加宽，面板紧贴输入框下沿，不用弹窗。空词显示本用户本机最近提交的 5 个不同关键词及服务端最近访问。输入框 DOM 和光标保持稳定，compositionstart 到 compositionend 期间忽略 input、方向键和 Enter，检查 isComposing/229，结束后只取一次最终值，与尾随 input 去重。200ms 防抖，取消过期请求。建议分表、工作流、任务，末行“查看全部结果”。↑↓ 选择，Enter 打开选中项，无选择或点末行进结果页，Esc 和点外部只收起。空词不发全量检索。最近词只存用户输入，无对象信息，换号隔离。

| 请求 | 数据与规则 |
| --- | --- |
| `GET /search?mode=results&q=&type=&scope=&spaceId=&sourceId=&layer=&owner=&page=&size=` | mode 取 suggest 或 results，类型和范围默认 all。返回 `{items,counts:{all,table,workflow,task},total,page,size}`，同一 SearchItem。建议各类最多 3 条，结果默认每页 20，按类型、名称、ID 稳定排序。类型计数在切页签前计算。 |
| `GET /catalog/tree`、`GET /catalog/tables?spaceId=&sourceId=&db=&layer=&businessDomain=&dataDomain=&page=&size=` | 全部可见表上生成三棵树，节点 `{key,label,count,children}`。数据源别名按空间源 ID 区分，下钻库，其他两棵按分层、业务域→数据域，空值归未分类。选择源时核对 S 与 sourceId 归属。列表允许空词，返回同一表行和分页。 |
| `GET /me/objects?kind=recent&limit=10`、`GET /me/objects/state?type=&id=&spaceId=` | kind 取 recent 或 favorite，列表按相应时间倒序，返回 ref、显示名称、空间、时间、favorite。单项供详情星标初始化。 |
| `POST /me/visits`、`PUT /me/favorite` | body 为 ref，收藏另带 enabled。对象详情成功加载才记访问，收藏只改 favorited_at，重复设置幂等，取消立即同步首页，失败还原。不写通知偏好。 |
| `GET /me/queries/{id}?spaceId=S` | 按主键、executed_by、原空间和当前有效源核验，只给本人恢复所需源、库、SQL。列表仅显示库和执行时间，不带预览或 SQL。加载工作区后追加新标签，不执行、不覆盖草稿，再清参数。 |

SearchItem 包含 `ref,name,spaceName,favorite`，表另含 `db,layer,businessDomain,dataDomain,owner,spaces[]`。每个空间项携带自己的 ref、源 ID/别名、favorite、命中类型和可见字段命中。复用 globalSearch 的表/字段及注释匹配，保留数据源、分层、负责人筛选（表页签按条件请求，服务端分页前过滤）。流程和任务查名称，排除删除项，不查定义或 SQL。目录和表检索共用 active、未删、有库名、有效空间源的候选条件，目录不做空词字段 JOIN。目录、结果共用 TableResultRow。

先计算每空间可见表与可见命中，再按 tableId 合并，同名异源不合并。字段是唯一命中时仅在有权的空间显示该命中，隐藏字段不能单独触发结果。all 行列出范围内全部可见空间，默认打开有命中的当前空间，否则按空间 ID 取首个命中，明确点空间则按所选上下文。字段摘要只显示目标空间允许的内容。工作流、任务按完整 ref 去重。星标绑定所选 ref，切换空间同步切换星标；原空间失权不偷偷改指其他空间。表行和各详情复用 FavoriteButton，QUERY_HISTORY 仅记最近。保留旧单空间 `/v1/tables/search` 的调用契约。

## 消息中心与待处理

NotificationBell 位于搜索和头像之间，角标只数当前可见未读。浮层显示最近消息、全部已读、查看全部消息、通知设置。进入页面和打开浮层刷新，前台每 60 秒刷新摘要，隐藏或退出停止，恢复前台重新拉取。首页同步刷新待处理，读取失败保留错误提示。单条已读和恢复独立，重跑请求成功受理时不得提前清除问题。

| 请求 | 结果 |
| --- | --- |
| `GET /notifications?unreadOnly=&spaceId=&category=&page=&size=` | 按时间、ID 倒序，返回 items、筛选后 total 和全局 unreadCount。铃铛取前 5 条。每项 eventId、category、occurredAt、ref、现场生成的标题、readAt、recovered。消息页有全部/未读、空间和类别筛选。 |
| `PUT /notifications/{eventId}/read`、`PUT /notifications/read-all` | 仅本人可见收件行，空 read_at 写入当前时间，第二次不变。全部已读作用于请求时已有的全部可见消息，返回剩余未读数。点消息读后跳目标。 |
| `GET /notifications/settings`、`PUT /notifications/settings/{category}` | 用户自己的类别列表及 enabled，默认开。关闭只阻止后续投递，既有消息、待处理和收藏不变，重开不补发。备份标“待接入”。 |
| `GET /me/pending?spaceId=&page=&size=5` | 按当前职责及业务未解决状态聚合，返回 `items[{key,category,ref,title,openedAt}],total,bySpace`。bySpace 是分页前各空间本人待处理数，按问题键去重，首页与全部页同口径。只读不显示处理入口。 |

### 事件来源与恢复

每种问题共用一条判定规则供生产、消息“已恢复”和待处理查询使用。业务写入成功后才生成事件，按唯一 occurrence_key 插入一次，再按事件发生时的责任人、类别开关写收件关系。同一事件与收件行同事务，重复同步不重新置未读。采集、调度等已有独立结果事务的路径在结果落库后触发，通知失败记录类别和业务 ID，不回滚已成功的外部动作。只对启用的 USER 投递，服务账号、ALL 和只读成员不接收故障消息。投递时只存引用，读时再验权限。巡检作业的系统账号不能代替收件人判断表可见性。先从有效成员中找候选，在各候选本人的空间上下文中复用 visibleIssues，负责人无权才试符合条件的管理员。无合法接收人时不扩大范围。本人角色变更允许降为只读后接收。

| 类别 | 写入点、唯一范围和接收人 | 待处理与原消息 |
| --- | --- | --- |
| RUN_FAILED | 作业 `WorkflowExecutionSyncJob:39–58` 和 `WorkflowInstanceCacheService:34–46` 收到可信实例，统一写运行状态。首次进入 failed 按本地 runId 与首次失败时间通知流程负责人。负责人缺失、失效或无开发权时不通知任何人，待处理也不列出，直到补上负责人（2026-12-17 用户决定；失败仍可在运维概览和运行记录查看）。 | 同一实例失败至成功期间为一件，重跑中、再次失败、后续周期成功、缓存淘汰均不解除。相同调度目标、流程、实例核验成功后标已恢复。 |
| QUALITY | `service/inspection/InspectionSupport.java:57–74` 的 insertIssue 成功后带实际 ruleId 及 issueId。任务取任务空间，表取绑定端点的有效空间，按 issueId、空间各一次。优先该空间有权的规则负责人，否则该空间 ADMIN。 | 复用 InspectionService 可见性，只处理能归属的表/任务问题。open、acknowledged 均未结，resolved 已恢复，ignored 退出待处理并标已忽略。重复读取同一问题不重发，另一次巡检生成的新 issue 按新记录处理。 |
| SOURCE_SYNC | #591 `DolphinDatasourceSyncService.java:94–108,279–301` 在保存后及迁移同步的实际结果写回点。按空间源一次连续 FAILED 通知空间 ADMIN。 | 只看该源 dolphin_sync_status，重新保存写回 SYNCED 后恢复。UNBOUND 提示配置未绑定，不触发新失败，也不能作为同步成功。 |
| METADATA | `MetadataSyncHistoryService.java:43–92` 汇合手动、自动及 inventory。空间源按 space_datasource_id 给所在空间 ADMIN，明确计算源作业按 cluster_id 给平台管理员。按 DataTableMetadataSyncService.java:173–177 的实际记录口径，Doris 手工采集归计算源。FAILED、PARTIAL 计异常，连续异常合并。 | 键为源类型、源 ID、采集种类、scopeType、规范化 scopeTarget。以该键最近一次 SUCCESS 后首个异常 historyId 为本次事件，按 finished_at、id 排序。同键成功才恢复，其他库、inventory 或其他空间同端点的成功不抵消。 |
| RO_ISOLATION | `SpaceDatasourceService:160–199` 核验写入和 `SpaceDatasourceImportRunner:71–86` 导入。新建为 false、已有 true→false、上线首次发现存量 false 时通知该空间 ADMIN。 | 以源 ID 和本轮未隔离起点去重。false→false 不重发，保存重新核验写入 true 才解除。失败回滚或只改外部授权不解除。再次失隔离新发一次。 |
| MEMBERSHIP | `SpaceAccessService:206–237` insertMember、saveMember、removeMember，含 `SpaceProjectService:49–52` 首次加人。比较变更前后，真实新增、换角色、移除每次写一条，只给被改 USER。一次实际变更在原写事务中生成一个变更 ID 作唯一键，重复请求无状态变化则不生成。 | 无待处理。不向 ALL 扇出，不通知 SERVICE。无变化不写。移除显式成员后若 ALL 仍有效，说明剩余只读资格；彻底撤权只留脱敏提示。 |
| BACKUP | 仅保留类别和平台管理员接收语义。 | 本期不产事件或待处理，不把提交备份当成备份成功。 |

待处理直接查运行、巡检、空间源核验/同步结果和采集历史，不依赖通知或 read_at。职责改变后按新负责人计算。平台级采集异常计入平台状态，平台管理员可由状态卡进入对应采集记录，不给无空间成员权的管理员授予数据访问。消息只向原收件人展示仍有权见到的内容。业务对象已删除时隐藏，无法核实的状态不标恢复。元数据历史清理保留各键的当前未结段和判定仍在展示事件恢复所需的成功边界，清理过期已结历史时同步移除对应过期消息。V76 以前无法可靠归属的历史不倒推接收人。既有故障不批量补发历史消息，只处理上线时仍未隔离的源及新观察到的业务结果。

## 统计、运行记录和平台状态

**数据总览** `GET /overview/data`。返回 sourceCount（可见表涉及的端点去重）、totalTables、totalDomains（可见表引用的数据域去重）、hotTables、longUnusedTables 及原访问统计的窗口、审计源、状态、覆盖起点、覆盖完整性、同步时间和提示。按 DashboardController 的逐空间可见 ID 并集选表，域不能直接 count 全库。把可见集传入 DorisTableAccessService 的汇总过程，筛完再算覆盖、排序取前 10，不能共用只按 cluster 缓存的最终榜单。保留近 30 天热点和超 90 天未用，覆盖不全时不作冷表判断。每项附 asOf 和口径，资产标“截至本次查询”，访问标窗口与真实同步时间，日批能确认才标 T+1。无过滤器、刷新按钮或管理范围统计。

**概览补充（用户 2026-12-17 确认，对照 DataWorks 数据总览/运维大屏、OpenMetadata 数据洞察、Databricks Runs）。**

- 数据总览另返回：`storage`（可见表 `data_table.storage_size` 之和、总行数，占用最多的前 10 张表）；`storageTrend`（近 30 天，按天取每张可见表当天最后一次 `table_statistics_history.data_size`，当天无采集沿用上一值，再求和；无历史的日子不画点）；`completeness`（可见表中有表说明、有负责人、有分层的比例，及缺项最多的前 10 张表）。均先按可见集过滤再聚合，标注口径与 asOf。
- 运维概览另返回：`completionTrend`（今天按小时累计完成的运行数，对比近 7 天同时段的平均值）；`slowestRuns`（所选范围近 7 天耗时最长的前 10 次运行，取 `workflow_run.duration_ms`，可点到运行记录并高亮）；`topFailedWorkflows`（近 7 天失败次数最多的前 5 个工作流，点击进入运行记录并筛选该工作流与失败）。来源与运行记录同一服务。
- 页面注明执行类统计的起始日期（新运行记录表的覆盖起点）。不做稳定性评级。

**运维概览** `GET /overview/ops?scope=current|all&spaceId=`。返回范围、updatedAt、运行数据覆盖说明及下表指标。当前空间与全部空间切换重取。查询失败或尚未同步显示不可用或最近同步时间，不能填假零。展示更新时间，移除刷新按钮。

| 原控制台项目 | 运维概览与点击行为 |
| --- | --- |
| 数据任务、待解决问题、其中严重 | totalTasks 按有效空间任务，openIssues、criticalIssues 逐空间用 visibleIssues 过滤 open 后按 issueId 去重。任务数跳任务，问题数跳质量页并带 open、severity。跨空间先按空间列出可点击分项再进单空间页。 |
| 总执行次数、运行中、成功、失败、成功率 | totalExecutions、runningExecutions、successExecutions、failedExecutions、executionSuccessRate。执行类数字进运行记录，保留范围、时间及相应 status，成功率链接成功集合，分母为同范围全部状态。 |
| 今日执行、今日成功、今日失败 | todayExecutions、todaySuccessExecutions、todayFailedExecutions。按服务端业务日零点至次日零点的左闭右开区间，传相同 from、to，避免跨午夜改变日期。 |

**运行记录** `GET /runs?scope=&spaceId=&workflowId=&status=&from=&to=&ownerId=&runId=&page=&size=`。统一从已同步运行读取，按 startTime、id 倒序。先限定权限、流程、负责人、时间、定位 ID，再按状态分组得 counts（含 all 和零值），最后应用 status 得 total 和分页 records。状态沿用 DolphinExecutionMapper 的 success/failed/running/killed/paused/pending。单条含本地 ID、ref、spaceName、workflowId、instanceId、ownerId、状态、开始结束时间、是否可操作及原实例表所需字段。筛选候选从可见流程推导。运维与列表同一服务算数，同一数据时点“今日失败 N”到达的 total 也为 N，变化后以新更新时间为准。

RunsPanel 的范围、工作流、状态（如“失败 (3)”）、时间、负责人一行排列，状态计数替代四卡。查询条件保存在 URL。详页固定工作流和空间，省略相应控件、列和重复请求，保留 `executions` 页签键，改名“运行记录”。共用 WorkflowInstanceTable。跨空间按每行角色判写权，展开、日志和操作用行内 S 创建执行 client，严禁沿用当前空间或 `views/spaces/development.js` 缺省可写值。继续调用 `TaskExecutionController.java:51–84` 的重跑、从失败处重跑、停止、实例任务和日志。动作后点查原实例并更新，保留原上线、状态和权限限制。

**运行事实。** 独立于可淘汰的最近缓存，仅保存已观察到的最小运行信息。沿用在线流程五分钟同步及真实查询返回的有效实例，按实际 Dolphin 环境、项目、工作流和实例归并。定时作业对窗口外仍未解决的失败或在跑实例，按原目标点查；复用 `DolphinSchedulerService.java:1241–1249` 的归属验证，不能只查数值 ID。不可达、空响应或目标已变保留原状态并标明未更新。重跑接口只返回 Void（`TaskExecutionController:51–60`），禁止用下一次定时成功猜测重跑关联。旧本地日志按唯一可核实的工作流、execution_id 配对，已配对不重复计。沿用 `WorkflowExecutionMonitorService:317–333` 的无实例提交失败展示，标“提交失败”，无实例操作。此类行用本地日志 ID 和 local 来源作行键，无 RUN 引用，不能生成可重跑的实例消息。首次升级仅导入能核实原目标的现存实例，未关联日志另报数量，不用当前任务关系臆测历史绑定。历史覆盖及口径见待确认。

**平台状态** `GET /overview/platform` 单独校验平台 admin，返回 compute、metadata、scheduler、backup 各自的 state、asOf、必要的异常数。计算源和调度取最近一次保存配置测试结果，采集取当前计算源相应采集历史。未测、失效和未配置分别显示。入口依次到 `/settings?tab=compute`、`/metadata-sync`、`/settings?tab=dolphin` 和计算源行内 SchemaBackupManager。首页不并发探测所有外部服务。备份仅展示配置及最近提交时间，见 `service/SchemaBackupService.java:439–446`。不返回连接串、凭据或原始错误。

## MySQL 与 Flyway

`backend/app/src/main/resources/db/migration/` 在基线最高为 V76，#591 使用 `V77__scheduler_account.sql`。按以下顺序合入，关系表以 `_rel` 结尾。时间用 DATETIME(6)，ID 为 BIGINT，类别用短字符串。

| 迁移 | 结构和约束 |
| --- | --- |
| PR0 · `V78__portal_runs.sql` | `workflow_run` 含 id、space_id、workflow_id、dolphin_config_id、project_code、workflow_code、instance_id、state、start_time、end_time、schedule_time、duration_ms、trigger_type、observed_at、first_failed_at、recovered_at。唯一 (dolphin_config_id,project_code,workflow_id,workflow_code,instance_id)，索引 (space_id,start_time,id)。只存运行事实，不复制 rawJson。data_workflow 加可空 owner_user_id。 |
| PR1 · `V79__personal_objects.sql` | `user_object_rel` 主键 (user_id,space_id,object_type,object_id)，space_id 非空，last_visited_at、favorited_at 可空，各建 (user_id,相应时间) 索引。按列更新，取消后两时间均空可删。查询在 DataQueryService 两个历史入库点取得真实 ID 后记访问，历史被清理则读时剔除。 |
| PR2 · `V80__portal_notifications.sql` | `notification_event` 含 id、category、object_type、object_id、space_id 可空、occurrence_key 唯一、occurred_at、必要的角色变更码或采集 history_id。`notification_recipient_rel` 主键 (event_id,user_id)，read_at 可空，索引 (user_id,read_at,event_id)。`notification_preference` 主键 (user_id,category)，enabled，缺省开启。 |
| 同 V80 | inspection_rule 加可空 owner_user_id，inspection_issue 加可空 rule_id。space_datasource 加 ro_unisolated_since、sync_failed_since，用条件更新保持首次时间，恢复才清空，存量 false 初始化同一固定起点。通知键含类别、源 ID、起点。 |
| PR4 · `V81__portal_connection_checks.sql` | 对 doris_cluster 和 dolphin_config 各补最近一次测试结果 test_ok 和 tested_at，均可空。保存目标配置变化时清空。只记录 `ComputeSourceController:92–94`、`DolphinConfigController:87–89` 已保存目标测试，草稿测试不写。 |

工作流在详情用单空间 `PUT /v1/workflows/{id}/owner?spaceId=S` 单独写 ownerUserId（可清空），`GET /v1/workflows/owner-options?spaceId=S` 只列本空间可开发的启用 USER。规则沿用原平台管理员编辑入口补可选 ownerUserId，保存时校验有效 USER，默认空，退回管理员。所有权不授予角色。运行发生第一次失败写 first_failed_at，相同实例重跑运行中保留，确认成功写 recovered_at，消息据此回显。空间源也按当前未结起点是否为空或已进入后一次故障判定旧事件恢复；UNBOUND 不清掉未解决的同步失败起点。若恢复后同实例再次失败，用新失败起点作键，旧事件按原起点判已恢复。没有待处理表、额外消息队列或对象订阅表。

## 页面标题清理

下表路径相对 `frontend/src/views/`，同一容器的兄弟区域一并处理。新增页同样从操作或实际内容开始。

| 文件与基线行 | 改动 |
| --- | --- |
| `Layout.vue:93–99` | 去 portal-page-header、重复 h1 和占高，AiAssistantTrigger 移到顶栏搜索前，保留上下文提示。 |
| `settings/DataSourceManagement.vue:3–23` | 两种源去标题和副标题条，新增靠右，必要账号说明放编辑表单，保留隔离告警和 #591 同步状态。 |
| `domains/DomainManagement.vue:15–65` | 两栏去卡片头，保留区分业务域与数据域的短分区名及过滤器，各自新增靠右。 |
| `inspection/InspectionView.vue:3–21,70–124` | 去“数据巡检”标题行，执行巡检等操作移筛选区右端，保留真实统计和规则、历史页签。 |
| `lineage/LineageView.vue:3–5,91–106` | 去“数据血缘图”重复标题和多余外框，布局选择并入图工具区，保留条件与图。 |
| `executions/ExecutionMonitor.vue:3–68`、`monitor/MonitorView.vue:3–14` | 前者改 RunsPanel 宿主，去标题、副标题、四卡和刷新。后者是未挂载占位，确认无引用后删除，不恢复入口。 |
| `dashboard/Dashboard.vue:3–256` | 按指标表迁出全部内容及状态提示，删除旧页面、源筛选、刷新和外卡。 |
| `workflows/WorkflowManagement.vue:1–14`、`WorkflowList.vue:3–40`、`WorkflowDetail.vue:3–16,453–473` | 去列表页签及外卡，查询行最右放导入、新建。详情保留对象名、状态、星标和业务动作，去重复列表链接和旧分页。 |
| `tasks/TaskList.vue:2–6`、`TaskTable.vue:3–55` | 去只包表的卡片，筛选与新建同排，嵌入工作流时不重复流程上下文。 |
| `datastudio/CreateTableDrawer.vue:5–13,101–102,159–160`、`MemberGrantInspectDialog.vue` | 前者是抽屉标题和表单分区，保留。基线 git 跟踪文件及引用未找到后者，不新增或猜改其他对话框；合并时再核对。 |

PR3 在根 AGENTS.md 的 Frontend visual structure rules 追加以下原文，本设计不直接改规则文件。

> Do not add page title cards or title rows. Avoid repeating the selected menu, tab, current space, obvious labels, or links already offered by the sidebar. Keep object names and headings that distinguish sibling content. Place list actions at the right end of the filter row. Omit refresh buttons on overview pages.

## 待确认

下列五项涉及现有数据无法直接回答的问题。第 1 项由用户确认，第 2–5 项由协调者按建议方案确认（2026-12-17）。

1. **责任人（已定，用户 2026-12-17）。** 同 DataWorks 调度配置的「责任人」：data_workflow、inspection_rule 加可空 owner_user_id；新建时默认创建人，详情里可改；V78/V80 迁移用创建人回填存量，创建人已停用、已不在该空间或没有开发权限时留空；为空时消息发给空间管理员。
2. **巡检没有唯一责任空间。** 同一物理表可能有多个有效空间。建议首期只通知能落到空间的表、任务问题，每个相关空间按授权确定责任人，同一人在不同空间看到的责任项分别标明空间。服务、节点、慢查询保留在有权的巡检统计与原页，不做跨空间广播。
3. **历史与重跑关联。** 旧日志不是完整 Dolphin 实例史，近期窗口可能漏掉两次同步之间的运行，重跑也没有返回新 ID。建议本次以可验证的已同步实例为统计基础，保留全部指标，注明覆盖起点和未关联本地历史数量，不承诺与旧累计值相同。只有同一实例的成功自动解除；若联调证实产生新 ID，须由调度端提供明确的原实例关联再支持，不能靠时间猜。无实例的提交失败只保留运行记录。
4. **并非所有数字都对应运行。** 未跑过的任务、无运行的巡检问题无法通过运行筛选复现。建议执行类数字直达运行记录，任务与问题直达对应业务清单。跨空间先选分项，绝不跳到无关运行。
5. **平台健康缺少快照。** 配置启用不代表连通，备份时间也不能证明终态。建议显示最近一次实测及时间，无记录显示未测；备份显示已配置/未配置及最近提交，失败类别等可靠终态接入后启用。

## 用例、验证与规模

| 锚点 | 必须观察到的结果 | 对应 PR |
| --- | --- | --- |
| A1 分析师首页搜订单 | 同表单行标可见空间，无越权命中，详情切对空间 | 1、4 |
| A2 Studio 快捷键 | 顶栏聚焦，键盘选表，返回草稿原样 | 1、4 |
| A3 浏览目录 | 业务域缩小表集，表详情可达 | 1、4 |
| A4 昨日工作与星标 | 最近流程和查询、收藏表分列，恢复原空间，取消立即消失 | 1、4 |
| A5 昨夜失败 | 未读 +1，读后待处理仍在，重跑成功标恢复，VIEWER 无故障消息 | 0、2、3、4 |
| A6 只读未隔离 | 一轮一条，重新验证通过才清除 | 2、4 |
| A7 管理员 | 平台四项可达、旧指标齐全，失败链接同范围同数量 | 0、3、4 |
| A8 无空间 | 提示联系空间管理员，搜索、铃铛可用且空 | 1、2、4 |

预计新增生产代码行数，按后端 / 前端分别为 PR0 300 / 40，PR1 390 / 560，PR2 650 / 470，PR3 400 / 650，PR4 210 / 440，合计约 **1,950 / 2,160**。标题清理以删除为主，单列测试、文档与迁移差异。对照确认页的后端 1,500–2,000、前端 1,800–2,500，预计超过约两倍时停下汇报。具体测试、联调与回退见[计划](../plans/2026-12-17-home-search-messages-plan.md)。

**不在范围内。** 对象关注、收藏自动订阅、公告、审批、权限申请、标签、专辑、推荐、自定义首页、外部通知、实时推送、搜索 SQL 或表数据、扩展目录到其他资产、全量补采调度历史。无独立搜索引擎、通用工单系统或 DataAgent/MCP 契约改造。
