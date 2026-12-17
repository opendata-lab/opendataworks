# 空间数据源账号实施计划

对应[设计与九个用例](../design/2026-12-16-space-db-accounts-design.md)。后端 Java 17、门户 MySQL 8、Vue 3、内置 MCP 与 odw-skills 一起交付；本次不改 Dolphin 调度（归 #591）；独立 opendataagent 无代码改动。三个 PR 按依赖顺序评审，PR 1–2 整体联调、一起上线，PR 3 随后单独上线。中间提交不部署，不设置兼容开关。

**规模：约 3,400–4,600 行**（新增或实质改写，含测试和文档，纯删除另计）。PR 1–2 约 2,500–3,300 行，PR 3 约 900–1,300 行。每个 PR 合并前复核累计行数，超过上界 1.5 倍先停下汇报。

## PR 1　成员、空间源和访问账号（约 1,200–1,600 行）

1. core 的 SpaceAccessService、SpaceProjectService、SpaceMember、SpaceMemberMapper 及 api 的 SpaceController 拆开成员资格和管理资格：实现「所有用户」（ALL，仅 VIEWER）、平台管理员建空间自动成为 ADMIN、平台权限不合成成员、`GET /v1/spaces/manageable`。同步 `frontend/src/stores/spaces.js`、`views/spaces/SpaceAdmin.vue`、`SpaceList.vue` 和成员弹窗（可添加「所有用户」，只能只读）。
2. 新增 SpaceDatasource、SpaceDatasourceAccount 实体与 mapper。DorisClusterService 拆出端点复用与空间源管理，保留 V67、V69 键。api 增加 `/v1/spaces/{spaceId}/datasources` 管理入口：三个访问账号。按空间检查引用、默认源和重名。
3. 保存校验：三个访问账号逐个连通并核验身份，任一失败拒存。权限提示：Doris/MySQL SHOW GRANTS 只警告，写 `ro_isolated`；PG 只核验连通。可选 Doris 建号 SQL（`/account-sql`）与删除时的 Doris DROP USER 参考 SQL。沿用 PermissionCredentialCipher。更新 `views/settings/DataSourceManagement.vue`、`api/doris.js`：本空间 ADMIN 可管，列表标「只读未隔离」。
4. 在 [Flyway 目录](../../backend/app/src/main/resources/db/migration) 执行 V72：成员约束与 ALL、空间源与访问账号表、历史空间列、`legacy_managed_login` 清单与导入队列。

**验证 1、7、8、9。** 扩展 SpaceAccessServiceTest、SpaceProjectServiceTest、SpaceAuthorizationTest、DorisClusterServiceTest、DorisClusterControllerTest。用 Doris/MySQL SHOW GRANTS 固定样本测：只读多 LOAD 警告、三位同号警告、读不到授权提示「无法判断」、任一账号连不上拒存、密文不回显。组件测试覆盖建空间无需 SQL、三位同号可保存并显示「只读未隔离」、跨空间管理 403。

## PR 2　连接、目录、Studio、空间切换与旧权限清退（约 1,300–1,700 行）

