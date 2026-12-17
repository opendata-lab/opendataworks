# 空间数据源账号设计

2026-12-16 确认范围，代码基线 `d458db4f`。见[实施计划与验收](../plans/2026-12-16-space-db-accounts-plan.md)。本设计更新[项目空间](2026-12-13-project-spaces-design.md)中的全局选源、表写权限、默认成员和调度规则，以及 [MCP 服务令牌模式](2026-11-09-mcp-service-token-mode-design.md)中的执行身份。一次切换，删除按人授权路径。

内网小团队，几人到几十人，3–5 个空间，共用一个 Doris 集群。**每次数据访问选择一个空间，按有效成员角色取该空间数据源的一个账号。** 门户管成员和功能，DBA 执行建号及授权 SQL，数据库裁决 SQL。管理员建空间时无需执行 SQL。

## 九个用例

|编号|使用者、频率与可观察结果|
|---|---|
|1|空间管理员每月几次添加源。Doris 模板交 DBA 填 sales、dim，三档授权通过验证。只读多 LOAD 拒存，读写缺 LOAD 警告后保存。|
|2|只读成员每天在 Studio 查数。SELECT 成功，INSERT、DROP 收到 Doris 拒绝，目录看不到未授权库。|
|3|开发每天写入 sales.x，ALTER 被拒。发布 SQL 节点后 Dolphin 用本空间 `_rw` 跑成功。|
|4|成员每天在同一连接 JOIN sales、dim。引用未授权库时数据库拒绝。|
|5|空间管理员每周 ALTER、改表说明、加开发。改不可见表 403，新增成员在别的空间得不到 sales 权限。|
|6|同一人每天在 A 读写、B 只读，门户与 MCP 一致。代人查询记人、空间和账号，自动建号后仍须通过成员检查。|
|7|管理员偶尔维护或删除源。空间管理员只管本空间，平台管理员可跨空间管理，删除给出回收 SQL。|
|8|管理员按需加「所有用户」。新人登录即只读，不准提高内置成员角色，移除后非成员失去访问。|
|9|平台管理员偶尔建空间即成为成员管理员。在未加入的空间能管源、不能查数。移除发布人不影响调度，停用者不能经 MCP 再建号。|

不建库清单、个人例外、表列授权、跨集群查询、审批或新审计表。不隔离 Shell/Python 自带连接。不改独立 opendataagent，不引入签名委托或新令牌类型。

**预计新增或改写 5,400–7,400 行，含测试和文档。** 上界超过原估算两倍，实施前先报告。分项见[计划](../plans/2026-12-16-space-db-accounts-plan.md)。

## 空间和角色

下文行号均为基线。Java 简写为类名加行号，默认在 `backend/core/src/main/java/com/onedata/portal/service/`，实体在同级 `entity/`，认证在 `com/onedata/auth/`。控制器在 backend/api，过滤器在 backend/app，MCP 在 backend/mcp-server。SQL 的 V 编号指 [Flyway 目录](../../backend/app/src/main/resources/db/migration)，Vue 路径相对 frontend/src。

[现有成员表](../../backend/app/src/main/resources/db/migration/V71__project_spaces.sql) 第 12–21、30–32 行只认 USER、SERVICE，老账号在默认空间为开发。`SpaceAccessService.java:28–81,146–201` 给平台管理员合成全空间 ADMIN，任一空间开发可改表。`SpaceController.java:19–67`、`SpaceProjectService.java:27–43` 只在指定管理员时写成员。改为下表。

|当前空间有效角色|功能|交互连接|
|---|---|---|
|VIEWER|查看目录、血缘、任务、流程、实例和日志，Studio 查询与导出|本源 `_ro`|
|DEVELOPER|含只读功能，加新建、编辑、导入、发布、调度、运行、停止及重跑工作流和任务|本源 `_rw`|
|ADMIN|含开发功能，加本空间成员、源管理、表说明、分层、手动刷新、建表与物理修改|本源 `_admin`|
|无角色|无空间业务访问。平台管理员可单独进入成员与源管理|无|

