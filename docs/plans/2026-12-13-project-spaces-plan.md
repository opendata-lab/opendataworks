# 项目空间 v2 实施计划（#619）

[设计与七个验收锚点](../design/2026-12-13-project-spaces-design.md) · [原始用例](https://github.com/opendata-lab/opendataworks/issues/619)。四个 PR 顺序评审，一次上线。每个 PR 含对应测试，原三项约 3,200 行，空间管理员另计约 250 行。原三项累计超过约 6,400 行先停下报告。仅改 Java、门户 MySQL、Vue 和本仓库技能，独立 DataAgent 和部署拓扑不变。

## PR 1　空间、成员和访问检查（约 1,200 行）

1. 在 backend/app 的 Flyway 目录核对下一版本（当前 V69）。建 space、space_member_rel，按设计建默认空间并回填所有未删除的 USER 和 SERVICE 为开发，回填工作流、任务、发布、运行同步、实例缓存和执行日志六表。同步 core 实体、mapper、任务名约束、DataTaskIdentityArchiver、写入点及 scripts/setup-readme-demo.sql。保留原任务编码和 V66 环境维度。
2. core 新增 SpaceAccessService，api 提供空间列表与管理员成员维护，核对 sys_user 身份、类型、状态。沿用登录、服务 Token 和 OAuthUserProvisioner，成员变更下个请求生效。以服务端存量归属为准，校验新建、更新、导入、版本恢复、级联删除和任务依赖。
3. 按矩阵接入 WorkflowQueryService、WorkflowCommandService、DataTaskService、版本和发布记录、DashboardController、TaskExecutionLogMapper、表详情与血缘。TableFreshnessResult 加可空 workflow_id，WorkflowFreshnessTrigger 经 FreshnessCheckService 透传，buildRuns 在 LIMIT 前按工作流筛。旧结果保留表级历史，缺乏可靠关联时隐藏实例。
4. 接入 DataTableController、TableDesignerController、refreshVisible、completeMetadata 和全局配置写。保留 #614 的字段和整表检查，区分平台 403、引擎不支持与数据库拒绝。手动巡检修复走本人连接，保留管理员备份恢复和后台采集路径。

**验证 1、2、3、6**。用下文升级样本跑真实迁移，空库另跑一次，核对演示脚本显式写入默认空间。反射生产 mapper SQL 在 DuckDB 验证分页、统计和零成员。两队同名任务、异队父 ID、伪造归属、共享表上下游和新鲜度不得串队。逐类验证管理员写，开发和只读均 403。覆盖管理员不可见、只有 SELECT 的开发、仅只读但有 DDL 权限、无成员、停用和最后一个开发角色被撤销。验证隐藏列不能被改，手动刷新须开发，建表用本人库清单校验空库和无权库，Studio 仍按本人权限。

## PR 2　Dolphin 路由、监控和 MCP（约 1,150 行）

1. DolphinConfigService、DolphinOpenApiClient 和空间创建入口在 RuntimeBindingLock 下复核绑定，项目建成并核对后保存空间。默认空间新流程走固定目标，旧流程保留原绑定。已有项目禁止隐式重建。测试 201 业务失败、同名、超时对账、切默认环境和删除在用环境。
2. 将明确目标传给 DolphinSchedulerService、WorkflowDefinitionAssembler、WorkflowDefinitionLifecycleService、DolphinRuntimeDefinitionService、WorkflowRuntimeSyncService、WorkflowVersionOperationService，以及发布、调度、执行、删除、DataTaskService 旧同步、导入和任务组。覆盖 WorkflowExecutionSyncJob 目前仅传 workflowCode 的查询。保留 SQL 源解析和批同步两端校验，不加源映射。
3. WorkflowExecutionMonitorService 的近期查询改按环境和项目分组，WorkflowInstanceCacheService 与本地日志先限定工作流和空间再截断。实例操作核对定义、任务编码及状态。读日志增加 instanceId 并同步 frontend/src/api/execution.js 和 TaskInstanceLogDialog.vue，核实实例的任务列表后才读日志。
4. 更新 backend/mcp-server 的 tools.json、McpServerConfiguration、McpToolHandlers。顶层 spaceId 在转业务 DTO 前提取，空间越权在 SDK 包装前拒绝。同步 odw-skills/opendataworks-data-dev 的技能、模板、示例及 tests/test_mcp_contract.py。服务账号由管理员提供目标空间 ID。

**验证 2–5**。用模拟 Dolphin 让不同项目返回相同 workflowCode，验证最近列表、缓存降级、任务日志、重跑、强停、自动同步只命中所属项目。导入、回滚、发布、补数、上下线和删除不得写错项目。通过真实 HTTP 入口检查 /mcp 和 /mcp/ 无效 Token 为 401，异队读写为 403，伪报用户不提权。测单默认空间旧调用、多空间缺目标、列表并集、表写不依赖当前空间、混合元数据请求逐项报告失败。运行 McpContractTest 和技能契约测试。

## PR 3　门户与联调（约 850 行）

1. 不改现有顶部导航布局。点「数据开发」先进入空间列表页（名称、我的角色、工作流数），只有一个空间时直接进入；进入后开发页标题栏固定显示「当前空间：XX」和「切换」，返回空间列表。空间内新建、修改一律归当前空间，不再弹窗选择。数据目录、血缘、数据质量、Data Studio、智能问数和管理页面不显示空间。血缘和表详情中的任务标注所属空间：本人所在空间可点击进入该空间打开任务，其他空间只显示「其他空间的任务」。Pinia 和 router 加管理员建空间、维护用户及服务账号的最小入口。按登录人记住选择并重新校验。WorkflowManagement、WorkflowDetail、WorkflowImportDialog、TaskEditDrawer、ExecutionMonitor 随切换重置详情和分页，停止旧轮询，忽略迟到响应。流程详情及导入改读空间环境摘要。
2. TableDetail、设计器和 Studio 刷新按全部角色显示操作。无空间仍可浏览目录和查数。按设计调整「表权限」文案、隐藏全局管理写按钮，保留管理员绑定所需术语。更新 docs/handbook/authentication.md 及 features 下的 users-and-data-permissions.md、metadata-collection.md 和部署说明。

**验证 1–6**。组件测试覆盖换用户、换空间、只读、撤权、旧响应和空态。协调者用本地隔离门户、浏览器、MCP、Dolphin 3.2.2 和测试库逐项走设计首表。另核对 Studio 成功 ALTER 后 30 秒内可见新增列、两队选同源、表权限独立于入退空间、物理注释失败不误报。PR 逐项记录通过、失败或未跑及原因，不调用付费模型。

## PR 4　空间管理员（12 月 15 日补充，约 250 行，超过约 500 行先报告）

1. 在未发布的 V71 增加 ADMIN，保留开发回填。SpaceAccessService 统一判断开发资格和指定空间的成员管理权。SpaceController 保留创建、绑定的平台限制，提供精简候选账号。SpaceProjectService 在调用 Dolphin 前校验可选管理员，随空间保存成员。
2. 更新 Pinia、空间列表、开发页及成员弹窗，按角色显示入口和操作，同步权限手册。随前三项一起上线和回退。
3. **验证 7**。用 MockMvc、服务与组件测试覆盖指定管理员、用户及服务账号增改删、授权 ADMIN、跨空间与平台操作拒绝、开发及表写权限。隔离联调时以平台管理员和 U 分别登录复核。

## 升级对照、发布与回退

- **锚点 1**。在迁移前一版的隔离 MySQL 8 准备普通人、管理员、停用人、服务账号和 Token、托管及外部映射、两个原项目各一条在线流程、SQL 与 SeaTunnel、软删任务、版本、发布、同步、实例和日志。另备无配置库。保存 ID 集、行数、成员基数、项目与调度编码、授权和入口结果。
- 跑 Flyway 两次，核对一个默认空间、每个存量主体一条开发关系、六表无空归属，旧 ID、映射和调度不变，零建项目、重发或原生授权。用旧会话和 Token 对照列表、详情、目录、查询及同项目发布。验证新本地和 SSO 账号无成员。单列变化包括管理写收紧、手动刷新门槛、日志参数和多空间目标选择。
- 每步先跑相关 JUnit。最终运行 `backend/mvnw -B -ntp -f backend/pom.xml test -DexcludedGroups=integration -Djava.awt.headless=true`。用已验证依赖的 Python ≥3.10 虚拟环境跑 `python -m pytest odw-skills/tests/test_mcp_contract.py`。在根目录按 AGENTS.md 加载 nvm 并成功 `nvm use` 后运行 `npm --prefix frontend run test -- --cache=false` 和 `npm --prefix frontend run build`。
- 上线前核对现有项目绑定和客户端，备份门户库与绑定清单。暂停写入和门户后台作业，迁移并部署同版后端、前端与技能。对照通过后恢复服务。失败保持停写，恢复原库和旧版，复核原调度。外部已生效的项目及 DDL 单独对账，禁止自动删除项目。
