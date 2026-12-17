# 空间数据源账号实施计划

对应[设计与九个用例](../design/2026-12-16-space-db-accounts-design.md)。后端 Java 17、门户 MySQL 8、Vue 3、内置 MCP、odw-skills、Dolphin 与 Worker 配置一起交付。独立 opendataagent 无代码改动。四个 PR 按依赖顺序评审、整体联调、一次上线。中间提交不部署，不设置兼容开关。

**规模预警：约 5,400–7,400 行。** 按新增或实质改写计，含测试和文档，纯删除单列。原估算上限 3,500 行，补入 MCP 身份、ALL、共享物理表和调度改绑后，上界超过约 7,000 行。实施前向用户报告，按 PR 复核累计改动，触及原两倍预算先停下汇报。

## PR 1　成员、空间源和 DBA 操作（约 1,700–2,250 行）

1. core 的 SpaceAccessService、SpaceProjectService、SpaceMember、SpaceMemberMapper 及 api 的 SpaceController 按设计拆开成员资格和管理资格。实现 ALL、创建者入组、管理列表，平台权限不合成成员。同步 `frontend/src/stores/spaces.js`、`views/spaces/SpaceAdmin.vue`、`SpaceList.vue` 和成员弹窗。
2. 新增 SpaceDatasource、SpaceDatasourceAccount 实体与 mapper。DorisClusterService 拆出端点复用与空间源管理，保留 V67、V69 键。api 增加空间下的数据源管理入口。按空间检查引用、默认源和重名，禁止通过修改共享端点影响其他空间。
3. core 的 permission 和 datasource/adapters 下提取生成、身份验证、回读方法，沿用 PermissionCredentialCipher。先做 Doris，再补 MySQL、PostgreSQL 方言。区分无法验证、只读越权和缺项警告。实现保存、更新、删除及返回回收 SQL。更新 `views/settings/DataSourceManagement.vue`、`api/doris.js`，把本空间管理入口开放给 ADMIN。
4. 在 [Flyway 目录](../../backend/app/src/main/resources/db/migration) 一次写完 V72，含成员、空间源、历史、待重发字段和下节的回收清单与清退顺序。若版本已占用，整体改用下一空号。PR 1 只在隔离库验证新表和迁移，所有调用点切完后整体部署。

**验证 1、7、8、9。** 扩展 SpaceAccessServiceTest、SpaceProjectServiceTest、SpaceAuthorizationTest、DorisClusterServiceTest、DorisClusterControllerTest 和权限适配器测试。用真实回读格式的固定样本校验同库缺项、不同库混合权限、只读多授权、身份不符、不可解析、三档事务回滚和密文不回显。复用 spaces.spec.js、DataSourceManagement.spec.js 验证建空间无需 SQL、跨空间管理按钮、弹窗清除密码及回收 SQL。用 MySQL 8 验 ALL 限制和两个空间共端点只生成一条物理记录。

## PR 2　连接、目录、Studio 与旧权限清退（约 1,550–2,100 行）

1. 在数据请求入口绑定 spaceId。改 DatasourceSubjectAccessService、DorisConnectionService、DorisClusterController、DataQueryController、DataQueryService、DataQueryHistory、DataExportService。两条查询路径均从执行连接返回账号，覆盖确认、取消、历史、预览和导出。表过滤沿用 TableVisibility，在 DataTableService、DataTableQueryService、DataTableController、TableCreateService、DataTableMetadataSyncService 和血缘读取处约束本空间。DorisMetadataSyncService 的受限扫描禁止据缺失删除共享记录。逐一核对系统连接调用点，停掉无明确空间来源的旧作业。
2. 核对 V72 先生成无密的旧登录回收清单，再清理全局凭据、管理连接及旧授权表。复用原生身份解析和方言渲染管理员回收页。移除 DatasourcePermissionController、DatasourcePermissionService、DatasourceAccessPermissionMapper、DatasourceSubjectAccount 及其 mapper、旧角色写入与管理连接执行代码。替换 SubjectAccessService、PlatformUserManagementController、MyAccessController 的按源摘要和接口，调整 [演示脚本](../../scripts/setup-readme-demo.sql)。
3. Vue 的 `views/Layout.vue`、`views/datastudio/DataStudioNew.vue`、`views/datastudio/composables/useTabPersistence.js`、`views/TableDetail.vue`、`views/lineage/`、`api/query.js`、`api/table.js` 和路由按当前空间请求与重置。更新 `views/settings/UserManagement.vue`、`views/MyAccessView.vue` 和 `api/users.js`，去掉 `api/permissions.js`、DatasourcePermissionCenter、授权弹窗、逐源回收和无用测试，改测空间角色及升级清单。