- 保留成员唯一键。扩展类型 ALL，以 `(space_id, ALL, 0, VIEWER)` 表示「所有用户」。数据库 CHECK 与写接口均限定 ALL 的 ID 和角色，普通主体仍校验真实正 ID、类型和启用状态。无虚构 sys_user，无逐人展开。沿用成员增删接口，拒绝给 ALL 提权。新增空间可传 `allUsersReadOnly`，创建者和可选指定管理员去重，同事务写 ADMIN。最后一名空间管理员的移除、降级或停用均不拦截。
- `GET /v1/spaces` 取显式成员与公开空间的去重并集，显式角色优先。建议 ALL 覆盖已登录 USER（含 MCP 代人新建者），无用户头的 SERVICE 按自身显式成员判断。移除显式成员后仍有 ALL 则降为只读。角色只在请求内缓存，下次请求重算。无空间显示「你还没有加入任何空间，请联系空间管理员」。
- 管理检查为平台管理员或该空间 ADMIN。平台管理员另用 `GET /v1/spaces/manageable` 取全部空间 ID、名称用于管理，不带业务统计。平台建空间、账号管理和原全局设置仍需平台管理员。业务检查一律取上表，取消合成角色和跨空间开发判断。改表同时要求本空间 ADMIN 和该账号可见目标。
- 门户数据请求统一带查询参数 `spaceId`（含 POST、导出和停止），现有工作流 DTO 的目标与真实父对象须一致。入口验证后把空间放入本次调用作用域，服务层复查成员、源及资源归属。无目标报参数错误，越权 403。只在访问本人空间列表或管理接口时允许无当前业务空间。无主体的作业须显式取得持久化的空间源，不能默认管理员。

## 数据源归属与建号

### 保存一份物理表

`DorisCluster.java:26–104`、`DorisClusterService.java:56–117,132–176,211–217,354–369` 现将地址、源名、单一账号、连接选项、默认标志和同步设置放在全局 `doris_cluster`，删除时连表和字段一起软删。V67:5–26 对活跃端点去重，V69:1–11 的表键含 cluster_id。若直接按空间复制集群行，同一张表会有多份说明和分层。

|存储|调整|
|---|---|
|`doris_cluster`|保留内部物理端点及原 ID，按 V67 的引擎、主机、端口、PG 连接库复用。同一端点须使用同一地址写法。移除全局账号密码，全局名称、默认值、选项与同步配置退出选源。无空间源引用的端点不出现在列表或后台连接中。|
|`space_datasource`（新）|id、space_id、cluster_id、名称、默认标志、状态、连接选项、同步设置。唯一 (space_id, cluster_id) 和 (space_id, name)，引用空间及端点。每条记录只属一个空间。PG 连接库是地址的一部分。|
|`space_datasource_account`（新）|以 (space_datasource_id, role) 为主键，存核验后的 username、host（PG 为空）和 password_cipher。每源恰好三行，同事务替换。禁止同一端点复用另一空间的登录。|
|`data_table`、字段和血缘|保留 cluster_id、表 ID 和原关系。共库同表共用一份说明、分层。各空间先独立验证可见性，编辑后其他可见空间读到同一份修改。|

管理路由使用空间源 id。既有数据接口的 clusterId 仍指物理端点，必以 `(spaceId, clusterId)` 查本空间源，不准单凭物理 ID 建连。成员只能取本空间精简源选项。管理 DTO、默认源、名称查找、任务引用和重复检查均限定空间。修改连接地址按当前空间重新匹配端点，要求重填三份凭据，禁止向新地址试送旧密码或改动他人端点。原源有任务引用时沿用引用检查，限制到本空间，先解除引用再换端点或删除。

### 管理员操作

`DorisClusterController.java:55–134` 现为全局读、平台管理员写。管理改到 `/v1/spaces/{spaceId}/datasources`，每次按路径校验管理资格与源归属。跨空间 ID 返回 403。原 `/v1/doris-clusters` 保留成员用的选项和数据读入口，移除全局配置写入口。

