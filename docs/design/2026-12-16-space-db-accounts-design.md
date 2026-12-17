# 空间数据源账号设计

2026-12-16 确认范围，代码基线 `d458db4f`。见[实施计划与验收](../plans/2026-12-16-space-db-accounts-plan.md)。本设计更新[项目空间](2026-12-13-project-spaces-design.md)中的全局选源、表写权限、默认成员和调度规则，以及 [MCP 服务令牌模式](2026-11-09-mcp-service-token-mode-design.md)中的执行身份。一次切换，删除按人授权路径。

内网小团队，几人到几十人，3–5 个空间，共用一个 Doris 集群。**每次数据访问选择一个空间，按有效成员角色取该空间数据源的一个账号。** 门户管成员和功能，DBA 执行建号及授权 SQL，数据库裁决 SQL。管理员建空间时无需执行 SQL。

**定位：以 Doris 为中心（用户 2026-12-16 确认）。** 参照 Dataphin 的计算源与 DataWorks 的计算资源，分两层：

- **计算源**（平台级，仅 Doris）：平台管理员在管理中心「计算源」登记地址和一个**平台账号**。平台账号只给平台后台作业用（元数据采集、健康探测、巡检、审计采集、表结构备份、到期表清理），不给任何人查数据。每个计算源的作业只跑一次。
- **数据源**（空间级）：空间管理员在管理中心「数据源」（按空间切换）添加。选 Doris 时从已登记的计算源下拉选择、不填地址；选 MySQL/PostgreSQL 时自己填地址。两种都填管理员、开发、只读三个访问账号。用户查数、开发只走访问账号。
- 开发和分析人员在 Studio、目录里只看到「数据源」，不感知计算源（同 DataWorks 绑定计算资源后自动生成同名数据源）。
- **元数据采集只放一处，按权限过滤**（同 Dataphin「治理 → 元数据 → 元数据采集」、DataWorks「数据地图 → 元数据采集」）。计算源按平台账号定时采集；空间数据源保存后自动采集一次，此后每天自动采集（用只读账号）。「数据治理 → 数据地图 → 元数据采集」：平台管理员看到计算源和所有空间数据源；空间管理员只看到自己管理空间的 MySQL/PG 数据源（最近采集结果、立即采集）；普通成员不显示。列表带「所在空间」列和空间筛选。数据源列表不重复放采集操作。

**页面与入口（用户 2026-12-16 确认，上线后不再挪对象和入口）。** 参照 DataWorks 管理中心的全局层与工作空间层：