1. 数据请求入口绑定 spaceId。改 DatasourceSubjectAccessService、DorisConnectionService、DorisClusterController、DataQueryController、DataQueryService、DataQueryHistory、DataExportService：按「空间 + 有效角色」取访问账号，历史记录写 space_id 与实际登录；查询记录和草稿保持个人跨空间。表过滤沿用 TableVisibility，在 DataTableService、DataTableQueryService、DataTableController、TableCreateService、DataTableMetadataSyncService 和血缘读取处约束本空间。DorisMetadataSyncService 按空间源用只读账号采集，受限扫描不据缺失删除共享表。SQL 节点与批同步中「门户数据源」选项限定为当前空间的空间源（Dolphin 数据源选择不变）。
2. 计算源（设计「定位」一节）：`doris_cluster` 的 Doris 行即计算源，`/v1/compute-sources` 由平台管理员管理（空间管理员只取 id、名称），平台账号密码改存密文并在启动时加密旧明文，被空间源引用时不能删；平台后台作业（元数据采集、健康探测、巡检、审计采集、表结构备份、到期表清理、新鲜度探测）恢复为按计算源用平台账号运行，与现状一致；带用户主体的请求不得取到平台账号。空间源：Doris 必须选已登记计算源，MySQL/PG 填地址并复用内部端点；MySQL/PG 按空间源只读账号采集。管理中心菜单分「计算源」（平台管理员）和「数据源」（按空间切换）。V73 暂存未导入配置，清空 MySQL/PG 全局账号（Doris 保留为平台账号），按外键顺序删旧表；采集与巡检记录不加空间列，按可见性过滤。移除 DatasourcePermissionController、DatasourcePermissionService、DatasourceAccessPermissionMapper、DatasourceSubjectAccount 及其 mapper、旧角色写入与管理连接执行代码；SubjectAccessService、PlatformUserManagementController、MyAccessController 改为显示所在空间和角色；旧个人账号清单只在首次启动日志打印一次（不做页面和接口）。调整[演示脚本](../../scripts/setup-readme-demo.sql)。
3. Vue（按设计「页面与入口」）：管理中心分「空间设置 / 平台设置」，成员从项目空间页搬入，项目空间列表搬到平台设置，「数据开发」入口进 Studio，普通成员不显示管理中心；元数据采集页对平台管理员列计算源和全部空间源、对空间管理员只列其空间的 MySQL/PG 源（最近采集、立即采集）；空间源保存后自动采集并每日采集；智能问数不显示空间下拉。`views/Layout.vue` 顶部空间切换器；`views/datastudio/DataStudioNew.vue`、`views/TableDetail.vue`、`views/lineage/`、数据质量页、`api/query.js`、`api/table.js` 和路由按当前空间请求与重置；历史列表显示空间列。更新 `views/settings/UserManagement.vue`（按[原型](https://claude.ai/artifact/773vczHjbrUzdbgRVihi44)：所在空间列、来源列、空间抽屉、按空间筛选）、`views/MyAccessView.vue` 和 `api/users.js`；去掉 `api/permissions.js`、DatasourcePermissionCenter、授权弹窗、逐源回收及其测试。

**验证 2、3、4、5、6、7、8、9 和迁移。** DataQueryServiceTest、DataQueryControllerTest、DataExportServiceTest、DataTableServiceTest、DorisMetadataSyncServiceTest 覆盖目录、详情、血缘、历史（跨空间一份）、重查和撤权。按 SpaceSqlTest 的做法对生产 mapper SQL 用 DuckDB 验证先过滤再分页。组件测试覆盖切换空间清空结果与目录、过期响应丢弃、草稿不随空间变化、空态和账号列表。用升级样本核对凭据已清、表 ID 不变、清单只含 managed=1。

## PR 3　MCP 按用户执行（约 900–1,300 行，单独上线）

PR 1–2 期间 MCP 已强制 spaceId，并按服务账号在该空间的显式成员角色执行。

1. app 的 HttpAuthenticationFilter 先验证令牌，再按 X-Agent-User-Id 选主体；core 的 CurrentPrincipal 区分调用服务与操作人。OAuthUserProvisioner 抽取共享规则自动建号（来源标 mcp，不建 OAuth 绑定），拒绝停用、已删、与服务账号同名。DataQueryService 的 MCP 历史记执行人和服务账号。
2. 改[工具定义](../../backend/mcp-server/src/main/resources/mcp/tools.json)、McpToolHandlers 和 McpServerConfiguration；同步[平台工具技能](../../odw-skills/opendataworks-platform-tools/SKILL.md)、[数据开发技能](../../odw-skills/opendataworks-data-dev/SKILL.md)、示例与[契约测试](../../odw-skills/tests/test_mcp_contract.py)。（spaceId 必填部分在 PR 2 随数据入口一起落地。）
3. 新增 MCP 工具 `odw_list_my_spaces`（不带 spaceId，返回本人可进空间、角色、来源 MEMBER/ALL，与 `GET /v1/me/spaces` 同源），技能说明「先列空间，单空间直接用，多空间未说明先问」；工具权限与门户对应页面一致（个人类任何用户可用，平台管理类要求平台管理员）。约 +100 行。
4. 重写[账号与数据源权限](../handbook/features/users-and-data-permissions.md)全文，尤其「智能问数」：用户头、缺头、非成员和可信边界；同步[认证手册](../handbook/authentication.md)与部署文档。

**验证 6、8、9（MCP 部分）。** HttpAuthenticationFilterTest、OAuthUserProvisionerTest、McpSpaceHttpTest、McpContractTest：无效令牌不建号、带头不依赖服务账号成员、缺头按服务账号、显示名不参与身份、停用与同名被拒、并发首调只建一人、SSO 同名绑定、非成员 403 带提示、`odw_list_my_spaces` 只返回本人空间。

## 发布前复核（2026-12-17）

按设计补充工作流分区探测、表编辑与清理、慢查询归属、成员选源和执行接口的回归测试，验证跨标签页刷新和一次查询的空间一致性。升级时执行 V75，核对已删除端点只清除凭据与连接选项、巡检新增可空登录名列。验证无效密钥拒绝启动、空值仍可导入。沿用下述备份和回退流程。

## 联调验收

协调者用隔离门户 MySQL 8、Doris、Dolphin 3.2.2 和浏览器，准备空间 A、B、公开空间 C。A 授 sales、dim，B 只授 dim，另备未授权库 private_db。用真实 HTTP MCP 客户端模拟服务令牌与用户头，无需模型。每个 PR 按相关编号记录通过、失败或未跑。

|编号|入口、输入及预期|
|---|---|
|1|A 管理员选 Doris，生成建号 SQL，DBA 填两库执行；三个访问账号填入，验证保存成功。给只读多授 LOAD → 警告并可保存，列表标「只读未隔离」；三位填同一账号 → 同样警告可保存；任一密码错误 → 拒存。|
|2|A 只读在 Studio SELECT sales.x 成功，INSERT、DROP 由 Doris 拒绝；目录、表详情、导出不含 private_db；切到 B 后源列表和目录随之变化，sales 消失。|
|3|A 开发 INSERT INTO sales.x 成功，ALTER 被拒。SQL 节点的门户数据源只能选 A 的空间源；发布后在 Dolphin 照常运行（调度账号隔离归 #591）。|
|4|同一 Studio 连接 JOIN sales.x 和 dim.d 成功，JOIN private_db.t 被数据库拒绝。|
|5|A 管理员 ALTER sales.x、改说明和分层成功，改 private_db.t 返回 403；给某人 A 开发资格后 B 仍看不到 sales；改 A、B 共见的 dim.d 说明，B 看到同一值。|
|6|同一人 A 开发、B 只读：切 B 写入被拒；历史和草稿是同一份列表，记录标空间。PR 1–2：服务账号带 spaceId 调用按其自身角色执行，非成员 403。PR 3：带用户头按此人角色执行，陌生用户名首调只建一个普通账号且非成员被拒并提示。|
|7|A 管理员看不到、改不了 B 的源（403）；平台管理员可改删 B 的源；删除 Doris 源给出参考 DROP USER SQL，A 不受影响。|
|8|C 加「所有用户 · 只读」，新注册用户（PR 3 后含 MCP 自动建号者）能查，INSERT 被拒；把它改开发被拒；删除后非成员看不到 C。|
|9|平台管理员建 A 后成员列表有本人 ADMIN；在未加入的空间能管源，Studio 查询 403；移出发布人后其下次请求被拒，原定时流程仍成功；（PR 3）停用者带头请求被拒且不新建账号。|

## 升级演练、发布和回退

1. 在 V71 隔离库准备默认空间（含 ADMIN、开发、只读、停用者、SERVICE）和另一空间，含 managed=1/0 的个人映射、管理连接、旧历史、共享元数据和线上流程。另测空库全量迁移。
2. 停写，备份门户库与密钥。跑 Flyway，再跑一次应无变更。核对默认空间成员全只读且有「所有用户」，其他空间角色不变，原数据源已导入默认空间、三位为原账号并标「只读未隔离」，旧历史无空间，表 ID 不变，`legacy_managed_login` 只含 managed=1。Dolphin 调度不用暂停，线上流程不受影响。
3. 部署后端、前端和技能。启动导入后 space_datasource_import_pending 为空，计算源页可见原 Doris 源且后台作业照常运行。管理员按锚点 1 为各空间建源，按需授开发或管理员。从启动日志或升级说明的查询取旧个人账号清单交 DBA 核对回收。完成九项验收。
4. 回退：停写，恢复升级前门户库与旧版。Dolphin 定义未被修改，无需处理。旧个人登录在 DBA 回收前仍可用。

实施时先跑上述相关 JUnit 与组件测试，最后运行 `backend/mvnw -B -ntp -f backend/pom.xml test -DexcludedGroups=integration -Djava.awt.headless=true`；PR 3 另在已核对依赖的 Python ≥3.10 虚拟环境运行 `python -m pytest odw-skills/tests/test_mcp_contract.py`。前端先在仓库根目录执行 `export NVM_DIR="$HOME/.nvm" && [ -s "$NVM_DIR/nvm.sh" ] && . "$NVM_DIR/nvm.sh" && nvm use`，成功后运行 `npm --prefix frontend run test -- --cache=false` 和 `npm --prefix frontend run build`。

## 2.0 验收后修正（2026-12-17）

见[验收场景及接口](../design/2026-12-16-space-db-accounts-design.md#20-验收后修正2026-12-17)。

1. App 根组件配置中文，McpToolHandlers 在 schema 检查前处理非法空间。用真实组件、McpContractTest 和两条 HTTP 路由验证。
2. DataTableService 统一清理截止日与恢复校验，增加平台设置接口、管理页和回收站提示。验证改名、拒绝非法名、取消、权限及过期边界。
3. V77 增列与索引，采集任务写入源 ID，SpaceSourceCollectionService 按源读取。验证同端点两空间、历史空值与并列时间。
4. DashboardController 返回去重源，Layout、GlobalTableSearch 和控制台组件验证请求、链接和无空间情形。跑后端非集成套件、前端全测与构建。
5. 备份门户库后先迁移再更新前后端，冒烟验证上述四个场景。回退时恢复旧应用及备份，已物理清理的数据需从业务库备份恢复。