1. 填引擎、地址、端口、必要连接项。POST `/account-sql` 生成一组带随机短标识的独立登录名（如 `odw_a17c921b_admin`、同前缀 `_rw`、`_ro`），各用独立安全随机密码。返回带密码的建号 SQL、可重复的库级授权段和本次表单值。仅在当前弹窗展示并复制，禁止缓存、日志、草稿和持久化明文。DBA 填占位符、按库重复授权，在库外独立执行。建号段只执行一次。
2. 「验证并保存」用 POST 根或 PUT `/{id}` 提交连接与三档凭据。编辑未变的连接允许沿用已存密文。后端逐档新建连接、核验实际身份、读取自身授权，全部通过后才写入。返回脱敏配置和按账号列出的警告，失败不改原记录。GET 根及 `/{id}` 不回传密码。沿用 `PermissionCredentialCipher.java:18–50` 的 AES-GCM 和独立 `ODW_CREDENTIAL_KEY`，缺密钥或解密失败即拒绝。
3. DELETE `/{id}` 先检查引用，按保存的三份原生身份生成回收 SQL，事务删除本空间源和密文，返回 SQL 给管理员交 DBA。不得调用原来的全端点级联软删。DBA 核对地址和登录后执行 DROP USER，PG 用 DROP ROLE。仅改成员不生成数据库 SQL。

### 三种方言与验证判定

现有 `permission/NativePermissionAdapter.java:39–88,163–186` 将身份引用、角色变更和回读放在一起。裁剪成 SQL 生成与本连接检查。保留 `datasource/adapters/mysql/MysqlProtocolPermissionAdapter.java:22–52` 的 user@host、建删登录、CURRENT_USER 校验及各方言的标识符转义。旧 grantSql 面向角色，改为直接授给账号。下表每档包含前一档，全部不授转授权或建用户能力。