**验证 2、4、5、6、7、8、9 和迁移。** 在 DataQueryServiceTest、DataQueryControllerTest、DataExportServiceTest、DataTableServiceTest、DorisMetadataSyncServiceTest 覆盖目录、详情、血缘、历史、重查、跨空间确认和撤权。按 SpaceSqlTest 的做法对生产 mapper SQL 用 DuckDB 验证先过滤再分页。组件测试覆盖切换空间、过期响应、分键草稿、空态和账号列表。用升级样本核对凭据已清、无误删表、无误收外部账号。

## PR 3　调度改绑与待重发清单（约 900–1,300 行）

1. 改 DolphinDatasourceController、dolphin/DolphinOpenApiClient、DolphinSchedulerService、WorkflowDefinitionAssembler、WorkflowDeployService、DataTaskService。按流程所属空间及实际环境核对远端源，选项和发布用同一结果，检查导入、修复与 WorkflowVersionOperationService 回滚。改 BatchSyncConfigService、SeaTunnelConfigRenderer 及 [Worker 配置说明](../../deploy/README.md)，两端取各自空间源的读写账号。
2. 在 DataWorkflow、WorkflowPublishService、WorkflowScheduleService、WorkflowExecutionService 和 WorkflowExecutionMonitorService 落实待重发标志，核对定义和实例版本。更新 `views/workflows/` 的待重发筛选、重新选源与发布提示。导入未经核验的远端定义也须重新发布。发布成功前不允许通过定时、手动或历史重跑使用遗留源。

**验证 3、7、9 和迁移。** WorkflowDeployServiceTest、WorkflowPublishServiceTest、WorkflowExecutionServiceTest、SeaTunnelConfigRendererTest 模拟选错环境、同名异账号、伪造 ID、旧快照、不同空间共端点、缺少 Worker 密码引用。拒绝场景对 Dolphin 零发布写入。实机验收查实际登录、重发标志和移除发布人后的下一次运行。工作流停止和下线始终可由有权开发操作。

## PR 4　MCP 执行主体与交付核对（约 1,250–1,750 行）

1. app 的 HttpAuthenticationFilter 先验证 Token，再按头选主体。core 的 CurrentPrincipal 区分调用服务和操作人。OAuthUserProvisioner 提取共享规则，用 SysUserMapper 查含已删账号的记录，自动建号不创建 OAuth 绑定。更新 DataQueryService 的 MCP 历史归属。
2. 改 [工具定义](../../backend/mcp-server/src/main/resources/mcp/tools.json)、McpToolHandlers 和 McpServerConfiguration，同一规则覆盖预检和 SDK 分派。同步[平台工具技能](../../odw-skills/opendataworks-platform-tools/SKILL.md)、[数据开发技能](../../odw-skills/opendataworks-data-dev/SKILL.md)、引用模板、示例与[契约测试](../../odw-skills/tests/test_mcp_contract.py)。
3. 更新[账号与数据源权限](../handbook/features/users-and-data-permissions.md)全文，尤其「智能问数」的用户头、缺头、非成员和可信边界。同步[认证手册](../handbook/authentication.md)、[采集说明](../handbook/features/metadata-collection.md)与部署文档的建号、密钥、调度、升级和回退步骤。

**验证 5、6、8、9。** 扩展 HttpAuthenticationFilterTest、OAuthUserProvisionerTest、McpSpaceHttpTest、McpContractTest。逐工具断言 spaceId 必填、正整数、资源归属匹配及列表不合并。对 /mcp 和 /mcp/ 实测无效令牌不建号、带头不依赖服务成员、缺头按 SERVICE、显示名不参与身份、空头和同名服务账号被拒。覆盖并发首调只建一人、SSO 同名绑定、停用和软删不重建。核对 HTTP 403 有提示及实际查询记录三项。

## 联调验收

协调者用隔离门户 MySQL 8、Doris、Dolphin 3.2.2 和浏览器，准备 A、B、公开空间 C。A 授 sales、dim，B 只授 dim，另备未授权库 private_db。用真实 HTTP MCP 客户端模拟现有服务令牌与用户头，无需模型。每个 PR 按相关编号记录通过、失败或未跑和原因，最终逐行复核。