- 管理中心分两组。「空间设置」（成员、数据源）上方有自己的空间选择，只列我能管的空间，默认当前空间；「平台设置」（空间、计算源、账号管理、调度引擎、MinIO、智能助手）。空间管理员只看到空间设置，平台管理员两组都看到，普通成员不显示管理中心。成员管理从项目空间页搬入空间设置；项目空间列表搬到「平台设置 → 空间」，「数据开发」入口直接进 Studio。
- 顶栏空间下拉只出现在跟空间走的页面：Studio、数据集成、任务调度、表详情、数据血缘、数据质量。控制台、数据建模、元数据采集、智能问数和管理中心不显示。
- **智能问数是全局的**：一个助手、一个 MCP，以当前用户身份调用（PR 3）。助手先调 `odw_list_my_spaces`（不带空间，返回本人可进的空间和角色），每次查数或开发带 spaceId，权限与门户一致；只有一个空间时直接用，多个且未说明时先问用户。每个工具的权限与门户里对应的页面或接口一致：查数和开发类必带 spaceId、按空间角色；个人类（如 `odw_list_my_spaces`）任何登录用户可用；平台管理类（如采集任务状态，按需另加）要求平台管理员。
- 原型：[空间切换与管理中心](https://claude.ai/artifact/M2ZF9b1cHAm6r4LfXtF6mb)，[模型对照](https://claude.ai/artifact/1MjWyCQX8DQCzHk5VWSeBi)。MySQL/PostgreSQL 数据源只用于查询和同步，不跑平台作业（这些作业本来就只支持 Doris）。

## 十个用例

|编号|使用者、频率与可观察结果|
|---|---|
|0|平台管理员偶尔登记 Doris 计算源（地址、平台账号），连不上拒存。元数据采集、巡检、审计、备份、到期表清理按计算源用平台账号照常运行；任何成员查数都不会用到平台账号。|
|1|空间管理员每月几次添加源：Doris 从计算源下拉选（看不到地址和平台账号），MySQL/PG 填地址；再填管理员、开发、只读三个访问账号，可三位同号。可选生成 Doris 建号 SQL 交 DBA。任一账号连不上拒存。只读多 LOAD 或三位同号只警告，列表标「只读未隔离」。|
|2|只读成员每天在 Studio 查数。SELECT 成功，INSERT、DROP 收到 Doris 拒绝，目录看不到未授权库。|
|3|开发每天写入 sales.x，ALTER 被拒。发布的 SQL 节点在 Dolphin 照常运行（调度账号本次不变）。|
|4|成员每天在同一连接 JOIN sales、dim。引用未授权库时数据库拒绝。|
|5|空间管理员每周 ALTER、改表说明、加开发。改不可见表 403，新增成员在别的空间得不到 sales 权限。|
|6|同一人每天在 A 读写、B 只读，门户与 MCP 一致。代人查询记人、空间和账号，自动建号后仍须通过成员检查。|
|7|管理员偶尔维护或删除源。空间管理员只管本空间，平台管理员可跨空间管理。删除 Doris 源时给出可选 DROP USER 参考 SQL。仍被空间引用的计算源不能删除。|
|8|管理员按需加「所有用户」。新人登录即只读，不准提高内置成员角色，移除后非成员失去访问。|
|9|平台管理员偶尔建空间即成为成员管理员。在未加入的空间能管源、不能查数。移除发布人不影响已发布流程。停用者不能经 MCP 再建号（PR 3）。|

不建库清单、个人例外、表列授权、跨集群查询、审批或新审计表。不隔离 Shell/Python 自带连接。不改独立 opendataagent，不引入签名委托或新令牌类型。不做 MySQL/PostgreSQL 建号模板，不由平台生成旧个人登录的回收 SQL，不改 Dolphin 调度：调度账号绑定、同步到 Dolphin、SQL 节点只选一次均属 #591，下一个 PR 做。

**预计新增或改写约 3,400–4,600 行（含测试和文档），其中 PR 1–2 约 2,500–3,300 行，PR 3（MCP 按用户执行）约 900–1,300 行。** 首版估算 5,400–7,400 行，用户于 2026-12-16 确认砍掉三引擎模板与拦截校验、精确迁移识别，把调度整块移到 #591，并把 MCP 按用户执行拆到最后。分项见[计划](../plans/2026-12-16-space-db-accounts-plan.md)。

## 空间和角色

下文行号均为基线。Java 简写为类名加行号，默认在 `backend/core/src/main/java/com/onedata/portal/service/`，实体在同级 `entity/`，认证在 `com/onedata/auth/`。控制器在 backend/api，过滤器在 backend/app，MCP 在 backend/mcp-server。SQL 的 V 编号指 [Flyway 目录](../../backend/app/src/main/resources/db/migration)，Vue 路径相对 frontend/src。

[现有成员表](../../backend/app/src/main/resources/db/migration/V71__project_spaces.sql) 第 12–21、30–32 行只认 USER、SERVICE，老账号在默认空间为开发。`SpaceAccessService.java:28–81,146–201` 给平台管理员合成全空间 ADMIN，任一空间开发可改表。`SpaceController.java:19–67`、`SpaceProjectService.java:27–43` 只在指定管理员时写成员。改为下表。

|当前空间有效角色|功能|交互连接|
|---|---|---|
|VIEWER|查看目录、血缘、任务、流程、实例和日志，Studio 查询与导出|本源 `_ro`|
|DEVELOPER|含只读功能，加新建、编辑、导入、发布、调度、运行、停止及重跑工作流和任务|本源 `_rw`|
|ADMIN|含开发功能，加本空间成员、源管理、表说明、分层、手动刷新、建表与物理修改|本源 `_admin`|
|无角色|无空间业务访问。平台管理员可单独进入成员与源管理|无|

- 保留成员唯一键。扩展类型 ALL，以 `(space_id, ALL, 0, VIEWER)` 表示「所有用户」。数据库 CHECK 与写接口均限定 ALL 的 ID 和角色，普通主体仍校验真实正 ID、类型和启用状态。无虚构 sys_user，无逐人展开。沿用成员增删接口，拒绝给 ALL 提权。新增空间可传 `allUsersReadOnly`，创建者和可选指定管理员去重，同事务写 ADMIN。
- `GET /v1/spaces` 取显式成员与公开空间的去重并集，显式角色优先。建议 ALL 覆盖已登录 USER（含 MCP 代人新建者），无用户头的 SERVICE 按自身显式成员判断。移除显式成员后仍有 ALL 则降为只读。角色只在请求内缓存，下次请求重算。无空间显示「你还没有加入任何空间，请联系空间管理员」。
- 管理检查为平台管理员或该空间 ADMIN。平台管理员另用 `GET /v1/spaces/manageable` 取全部空间 ID、名称用于管理，不带业务统计。平台建空间、账号管理和原全局设置仍需平台管理员。业务检查一律取上表，取消合成角色和跨空间开发判断。改表同时要求本空间 ADMIN 和该账号可见目标。
- 门户数据请求统一带查询参数 `spaceId`（含 POST、导出和停止），现有工作流 DTO 的目标与真实父对象须一致。入口验证后把空间放入本次调用作用域，服务层复查成员、源及资源归属。无目标报参数错误，越权 403。只在访问本人空间列表或管理接口时允许无当前业务空间。无主体的平台作业（采集、巡检、审计、备份、清理）用计算源平台账号；其他无主体作业须显式取得持久化的空间源，不能默认管理员。

## 数据源归属与建号

### 保存一份物理表

`DorisCluster.java:26–104`、`DorisClusterService.java:56–117,132–176,211–217,354–369` 现将地址、源名、单一账号、连接选项、默认标志和同步设置放在全局 `doris_cluster`，删除时连表和字段一起软删。V67:5–26 对活跃端点去重，V69:1–11 的表键含 cluster_id。若直接按空间复制集群行，同一张表会有多份说明和分层。

|存储|调整|
|---|---|
|`doris_cluster`|保留物理端点及原 ID，按 V67 的引擎、主机、端口、PG 连接库复用。**Doris 行即计算源**：只由平台管理员在「计算源」页建、改、删，保留名称、地址、平台账号（username，password 改存 PermissionCredentialCipher 密文，启动时把旧明文加密）和元数据同步设置；被空间源引用时不能删。**MySQL/PostgreSQL 行只是内部端点**：由空间源保存时按地址复用或新建，不出现在计算源页，清空其全局账号密码。默认值与连接选项退出全局选源。|
|`space_datasource`（新）|id、space_id、cluster_id（Doris 必须指向已登记计算源，MySQL/PG 指向内部端点）、名称、默认标志、状态、连接选项、同步设置（仅 MySQL/PG 使用；Doris 的采集按计算源）、`ro_isolated` 标志（保存时检查结果，供列表标「只读未隔离」）。唯一 (space_id, cluster_id) 和 (space_id, name)，引用空间及端点。每条记录只属一个空间。PG 连接库是地址的一部分。|
|`space_datasource_account`（新）|以 (space_datasource_id, role) 为主键，role 为 ADMIN/DEVELOPER/VIEWER，存核验后的 username、host（PG 为空）和 password_cipher。每源恰好三行，同事务替换。三行可为同一登录；跨空间复用登录不拦，由 DBA 负责。|
|`data_table`、字段和血缘|保留 cluster_id、表 ID 和原关系。共库同表共用一份说明、分层。各空间先独立验证可见性，编辑后其他可见空间读到同一份修改。|

计算源管理在 `/v1/compute-sources`（平台管理员；空间管理员只能取 id 和名称做下拉），复用原全局 DorisClusterController 写入口并限定 Doris。管理路由使用空间源 id。既有数据接口的 clusterId 仍指物理端点，必以 `(spaceId, clusterId)` 查本空间源，不准单凭物理 ID 建连。成员只能取本空间精简源选项。管理 DTO、默认源、名称查找、任务引用和重复检查均限定空间。修改连接地址按当前空间重新匹配端点，要求重填三个访问账号的密码，禁止向新地址试送旧密码或改动他人端点。原源有任务引用时沿用引用检查，限制到本空间，先解除引用再换端点或删除。

### 管理员操作

`DorisClusterController.java:55–134` 现为全局读、平台管理员写。管理改到 `/v1/spaces/{spaceId}/datasources`，每次按路径校验管理资格与源归属。跨空间 ID 返回 403。原 `/v1/doris-clusters` 保留成员用的选项和数据读入口，移除全局配置写入口。

1. 选引擎。Doris 从计算源下拉选择（只显示名称），MySQL/PostgreSQL 填地址、端口和必要连接项。再填三个访问账号（管理员、开发、只读）的账号和密码，可填同一账号。
2. 可选辅助（仅 Doris）：POST `/account-sql` 生成三个带随机短标识的登录名（如 `odw_a17c921b_admin`、同前缀 `_rw`、`_ro`）和随机密码，返回 CREATE USER 与库级 GRANT 模板（库名为占位）并回填表单。仅在当前弹窗展示，禁止缓存、日志和持久化明文。其他引擎不生成。
3. 「验证并保存」用 POST 根或 PUT `/{id}` 提交。编辑未改的访问账号沿用已存密文。后端对每个访问账号新建连接并核验实际身份，任一失败拒存、不改原记录。随后做权限提示（见下节），只警告不拦截，结果写入 `ro_isolated`。GET 不回传密码。沿用 `PermissionCredentialCipher.java:18–50` 的 AES-GCM 和独立 `ODW_CREDENTIAL_KEY`；未配置时用内置默认密钥（用户 2026-12-16 决定）。解密依次尝试当前密钥、`ODW_CREDENTIAL_KEY_PREVIOUS` 与默认密钥，启动时把旧密文改用当前密钥重新加密，换密钥无需重填；都解不开才拒绝。
4. DELETE `/{id}` 先检查引用，事务删除本空间源和密文，不调用原来的全端点级联软删。Doris 源可返回可选的 DROP USER 参考 SQL（按保存的三个登录去重），交 DBA 自行判断。仅改成员不生成数据库 SQL。

### 建号模板与权限提示

现有 `permission/NativePermissionAdapter.java:39–88,163–186` 将身份引用、角色变更和回读放在一起。只保留两样：各方言的标识符转义与 CURRENT_USER 身份核验（`datasource/adapters/mysql/MysqlProtocolPermissionAdapter.java:22–52`），以及 Doris 的模板渲染。其余角色变更、回读与管理连接执行代码随旧权限一起删除。

- **Doris 模板**（[授权文档](https://doris.apache.org/docs/3.x/admin-manual/auth/authorization/internal/)，参考 `DorisPermissionAdapter.java:49–70,94–132`）：CREATE USER，向 internal 下的 `<库>.*` 授 SELECT_PRIV，开发加 LOAD_PRIV，管理员再加 CREATE_PRIV、ALTER_PRIV、DROP_PRIV，均不授 GRANT_PRIV。库级 DROP 有删库风险，模板注明由 DBA 核对范围。
- **权限提示**（只警告，不拦截）：Doris 与 MySQL 用本连接 SHOW GRANTS（MySQL 为 SHOW GRANTS FOR CURRENT_USER），按结构化行解析，不做全文子串匹配。只读账号含写入或建改删权限、或三位为同一登录时，`ro_isolated=false`，警告指出账号和权限（例如「只读账号在 sales 含 LOAD_PRIV」），列表标「只读未隔离」；开发、管理员账号低于默认档位时提示。读不到授权时只提示「无法判断」，不拒存。PostgreSQL 只核验连通与身份，不做权限提示。
- 只在保存时检查，后续授权变化由 DBA 负责。MySQL/PostgreSQL 建号模板记入待办。

## 从请求到数据库

`DatasourceSubjectAccessService.java:44–59,95–140` 现按 source_id、主体类型和 ID 查个人映射，再查授权不确定状态。保留其连接和目录入口，替换内部取号逻辑。先取本次有效角色，再找本空间源，最后按角色解密唯一凭据交给 DatasourceConnectionFactory。客户端不能指定账号或角色。缺配置、禁用、解密或建连失败均停止。JDBC 的 readOnly 参数只表达调用意图，不选择账号。

|入口和当前依据|改动|
|---|---|
|Studio，`DataQueryController.java:47–84`、`DataQueryService.java:349–370,410–431,497–499`、`DorisConnectionService.java:114–138`|分析和执行校验同一空间源。每次执行新取账号，整段 SQL 用同一连接。保留高风险确认和驱动原始拒绝信息。确认载荷（193–201、692–703 行）和运行中查询键加入空间，停止仅命中同人同空间。库间 JOIN 原样交给当前数据库。|
|目录，`DatasourceSubjectAccessService.java:147–194,200–216,222–286`、`TableVisibility.java:14–24`、`DataTableQueryService.java:344–369`|先按本空间源缩小候选，再由当前账号列库和可见列。请求内按空间、源、角色缓存。空库也从实际库列表取得。按库名推源只在当前可见集合内消歧，歧义报错。搜索、计数、分页、表详情、预览、DDL、血缘及元数据导出都先过滤，再聚合。关联任务仅取当前空间。|
|表写，`DataTableService.java:84–133,1432–1455`、`DataTableMetadataSyncService.java:36–43`、`TableCreateService.java:65–88`|将 requireTableWriter 改为本空间 ADMIN，按真实表 ID 和库表名验证可见及原整表列条件。新建校验目标库。分层等只写门户，物理注释、字段及 DDL 用本空间管理员连接。不可见时在写入前返回 403。|
|导出，`DataExportService.java:81–103,121–144,159–170`|ROWS 仅格式化传入行，仍验空间与所带源。重新查询保留原只读语句约束，用最新成员角色建连。撤权后不能用旧请求重查。|
|MCP，`McpToolHandlers.java:119–157`、`DataQueryService.java:1451–1468,1724–1738`|查表、推源、参考 DDL、血缘、导出、建表与工作流复用上述入口。query_readonly 保留只读工具契约，实际登录仍取有效角色。|

**后台作业用计算源的平台账号。** 当前 `DorisConnectionService.java:119–134` 和 `DatasourceSubjectAccessService.java:101–110,318–319` 用全局源账号。Doris 上的元数据采集、健康探测、巡检、审计采集、表结构备份、到期表清理和工作流成功后的分区新鲜度探测，继续按计算源用平台账号运行，行为与现状一致；`DorisMetadataSyncService.java:949–1006,1610–1619` 的全量扫描与删除标记保持不变（平台账号看得到全部对象）。手动采集在平台级「元数据采集」页，由平台管理员触发。DDL 后的单表刷新也用平台账号。平台账号只在这些作业和计算源页的连通测试里使用，任何带用户主体的请求（门户、MCP）都不得取到它。

MySQL/PostgreSQL 数据源没有平台账号，其元数据按空间源用只读账号采集，局部扫描所缺的表不据此删除。巡检、采集历史不加 space_id：表级结果按当前空间可见性过滤显示，集群级结果在使用该计算源的空间显示。

**发布前复核（2026-12-17）。** 工作流后台仅探测目标表分区，跳过列、查询、元数据模式；手动检查的自定义 SQL 和列模式走当前空间只读账号。普通表编辑只接受可编辑字段，到期清理锁定并复查废弃记录与改名标记。成员选源隐藏计算源地址。慢查询单独保存审计登录名，只有该集群上唯一使用此登录的空间能查看，旧记录无登录名时隐藏。V75 清除已删除端点的密码和连接选项，非空无效密钥阻止启动。浏览器按当前路由校验空间，同一次执行固定空间。执行监控与任务、工作流列表绑定请求空间。

### Studio 历史与草稿

- 目前 `DataQueryHistory.java:17–55` 无 space_id，`DataQueryService.java:560–599,1244–1262` 按人和可选源、库筛选，平台管理员可越过人员过滤。MCP 在 1482–1506 行写 agent_id 并事后反查映射。`views/datastudio/composables/useTabPersistence.js:13–28,68–91` 的普通草稿仅按用户保存到 localStorage，含 SQL、源和库。
- 新记录写 space_id、cluster_id、executed_by（有效主体 ID）、execution_account（从执行连接取得）。MCP 的 agent_id 仍记认证服务账号 ID，保留 reported_agent_id、reported_user_id，执行结果对象带回实际登录，删去事后查映射。沿用原记录时机和发布、实例记录。查询记录和草稿是**个人的、跨空间的一份列表**：历史按本人过滤（不按空间拆分），列表显示每条的空间；旧行 space_id 留空，显示为「—」。平台管理员越过人员过滤的旧行为取消。
- 扩展 `stores/spaces.js:9–22,69–84`，顶部一个空间切换器，默认上次使用且仍有权的空间；唯一空间自动进入。按当前空间工作：Studio、工作流、数据集成、表详情、血缘、数据质量。不跟空间走：控制台、数据建模、元数据采集、智能问数（见「定位」）、管理中心。切换空间时清空结果、选源、确认及目录缓存，丢弃旧响应；草稿仍按用户保存在原键，不按空间分键。打开旧记录或草稿重跑时按当前空间的源和角色执行，当前空间无权时由数据库或空间源校验报错。无源显示「请空间管理员添加数据源」。

## Dolphin 调度（本次不改）

本次不动 Dolphin：SQL 节点照旧选 Dolphin 数据源（`DolphinDatasourceController.java:31–47`），批同步照旧用 Worker 密码文件（`BatchSyncConfigService.java:92–102`、`SeaTunnelConfigRenderer.java:319–324`），已上线流程无需重发。只把 SQL 节点与批同步里「门户数据源」的选项限定为当前空间的空间源。

已知缺口（直到 #591）：调度任务的执行账号由所选 Dolphin 数据源决定，不受空间隔离，与现状相同。#591 一次完成调度账号绑定、同步到 Dolphin、SQL 节点只选平台源和发布时转换。

## MCP 身份与空间参数

**分两步交付。** PR 1–2：MCP 工具全部必填 spaceId（下文第 4 条），执行主体仍是服务账号，按它在该空间的显式成员角色取账号，非成员 403。PR 3：第 1–3 条的按用户执行与自动建号，以及「所有用户」对代人主体生效。

`HttpAuthenticationFilter.java:69–87` 现在只创建 SERVICE，两个上报字段只记历史。`CurrentPrincipal.java:16–30,51–95` 已区分账号类型与认证方式。当前[手册](../handbook/features/users-and-data-permissions.md)的「智能问数」与此基线一致，实施时必须随新行为重写。

1. 仅在服务路由先验证网络限制和 Bearer 服务令牌，失败 401（网络拒绝仍为 403），不创建用户。无 X-Agent-User-Id 时主体为该 SERVICE。有头时取完整 ODW 用户名，须等于 SSO preferred_username，拒绝空、重复、非法、超长或与实际用户名不一致的值。X-Agent-User-Name 仅供新用户显示，X-Agent-Id 仅记录。门户会话忽略这些身份头。
2. 抽取 `OAuthUserProvisioner.java:80–95,118–163,181–185,210–214` 的用户名、状态、昵称和普通用户初始化规则。`SysUserMapper.java:23–28` 的 findAllByUsername 包含软删行。同名停用、删除或 SERVICE 返回 403，不重建也不退回服务账号。查无才插入启用 USER、普通角色、空密码、auth_source=mcp，无成员。不伪造 OAuth sub、身份绑定或登录时间。唯一键冲突重读一次并重新校验。真实 SSO 首登仍由 provision 按同名绑定原 ID。建号独立于之后的成员拒绝。
3. 带头时构造 USER 主体，subjectId、username、角色来自该人，authenticationMethod 保持 SERVICE_TOKEN，单列保存已认证 serviceAccountId。操作人、成员与选号只看有效主体。服务账号不必入空间，不取两者交集或并集。`McpToolHandlers.java:73–82` 改验认证方式，`McpServerConfiguration.java:23–36,60–65` 继续传递并恢复主体。持令牌者可声明任意用户名，限可信内网调用方使用，不能把上报头当作已验证的 SSO 断言。
4. [tools.json](../../backend/mcp-server/src/main/resources/mcp/tools.json) 第 3–1592 行共 23 项，目前只有 708、1170、1208、1384 行声明 spaceId。全部工具的 arguments 顶层 required 加正整数 spaceId，含分析、预览、列表、表工具和按 ID 操作。初始化和工具发现无需空间。更新 `McpToolHandlers.java:37–70,119–155` 的预检和分派，先校验并绑定空间再移除 DTO 外参数。按 ID 查真实所属，检查父工作流和子任务，不允许省略或跨空间合并。缺参给参数错误。两条 MCP 路由在 SDK 前拒绝越权并返回含提示的 HTTP 403（`McpServerConfiguration.java:76–84` 现为空响应）。非成员提示「你还不是空间 X 的成员，请联系空间管理员」。业务层重复校验。
5. 保留现有 opendataagent 服务令牌和用户头，更新本仓库技能和示例，由调用方按已知目标填写 spaceId，缺目标先确认。上线核对实际用户名和工具参数，不改外部仓库。

## 一次升级与旧授权清退

基线最后为 V71，PR 1 使用 V72，PR 2 使用 [V73](../../backend/app/src/main/resources/db/migration/V73__retire_personal_datasource_access.sql) 清退旧表。Flyway 先于启动导入器运行，因此 V73 先将尚未导入的连接配置暂存于 space_datasource_import_pending，再清空 MySQL/PostgreSQL 的全局账号（Doris 保留为平台账号）。导入器在写入三个密文访问账号的同一事务中删除暂存行。迁移仅改门户 MySQL。停写、下线旧调度和备份顺序见[计划](../plans/2026-12-16-space-db-accounts-plan.md)。

1. 改成员约束。仅默认空间原成员（含 SERVICE、原 ADMIN）全部降为 VIEWER，加一条 ALL 只读。其他空间保留成员。建空间源和凭据表，**Doris 行原样成为计算源，原全局账号成为平台账号**（启动时加密）；**将所有已有活跃数据源导入默认空间**，不按旧个人权限推导：复制原名称、默认标志、连接选项与同步设置，原全局账号加密填入管理员、开发、只读三个访问账号并标「只读未隔离」（在 DBA 替换只读账号前，默认空间内所有成员仍使用原账号、具备写权限）。保留物理键和共享元数据，清掉 MySQL/PostgreSQL 旧源密码、含凭据的连接选项与旧默认连接。加可空历史空间列和空间、执行人、时间索引。
2. V54:5–14 存个人映射，V58:1–3 以 managed 标记平台自动建的登录。**删旧表前先留一张无密清单**：V72 把 managed=1 的映射（含已软删源）复制到 `legacy_managed_login`，只存端点、引擎、用户名、host（V56 的 native_identity 有则带上）和映射状态，不存密码。
3. 不做页面和接口：升级后首次启动在日志中打印一次 `legacy_managed_login` 清单（标明「仅供核对，可能含建号失败的记录」），升级说明附一条查询 SQL，交 DBA 核对后自行回收。平台不生成 REVOKE/DROP SQL，不做与外部账号的冲突识别。
4. 按外键顺序删除 datasource_access_member_role、datasource_access_grant、datasource_access_member、datasource_access_role、datasource_subject_account、datasource_permission_manager。原 datasource_permission_operation 仅作历史留存，停用相关 API。移除 `DatasourcePermissionService.java:558–616,1262–1268` 的管理连接、回退、原生执行和个人回收，删除旧 mapper、账号实体和角色管理逻辑。移除 `DatasourcePermissionController.java:12–25`、`MyAccessController.java:18–35` 的旧接口及权限中心。将 `permission/SubjectAccessService.java:48–73`、`views/settings/UserManagement.vue:100–135` 的按源数据权限改成所在空间和有效角色，移除停用、删除时的逐源撤权操作。
恢复服务前平台管理员补配空间源及成员。失败恢复升级前备份，旧个人登录在 DBA 回收前仍可用。

## 后续

均记入[待办](../TODO.md)，本次不设计：

- #591 门户数据源与 Dolphin 统一绑定（下一个 PR）：空间源加调度账号（绑定 Dolphin 已有数据源或由平台同步建源），SQL 节点只选平台源、只能用本空间的，发布时转换为 Dolphin 数据源 ID；同时补上调度账号的空间隔离和待重发清单。
- MySQL/PostgreSQL 建号模板。
- 服务账号移除，改为管理员代用户签发令牌（类似 Dolphin）。
- 独立的「数据目录」页，放在「数据治理 → 数据地图」下，给分析师找表。

## 2.0 验收后修正（2026-12-17）

延续上面的用例 0、1、5、6 和[发布前复验](../reports/2026-12-17-space-db-accounts-acceptance.md)，在同一套门户、内置 MCP 和 MySQL 8 上验证以下场景。范围限本次验收的错误提示、回收站、采集结果和全局页面，预计含测试约 700 行。不改角色、调度、排名规则或 DataAgent。

- 成员日常确认操作时看到「确定／取消」。助手每次调用单个空间工具，缺少合法 spaceId 时先收到列空间指引，列空间本身照常可用。
- 空间管理员偶尔恢复一张 Doris 表，原名冲突后填写新名称，保留同一表 ID 和数据。平台管理员调整保留期后，删除、剩余天数与每日清理遵守新设置。
- 两个空间每天采集同一 MySQL 或 PostgreSQL 端点，分别成功与失败时，各自只显示自己的最近结果。
- 成员每天在全局页搜索表，三个入口都打开搜索时标明的空间。控制台统计本人可读空间的源，同端点只计一次。零空间用户看到加入空间提示。

### 接口与边界

沿用空间权限与可见性校验。恢复接口增加可选 newName，只接收单个安全标识符，目标名冲突返回业务码 409。平台设置 GET/PUT /v1/settings/recycle-bin 用 sys_config 保存保留天数，登录可读，仅平台管理员可改，默认 30 天。删除时记录截止日，自动清理同时满足已记录的截止日和当前保留期，调短不会提前销毁已有表。显示两者中的较晚日期。

V77 在 metadata_sync_history 增加可空 space_datasource_id，空间源的采集记录按源及当前端点查询，按开始时间和 ID 倒序。旧历史无法可靠归属，保留空值，Doris 仍按计算源采集。控制台统计同时返回相同可读空间集合内的可用数据源选项。顶栏以显示的空间发请求和构造链接。