|引擎与代码依据|模板|保存时读取|
|---|---|---|
|[Doris](https://doris.apache.org/docs/3.x/admin-manual/auth/authorization/internal/) 优先，`DorisPermissionAdapter.java:49–70,94–132,170–174`|CREATE USER，向 internal 下的 `<库>.*` 授 SELECT_PRIV，读写加 LOAD_PRIV，管理员再加 CREATE_PRIV、ALTER_PRIV、DROP_PRIV。库级 DROP 有删库风险，DBA 核对范围。|本连接 SHOW GRANTS，读全局、目录、库和表的权限列，规范化前缀与权限名。旧 atoms 解析的是 SHOW ROLES，不能把角色行格式当作登录回读。|
|[MySQL 8](https://dev.mysql.com/doc/refman/8.0/en/show-grants.html)，`MysqlPermissionAdapter.java:50–75,206–219`|CREATE USER，库级 SELECT，读写加 INSERT、UPDATE、DELETE，管理员再加 CREATE、ALTER、DROP。模板提示按实例设置处理库名通配符。|SHOW GRANTS FOR CURRENT_USER，沿用 ENABLED_ROLES 和 USING 展开已启用角色。|
|[PostgreSQL 16](https://www.postgresql.org/docs/16/ddl-priv.html)，`PostgresqlPermissionAdapter.java:43–82,159–164,197–215`|CREATE ROLE LOGIN，连接库内按 schema 授 USAGE、现有表 SELECT，读写加表 DML 和必要序列 USAGE，管理员再加 schema CREATE。已有对象 ALTER/DROP 依赖所有权，未来表由 DBA 补授权。|无 SHOW GRANTS。复用 pg_roles 与授权目录，补[有效权限函数](https://www.postgresql.org/docs/16/functions-info.html)检查业务 schema、表、序列及所有权。|

- 按回读的实际库或 schema 分别核对，不能把两个库的零散权限凑成一档。范围仅在本次验证中比较，不保存授权清单。三次连接任一失败、身份不符、授权无法读取或只读安全性无法判定时拒存。三档均拒绝建号、全局管理或转授权能力。
- 只读出现写入、建改删权限即拒存，指出账号、范围和权限，例如「只读账号在 sales 含 LOAD_PRIV」。读写和管理员缺项只警告并保存。读写多出 DDL 提醒 DBA 修正。只读缺 SELECT 提示无法查询。回读处理结构化行，禁止用 SQL 全文子串判断。只在保存时检查，后续授权变化由 DBA 负责。

## 从请求到数据库

`DatasourceSubjectAccessService.java:44–59,95–140` 现按 source_id、主体类型和 ID 查个人映射，再查授权不确定状态。保留其连接和目录入口，替换内部取号逻辑。先取本次有效角色，再找本空间源，最后按角色解密唯一凭据交给 DatasourceConnectionFactory。客户端不能指定账号或角色。缺配置、禁用、解密或建连失败均停止。JDBC 的 readOnly 参数只表达调用意图，不选择账号。

|入口和当前依据|改动|
|---|---|
|Studio，`DataQueryController.java:47–84`、`DataQueryService.java:349–370,410–431,497–499`、`DorisConnectionService.java:114–138`|分析和执行校验同一空间源。每次执行新取账号，整段 SQL 用同一连接。保留高风险确认和驱动原始拒绝信息。确认载荷（193–201、692–703 行）和运行中查询键加入空间，停止仅命中同人同空间。库间 JOIN 原样交给当前数据库。|
|目录，`DatasourceSubjectAccessService.java:147–194,200–216,222–286`、`TableVisibility.java:14–24`、`DataTableQueryService.java:344–369`|先按本空间源缩小候选，再由当前账号列库和可见列。请求内按空间、源、角色缓存。空库也从实际库列表取得。按库名推源只在当前可见集合内消歧，歧义报错。搜索、计数、分页、表详情、预览、DDL、血缘及元数据导出都先过滤，再聚合。关联任务仅取当前空间。|
|表写，`DataTableService.java:84–133,1432–1455`、`DataTableMetadataSyncService.java:36–43`、`TableCreateService.java:65–88`|将 requireTableWriter 改为本空间 ADMIN，按真实表 ID 和库表名验证可见及原整表列条件。新建校验目标库。分层等只写门户，物理注释、字段及 DDL 用本空间管理员连接。不可见时在写入前返回 403。|
|导出，`DataExportService.java:81–103,121–144,159–170`|ROWS 仅格式化传入行，仍验空间与所带源。重新查询保留原只读语句约束，用最新成员角色建连。撤权后不能用旧请求重查。|
|MCP，`McpToolHandlers.java:119–157`、`DataQueryService.java:1451–1468,1724–1738`|查表、推源、参考 DDL、血缘、导出、建表与工作流复用上述入口。query_readonly 保留只读工具契约，实际登录仍取有效角色。|

**后台连接也需指定来源。** 当前 `DorisConnectionService.java:119–134` 和 `DatasourceSubjectAccessService.java:101–110,318–319` 用全局源账号。`DorisMetadataSyncService.java:949–1006,1610–1619` 会将未枚举出的表标为删除。改为按空间源调度，用该源 `_ro` 采集可见对象，按原物理键新增或更新。局部扫描所缺的表不能据此删除，共用端点的不可见表由实时可见性过滤。手动刷新和 DDL 后的刷新携带原空间源，禁止换到其他空间补读。旧后台调用若仅有物理 ID，不得任取一个空间或回退全局密码。升级时停用没有明确空间源的旧连接作业，列入部署核对，其他运维功能不扩权。

### Studio 历史与草稿

- 目前 `DataQueryHistory.java:17–55` 无 space_id，`DataQueryService.java:560–599,1244–1262` 按人和可选源、库筛选，平台管理员可越过人员过滤。MCP 在 1482–1506 行写 agent_id 并事后反查映射。`views/datastudio/composables/useTabPersistence.js:13–28,68–91` 的普通草稿仅按用户保存到 localStorage，含 SQL、源和库。
- 新记录写 space_id、cluster_id、executed_by（有效主体 ID）、execution_account（从执行连接取得）。MCP 的 agent_id 仍记认证服务账号 ID，保留 reported_agent_id、reported_user_id，执行结果对象带回实际登录，删去事后查映射。沿用原记录时机和发布、实例记录。历史查询先验成员，再按空间和原人员范围过滤，平台管理员同样需要成员资格。旧行 space_id 留空，不自动归给默认空间，不在空间历史中展示。
- 扩展 `stores/spaces.js:9–22,69–84`，Studio、目录、表详情、血缘与开发页共用顶部空间选择器。唯一空间自动进入，多个空间恢复本人仍有权的上次选择，否则先选空间。草稿按用户和空间分键。切换前保存旧草稿，清空结果、选源、确认及目录缓存，丢弃旧响应。旧个人草稿保留在原键，不自动载入。重跑重新验证本空间源和当前角色。无源显示「请空间管理员添加数据源」。

## Dolphin 执行身份

`DolphinDatasourceController.java:31–47`、`DolphinSchedulerService.java:1797–1818` 当前按环境列源。`WorkflowDefinitionAssembler.java:540–565` 依名称或 ID 回填，`WorkflowDeployService.java:297–311,368–369`、`DolphinSchedulerService.java:1730–1733` 将远端数据源 ID 交给 SQL 节点。`DataTaskService.java:560–585` 另有按名发布路径。改门户 JDBC 密码不会改变 Dolphin 定义。

1. DBA 建好账号后，调度管理员在流程实际目标环境配置使用本空间 `_rw` 的 Dolphin 源。建议远端源名等于该登录名。后端在该环境精确匹配，取 [Dolphin 3.2.2 数据源详情](https://github.com/apache/dolphinscheduler/blob/3.2.2/dolphinscheduler-api/src/main/java/org/apache/dolphinscheduler/api/controller/DataSourceController.java#L129-L139) 核对连接用户、地址、端口、引擎及 PG 连接库。Doris 使用已部署的 MySQL 协议连接（[部署说明](../../deploy/README.md) 第 171 行）。不得将 Dolphin 创建人当作数据库用户。匹配不到、不可核验或不唯一时拒绝发布。密码由管理员在 Dolphin 配置，门户不向任务 JSON 写凭据。
2. 选项仅返回该空间匹配项。新建、导入、版本回滚、修复和两条发布路径共用检查，核对最终节点参数，拒绝外空间 ID，旧定义要求重新选源。写入经过核对的远端 ID 和类型。手动执行、补数、重跑和上线使用已核验的发布版本，不能借旧实例重跑未改绑定义。定时任务独立用该空间 `_rw`，发布人退出无需变更。
3. 批同步现读两端 syncUsername，以 clusterId 引用 Worker 密码（`BatchSyncConfigService.java:92–102,340–343`、`SeaTunnelConfigRenderer.java:319–324,672–680`）。两端分别按流程空间取对应源的 `_rw`，包括 `WorkflowDeployService.java:698–722` 的存在性检查。密码占位符改为 `ODW_SPACE_DS_<spaceDatasourceId>_RW_PWD`，由 Worker 挂载文件提供，替换旧同步用户名和旧变量。缺凭据报错，禁止切换身份。

## MCP 身份与空间参数

`HttpAuthenticationFilter.java:69–87` 现在只创建 SERVICE，两个上报字段只记历史。`CurrentPrincipal.java:16–30,51–95` 已区分账号类型与认证方式。当前[手册](../handbook/features/users-and-data-permissions.md)的「智能问数」与此基线一致，实施时必须随新行为重写。

1. 仅在服务路由先验证网络限制和 Bearer 服务令牌，失败 401（网络拒绝仍为 403），不创建用户。无 X-Agent-User-Id 时主体为该 SERVICE。有头时取完整 ODW 用户名，须等于 SSO preferred_username，拒绝空、重复、非法、超长或与实际用户名不一致的值。X-Agent-User-Name 仅供新用户显示，X-Agent-Id 仅记录。门户会话忽略这些身份头。
2. 抽取 `OAuthUserProvisioner.java:80–95,118–163,181–185,210–214` 的用户名、状态、昵称和普通用户初始化规则。`SysUserMapper.java:23–28` 的 findAllByUsername 包含软删行。同名停用、删除或 SERVICE 返回 403，不重建也不退回服务账号。查无才插入启用 USER、普通角色、空密码、auth_source=mcp，无成员。不伪造 OAuth sub、身份绑定或登录时间。唯一键冲突重读一次并重新校验。真实 SSO 首登仍由 provision 按同名绑定原 ID。建号独立于之后的成员拒绝。
3. 带头时构造 USER 主体，subjectId、username、角色来自该人，authenticationMethod 保持 SERVICE_TOKEN，单列保存已认证 serviceAccountId。操作人、成员与选号只看有效主体。服务账号不必入空间，不取两者交集或并集。`McpToolHandlers.java:73–82` 改验认证方式，`McpServerConfiguration.java:23–36,60–65` 继续传递并恢复主体。持令牌者可声明任意用户名，限可信内网调用方使用，不能把上报头当作已验证的 SSO 断言。
4. [tools.json](../../backend/mcp-server/src/main/resources/mcp/tools.json) 第 3–1592 行共 23 项，目前只有 708、1170、1208、1384 行声明 spaceId。全部工具的 arguments 顶层 required 加正整数 spaceId，含分析、预览、列表、表工具和按 ID 操作。初始化和工具发现无需空间。更新 `McpToolHandlers.java:37–70,119–155` 的预检和分派，先校验并绑定空间再移除 DTO 外参数。按 ID 查真实所属，检查父工作流和子任务，不允许省略或跨空间合并。缺参给参数错误。两条 MCP 路由在 SDK 前拒绝越权并返回含提示的 HTTP 403（`McpServerConfiguration.java:76–84` 现为空响应）。非成员提示「你还不是空间 X 的成员，请联系空间管理员」。业务层重复校验。
5. 保留现有 opendataagent 服务令牌和用户头，更新本仓库技能和示例，由调用方按已知目标填写 spaceId，缺目标先确认。上线核对实际用户名和工具参数，不改外部仓库。

## 一次升级与旧授权清退

基线最后为 V71，新增 `V72__space_db_accounts.sql`，合入前复核空号。迁移仅改门户 MySQL。停写、下线旧调度和备份顺序见[计划](../plans/2026-12-16-space-db-accounts-plan.md)。

1. 改成员约束。仅默认空间原成员（含 SERVICE、原 ADMIN）全部降为 VIEWER，加一条 ALL 只读。其他空间保留成员。建空间源和凭据表，**所有空间初始零源**，不按旧个人权限推导。保留物理键和共享元数据，清掉旧源密码、含凭据的连接选项与旧默认连接。加可空历史空间列和空间、执行人、时间索引。
2. V54:5–14 存个人映射，V55:12–76 建角色、成员、关系、授权项、操作和管理连接，V56:2 加 native_identity，V58:1–3 以 managed 标记托管登录。`permission/DatasourcePermissionService.java:488–519,531–553,645–672,1180–1202` 会先保存映射再尝试建号，失败也可能留下 managed=1。**先留无密回收清单再删旧表**。以 managed=1 为候选，按源与主体类型、ID 左联成员、关系和角色，含已软删源，在 `legacy_managed_login` 保留端点、引擎、用户名、已验证身份、状态和托管角色原生名。删旧表前标出与同端点外部登录冲突的候选。排除 managed=0，不按名前缀猜归属。
3. 平台管理员从升级页 `GET /v1/spaces/legacy-login-sql` 读取清单。按端点和实际身份去重，核对用户名、host 及托管归属。只给已核验且无外部映射冲突的登录生成逐角色 REVOKE 和 DROP USER（PG DROP ROLE），复用 `NativePermissionAdapter.java:69–74` 和对应方言。缺身份、冲突或未完成的操作只列给 DBA 人工核实，不生成破坏性语句。DBA 核对现网后执行，PG 先处理所有权，不级联删对象，不改 DBA 自建账号或删除共用角色。
4. 按外键顺序删除 datasource_access_member_role、datasource_access_grant、datasource_access_member、datasource_access_role、datasource_subject_account、datasource_permission_manager。原 datasource_permission_operation 仅作历史留存，停用相关 API。移除 `DatasourcePermissionService.java:558–616,1262–1268` 的管理连接、回退、原生执行和个人回收，删除旧 mapper、账号实体和角色管理逻辑。移除 `DatasourcePermissionController.java:12–25`、`MyAccessController.java:18–35` 的旧接口及权限中心。将 `permission/SubjectAccessService.java:48–73`、`views/settings/UserManagement.vue:100–135` 的按源数据权限改成所在空间和有效角色，移除停用、删除时的逐源撤权操作。
5. 为 data_workflow 加 `needs_account_republish`。对已有远端定义或已发布版本的未删流程置位（`DataWorkflow.java:24–40,67–69`），按空间列出待重发清单，核对线上调度和导入流程。标记期间禁止执行、补数、重跑或上线，允许下线、停止、编辑与重发。仅实际部署成功并核对新绑定后清除，保存草稿和预览不清除。旧实例仍指向旧定义时禁止重跑。旧定时任务必须在 Dolphin 先停，单改数据库标记不会阻止外部触发。

恢复服务前平台管理员补配空间源及成员，按清单重发。失败恢复升级前备份及原定义，已回收的个人登录由 DBA 重建并重新授权。

## 后续

服务账号替换仅记入[待办](../TODO.md)。
