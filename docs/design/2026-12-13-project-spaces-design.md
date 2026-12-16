# 项目空间 v2（#619）

## 用例与验收锚点

按 [#619](https://github.com/opendata-lab/opendataworks/issues/619) 的六个场景及 12 月 15 日补充的空间管理员用例设计。[实施计划](../plans/2026-12-13-project-spaces-plan.md)按内网单套门户、两队共用一套 Doris 验收，数量为测试样本。

|编号|使用场景|入口、输入与可见结果|
|---|---|---|
|1|管理员升级一次，已有两个调度环境|跑 Flyway 后用原会话和服务 Token 在默认空间读写旧流程。任务、发布、执行历史和项目编码一致，线上调度不动。|
|2|财务 Bob 每天看两队各十个流程中的本队记录|列表第一页、总数和监控只含财务。直开 A 的详情、实例和日志均 403。共用表的血缘不显示 A 的任务。|
|3|Alice 每天在 A 开发，在 B 只读|从空间列表进入或在开发页点「切换」后 A 能发布，B 能读日志、发布 403。在 B 仍可给可见表改分层。只有 SELECT 时改物理注释报数据库拒绝。|
|4|平台管理员偶尔新建一个空间|提交后 Dolphin 增加一个项目。两队可选同一数据源，新流程只发布到新项目。|
|5|同一服务账号每天多次调用 MCP|Token 能查获授权的表，只列成员空间的流程。发布其他空间的流程返回 HTTP 403，调度端零写入。|
|6|每月少量本地和 SSO 新人|开户或首次登录后空间列表为空。授表权限可搜表、查数，不能手动刷新。管理员加为只读仍不能改表，改为开发后可刷新。|
|7|平台管理员偶尔建 A，指定 U 每月维护几名成员|创建后 U 的列表显示「空间管理员」与「成员管理」。U 可加用户 V 为开发、服务账号 S 为只读，改 V 为只读、移除 S，也可授予 ADMIN。U 可在 A 发布、编辑可见表。U 在 B 仅有开发权限。U 管理 B 的成员、新建空间或绑定默认空间均返回 403。|

**三条规则**。空间只管工作流、任务、发布和执行监控。成员分空间管理员、开发和只读。下文的开发权限均包含空间管理员。非成员不可见，平台管理员全局可管。表的查看与查询取决于本人的数据库权限。改表须「能看到这张表 + 是开发」，任一空间的开发或平台管理员都满足角色条件。平台管理员统一配置数据源和授予表权限，各空间均可选源。选源不授查数权，切空间不改变表权限，`owner` 仅为文字。

不开放成员自行建空间、空间设置、改名或删除。不做数据源归属或共享、团队代授权、表归属、跨空间依赖或搬迁、多租户数据隔离、自定义角色、SSO 组映射、审批和新审计。Studio SQL 和调度任务各沿用现有执行身份。

**规模**。12 月 15 日补充的空间管理员预计另加 250 行（含测试）。原三项预计迁移与模型 220 行，后端授权与过滤 850，Dolphin 550，接口、MCP 与技能 280，Vue 500，测试 800，合计 **3,200 行**。比 v1 的 4,500 少 1,300，省去团队授权和源管理改造。比原全局角色备选的 2,230 多 970，保留跨团队隔离、不同角色和分项目调度。两项旧估算均含团队授权。

### 归属与迁移

基线 `origin/main` 的 V69，合入时取下一空号。停写后创建唯一默认空间，先加可空列，回填全部历史及软删行，核对后设非空，无列默认值。迁移不调用外部系统。

|表|约束与写入来源|
|---|---|
|`space`|id、唯一名称、默认标识、dolphin_config_id、project_name、project_code。环境与项目编码组合唯一。默认空间允许暂未配置。|
|`space_member_rel`|唯一键 (space_id, subject_type, subject_id)，反向主体索引。匹配 sys_user.account_type 和数字 id，USER/SERVICE，角色 DEVELOPER/VIEWER/ADMIN。所有未删除存量账号一次性加入默认空间为开发，停用仍禁用。新 ID 无成员，SSO 绑定旧 ID 保留成员。|
|`data_workflow`、`data_task`|加 space_id 和列表索引。V6 查重、归档和唯一键改按 (space_id, task_name, deleted)，task_code 保持全局唯一，冲突不得改动别队任务。|
|`workflow_publish_record`、`workflow_runtime_sync_record`、`workflow_instance_cache`、`task_execution_log`|同加 space_id，前三者从工作流复制，日志从 task_id 取，workflowId 非持久字段。按空间与父 ID 索引。版本从工作流取，workflow_task_relation 两端同空间。|

## 工作流与任务

**统一检查**。core 的 `SpaceAccessService` 以 CurrentPrincipal 的类型和 ID 查角色，仅请求内缓存。平台管理员在全部空间的有效角色为 ADMIN。GET /v1/spaces 返回本人可进空间、角色与环境摘要。仅平台管理员可 POST /v1/spaces 和 /v1/spaces/default/binding。平台管理员和该空间管理员可 GET、POST /v1/spaces/{id}/members，PUT、DELETE 其 /{type}/{subjectId}，可授予或移除 ADMIN，允许移除最后一名，由平台管理员补设。不联动表授权。GET /v1/spaces/{id}/member-options 同样校验该空间管理权，只返回启用账号的 ID、类型、用户名和昵称。

列表按 spaceId 过滤，省略取可读并集，空集返回空。显式越权返回 403。新建、导入等需目标的操作用 spaceId（GET 参数、POST 请求体），建议仅在全站只有默认空间时允许省略目标，仍检查角色。已有对象按库中归属判断，传入空间必须一致。校验父子 ID、上下游任务、导入和回滚快照，通过后才查询远端或写入。禁止改属和跨空间依赖，越权抛 ForbiddenException，避免被通用 catch 包成成功。后台作业按持久对象定位，缺失主体不授管理员权。

**HTTP 清单**。下文省略 /v1，括号表示同级后缀。读需该空间成员，写需该空间开发，含下列预检。

|前缀|读|写|
|---|---|---|
|workflows|GET 根、/{id}（版本、发布、实例）、/{id}/(freshness、export-json、lineage-consistency、publish/preview)，POST /{id}/versions/compare|POST 根、/import/(preview、commit)，GET /import/dolphin 及 /{workflowCode}，PUT、DELETE /{id} 含级联|
|workflows/{id}|同上|PUT /scheduler-engine、/schedule，POST /versions/{versionId}/rollback、/publish、/publish/repair-metadata、/execute、/backfill、/schedule/(online、offline)，DELETE /versions/{versionId}|
|tasks|GET 根、/check-task-name、/{id}、/{id}/lineage、/config/dolphin-webui|POST 根，PUT、DELETE /{id}|
|executions|GET /workflow-instances，及 /workflows/{workflowId} 下 /instances/{instanceId}/tasks、/task-instances/{taskInstanceId}/log|POST /workflows/{workflowId}/instances/{instanceId}/execute，含重跑和强停|
|dolphin|GET /datasources、/task-groups、/worker-groups、/tenants、/alert-groups、/environments，POST /schedules/preview，按目标环境取选项、项目取任务组|无|

**关联读取**。分页、统计和 LIMIT 前过滤，覆盖任务上下游、/dashboard/statistics、/tables/{id}/(detail、tasks、lineage)、/lineage 和导出。保留可见表间关系，隐藏无权任务的 ID、名称、SQL 及关联工作流和实例。新鲜度结果现仅存 Dolphin 实例号（TableFreshnessService.buildRuns），新结果补可空 workflow_id，按工作流筛后再聚合。按表权限返回表级结果，对无权或归属不明的运行隐藏引用。

**MCP**（tools.json，略 odw_）。按服务账号授权，同账号 Token 共用成员关系，报告身份不授权。列表与创建用顶层 spaceId，规则同 HTTP。表工具不带空间。

- 空间读 5 项，get_task、list_tasks、get_workflow、list_workflows、preview_publish。
- 空间开发 8 项，create_task、update_task、create_workflow、update_workflow、publish_workflow、upsert_schedule、workflow_schedule_online、workflow_schedule_offline。
- 表写 2 项，create_table、update_table_metadata。其余 8 项 search_tables、get_lineage、resolve_datasource、export_metadata、get_table_ddl、query_readonly、analyze_sql、preview_create_table 沿用本人范围，关联信息同上。

McpToolHandlers 当前将拒绝包装为 isError 和「403」文本。锚点 5 要求真实 HTTP 403，在 McpServerConfiguration 的 /mcp 和 /mcp/ 路由进入 SDK 前对 tools/call 复用空间检查，保留请求体。业务层仍校验实际资源。

## 表权限与全局管理

沿用 [#614](https://github.com/opendata-lab/opendataworks/blob/92a12c57059333fb8362c6e3aefe132adc27f741/docs/design/2026-12-13-metadata-visibility-design.md) 的 TableVisibility、isVisible 和请求内列缓存，管理员同样须可见。表写统一加任一空间开发或平台管理员检查。校验真实源、库、表、字段归属及已有的整表列可见性，再做确认或执行。行号据 [backend/core 的服务实现](https://github.com/opendata-lab/opendataworks/blob/92a12c57059333fb8362c6e3aefe132adc27f741/backend/core/src/main/java/com/onedata/portal/service/DataTableService.java#L561-L691)（`92a12c57`）。

|入口（略 /v1）|实际效果与依据|
|---|---|
|PUT、DELETE /tables/{id}，PUT 其 /comment|分层、业务域、数据域、owner 只更新门户。DELETE 只删目录记录。已同步表改名、改非空表注释、分桶、副本及专用注释接口可发 DDL。见 DataTableService:371–414、561–691。|
|POST /tables/{id}/fields，PUT、DELETE 其 /{fieldId}，POST /tables/{id}/(soft-delete、restore、purge-now)|已同步表增改删列含字段注释、重命名、恢复和立即 DROP 走引擎。未同步时只改门户，未另设平台注释列。见 DataTableService:695–798、954–1058、1119–1134。|
|PUT、DELETE /tables/{id}/freshness，POST 其 /check，POST /tables/refresh|契约和检查结果存门户，按名称刷新先验可见。见 TableFreshnessService:73–123、DataTableMetadataSyncService:34–43。保留 [#613](https://github.com/opendata-lab/opendataworks/blob/92a12c57059333fb8362c6e3aefe132adc27f741/docs/design/2026-12-13-metadata-auto-sync-design.md) 的自动采集、DDL 后刷新与重建规则。|
|POST /table-designer、MCP create_table|新表尚不存在，建议校验开发资格和本人可见目标库（DorisConnectionService.getAllDatabases），实际 CREATE 由数据库裁决。保留仅建门户记录选项。取名、预览不写。见 TableCreateService:62–92。|
|MCP update_table_metadata|按 ID 或唯一可见名称解析，一次验资格，注释、属性、字段、新鲜度按原接口逐项报告成功和失败。见 DataTableService:1419–1465、1572–1623。|

物理变更沿用支持的引擎和本人连接（DatasourceSubjectAccessService:114–125），不预查写权限。拒绝时明确提示「数据库拒绝修改表注释，请联系管理员调整表权限」，按实际动作替换，不能记作成功或切换系统连接。只获 SELECT 的开发可改说明性属性，无表权限的管理员也不能编辑。Studio 仍可执行本人获准的 SQL。

**收归平台管理员**。下列原仅登录的操作统一加 RequireRole("admin")，涉及表仍保留可见性校验。

- PUT /settings/agent。/settings/minio、/settings/dolphin/configs 各 POST 根、PUT 和 DELETE /{id}、POST /{id}/default。另 POST /settings/dolphin/test、/settings/dolphin/configs/{id}/test。
- /business-domains 与 /data-domains 各 POST 根、PUT 和 DELETE /{id}。/doris-clusters/{id}/schema-backups/{schema} 的 PUT、POST /backup 和 /restore。
- /inspections 下 POST /run、/issues/{issueId}/fix，PUT /issues/{issueId}/status、/rules/{ruleId}、/rules/{ruleId}/enabled。手动副本修复现用系统连接（InspectionService:214–218），改用本人的 setReplicationNum（DorisTableEngineHandler:462–468）。

用户与 Token、数据源配置、权限中心全部操作、稽核和管理同步维持管理员专属。备份与环境管理读限管理员，工作流取环境摘要。域列表、个人权限、助手 ID 和 Studio 保留原读法。

## Dolphin 项目与界面

- 默认空间沿用 V51 选出的有效默认环境及项目。存量多环境流程保留各自配置、项目、定义和调度编码，升级前只读核对，冲突先对账。无配置可用目录与草稿，配置后由管理员核实并固定，缺项目时显式创建。新空间各建一个项目。RuntimeBindingLock 同时保护空间和既有绑定，切全局默认不迁移项目。
- 平台管理员调用 `POST /v1/spaces`，请求体示例为 `{"name":"示例","dolphinConfigId":7,"adminSubjectType":"USER","adminSubjectId":9}`。管理员类型与 ID 可同时省略。指定时在建项目前验证账号已启用且类型匹配，空间和 ADMIN 成员同事务入库。系统生成唯一项目名。迁移后默认空间无项目编码时，管理员用 `POST /v1/spaces/default/binding` 提交 `{"dolphinConfigId":7,"createProject":false}` 核对并固定配置中的项目，确认缺失后可显式传 `true` 创建。已固定的项目不能改绑，原切换环境接口仅接受原环境。
- 平台管理员选启用环境，DolphinOpenApiClient.createProject 调 [3.2.2 POST /projects](https://github.com/apache/dolphinscheduler/blob/3.2.2/dolphinscheduler-api/src/main/java/org/apache/dolphinscheduler/api/controller/ProjectController.java#L83-L96)，表单 projectName 必填、description 可选。验 201 和业务成功，存 64 位 [data.code](https://github.com/apache/dolphinscheduler/blob/3.2.2/dolphinscheduler-api/src/main/java/org/apache/dolphinscheduler/api/service/impl/ProjectServiceImpl.java#L104-L149)。固定唯一项目名与描述中的请求标识，超时只读核对，不接管同名项目。失败不开放空间，远端孤项由管理员核对。
- 从空间和原流程构造目标配置副本，拒绝请求覆盖环境和项目，贯穿导入、版本回滚、发布修复、调度、执行、删除、链接和后台同步。复用 `*AtTarget`，按配置、URL、项目名缓存并核对编码，不让普通访问隐式建项目。监控按环境和项目分组，组内匹配 workflowCode。缓存降级先限可读工作流。日志补传 instanceId，核实项目、定义、实例、任务链后读日志或操作实例。
- **取消 SQL 源映射前置检查**。各空间均可选源。WorkflowDefinitionAssembler 仍在目标环境解析 Dolphin 源名和 ID，SeaTunnel 保留两端校验。无需匹配门户 source_id，也不新增映射表。
- 门户入口参照 DataWorks 数据开发和 Dolphin 项目：不改顶部导航，「数据开发」先进空间列表，进入后开发页固定显示当前空间，空间内操作不再询问空间；目录、血缘、Data Studio 等全局页面不出现空间（DataWorks 数据地图同样租户内共享、读写权限不共享）。切换空间只更新工作流相关列表、按钮和轮询，丢弃旧响应。表按钮结合可见性和全部空间角色。「我的权限」的 MyAccessView.vue:16–36、DataStudioExportDialog.vue:73 和普通错误提示改用「表权限」。UserManagement、SubjectAccessDrawer 和权限中心成员绑定、批量授权、管理连接等仍出现「数据库账号」，仅在管理员需辨认或输入登录名时保留。沿用现有页面。