|编号|入口、输入及预期|
|---|---|
|1|A 管理员选 Doris、复制模板，DBA 填两库执行。验证并保存，逐库 SHOW GRANTS 对照 SELECT，另加 LOAD，再加 ALTER、CREATE、DROP。ro 多 LOAD 时拒绝并定位，撤掉后 rw 少 LOAD 仅警告可存。恢复标准授权。MySQL 8、PG 16 分别核对建号、回读与回收模板。|
|2|A 只读在 Studio SELECT sales.x 成功。完成现有确认后 INSERT 和 DROP 均由 Doris 拒绝。目录、表详情与导出不返回 private_db 内容。切到 B 后源列表和目录同步更新，sales 消失。|
|3|A 开发 INSERT INTO sales.x 成功，ALTER TABLE 被数据库拒绝。发布 SQL 节点，在 Dolphin 执行并从节点查询 CURRENT_USER() 的结果确认 A 的 `_rw`。|
|4|在同一 Studio 连接 JOIN sales.x 和 dim.d 成功，改为 JOIN private_db.t 得到数据库拒绝。|
|5|A 管理员 ALTER sales.x、改说明和分层成功，改 private_db.t 返回 403。给某人 A 开发资格，B 仍看不到 sales。再改 A、B 共见的 dim.d 说明，B 能看到同一值。|
|6|同一人在 A 开发、B 只读。切 B 写 dim 被拒，历史和草稿不串。让不在 A 的服务账号带此人用户名与 A 的 spaceId 调 query_readonly，查 executed_by、space_id、execution_account。陌生用户名首调只建一个普通账号，A 返回「你还不是空间 A 的成员，请联系空间管理员」，加入后成功。|
|7|A 管理员列表无 B 源，直接取、改、删 B 源均 403。平台管理员可改删 B 的无引用源，返回只针对 B 的三份 DROP USER。A 的目录、凭据和说明不变。|
|8|C 加 ALL 只读，新注册和 MCP 自动建号者都能查，INSERT 被拒。ALL 改开发失败，显式开发优先。删除 ALL 后非成员列表无 C，旧请求失败。|
|9|平台管理员建 A 后查成员有本人 ADMIN。在未加入的私有空间维护源成功，Studio 返回 403。移出发布人后其下次请求被拒，原定时流程仍以 A 的 `_rw` 成功。停用后再带头请求被拒，用户数不变。|

## 升级演练、发布和回退

1. 在 V71 隔离库准备含原 ADMIN、开发、只读、停用者、SERVICE 的默认空间和另一空间。备托管成功、失败待核、软删源映射、DBA 自有登录、管理连接、旧历史、共享元数据、线上 SQL 与批同步流程、未发布草稿。记录各表 ID、成员、工作流版本、环境、项目、定时状态和原生授权。另测空库全量迁移。
2. 停止门户写入与后台作业，在 Dolphin 暂停相关调度，核对在途实例。备份门户库、密钥、旧版配置、Dolphin 定义和 Worker 凭据。跑 Flyway 后再跑一次应无变更，期间不连接业务库或发布流程。核对默认空间全只读且有 ALL，其他空间角色不变，所有空间源为空。登录见「请空间管理员添加数据源」，旧历史无空间，表 ID 不变。
3. 同版部署后端、前端和技能。管理员导出回收清单，对照托管及外部映射。按锚点 1 建源，按需授开发或管理员，更新 Dolphin 连接和 Worker 密码。确认待重发清单覆盖所有线上定义且不含纯本地草稿。逐项重发并核对实际账号，失败项保持停调度。DBA 核对后回收旧个人登录，验证外部账号未变。完成九项验收再恢复对应调度和服务。
4. 回退时再次停写停调度，恢复升级前门户库、旧版及配置、原 Dolphin 定义和 Worker 凭据。DBA 恢复已回收的个人账号及原授权，核对旧映射可登录。门户备份不能撤销外部 DDL 或权限变更，逐项核对后恢复原定时状态。

实施时先跑上述相关 JUnit 与组件测试，最后运行 `backend/mvnw -B -ntp -f backend/pom.xml test -DexcludedGroups=integration -Djava.awt.headless=true`。在已核对依赖的 Python ≥3.10 虚拟环境运行 `python -m pytest odw-skills/tests/test_mcp_contract.py`。前端先在仓库根目录执行 `export NVM_DIR="$HOME/.nvm" && [ -s "$NVM_DIR/nvm.sh" ] && . "$NVM_DIR/nvm.sh" && nvm use`，成功后运行 `npm --prefix frontend run test -- --cache=false` 和 `npm --prefix frontend run build`。
