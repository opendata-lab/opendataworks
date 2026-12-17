# 空间数据源账号实施计划

对应[设计与九个用例](../design/2026-12-16-space-db-accounts-design.md)。后端 Java 17、门户 MySQL 8、Vue 3、内置 MCP 与 odw-skills 一起交付；Dolphin 只读其数据源列表，不改 Dolphin 侧配置；独立 opendataagent 无代码改动。四个 PR 按依赖顺序评审，PR 1–3 整体联调、一起上线，PR 4 随后单独上线。中间提交不部署，不设置兼容开关。

**规模：约 4,000–5,400 行**（新增或实质改写，含测试和文档，纯删除另计）。PR 1–3 约 3,100–4,100 行，PR 4 约 900–1,300 行。每个 PR 合并前复核累计行数，超过上界 1.5 倍先停下汇报。

## PR 1　成员、空间源和账号位（约 1,200–1,600 行）

1. core 的 SpaceAccessService、SpaceProjectService、SpaceMember、SpaceMemberMapper 及 api 的 SpaceController 拆开成员资格和管理资格：实现「所有用户」（ALL，仅 VIEWER）、平台管理员建空间自动成为 ADMIN、平台权限不合成成员、`GET /v1/spaces/manageable`。同步 `frontend/src/stores/spaces.js`、`views/spaces/SpaceAdmin.vue`、`SpaceList.vue` 和成员弹窗（可添加「所有用户」，只能只读）。
2. 新增 SpaceDatasource、SpaceDatasourceAccount 实体与 mapper。DorisClusterService 拆出端点复用与空间源管理，保留 V67、V69 键。api 增加 `/v1/spaces/{spaceId}/datasources` 管理入口：三个账号位 + 调度位（Dolphin 已有数据源 ID）。按空间检查引用、默认源和重名。
3. 保存校验：三个账号位逐个连通并核验身份，任一失败拒存；调度位校验 Dolphin 数据源存在且地址一致。权限提示：Doris/MySQL SHOW GRANTS 只警告，写 `ro_isolated`；PG 只核验连通。可选 Doris 建号 SQL（`/account-sql`）与删除时的 Doris DROP USER 参考 SQL。沿用 PermissionCredentialCipher。更新 `views/settings/DataSourceManagement.vue`、`api/doris.js`：本空间 ADMIN 可管，列表标「只读未隔离」。
4. 在 [Flyway 目录](../../backend/app/src/main/resources/db/migration) 一次写完 V72：成员约束与 ALL、空间源与账号位表、历史空间列、`legacy_managed_login` 清单与旧表清退顺序。若版本已占用，整体改用下一空号。

**验证 1、7、8、9。** 扩展 SpaceAccessServiceTest、SpaceProjectServiceTest、SpaceAuthorizationTest、DorisClusterServiceTest、DorisClusterControllerTest。用 Doris/MySQL SHOW GRANTS 固定样本测：只读多 LOAD 警告、三位同号警告、读不到授权提示「无法判断」、任一账号连不上拒存、密文不回显。组件测试覆盖建空间无需 SQL、三位同号可保存并显示「只读未隔离」、跨空间管理 403。

## PR 2　连接、目录、Studio、空间切换与旧权限清退（约 1,300–1,700 行）

1. 数据请求入口绑定 spaceId。改 DatasourceSubjectAccessService、DorisConnectionService、DorisClusterController、DataQueryController、DataQueryService、DataQueryHistory、DataExportService：按「空间 + 有效角色」取账号位，历史记录写 space_id 与实际登录；查询记录和草稿保持个人跨空间。表过滤沿用 TableVisibility，在 DataTableService、DataTableQueryService、DataTableController、TableCreateService、DataTableMetadataSyncService 和血缘读取处约束本空间。DorisMetadataSyncService 按空间源用只读位采集，受限扫描不据缺失删除共享表。
2. 移除 DatasourcePermissionController、DatasourcePermissionService、DatasourceAccessPermissionMapper、DatasourceSubjectAccount 及其 mapper、旧角色写入与管理连接执行代码；SubjectAccessService、PlatformUserManagementController、MyAccessController 改为显示所在空间和角色；新增「旧个人账号清单」只读页（`GET /v1/legacy-logins`）。调整[演示脚本](../../scripts/setup-readme-demo.sql)。
3. Vue：`views/Layout.vue` 顶部空间切换器；`views/datastudio/DataStudioNew.vue`、`views/TableDetail.vue`、`views/lineage/`、数据质量与智能问数页、`api/query.js`、`api/table.js` 和路由按当前空间请求与重置；历史列表显示空间列。更新 `views/settings/UserManagement.vue`（按[原型](https://claude.ai/artifact/773vczHjbrUzdbgRVihi44)：所在空间列、来源列、空间抽屉、按空间筛选）、`views/MyAccessView.vue` 和 `api/users.js`；去掉 `api/permissions.js`、DatasourcePermissionCenter、授权弹窗、逐源回收及其测试。

**验证 2、4、5、6、7、8、9 和迁移。** DataQueryServiceTest、DataQueryControllerTest、DataExportServiceTest、DataTableServiceTest、DorisMetadataSyncServiceTest 覆盖目录、详情、血缘、历史（跨空间一份）、重查和撤权。按 SpaceSqlTest 的做法对生产 mapper SQL 用 DuckDB 验证先过滤再分页。组件测试覆盖切换空间清空结果与目录、过期响应丢弃、草稿不随空间变化、空态和账号列表。用升级样本核对凭据已清、表 ID 不变、清单只含 managed=1。

## PR 3　调度位与待重发清单（约 600–800 行）

1. DolphinDatasourceController 选项只返回当前空间各源绑定的 Dolphin 数据源；WorkflowDeployService、DataTaskService、WorkflowDefinitionAssembler、导入与 WorkflowVersionOperationService 回滚共用一个检查：SQL 节点引用的 Dolphin 数据源必须属于流程所在空间的绑定集合，否则拒绝发布。BatchSyncConfigService 两端源选择限定本空间，Worker 密码机制不变。
2. 待重发清单：按空间实时列出 SQL 节点引用的 Dolphin 数据源不在绑定集合内的已发布流程（`views/workflows/` 增加筛选与提示）。不加数据库标志。

**验证 3、9 和迁移。** WorkflowDeployServiceTest、WorkflowPublishServiceTest 覆盖外空间 Dolphin 数据源被拒、导入与回滚同样受检、拒绝场景对 Dolphin 零写入。实机验收：发布 SQL 节点后在 Dolphin 执行，节点查询 CURRENT_USER() 为调度位数据源配置的登录；移除发布人后下一次定时运行仍成功；已指向绑定数据源的线上流程不进清单。

## PR 4　MCP 按用户执行（约 900–1,300 行，单独上线）

PR 1–3 期间 MCP 已强制 spaceId，并按服务账号在该空间的显式成员角色执行。

1. app 的 HttpAuthenticationFilter 先验证令牌，再按 X-Agent-User-Id 选主体；core 的 CurrentPrincipal 区分调用服务与操作人。OAuthUserProvisioner 抽取共享规则自动建号（来源标 mcp，不建 OAuth 绑定），拒绝停用、已删、与服务账号同名。DataQueryService 的 MCP 历史记执行人和服务账号。
2. 改[工具定义](../../backend/mcp-server/src/main/resources/mcp/tools.json)、McpToolHandlers 和 McpServerConfiguration；同步[平台工具技能](../../odw-skills/opendataworks-platform-tools/SKILL.md)、[数据开发技能](../../odw-skills/opendataworks-data-dev/SKILL.md)、示例与[契约测试](../../odw-skills/tests/test_mcp_contract.py)。（spaceId 必填部分在 PR 2 随数据入口一起落地。）
3. 重写[账号与数据源权限](../handbook/features/users-and-data-permissions.md)全文，尤其「智能问数」：用户头、缺头、非成员和可信边界；同步[认证手册](../handbook/authentication.md)与部署文档。

**验证 6、8、9（MCP 部分）。** HttpAuthenticationFilterTest、OAuthUserProvisionerTest、McpSpaceHttpTest、McpContractTest：无效令牌不建号、带头不依赖服务账号成员、缺头按服务账号、显示名不参与身份、停用与同名被拒、并发首调只建一人、SSO 同名绑定、非成员 403 带提示。

## 联调验收

协调者用隔离门户 MySQL 8、Doris、Dolphin 3.2.2 和浏览器，准备空间 A、B、公开空间 C。A 授 sales、dim，B 只授 dim，另备未授权库 private_db。用真实 HTTP MCP 客户端模拟服务令牌与用户头，无需模型。每个 PR 按相关编号记录通过、失败或未跑。

|编号|入口、输入及预期|
|---|---|
|1|A 管理员选 Doris，生成建号 SQL，DBA 填两库执行；三个账号位填入，调度位选 Dolphin 已有数据源，验证保存成功。给只读多授 LOAD → 警告并可保存，列表标「只读未隔离」；三位填同一账号 → 同样警告可保存；任一密码错误 → 拒存。|
|2|A 只读在 Studio SELECT sales.x 成功，INSERT、DROP 由 Doris 拒绝；目录、表详情、导出不含 private_db；切到 B 后源列表和目录随之变化，sales 消失。|
|3|A 开发 INSERT INTO sales.x 成功，ALTER 被拒。发布 SQL 节点，Dolphin 执行时 CURRENT_USER() 为调度位数据源的登录；选 B 绑定的 Dolphin 数据源发布被拒。|
|4|同一 Studio 连接 JOIN sales.x 和 dim.d 成功，JOIN private_db.t 被数据库拒绝。|
|5|A 管理员 ALTER sales.x、改说明和分层成功，改 private_db.t 返回 403；给某人 A 开发资格后 B 仍看不到 sales；改 A、B 共见的 dim.d 说明，B 看到同一值。|
|6|同一人 A 开发、B 只读：切 B 写入被拒；历史和草稿是同一份列表，记录标空间。PR 1–3：服务账号带 spaceId 调用按其自身角色执行，非成员 403。PR 4：带用户头按此人角色执行，陌生用户名首调只建一个普通账号且非成员被拒并提示。|
|7|A 管理员看不到、改不了 B 的源（403）；平台管理员可改删 B 的源；删除 Doris 源给出参考 DROP USER SQL，A 不受影响。|
|8|C 加「所有用户 · 只读」，新注册用户（PR 4 后含 MCP 自动建号者）能查，INSERT 被拒；把它改开发被拒；删除后非成员看不到 C。|
|9|平台管理员建 A 后成员列表有本人 ADMIN；在未加入的空间能管源，Studio 查询 403；移出发布人后其下次请求被拒，原定时流程仍成功；（PR 4）停用者带头请求被拒且不新建账号。|

## 升级演练、发布和回退

1. 在 V71 隔离库准备默认空间（含 ADMIN、开发、只读、停用者、SERVICE）和另一空间，含 managed=1/0 的个人映射、管理连接、旧历史、共享元数据、线上 SQL 与批同步流程。另测空库全量迁移。
2. 停写，备份门户库与密钥。跑 Flyway，再跑一次应无变更。核对默认空间成员全只读且有「所有用户」，其他空间角色不变，所有空间源为空，旧历史无空间，表 ID 不变，`legacy_managed_login` 只含 managed=1。Dolphin 调度不用暂停。
3. 部署后端、前端和技能。管理员按锚点 1 为各空间建源并绑定 Dolphin 数据源（优先绑定线上流程已在用的），按需授开发或管理员；按待重发清单改选并重发其余流程。导出旧个人账号清单交 DBA 核对回收。完成九项验收。
4. 回退：停写，恢复升级前门户库与旧版。Dolphin 定义未被修改的流程无需处理；已重发的流程按发布记录回滚。旧个人登录在 DBA 回收前仍可用。

实施时先跑上述相关 JUnit 与组件测试，最后运行 `backend/mvnw -B -ntp -f backend/pom.xml test -DexcludedGroups=integration -Djava.awt.headless=true`；PR 4 另在已核对依赖的 Python ≥3.10 虚拟环境运行 `python -m pytest odw-skills/tests/test_mcp_contract.py`。前端先在仓库根目录执行 `export NVM_DIR="$HOME/.nvm" && [ -s "$NVM_DIR/nvm.sh" ] && . "$NVM_DIR/nvm.sh" && nvm use`，成功后运行 `npm --prefix frontend run test -- --cache=false` 和 `npm --prefix frontend run build`。
