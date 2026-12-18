# 待办清单

记录已确认需要做、但当前不做的事项，按需要逐项完善。

使用约定：

- 新的待办统一追加到这里，不另建零散的 TODO 文件，也不只写在代码注释或会话记录里。
- 每条写清楚：现状、要做什么、来源或关联文档。来源写明发现的日期。
- 开始做某一条时，如果属于中大型变更，先按 AGENTS.md 的流程写 `design/` 和 `plans/`，并在这里附上链接。
- 做完后把这一条移到文末的"已完成"，保留结果链接，不直接删除。

## 权限与数据源

### 用管理员签发的用户令牌替代服务账号和个人令牌（2026-12-16）

- 来源为 2026-12-16 用户确认的[空间数据源账号设计](design/2026-12-16-space-db-accounts-design.md)与[实施计划](plans/2026-12-16-space-db-accounts-plan.md)。现有 MCP 服务账号及服务令牌仅作过渡。后续移除服务账号，参考 DolphinScheduler，由管理员给用户生成令牌，持令牌的调用以该用户身份执行，统一替代个人令牌方案。另行设计。

### 空间账号发布前复核（2026-12-17）

- [空间账号验收](plans/2026-12-16-space-db-accounts-plan.md)的修复验证在 Codex 沙箱中无法监听本地端口或连接 MySQL。发布前在允许本地套接字的环境中重跑后端全套测试并核对 V75 升级结果。

### 空间数据源账号的后续项（2026-12-16）

- 来源同上。以下为用户确认推迟、本次不做的部分：
  - MySQL/PostgreSQL 的建号 SQL 模板（本次只做 Doris；其他引擎直接填账号）。
  - 独立「数据目录」页，放在「数据治理 → 数据地图」下给分析师找表；先写用例页再做。含全局数据地图（不选空间，显示本人所有空间可见表的并集；参照 DataWorks 数据地图全局检索）。
  - 首页（用户 2026-12-16 同意方向，发版后先写用例页和原型）：顶栏第一项加「首页」，取消单独的控制台。参照 Databricks、Snowsight、OpenMetadata、DataWorks 的首页：最上面一个大搜索框（表、工作流、任务，只含本人所在空间可见的，标明空间）；下面放最近访问（表、工作流、查询，需新增访问记录）、我的空间（角色和快捷入口）、待处理（失败运行、未处理质量问题）；平台管理员另有「平台状态」面板（计算源健康、采集失败），现控制台统计并入此处。
  - 2026-12-17 端到端验收发现（已有或非本次范围，未修）：Element Plus 未配置中文语言包，确认气泡与弹窗按钮显示 Yes/No/OK（main 上同样存在）；`X-Agent-User-Name` 为中文时无法直接作为 HTTP 头发送，需与 DataAgent 约定编码（如 URL 编码）后由后端解码；MCP 调用缺少 spaceId 时，SDK 返回的英文 schema 校验信息（含 outputSchema 字样）不直观，应改为「请先调用 odw_list_my_spaces 并传入 spaceId」。
  - 2026-12-17 发布前产品与 UI 评审中决定后续处理的项：新建空间表单必填标识与授权说明；数据源与计算源页的空状态和加载失败文案；Studio 数据库选择器被截断（保留库名末尾）；元数据采集页计算源区仍用「数据源」「采集账号」等旧称及「个人映射账号」旧说明；计算源与账号列表 1440px 下列被遮挡；控制台空状态过高、卡片嵌套过深；采集结果按物理端点而非空间数据源归属（同一 MySQL 端点被两个空间接入时状态互相覆盖）；全局页（控制台、顶栏搜索）隐式依赖上次的空间；移除显式成员后仍经「所有用户」保留只读，提示与筛选文案需说明；查询历史显示实际登录并提示跨空间重跑；保存数据源前就地提示三位同号；空间管理员删表后的恢复入口（仅平台管理员可在计算源详情恢复）。
  - 回收站后续（用户 2026-12-17 同意记入，发版后做）：原表名已被占用时允许恢复为新表名（参照 Doris `RECOVER TABLE ... AS`、MaxCompute `RESTORE ... AS`）；保留天数改为平台设置（默认 30 天）；删除的任务和工作流也进回收站（参照 DataWorks 数据开发回收站）；基于 Doris `BACKUP SNAPSHOT` 到已接入的 MinIO 做按表定时数据快照，补「回到某个时间点」（中等规模，需能建仓库的高权限账号，先写用例页）。
  - 平台级 MCP 工具（如元数据采集任务状态），不带 spaceId、与门户对应页面同权限（平台管理员）；有具体需求时再加。
- 门户数据源与 Dolphin 统一绑定（#591）已完成，见文末「已完成」。

### 项目空间管理员验证（2026-12-15，#619）

- 本地 MockMvc、服务和门户组件测试通过。沙箱禁止 Dolphin 导出兼容测试监听端口，完整后端套件在 core 中断。待 CI 复跑，并按[实施计划](plans/2026-12-13-project-spaces-plan.md)在隔离环境复核[锚点 7](design/2026-12-13-project-spaces-design.md)，验证 V71、建项目时指定管理员、成员变更及越权拒绝。

### 项目空间 PR 3 验证（2026-12-15，#619）

- 门户组件使用模拟响应。沙箱中 Dolphin 导出兼容测试无法监听端口，后端完整套件待 CI 复跑。协调者按[实施计划](plans/2026-12-13-project-spaces-plan.md)在隔离门户验证六个锚点，包括升级、实际调度与日志、服务 Token、表权限和 Studio DDL 后的自动刷新。

### 项目空间 PR 2 验证（2026-12-15，#619）

- 沙箱禁止监听端口和连接 MySQL。按[实施计划](plans/2026-12-13-project-spaces-plan.md)在 CI 复跑完整后端套件（含 Dolphin 导出兼容与工作流持久化测试），在 PR 3 隔离联调时用真实 Dolphin 3.2.2、门户和服务 Token 复核锚点 2–5。本轮使用模拟 Dolphin 与 MockMvc 验证。

### 项目空间 PR 1 验证（2026-12-15，#619）

- 本地沙箱禁止监听端口和访问 Docker，未配置隔离 MySQL。按[实施计划](plans/2026-12-13-project-spaces-plan.md)在隔离 MySQL 8 运行 V69 升级、空库迁移及演示脚本测试，并在可监听本地端口的环境重跑完整后端非集成套件。

### 权限中心交互体验（2026-11-05 UX走查）

来源：[权限交互快速修复报告](reports/2026-11-05-permission-ux-quick-fixes.md)。快速修复已完成，以下为延后项；已确认按[访问控制中心设计](design/2026-11-05-access-control-center-design.md)与[执行计划](plans/2026-11-05-access-control-center-plan.md)分 4 个 PR 实施（PR 1 按人查看与回收、PR 2 服务账号一步完成、PR 3 矩阵定位／可读预览／模板编辑、PR 4 权限诊断）。

- **诊断逐行对照（2026-11-05 PR 4 评审）**：PR 4 已完成诊断弹窗（阻断横幅、期望权限与原生回读并列、成员状态细分、授权记录筛选）。逐行判断一致／缺失／外部授权需要后端返回结构化原生授权（库、对象、原生权限，保留标识符大小写与引号），并按与下发相同的展开规则（PostgreSQL 库级授权展开到当前表、WRITE 展开为 INSERT/UPDATE/DELETE）比对；当前回读是文本行，前端解析不可靠，故未做。关联[设计 §8](design/2026-11-05-access-control-center-design.md)。

### 权限中心剩余验证与边界

- **成员部分授权后的角色删除关联（2026-11-04 用户要求精简）**：既有成员失败统一ERROR并刷新页面，不再预写新旧角色并集。若原生GRANT成功而后续失败，新角色可能尚未计入平台memberCount，ERROR状态本身不会阻止该角色删除。当前需先核对授权记录并恢复成员，再删除角色；若后续要自动保护，需另行确定简洁规则。本轮按用户选择不增加保护机制。关联[当前设计](design/2026-11-03-backend-mcp-auth-consolidation-design.md#pr评审后契约修正2026-11-04)与[报告](reports/2026-11-04-backend-pr-review-fixes.md)。


- **托管数据库登录的部署验收（2026-11-04，2026-12-09 更新）**：MySQL8／PG16真实自动建号、重试、权限核验及移除已通过；Doris 2.0.15 已于 2026-11-06 通过平台 HTTP 全流程，并于 2026-12-09 在浏览器端闭环验证自动建 `odw_m_*` 登录、仅视图/只读角色授权与权限诊断原生回读（见[环境缺口验收报告](reports/2026-12-09-env-gap-verification.md)）。剩余：Doris 2.1+／3.x 未实测（源码显示 2.1 起不再生成 `default_cluster:` 前缀，去前缀对其无影响）。来源：[建号报告](reports/2026-11-04-managed-database-accounts-validation.md)、[评审修复报告](reports/2026-11-04-backend-pr-review-fixes.md)。


- **本轮后端收敛的外部完整链路覆盖（2026-11-03，2026-12-09 更新）**：真实 MySQL、Dolphin 3.2.2 与全部 23 个 HTTP MCP handler 已验证；2026-12-09 已在独立 DataAgent 上完成 ODW MCP 23 工具检测、门户「智能问数」真实模型（`deepseek-flash`）最终回答及刷新后消息持久化验证，并完成 PostgreSQL 16 / Doris 2.0.15 原生权限与 Doris 物理 DDL 闭环（见[环境缺口验收报告](reports/2026-12-09-env-gap-verification.md)）。剩余：生产快照升级、生产代理拓扑部署环境验收。来源：[实施报告](reports/2026-11-03-backend-consolidation-validation.md)，关联[主计划](plans/2026-11-03-backend-mcp-auth-consolidation-plan.md)。


- **平台用户与服务账号功能权限模型（RBAC）**（2026-11-03 用户决策登记）：在尚未设计平台级用户功能权限的前提下，23 个 MCP 工具（含工作流/任务查询、SQL 分析、表设计、草稿编辑及执行时重新预检的发布/上线）对已通过认证的服务账号保持可用，不再硬编码拦截为 403（数据源原生库/表/列权限与物理 DDL 映射账号校验仍严格生效）。后续需独立设计平台级功能权限体系（涵盖门户用户与服务账号对工作流、任务、建表、元数据修改等平台资源与 MCP 工具动作的细粒度授权与审计）。关联：[主收敛设计 §2.2](design/2026-11-03-backend-mcp-auth-consolidation-design.md#22-非目标与待办边界out-of-scope)、[历史验证报告](reports/2026-11-03-dataagent-widget-question-verification.md)、[设计11](design/2026-10-26-dataagent-datasource-identity-design.md#service-accounts)。
- **从 Dolphin 运行态回拉入口已移除且发布差异对同名异码任务展示为删+增（不做）**：
  - 现状：commit `da5dfe49`（2026-02-26）移除了从 Dolphin 运行态同步回门户的入口（`WorkflowRuntimeSyncController`），因此在 Dolphin 侧直接修改或由另一套门户发布的变更无法拉回；发布预览对比时，同名但 `taskCode` 不同的任务会展示为「删除 + 新增」。
  - 2026-12-08 用户决定不需要，不做。以后有需要再评估。

用户管理和源内多角色中心已实现并完成本机验收，结果移至「已完成」。当前模型以[设计第10节](design/2026-10-26-dataagent-datasource-identity-design.md#implementation-contract)为准，历史单角色／共享角色账号草案不适用。

- **跨源实例别名**（2026-10-30设计确认，2026-11-02保留）：同源禁止多个成员复用同一个数据库账号；同物理实例被登记为不同源仍未去重，不能承诺跨sourceId隔离，需另行设计物理实例与原生身份唯一约束。
- **能力扩展**（2026-10-30确认延期）：用户组、用户直接资源授权、字段／行级与脱敏、ABAC、审批、所有权移交、PG按创建者设置未来默认权限、Dolphin身份统一、定时漂移对账及全量直连审计。已有直接授权／外部角色可能扩大范围，不由平台自动撤销。原生按名称授权无法检测两次观测间的同名删除重建，严格代际隔离需DDL审计。见同主题设计第10节与[使用说明](handbook/features/users-and-data-permissions.md)。

### 主体映射的验证与使用限制

- **MySQL原生角色的转义库名限制（2026-11-01真实库发现）**：MySQL8.0.45／partial_revokes=OFF下，含`_`／`%`的转义库级ROLE授权存在官方Bug110582；不转义会越权，补当前表不能保证未来对象。生产预览明确拒绝该组合，保留表／视图级授权；不改全局安全配置、不静默展开为当前表。后续在修复版本及partial_revokes=ON隔离环境验证后扩展能力，见[设计10.5](design/2026-10-26-dataagent-datasource-identity-design.md#105-实测mysql库名通配符限制2026-11-01)。


- **Doris 内网验证**（来源：2026-10-26 决策，2026-12-09 更新）：2026-12-09 已在本地 Doris 2.0.15 验证通过全部权限隔离项（仅视图授权无底表可查且直查底表被拒、`EXPLAIN` 拒绝无权对象且有权视图通过、`Select_priv` 账号写入被拒、`information_schema.columns` 仅返回有权字段）及 Compose Keycloak 浏览器登录（见[环境缺口验收报告](reports/2026-12-09-env-gap-verification.md)）。剩余仅限真实内网现场部分：生产内网 Doris 集群与现场第三方 OAuth 提供方回归。

### PostgreSQL 数据源的后续支持

来源：2026-10-23 codex review（[PostgreSQL 数据源设计](design/2026-10-22-postgresql-datasource-design.md)）。本轮修复之外、暂不处理的部分：

- 数据查询页的语句切分仍按 MySQL 词法处理：`$tag$...$tag$` 美元引号会被错切，`#` 运算符会被当成注释；风险确认里的对象名规范化会丢掉引号，并按空白截断。
- 完整可恢复的 DDL 导出、结构编辑（需要 PostgreSQL 的 `TableEngineHandler`）、schema 快照备份。
- 新鲜度检查的 `METADATA` / `PARTITION` 模式与分区详情（2026-12-13 核对：`COLUMN` 与 `CUSTOM_SQL` 模式已支持 PostgreSQL，见 `PostgresqlAdapter` 与 `TableFreshnessServiceTest#postgresql_allowsColumnMode`；剩余 `METADATA` / `PARTITION` 模式及分区详情仍按能力门禁不支持）。
- domain 类型上的 `NOT NULL` 约束（目前只看 `attnotnull`）。
- 真实模型、MCP、Java agent API 到 PostgreSQL 的 NL2SQL 已在 2026-10-27 验证；见文末主体映射结果。Doris 和生产沙箱容器拓扑仍待内网回归。
- 旧范围解析已在 2026-10-27 删除；实时目录/元数据对象匹配仍须遵循引擎大小写语义（特别是 MySQL/Doris `lower_case_table_names=1/2`），需在相应实例验证。
- 旧表引用范围解析误拒 `TABLESAMPLE`、`WITH ROLLUP`、`JSON_TABLE` 等语法（2026-10-23 codex 第四轮评审）；范围解析已删除，不再规划替代的范围解析器。只读守卫仍保留，其语法支持单独验证，不能保证删除范围解析就支持全部语法。
- 数据查询页对 PostgreSQL 执行的取消与超时 HTTP 冒烟与浏览器手工验证（2026-12-13 核对：PostgreSQL 16 网页查询与高风险确认执行已在[结果区验收报告](reports/2026-12-08-datastudio-result-grid-verification.md)与[环境缺口验收报告](reports/2026-12-09-env-gap-verification.md)通过；剩余取消与超时验证）。
- DataAgent 旧接口只接受 database 名，多源同名 schema（如 `public`）可能定位冲突；当前定稿仍保留该接口并拒绝歧义，本轮不扩展；后续需单独设计数据源 ID 契约，不能重新依赖已删除的范围配置消歧。

### 统一 SQL 执行路径（网页查询、MCP、表数据预览）

- **现状（2026-11-06 核实，2026-12-13 更新）**：同一 `DataQueryService` 里仍有两套执行代码，表预览（`DorisConnectionService.previewTableData`）是第三套。权限拒绝与 MCP 非权限报错已分别在 [PR #574](https://github.com/opendata-lab/opendataworks/pull/574) 与 [PR #577](https://github.com/opendata-lab/opendataworks/pull/577) 对齐为复用 `DataQueryService.permissionMessage` / `sqlErrorMessage`（仅去掉 Doris 的 `errCode = 2, detailMessage = ` 前缀，按 2026-12-09 用户决定不再脱敏登录名与主机）。当前仍存在的差异：
  - 表预览报错：`DorisConnectionService.previewTableData` 仍直接拼接驱动异常文案，尚未复用 `permissionMessage` / 统一执行器。
  - 读取结果：网页自写循环、无总大小上限；MCP 用 `BoundedJdbcRows`（128 KiB 完整行预算）。
  - 连接：网页读写连接、无流式读取；MCP 只读连接、流式读取（PostgreSQL fetchSize 100，MySQL/Doris 流式）。
  - （2026-11-09 已删除）服务账号代用户的 `EXPLAIN` 交集检查，见[服务令牌模式设计](design/2026-11-09-mcp-service-token-mode-design.md)。
  - 查询历史 `result_preview`：网页留空，MCP 写有大小上限的行数组。`execution_account` 一处为 `user@host`、一处为账号名。
  - 网页 `splitStatements` 不识别反引号与反斜杠转义；`SqlQueryRequest.clusterId` 注释为可空，但 `DorisConnectionService.resolveCluster` 为空时直接报错。
- **要做**：一个执行器供三处共用，负责以调用者自己的数据库登录打开连接、语句设置（只读时流式读取，仅限单个只读结果集）、`BoundedJdbcRows` 读行、错误映射（沿用 [PR #574](https://github.com/opendata-lab/opendataworks/pull/574) / [PR #577](https://github.com/opendata-lab/opendataworks/pull/577) 的统一规则，让表预览一并接入）和查询历史写入。各自保留：网页的多语句、高危语句强确认与停止；MCP 的单语句只读与响应格式；对外 HTTP/MCP 契约不变；删除重复代码。
- **已确认的决定（2026-11-06 用户，2026-12-09 更新）**：网页结果上限 1 MiB（MCP 保持 128 KiB）；权限拒绝与 MCP 非权限错误已于 2026-12-09 按用户决定改为直接返回驱动原文（仅去 Doris 前缀，见 [PR #574](https://github.com/opendata-lab/opendataworks/pull/574)、[PR #577](https://github.com/opendata-lab/opendataworks/pull/577)）；表数据预览在同一次改动中迁到该执行器。
- **注意**：属于中等改动，先写设计与计划文档；保持现有不变量：SQL 原样执行、只靠驱动限制行数与超时、每次以调用者自己的托管登录执行并由数据库按权限中心下发的授权判定、MCP 只读。
- **补充（2026-12-07，MCP 路径已于 2026-12-13 修复，[PR #623](https://github.com/opendata-lab/opendataworks/pull/623)）**：网页路径在 [结果区计划](plans/2026-12-07-datastudio-result-grid-actions-plan.md) 任务 1 中修复，MCP 路径的 `BoundedJdbcRows` 已复用同一唯一键规则（`DataQueryService.resolveUniqueColumnKeys`），统一执行器时继续沿用即可。
- **补充（2026-12-08）**：按当日用户决定，本 PR 起网页查询历史不再写入 `result_preview`。MCP 仍写入有大小上限的结果预览，统一执行路径时再决定是否保留。
- **来源**：2026-11-06 用户提出统一网页与 MCP 的 SQL 执行；Gemini 4 Argon 设计稿与 Claude 核实记录见 `~/.agents/handoffs/2026-11-06-gemini-odw-unified-sql-execution-design/`（`result.md`、`notes.md`，仓库外）。

### 数据源适配器架构（剩余事项）

- **现状**（2026-10-26）：阶段一至三、Java 阶段四、能力目录和额外连接字段已实施，已完成部分移至文末。见 [设计](design/2026-10-22-datasource-adapter-design.md)、[计划](plans/2026-10-22-datasource-adapter-plan.md)、[验证报告](reports/2026-10-25-datasource-adapter-verification.md)。
- **驱动已决定、加载待实施**（2026-10-25 决策；2026-10-26 确认本轮不纳入）：内置为主，保留 Doris/MySQL/PostgreSQL 驱动；外置目录仅可选新增 JDBC 数据库或覆盖内置版本。当前只检查驱动类可用性；后续需 manifest、独立 ClassLoader、Java/依赖/校验和检查、driverId 持久绑定与选择器，并验证双版本隔离不影响平台连接。升级仍无需目录或旧源版本绑定迁移。
- **Python 与模型全链路（2026-12-09 更新）**：2026-10-27 已删除未使用的 Python 直连 resolver/tool，模型账号已可用；2026-12-09 已在 Compose 门户内嵌独立 DataAgent（`deepseek-flash` + ODW MCP 服务令牌）完成 PostgreSQL 完整问数与刷新后消息持久化验证（见[环境缺口验收报告](reports/2026-12-09-env-gap-verification.md)）。剩余：生产子容器跳转未验证，见[主体映射报告](reports/2026-10-26-dataagent-datasource-identity-verification.md)。


## 采集账号一致性与局部功能整理

来源：2026-10-29 用户最终确认顶部“数据开发 / 数据治理 / 智能问数 / 管理中心”，左侧组织现有能力；数据地图在治理内含元数据采集/血缘，资产目录/元数据检索暂不实现；任务调度复用当前工作流/任务/监控，不大动业务。用户随后于同日要求开始实施，已交付局部调整。[设计](design/2026-10-29-portal-information-architecture-design.md)、[实施计划](plans/2026-10-29-portal-information-architecture-plan.md)。


- **明确延期的页面（2026-12-13 更新）**：跨数据源表/字段元数据检索已通过顶部全局搜索框交付（`GET /v1/tables/search`、`GlobalTableSearch.vue`，见 [PR #611](https://github.com/opendata-lab/opendataworks/pull/611)）；独立的资产目录页与独立元数据检索页仍未实现，不显示空菜单，后续有需求再按变更大小编写设计/计划。现有 SQL 实时树不直接当作平台资产目录。
- **原业务重构已缩减（2026-12-13 更新）**：独立只读表详情页（`/tables/:id`、`GET /v1/tables/{id}/detail`）已于 [PR #612](https://github.com/opendata-lab/opendataworks/pull/612) 交付；剩余的独立任务/运行详情、工作流与运维业务拆分、目录权限服务和通用草稿/返回机制仍未纳入。仅导航归位，不将这些作为账号修复的前置或必须完成的后续。

此前调研记录的现有能力限制保留如下，仅为后续候选，不扩入当前实施：

- **持久化采集范围与多采集器**（2026-10-29）：自动按源全量、手动库/表选择只对本次生效；若以后需要保存范围或多周期采集器，再设计范围变更与历史/调度语义。
- **字段血缘与影响报告**（2026-10-29）：当前关系模型提供表级关系与 taskId；字段级存储/解析及导出报告需独立需求和设计。
- **完整数据建模**（2026-10-29）：当前主要是业务域/数据域维护；本次只将菜单归为数据建模，页面仍是域管理，不将其当完整维度模型/指标系统。
- **跨调度绑定历史定位**（2026-10-29）：仅 workflowId/数字 instanceId 不能证明切换 Dolphin 后的旧实例归属；完整历史定位需独立执行目标快照设计，本次不新增运行详情。
- **完整运行日志与执行快照**（2026-10-29，2026-12-13 更新）：门户原生任务实例分段日志查看（[PR #605](https://github.com/opendata-lab/opendataworks/pull/605)）以及工作流实例重跑、从失败处重跑、停止与单节点运行（只跑本节点/加下游，[PR #609](https://github.com/opendata-lab/opendataworks/pull/609)）已交付。剩余：全局监控仅展示最近 50 条、平台提交历史不等于全量周期实例、暂无完整运行 SQL 快照契约。

## 批同步（SeaTunnel）

来源：[批同步设计](design/2026-11-30-seatunnel-batch-sync-design.md) 第 7、8 节（2026-12-01 确认）。设计已评审，编码前实测已完成（[报告](reports/2026-12-01-seatunnel-batch-sync-precode-checks.md)），[实施计划](plans/2026-12-01-seatunnel-batch-sync-plan.md)已写。

- **独立 Dinky 平台上的批作业迁移（2026-12-01 用户确认约 4–5 个）**：现状：Doris ↔ MySQL 批作业跑在一套独立的 Dinky 平台上，本平台从未有过 Dinky 任务。要做：批同步上线后，运维用批同步节点重建到对应工作流，并行核对结果后停掉 Dinky。运维动作，不改代码。
- **同步节点的权限控制（2026-12-01 Codex 评审 PR #527 发现，用户决定首版不做）**：现状：任务创建只要求登录（`DataTaskController` 的 `@RequireAuth`），同步节点用数据源上的专用同步账号执行，不按提交人身份校验，普通用户可借同步节点读写自己在权限中心无权访问的表；工作流全局参数 `biz_date` 由 Dolphin 按文本替换进过滤条件和删除条件，能编辑工作流的人可借此改变删除范围。要做：参照 DataWorks（数据源只由管理员维护、生产任务用数据源调度身份执行）：① 只有管理员能创建和修改同步节点；② 含同步节点的工作流只有管理员能发布和部署。两处都在服务层检查，覆盖 REST 和 MCP。同步账号按源表、目标表最小授权，凭据文件只放在专用 Worker 组。关联[设计 §8](design/2026-11-30-seatunnel-batch-sync-design.md#8-后续记入-todo)，评审记录见 `~/.agents/handoffs/2026-12-01-codex-pr527-docs-review/`（仓库外）。
- **批同步的后续能力（2026-12-01 设计时明确不做）**：平台按任务向 Worker 动态下发密码（替代手工维护 `/etc/odw-sync-secrets.env`）；在同步定义里透传 SeaTunnel 特殊参数、多表作业；数据量增大后切 `deployMode = "cluster"`；千万级大表的 Worker 内存与限速压测。

## Data Studio 右键操作与长字段查看


来源：2026-12-07 用户提出，要求先调研同类产品交互再完善需求。[调研报告](reports/2026-12-07-datastudio-table-actions-research.md)（含官方文档截图直链）。

- **平台操作审计（待设计，2026-12-08 用户决定）**：
  - 现状：平台尚未建设统一的操作审计记录（覆盖数据导出、删除表、权限变更等操作），2026-12-08 用户决定不为 Data Studio 导出单独建表。
  - 要做：另行设计平台级统一操作审计模型、采集点与查询界面。关联：[结果区设计](design/2026-12-07-datastudio-result-grid-actions-design.md)。
- **目录树表右键（暂缓）**：
  - 现状（2026-12-07 核对代码）：主流产品表右键的功能里，我们只缺「复制表名 / 完整表名」和「生成 SELECT / INSERT 模板」。其余都有现成入口：单击表打开表标签、对象详情、DDL 复制、删除表、新建表。
  - 要做：一个小的右键菜单，只放打开、复制表名、复制完整表名、生成 SQL。
  - 2026-12-07 用户判断优先级不高，暂不做。
- **复制为 INSERT 识别手写单表查询（不做）**：
  - 现状：只有未改动的表标签默认查询用真实表名，其余用 `target_table`。Doris 2.0.15 不返回列的来源表（2026-12-07 实测）。要识别手写单表查询，只能在后端解析 SQL。
  - 2026-12-07 用户选择从简，不做。以后有需要再评估。
- **结果网格拖选超出视口自动滚动（2026-12-09 明确不做）**：现状：结果网格已支持按住鼠标拖选单元格矩形、整行和整列，但拖到 `el-table-v2` 视口边缘外时不会自动滚动。要做：如需支持大范围拖选，按指针超出网格边缘的偏移定时驱动虚拟表格滚动并同步扩展选区。来源：2026-12-09 结果网格拖选修复非目标，关联[结果区设计](design/2026-12-07-datastudio-result-grid-actions-design.md)。

## 测试与工程卫生

- **v1.8 发版验收未覆盖项（2026-12-09）**：（1）访问统计写入已于 2026-12-11 在开启 auditloader 的 Doris 2.0.15 上验证，并修复了 2.0 审计表名识别（[#585](https://github.com/opendata-lab/opendataworks/issues/585)）。验证时发现后端不在 Asia/Shanghai 时区运行时同步不到记录，已在 [#604](https://github.com/opendata-lab/opendataworks/issues/604) 修复；（2）#574 的 MCP 拒权返回数据库原文未端到端验证（被上面「删除数据源后 MCP 按库名查询」问题阻断，单测覆盖同一 `permissionMessage`）。来源：[v1.8 发版验收报告](reports/2026-12-09-v1.8-release-acceptance.md)。

- **OAuth 登录：现场 SSO 与容器挂载未验证**（2026-11-16 发现，2026-12-09 更新）：2026-12-09 已在 Compose 环境中实际只读挂载 `/app/config/application.yml` 并接入 Keycloak 26.0.7 完成浏览器跳转登录、`/api/auth/me` 与本地登录并存验证（见[环境缺口验收报告](reports/2026-12-09-env-gap-verification.md)）。**剩余未验证**：现场真实身份提供方接入；现场 SSO 的用户信息若是包装结构（如 `{"code":0,"data":{"uid":...}}`），按设计（只用标准配置）不能登录，需先确认其格式。历史参考：[2026-11-16 验证报告](reports/2026-11-16-oauth-login-verification.md)。

## 门户内嵌问数的用户身份

- **智能问数浮动按钮遮挡右侧抽屉底部按钮（2026-12-09 v1.8 发版验收发现）**：现状：右下角常驻浮动按钮会盖住抽屉底部右侧的主按钮（如「新建工作流」的「创建」），v1.7.0 已有。用户判断可拖动按钮绕开，暂不处理；以后可在抽屉打开时让开或避开该区域。来源：[v1.8 发版验收报告](reports/2026-12-09-v1.8-release-acceptance.md)，截图 `bug-floating-widget-blocks-drawer-footer.png`。

- **OAuth 访问令牌模式：聊天中授权后继续问数**（2026-11-09 用户决定，2026-11-16 用户补充流程）：MCP 现只按服务账号 Token 授权，使用同一智能体的所有人看到同一范围（[服务令牌模式设计](design/2026-11-09-mcp-service-token-mode-design.md)）。要按人隔离，调用方改为传入用户本人的 OAuth 访问令牌，平台验证后以该用户为主体按其角色授权。取代原「签名身份断言／可信自然人委托」方案（[原设计 9.9](design/2026-10-26-dataagent-datasource-identity-design.md#trusted-identity)）。
  - **目标流程**：用户在聊天中提问 → 智能体调用 OpenDataWorks MCP，平台返回 401 并指明授权方式 → 聊天中显示“授权 OpenDataWorks”→ 用户在 OpenDataWorks 登录（本地账号或 SSO，见 [OAuth 登录设计](design/2026-11-16-oauth-login-design.md)）并同意授权 → 回到聊天，客户端取得该用户的访问令牌，重试工具调用并继续对话；之后的调用都以该用户身份执行，令牌过期用刷新令牌续期。
  - **待设计**：按 [MCP 授权规范](https://modelcontextprotocol.io/specification/2025-06-18/basic/authorization)，OpenDataWorks 作为授权服务器（优先评估 Java 标准实现 Spring Authorization Server）与 MCP 资源服务器：受保护资源元数据（RFC 9728）与 `WWW-Authenticate`、授权服务器元数据（RFC 8414）、客户端注册方式、授权码 + PKCE、同意页、访问与刷新令牌、令牌受众绑定 MCP 地址、撤销与用户授权管理；服务账号 Token 继续可用。DataAgent 侧（[opendataagent](https://github.com/opendata-lab/opendataagent)）要实现 MCP 客户端授权：按用户保存令牌、聊天中展示授权入口并在授权后续跑，现有 MCP 配置的 `oauth_required` 与“OAuth 授权”按钮只是占位（`McpConfig.vue` 的 `handleOAuth` 仅弹提示）。与 OntoFoundry SL-16（MCP 客户端浏览器授权，见其外部智能体接入设计）对齐。跨仓库、涉及认证与数据权限，属大型变更，先写设计与计划。
- **DataAgent 会话归属仍依赖宿主上报的用户**（2026-10-27 发现，2026-11-25 更新）：DataAgent 信任已登记站点 + Origin 白名单 + 纯用户名（不设站点访问密钥），门户 widget 由前端直接发送 `/auth/me` 的 `username`（不再拼 `local:` 前缀）。该请求头可在浏览器中改写，且任何能直连 DataAgent API 的内网调用方都可为已登记站点宣称任意用户名。改为服务令牌模式后它不影响平台数据权限，但 DataAgent 用它区分会话与历史记录，改写后可能看到他人的问数会话；此风险由用户接受、仅限可信内网部署并确保 DataAgent 8900 端口不对外暴露。若后续扩展到非可信网络，仍需由门户可信地提供身份（例如签名断言或统一登录）。见[拆分设计](design/2026-09-14-dataagent-opendataworks-decoupling-design.md)第 5 节。
- **用户看不到智能体代其执行的查询历史**（2026-11-10 评审 PR #511 发现）：服务令牌模式下 MCP 查询历史的 `executed_by` 为空，只写 `reported_user_id`（未认证）；查询历史列表对非管理员按 `executed_by` 过滤（`DataQueryService` 查询历史分页），所以普通用户看不到智能体替自己跑的查询，只有管理员可见。需决定是否按 `reported_user_id` 展示（它可被调用方改写，只能作展示，不能当作归属依据），或等 OAuth 访问令牌模式落地后以真实主体记录。见[服务令牌模式设计](design/2026-11-09-mcp-service-token-mode-design.md)。

## 已完成

- **调度账号与数据源统一（2026-12-17 完成，#591）**：V77 迁移为空间数据源新增第四个必填账号 `SCHEDULER`（「调度账号」）、可选 `default_database`（「默认数据库」）、同步状态列与 `data_task.space_datasource_id`；保存事务提交后经 `DolphinDatasourceSyncService` 同步到本空间 Dolphin 环境（固定名 `odw_s<spaceId>_ds<spaceDatasourceId>`，不接管同名手工源，失败仅标「调度未同步」/「尚未绑定调度环境」，数据库优先取默认数据库、其次端点库名、否则 `information_schema`）；SQL 节点改为单一本空间数据源下拉（`GET /v1/spaces/{spaceId}/datasources/options`），保存校验归属并覆盖 `datasourceName`/`datasourceType`，发布直用 `dolphin_datasource_id` 并校验环境一致与同步状态；`SchedulerAccountMigrationRunner` 升级一次性迁移存量 SQL 任务、按原 Dolphin 数据源推断默认数据库并 WARN 打印冲突或未匹配项；同步更新版本快照/回滚/导入、MCP 工具说明与 `odw-skills`。见[设计](design/2026-12-17-scheduler-account-design.md)、[实施计划](plans/2026-12-17-scheduler-account-plan.md)。
- **删除数据源后 MCP 按库名查询解析到已删除数据源；删除数据源不检查引用、不清理表元数据（2026-12-09 v1.8 发版验收发现，2026-12-14 完成，[PR #628](https://github.com/opendata-lab/opendataworks/pull/628)）**：`DorisClusterService.delete` 删除前检查 `table_task_relation` 与批同步 `sync_config_json` 引用，存在引用时拒绝并列出最多 10 个任务/工作流；无引用时同事务逻辑删除其 `data_field` 与 `data_table` 元数据（保留权限中心历史记录，不自动删除远端托管登录并已在手册说明）；`DatasourceSubjectAccessService` / `DataTableMapper.selectActiveClusterIdsByDbName` 按库名解析数据源时排除已删除数据源。来源：[v1.8 发版验收报告](reports/2026-12-09-v1.8-release-acceptance.md)。
- **PostgreSQL 血缘解析标识符引号与大小写匹配（2026-10-23 发现，2026-12-14 完成，[PR #631](https://github.com/opendata-lab/opendataworks/pull/631)）**：`SqlTableMatcherService` 改为遵循引擎标识符规则——双引号标识符保留原始大小写与内部空格（支持 `""` 转义），未加引号标识符折叠为小写，正则回退与 CTE 匹配支持双引号与反引号并跳过双引号字面量内的关键字；候选表匹配按 `DorisCluster.sourceType` 区分引擎（`POSTGRESQL` 按采集的 `db_name`/`table_name` 精确区分大小写，MySQL/Doris 保持反引号与大小写不敏感匹配），并补齐 `SqlTableMatcherServiceTest` 回归单测。原来源：2026-10-23 codex review（[PostgreSQL 数据源设计](design/2026-10-22-postgresql-datasource-design.md)）。
- **DolphinScheduler 中 PostgreSQL 数据源的调度接入（2026-10-23 发现，2026-12-13 核对已完成）**：SQL 节点已直接拉取并绑定 DolphinScheduler 全类型数据源（含 `POSTGRESQL`，见 `DolphinOpenApiClient.listDatasources`、`WorkflowDefinitionAssembler`），真实 PostgreSQL SQL 任务已在 Dolphin 3.2.2 端到端跑通（[PR #605](https://github.com/opendata-lab/opendataworks/pull/605)、[PR #609](https://github.com/opendata-lab/opendataworks/pull/609)）；SeaTunnel 批同步节点已支持 `POSTGRESQL ↔ DORIS`（[PR #530](https://github.com/opendata-lab/opendataworks/pull/530)–[PR #543](https://github.com/opendata-lab/opendataworks/pull/543)、[PR #570](https://github.com/opendata-lab/opendataworks/pull/570)，见[v1.8 发版验收报告](reports/2026-12-09-v1.8-release-acceptance.md)）。门户与 Dolphin 数据源自动映射另在上方通用条目跟踪。
- **数据源适配器架构验证补齐（2026-10-25 发现，2026-12-13 核对已完成）**：原待补齐项均已完成：① 原 7 项因 DolphinScheduler 不可达未通过的 `WorkflowRuntimeSyncRealIntegrationTest` 已在真实 Dolphin 3.2.2 上 7/7 通过（[PR #493](https://github.com/opendata-lab/opendataworks/pull/493)，见[实施报告](reports/2026-11-03-backend-consolidation-validation.md)，并在 [PR #544](https://github.com/opendata-lab/opendataworks/pull/544) 复验）；② 真实 Doris 2.0.15 的 Data Studio 浏览器闭环与权限校验已于 2026-12-09 通过（见[环境缺口验收报告](reports/2026-12-09-env-gap-verification.md)）；③ 验收期间发现的 Data Studio 物理改列后 DDL 缓存未失效已在 [PR #573](https://github.com/opendata-lab/opendataworks/pull/573) 修复。原来源：[数据源适配器验证报告](reports/2026-10-25-datasource-adapter-verification.md)。
- **MySQL 仅视图权限（2026-10-27 发现，2026-12-13 核对已过时，[PR #511](https://github.com/opendata-lab/opendataworks/pull/511)）**：该限制源自旧版 MCP 代人问数的 `checkReadAccess`（`EXPLAIN` 预检，见[原设计 §3](design/2026-10-26-dataagent-datasource-identity-design.md#3-代人问数的-explain-检查)）。[PR #511](https://github.com/opendata-lab/opendataworks/pull/511)（2026-11-09）已删除 `checkReadAccess`（见[服务令牌模式设计](design/2026-11-09-mcp-service-token-mode-design.md)），门户查询（`DataQueryService.executeQuery`）与 MCP 只读查询均直接执行 SQL、不再自动运行 `EXPLAIN`；MySQL 8.0 仅授视图 `SELECT` 可直接查询视图（仅手动执行 `EXPLAIN` 时受 MySQL 原生行为限制）。原来源：[主体映射报告](reports/2026-10-26-dataagent-datasource-identity-verification.md)。
- **工作流发布审批只有骨架（2026-12-01 核对 PR #527 评审发现，2026-12-13 决策删除，[PR #620](https://github.com/opendata-lab/opendataworks/pull/620)）**：移除未使用的 `POST /v1/workflows/{id}/publish/{recordId}/approve` 接口、`WorkflowApprovalRequest`、`WorkflowPublishRequest` 中的审批字段、`WorkflowPublishService` 的 `pending_approval`/审批与漂移校验逻辑，以及前端 `workflowApi.approve`、`requireApproval` 参数、`pendingApprovalFlags`/待审批徽标与状态文案，同步清理文档残留；发布保持直接部署，无 DB 迁移（既有 `pending_approval` 历史记录保留）。后续如需审批流将结合平台功能权限模型重新设计。
- **平台代码里的 Dinky 残留（2026-12-01 发现，2026-12-11 完成，[#584](https://github.com/opendata-lab/opendataworks/issues/584)）**：V68 将 `data_task.engine` 收窄为 `dolphin`（存量 `dinky` 行改为 `dolphin`），删除 `dinky_job_id`；两个工作流生命周期集成测试只读取本次运行创建的任务，不再改动库里的无关任务。
- **执行信息「结果信息」列过窄，权限拒绝原文看不全（2026-12-09 v1.8 发版验收发现，2026-12-11 完成，[#583](https://github.com/opendata-lab/opendataworks/issues/583)）**：报错行在「结果信息」列完整换行、红字显示原文，其他行保持单行省略并可悬停查看全文。
- **MCP 只读查询及主体数据库操作报错缺少原因（2026-12-09，[PR #577](https://github.com/opendata-lab/opendataworks/pull/577)）**：`DataQueryService.executeReadOnlyRows`（`odw_query_readonly`）及 `DatasourceSubjectAccessService.fetchTableDdl`（`odw_get_table_ddl`）、`executeAsPrincipal`（`odw_create_table` / `odw_update_table_metadata`）遇到非权限 `SQLException` 时改为附带数据库驱动原始报错（仅去掉 Doris 的 `errCode = 2, detailMessage = ` 前缀），权限拒绝统一复用 `permissionMessage`，便于智能体据此自行修正 SQL。

- **门户前端硬编码 Widget 站点 ID 与后端 `ODW_DATAAGENT_WEBSITE_ID` 脱节（2026-12-09 环境缺口验收发现）**。悬浮助手和内联问数页均使用设置接口返回的站点标识，缺失时提示未配置。[PR #575](https://github.com/opendata-lab/opendataworks/pull/575)。见[设计](design/2026-12-09-widget-site-id-from-backend-design.md)和[环境缺口验收报告](reports/2026-12-09-env-gap-verification.md#bug-2门户前端硬编码-widget-站点-id-与后端-odw_dataagent_website_id-脱节)。

- **Doris 只读账号执行写入误报为「没有读取权限：表 internal」（2026-12-09，[PR #574](https://github.com/opendata-lab/opendataworks/pull/574)）**：查询、重新执行导出与 MCP 只读查询显示数据库驱动的原始拒权消息，仅去掉 Doris 的前缀 `errCode = 2, detailMessage = `。按用户 2026-12-09 的决定，移除 12-08 加入的脱敏，保留驱动消息中的托管账号与客户端主机。见[环境缺口验收报告](reports/2026-12-09-env-gap-verification.md#bug-1doris-只读账号执行-insert-被误报为没有读取权限表-internal)。
- **Data Studio 物理修改字段后右侧「DDL」标签页展示旧缓存（2026-12-09，[PR #573](https://github.com/opendata-lab/opendataworks/pull/573)）**：DDL 页新增「刷新」按钮，保存字段或表信息后清除缓存，切回 DDL 页时重新加载。来源：[环境缺口验收报告](reports/2026-12-09-env-gap-verification.md#bug-3data-studio-物理编辑字段后右侧ddl标签页展示旧缓存)。
- **`DorisAuditAccessSyncTask` 后台定时任务缺少认证主体报错（2026-12-09，[PR #572](https://github.com/opendata-lab/opendataworks/pull/572)）**：审计表探测、源时间读取和事件批量查询均使用数据源系统连接，单测覆盖无认证主体的同步。来源：[环境缺口验收报告](reports/2026-12-09-env-gap-verification.md#bug-4后台定时任务-dorisauditaccesssynctask-因缺少认证主体持续报错)。
- **Doris 原生验收（2026-12-09，环境缺口专项验收）**：在 Doris 2.0.15 上通过门户权限中心与 Data Studio 完成仅视图授权（不授底表可查视图且直查底表被拒）、`EXPLAIN` 拒绝无权对象（有权视图通过）、`Select_priv` 只读账号 `INSERT` 被拒、`information_schema.columns` 仅返回有权字段、托管登录自动建号与原生回读及只读服务账号 MCP 查询。见[环境缺口验收报告](reports/2026-12-09-env-gap-verification.md)（原来源：[2026-11-02 报告](reports/2026-11-02-users-and-permissions-verification.md)）。
- **PG／Doris 服务 Token 真实回归（2026-12-09，环境缺口专项验收）**：在 PostgreSQL 16 与 Doris 2.0.15 上通过门户 UI 创建服务账号与 Bearer Token（`odw_sa_*`）、授予只读角色，并经 HTTP MCP `/api/mcp/` 验证授权表查询、视图查询、无权表脱敏拒权、写操作（`INSERT` / CTE `DELETE`）拒绝，以及 UI 撤销 Token 后立即返回 HTTP 401。见[环境缺口验收报告](reports/2026-12-09-env-gap-verification.md)（原来源：[2026-11-02 报告](reports/2026-11-02-service-accounts-verification.md)）。
- **PR 3 完整 HTTP／浏览器验证（2026-12-09，环境缺口专项验收）**：在全新 Compose 部署的 PostgreSQL 16 环境下完成浏览器闭环验证：角色矩阵资源计数与「仅看已授权/变更」筛选、模板编辑（只读 → 读写 → 授权 WRITE → 降级只读被阻断 → 撤销 WRITE → 降级只读）、可读预览与原生 SQL 展开 → 执行 → 权限诊断原生回读及 `psql` 交叉核验。见[环境缺口验收报告](reports/2026-12-09-env-gap-verification.md)（原来源：[PR 3 报告](reports/2026-11-05-access-control-matrix-preview.md)）。
- **Doris 2.0.15 Stream Load 同步 PostgreSQL `TIMESTAMPTZ` 时区偏移（2026-12-09，[PR #570](https://github.com/opendata-lab/opendataworks/pull/570)）**：在 `DorisConnectionService.queryDorisTimeZoneAsSystem` 中直读目标 Doris `@@global.time_zone`，由 `WorkflowDeployService`（复用 `PrecheckCacheScope` 缓存）在预检、发布预览与部署阶段统一传给 `SeaTunnelConfigRenderer`，在 Doris Sink `doris.config` 中透传 `timezone = "<dorisTimeZone>"`（SeaTunnel 2.3.13 `HttpPutBuilder` 映射为 Stream Load HTTP `timezone` 请求头），并同步更新 `deploy/README.md`。后端单测与本地 Doris 2.0.15（`Etc/UTC`）实测通过；完整 `PG TIMESTAMPTZ -> SeaTunnel 2.3.13 -> Doris` 作业待合并后综合验收复核。见[设计](design/2026-12-09-doris-streamload-timezone-design.md)、[计划](plans/2026-12-09-doris-streamload-timezone-plan.md)、原来源[任务 9b 验收报告](reports/2026-12-01-seatunnel-batch-sync-verification.md)。
- **智能助手 ID 保存时校验（2026-12-09，[PR #569](https://github.com/opendata-lab/opendataworks/pull/569)）**：保存 `PUT /v1/settings/agent` 时由后端（`AgentSettingsService` / `DataAgentClient`）携带门户 Widget 站点标识与当前登录用户名（服务端调用不带 `Origin`）向 DataAgent `GET /api/v1/dataagent/agents/{agent_id}` 校验每个去重后的非空助手 ID（允许空串清空且不调远程）；不存在抛 `BusinessException` 返回 HTTP 400「助手 ID 不存在：`<id>`」，DataAgent 不可达或未配置 `ODW_DATAAGENT_BASE_URL` 时返回 HTTP 400 明确提示并阻断保存；前端沿用默认请求通知单次提示并保持已保存状态不变。关联[设计](design/2026-12-09-assistant-id-validation-design.md)、[计划](plans/2026-12-09-assistant-id-validation-plan.md)。原来源：2026-11-10 评审 PR #512。

- **Data Studio 浏览器草稿按平台用户隔离（2026-12-09，[PR #568](https://github.com/opendata-lab/opendataworks/pull/568)）**：核查 Data Studio 全部浏览器存储键（仅 `useTabPersistence` 的工作区 Tab 快照），非演示模式改为按平台用户 ID 分键（`odw:datastudio:workspace-tabs:v1:user:<userId>`，未登录不读写），首次加载直接清除旧版未隔离键 `odw:datastudio:workspace-tabs:v1` 且不做跨用户迁移；退出登录或会话过期时先将当前用户草稿刷入自有键，再清空 Data Studio 内存态（标签、SQL/结果、连接与目录/血缘/历史缓存、在途查询中止与迟到响应丢弃），并补齐 Vitest 隔离与退出清理用例。原来源：[服务账号验证报告](reports/2026-11-02-service-accounts-verification.md)。
- **数据源唯一键排除已删除记录并区分数据库（2026-12-09，[PR #567](https://github.com/opendata-lab/opendataworks/pull/567)）**：合并完成「数据源 host+port 唯一键含已删除记录」（2026-11-06）与「源软删除端点唯一键」（2026-11-01）。新增 Flyway `V66__doris_cluster_active_endpoint_unique_key.sql`，以 MySQL 8 `VIRTUAL` 生成列 `active_flag`（`deleted=0` 为 `1`、已删除为 `NULL`）与 `endpoint_database_name`（仅 `POSTGRESQL` 取去空白后的 `database_name`，其余引擎为空串）将 `doris_cluster.uk_cluster_host_port` 替换为 `uk_doris_cluster_active_endpoint (source_type, fe_host, fe_port, endpoint_database_name, active_flag)`，存量软删除重复行可顺利迁移；软删除后重建创建新数据源，不复活旧记录或权限绑定。服务层 `DorisClusterService` 与 `DorisClusterMapper#findActiveEndpointConflict` 预检并兜底并发 `DuplicateKeyException`，以 `BusinessException`（HTTP 400）返回「已存在相同地址的数据源：<name>」。见[设计](design/2026-12-09-datasource-unique-key-design.md)与[计划](plans/2026-12-09-datasource-unique-key-plan.md)。
- **`workflow_runtime_sync_record` 补充 `dolphin_config_id` 隔离跨环境同步基线（2026-12-09，[PR #566](https://github.com/opendata-lab/opendataworks/pull/566)）**：通过 Flyway V66 新增 `workflow_runtime_sync_record.dolphin_config_id` 列及复合索引，仅在 `(project_code, workflow_code)` 仍与 `data_workflow` 当前绑定一致且 `data_workflow.dolphin_config_id` 非空时回填存量记录，其余保留 `NULL` 且永不跨环境匹配；同步成功与失败记录均持久化 `dolphinConfigId`；`WorkflowRuntimeSyncRecordMapper` 新增显式 `@Select` 查询并在 `WorkflowRuntimeSyncService.findLatestSyncRecord` 按工作流当前 Dolphin 环境过滤，补齐 DuckDB SQL 契约单测与切换环境未重发布服务单测。见[设计](design/2026-12-09-sync-record-dolphin-env-design.md)、[计划](plans/2026-12-09-sync-record-dolphin-env-plan.md)。原来源：2026-12-07 Codex 复审 PR #539。
- **前端 PR 检查改为运行全部前端测试（2026-12-09，[PR #565](https://github.com/opendata-lab/opendataworks/pull/565)）**：按 2026-12-09 用户决定，将 `.github/workflows/frontend-checks.yml` 中 PR #563 新增的定向前端测试改为运行全部前端 Vitest 套件（`npm --prefix frontend test`，含静态守卫与通知回归用例），并将作业名更新为 `Frontend Tests`，同步更新[计划](plans/2026-12-09-frontend-error-notification-plan.md)与[设计](design/2026-12-09-frontend-error-notification-design.md)。
- **前端错误提示 #563 复审三处跟进修复（2026-12-09，[PR #564](https://github.com/opendata-lab/opendataworks/pull/564)）**：补齐 `useCatalogTree.js`（`loadTables` / `loadClusters` / `refreshCatalog`）`catch` 中的 `notifyError` 兜底提示，避免本地处理异常静默失败；退出登录改为 `errorNotification: 'caller'`、成功后再清空 `currentUser` 并在 `Layout.vue` 捕获失败弹单次提示且留在当前页；移除 `WorkflowCreateDrawer.vue` 与 `useInlineFieldEditing.js` 加载 Dolphin 任务组失败时的重复 `ElMessage.warning`，仅保留拦截器单条错误提示。来源：2026-12-09 Codex 复审 PR #563（关联[设计](design/2026-12-09-frontend-error-notification-design.md)）。
- **发布校验失败提示重复（2026-12-08，[PR #562](https://github.com/opendata-lab/opendataworks/pull/562)）**：工作流列表和详情页的发布、预览与元数据修复失败时各显示一次后端消息，保留任务和数据源名称。[冒烟报告](reports/2026-12-08-workflow-fixes-smoke.md#发现的问题)
- **发布校验失败按系统错误返回（2026-12-08，[PR #562](https://github.com/opendata-lab/opendataworks/pull/562)）**：发布、部署与元数据修复的可修正校验通过 `BusinessException` 返回 HTTP 400，按 warn 级别记录，并展示原始业务消息。[冒烟报告](reports/2026-12-08-workflow-fixes-smoke.md#发现的问题)

- **Data Studio 结果区（2026-12-08，[PR #559](https://github.com/opendata-lab/opendataworks/pull/559)）**：值查看器、悬浮复制与展开、选区复制、复制为 INSERT / IN / CSV / JSON / Markdown、导出对话框、同名列修复已全部上线。上线模拟验收（Compose 从 `v1.7.0` 升级、Doris / MySQL 8 / PostgreSQL 16 非管理员门户操作、失败场景、回滚演练）通过；唯一未实测项「Excel 原生客户端双击打开 CSV」因验收机无 Excel，以 UTF-8 BOM 与解析校验替代，2026-12-08 用户决定接受。见[设计](design/2026-12-07-datastudio-result-grid-actions-design.md)、[计划](plans/2026-12-07-datastudio-result-grid-actions-plan.md)、[验收报告](reports/2026-12-08-datastudio-result-grid-verification.md)。
- **切换 Dolphin 环境后旧数据源 ID 残留（2026-12-08，[PR #556](https://github.com/opendata-lab/opendataworks/pull/556)）**：`WorkflowDefinitionAssembler.resetDefinitionRuntimeBinding`（`resetTaskRuntimeBindings`）在清除 `taskGroupId` 时同步移除 `taskParams.datasourceId`/`datasource`，交由 `enrichMetadataFromCatalog` 仅按 `datasourceName` 在目标环境目录重新解析（去掉同名未命中时回退按 ID 查目录的分支）；无匹配时保持缺失，由 `WorkflowPublishService` / `WorkflowDeployService` 阻断发布并明确提示任务名与数据源名；同环境切换（`WorkflowExecutionService.switchSchedulerEngine`）保持原定义与绑定不变。已核对 `DataTask` 仅存名称/类型、`SEATUNNEL` 节点不携带 Dolphin 数据源 ID。
- **前端容器健康检查 `localhost` 误报 `unhealthy`（2026-12-08，[PR #557](https://github.com/opendata-lab/opendataworks/pull/557)）**：将 `deploy/docker-compose.prod.yml` 与 `deploy/docker-compose.dev.yml` 中 `frontend` 服务的 healthcheck 从 `http://localhost/` 改为 `http://127.0.0.1/`，避免 BusyBox `wget` 解析 `::1` 访问仅监听 IPv4 的 nginx 导致误报 `unhealthy`。原来源：[任务 9b 验收报告](reports/2026-12-01-seatunnel-batch-sync-verification.md)。
- **OAuth 用户调用改密接口提示不准确（2026-12-08，[PR #557](https://github.com/opendata-lab/opendataworks/pull/557)）**：`SysUserService.changePassword` 对无密码的非服务账号返回「第三方账号请在身份提供方修改密码」（与 `PlatformUserManagementService.resetPassword` 一致），缺失用户与服务账号保持「用户不存在」，并补齐 `SysUserServiceTest` 单元测试。原来源：[验证报告](reports/2026-11-16-oauth-login-verification.md)。
- **MyBatis 调试日志下避免打印版本快照明文 `rawScript`（2026-12-08，[PR #557](https://github.com/opendata-lab/opendataworks/pull/557)）**：在 `backend/app/src/main/resources/application.yml` 中将 `logging.level.com.onedata.portal.mapper.WorkflowVersionMapper` 固定为 `info`，`ODW_LOG_LEVEL=debug` 时不再输出 `WorkflowVersionMapper` 的 SQL 参数（`structureSnapshot` / `rawScript`）与结果行；其余 `com.onedata.portal` 包及 Mapper 仍受 `ODW_LOG_LEVEL` 控制，并补齐 `WorkflowVersionMapperLoggingConfigTest`。原来源：2026-12-07 Codex 复审 PR #539。
- **primaryKeyControls 单测并发超时（2026-12-08，[PR #557](https://github.com/opendata-lab/opendataworks/pull/557)）**：移除 `primaryKeyControls.spec.js` 每用例全量注册 `ElementPlus` 插件及完整 `ElTable`/Popper 延迟挂载开销，改用行序 `ElTable` 与非测单元格组件桩并保留真实 `ElSwitch`；未调高超时，连续 3 次全量 `vitest run`（80 文件 654 项）全通过，原超时用例稳定在 8–12ms（`MYSQL synced=1` 23–46ms）。原来源：[本轮报告](reports/2026-11-02-service-accounts-verification.md)。
- **REST 任务更新省略 `workflowId` 会静默解绑工作流（2026-12-08，[PR #558](https://github.com/opendata-lab/opendataworks/pull/558)）**：`PUT /v1/tasks/{id}` 复用 MCP `odw_update_task` 的 `TaskDefinitionRequest`（`Map<String, Object> task`）与 `DataTaskService.update(..., boolean workflowIdProvided)` 统一路径：`task` 省略 `workflowId` 键时保留当前工作流绑定（并在行锁内继续校验 `SEATUNNEL` 所属工作流全局参数），显式传 `"workflowId": null` 才解绑，显式传目标 ID 时绑定/迁移；同步修复前端唯一调用方 `TaskEditDrawer.vue`（补充 `:value-on-clear="null"` 与 `buildTaskPayload` 显式 `null` 归一化）并补齐前后端单测。关联[批同步实施计划](plans/2026-12-01-seatunnel-batch-sync-plan.md)。
- **Data Studio 结果区与导出浏览器验收未覆盖项（2026-12-08，[PR #552](https://github.com/opendata-lab/opendataworks/pull/552)、[PR #554](https://github.com/opendata-lab/opendataworks/pull/554)）**：2026-12-08 在真实浏览器补测完毕。PostgreSQL 16 与同名列 JOIN 在 #552 复验通过；MySQL 8.0 数据源（精度、复制与导出写回零差异）与复制 2,000 / 2,001 行拦截通过；Nginx 托管构建产物可用，32 MiB 以下导出成功、32–33 MiB 由后端以中文提示拒绝（按设计）、超过 33 MiB 的 Nginx HTML 413 原先只显示 `Request failed with status code 413`，二进制列在 CSV / Excel 中实为 Base64 而对话框写「导出为 NULL」——这两处已在 #554 修复（提示按格式区分、413 显示可读提示）。未覆盖：本机 Excel 客户端打开、非 UTC 的 MySQL 会话。关联：[结果区设计](design/2026-12-07-datastudio-result-grid-actions-design.md)。
- **多门户共用同一 Dolphin 实例时本地生成的 taskCode 可能冲突（2026-12-08，[PR #553](https://github.com/opendata-lab/opendataworks/pull/553)）**：改用移植自 DolphinScheduler 3.2.2 `CodeGenerateUtils.CodeGenerator` 的 `DolphinTaskCodeGenerator` 生成任务编码（`(ms - START_TIMESTAMP) << 10 | 5 位 hostname-pid 哈希 << 5 | 5 位毫秒内序列`），移除进程内递增计数器及调用方查库对齐；既有任务编码无需迁移（新编码约 `1.9e14`，旧毫秒编码约 `1.7e12–1.8e12`）。残余风险：两个进程恰好撞到相同 5 位哈希且在同一毫秒内发号（与 DolphinScheduler 自身多 api-server 一致）。
- **批同步 BUG-2 运行态基线规范化修复与 Doris 分区表覆盖写复验（2026-12-07，任务 9c，[PR #544](https://github.com/opendata-lab/opendataworks/pull/544)）**：将运行态差异快照与已发布基线对齐收口至 `WorkflowRuntimeDiffService` 单一规范化实现（覆盖 `globalParams`、`description`、`taskPriority`、`taskGroupId`、`flag` 与去重边），删除 `WorkflowRuntimeSyncService` 平行规范化逻辑；真实 DolphinScheduler 3.2.2 集成测试 `WorkflowRuntimeSyncRealIntegrationTest#shouldComparePublishedSeaTunnelWithoutOverwritingDraft` 复跑通过（`diffSummary.changed == false`），并在 Doris 2.0.15 `RANGE(biz_date)` 分区 `DUPLICATE` 与 `UNIQUE`（含 `biz_date` 键）表上完成保存期拒绝、门户 UI 2 天补数与单日重跑实测。见[验收报告 §7](reports/2026-12-01-seatunnel-batch-sync-verification.md#7-复验9cbug-2-修复与-doris-分区表覆盖写实测)与 [PR #544](https://github.com/opendata-lab/opendataworks/pull/544)。
- **批同步编码前实测（2026-12-01）**：Doris 密码变量、时间类型、Doris Sink 覆盖写、Sink 默认值四项通过；时间类型要求 Worker `TZ` 与 Doris 一致、MySQL URL 不加 `serverTimezone`，已写入设计。见[报告](reports/2026-12-01-seatunnel-batch-sync-precode-checks.md)。

### MCP 只按服务账号 Token 授权（2026-11-09）

- 平台不再按 `X-Agent-User-Id` 收窄 MCP 访问，上报的智能体与用户只写入查询历史；「浏览器上报的用户可冒充他人查数」对平台数据访问不再成立，原「延期范围与本轮选择」中的可信委托改由上方 OAuth 访问令牌模式承接。见[设计](design/2026-11-09-mcp-service-token-mode-design.md)、[计划](plans/2026-11-09-mcp-service-token-mode-plan.md)。

### 数据源列表数据权限列（2026-11-05）

- 数据源列表新增管理员可见的「数据权限」列，显示 `N 位成员 · M 个角色` 与异常成员数，点击直接打开权限抽屉；操作列保留编辑／测试连接／权限配置，「设为默认」「元数据采集」「删除」收进「更多」。计数来自新接口 `GET /v1/doris-clusters/permission-summary`（一条平台表聚合查询）。

来源：2026-11-05 UX 走查；见[设计 §8](design/2026-11-05-access-control-center-design.md#8-用户决定与评审修订2026-11-05)。

### 角色矩阵定位、可读预览与模板编辑（2026-11-05，PR 3 已合并）

- **角色矩阵定位**：资源类型与数据库显示已授权／待变更资源计数，支持跨库「仅看已授权/变更」与新增／撤销动作计数；预览提供新增／撤销／调整资源清单，原生 SQL 折叠。
- **只读模板锁定**：编辑角色可显式切换模板，切回 READONLY 前校验已保存授权；矩阵保留只读保护，按模板勾选仅作用于当前列表的支持动作。

来源：2026-11-05 UX 走查；实现、验证与边界见[PR 3 报告](reports/2026-11-05-access-control-matrix-preview.md)及[执行计划](plans/2026-11-05-access-control-center-plan.md#pr-3角色矩阵定位可读预览与模板编辑)。

### PR #493 评审回归修复

2026-11-04修复矩阵参数鉴权、门户MCP代理边界、任务半边血缘、显式导出限额、空arguments、委托查询审计与owner归属，以及失败刷新／APPLYING状态、错误连接指引、创建超时、列标签和文档残留。首次评审修复验证通过；用户随后要求精简TLS验证、URL解析与角色并集逻辑，当前行为和复验结果见[报告](reports/2026-11-04-backend-pr-review-fixes.md)。

### 角色分配自动创建数据库账号

2026-11-04完成用户要求：首次角色分配为USER／SERVICE自动创建独立数据库登录、加密凭据、分配并核验角色；复用同一账号，失败可恢复，保护同名外部账号，移除仅删除核验过的托管登录。保留既有DBA映射。Java615、Vue481、Python13、真实MySQL20及PG11验收通过，本机保留演示成员。见[设计15](design/2026-10-26-dataagent-datasource-identity-design.md#15-分配角色时自动创建数据库登录账号2026-11-03)、[计划11](plans/2026-10-26-dataagent-datasource-identity-plan.md#11-自动创建数据库登录账号2026-11-03)、[报告](reports/2026-11-04-managed-database-accounts-validation.md)。


### Backend 四模块、内置 MCP 与认证收敛

2026-11-03 完成 PR #493 的代码实施：Java 17 / Boot 3.5.7 四模块、统一主体上下文和 HTTP 认证、23 个内置 MCP 工具、原生访问身份守恒、完整行查询预算、平台 Mapper 与显式 Dolphin 目标、历史接口及部署清理。Java 596 项、真实 Dolphin/MySQL 集成 7 项、Vue 480 项、Python 13 项以及真实 HTTP 验收通过；工具/Skill 同步为顶层 camelCase 参数。设计复核 R1～R8、N1～N3、F1～F5 的结果见[实施报告](reports/2026-11-03-backend-consolidation-validation.md)、[主设计](design/2026-11-03-backend-mcp-auth-consolidation-design.md)、[主计划](plans/2026-11-03-backend-mcp-auth-consolidation-plan.md)、[清理设计](design/2026-11-03-backend-legacy-redundancy-cleanup-design.md)、[清理计划](plans/2026-11-03-backend-legacy-redundancy-cleanup-plan.md)。原“代码待实施”条目迁至此处；外部环境剩余验证另列下方待办。


### 废弃智能体身份请求头残留清理

2026-11-03完成用户要求的未使用代码清理：删除X-Agent-Id常量、Controller的X-Agent-Operator绑定、MCP operator上下文及旧测试／注释；业务审计参数继续使用已认证服务账号ID，保留防伪旧头负向回归，开发写接口仍403。Java23项／打包、MCP43项及真实Java／MCP／MySQL22项通过；无账号授权或业务数据变化。来源：2026-11-02用户要求删除并提交、11-03继续，见[设计14](design/2026-10-26-dataagent-datasource-identity-design.md#14-废弃身份请求头残留清理2026-11-02)、[计划10](plans/2026-10-26-dataagent-datasource-identity-plan.md#10-清理旧身份头2026-11-02)、[报告](reports/2026-11-03-legacy-agent-header-cleanup.md)。

### 成员实际权限回读

2026-11-02修复演示源USER／SERVICE实际权限回读失败：原因是旧流程使用采集账号读取mysql.role_edges被1142拒绝，并非成员账号无法登录。现通过已验证成员连接自查，MySQL按已激活角色及真实host展开SHOW GRANTS，补失败步骤／SQLState／错误码；不提升采集权限或回退其他账号。Java定向21项与打包、真实MySQL／HTTP17项及管理员浏览器两个成员回读通过，临时账号／角色／库和绑定已清理，原配置未变。见[设计13](design/2026-10-26-dataagent-datasource-identity-design.md#13-成员原生权限回读修复2026-11-02)、[计划9](plans/2026-10-26-dataagent-datasource-identity-plan.md#9-修通实际权限回读2026-11-02)、[报告](reports/2026-11-02-native-permission-inspection-verification.md)。

### 数据源权限中心组件拆分

2026-11-02依据用户评审建议实施：主组件从3086行减至603行，拆分成员、权限矩阵、记录与弹窗，共12个功能视图；6个composable分别管理上下文与功能状态。保持成员优先布局、API及原生权限语义，补关闭／切源凭据清理、迟到响应和旧预览隔离。原10项断言保留，权限中心现18项、相关5文件41项通过，定向ESLint／Prettier及构建通过，浏览器核对布局和表单。拆分时发现的演示源实际权限回读失败已由下述后续修复完成（见本节「成员实际权限回读」）。见[设计12](design/2026-10-26-dataagent-datasource-identity-design.md#12-权限中心前端组件拆分2026-11-02)、[计划8](plans/2026-10-26-dataagent-datasource-identity-plan.md#8-权限中心组件拆分2026-11-02)、[报告](reports/2026-11-02-permission-center-component-extraction.md)及[PR #491](https://github.com/opendata-lab/opendataworks/pull/491)。

### 平台普通用户与服务账号

2026-11-02完成USER／SERVICE账号管理、V57已有绑定迁移、服务Token摘要与独立撤销／到期／启停、源内平台账号选择和Bearer主体识别。平台权限不再访问DataAgent智能体目录。服务独立查询、可选人交集、真实MySQL／MCP 27项、真实模型12／668.90、管理员／普通用户浏览器登录与查询通过；普通目录激活已改用当前用户账号。前端委托agy本轮无写入，由主会话完成。临时资源清理，保留本机正式接入Token。见[设计11](design/2026-10-26-dataagent-datasource-identity-design.md#service-accounts)、[计划7](plans/2026-10-26-dataagent-datasource-identity-plan.md#7-账号类型与服务token实施2026-11-02)、[报告](reports/2026-11-02-service-accounts-verification.md)。可信人委托、开发写授权和下方已列环境／浏览器草稿缺口不在本次完成范围。

### 平台用户管理与原生多角色权限中心

来源：2026-10-29～30用户要求；2026-11-01～02实际实施。用户管理／登录会话失效／审计，源内成员、角色、账号绑定，MySQL8／PG16／Doris方言，预览／即时执行／回读与部分失败处理，管理密文连接及旧账号入口约束已落地。一个成员账号持多个ROLE，不是一个角色一个共享账号。管理员／普通用户真实登录、原生查询与写入／撤权、双写故障恢复、MCP和真实模型完成本机验收。前端由用户指定agy Gemini Argon完成并经主任务审查。见[设计10](design/2026-10-26-dataagent-datasource-identity-design.md#implementation-contract)、[计划4](plans/2026-10-26-dataagent-datasource-identity-plan.md#unified-access-plan)、[使用说明](handbook/features/users-and-data-permissions.md)、[验收报告](reports/2026-11-02-users-and-permissions-verification.md)。可信签名身份与真实Doris环境验证继续保留上方，不把固定身份本机通过作为生产可信身份验收。

<details>
<summary>2026-10-29～11-01原型阶段与旧草案记录（历史，不是当前实施模型）</summary>

### 平台用户管理缺口

来源：2026-10-30用户反馈无处管理平台成员；代码检查仅有登录／改密与账号绑定用的用户列表，没有用户管理页面或创建用户API。[设计9.14](design/2026-10-26-dataagent-datasource-identity-design.md#platform-user-management-prototype)已补原型的用户管理、创建／编辑／停用和数据源已有／新建用户授权路径。原型已验证，但生产用户管理页面、管理员API、密码哈希／初始化口令处理、停用后的认证与会话失效、审计尚未实施；需在同主题设计／计划收敛后实现，不把原型当实际登录用户创建能力。

<a id="unified-table-access"></a>

### 统一表级权限中心

- **原型交互精简完成（2026-10-30）**：用户明确优先成员分配；统一数据源上下文，成员列表直接分配角色／绑定账号，小表单一次保存，取消多余教学区块与角色内部成员页签，原生细节按需查看。[设计9.13](design/2026-10-26-dataagent-datasource-identity-design.md#prototype-tob-distill)与[图集](design/prototypes/2026-10-30-data-access/README.md)已更新。浏览器模拟和宽窄容器检查通过，生产实现仍待收敛并执行。

- **最新原型交付（2026-10-30）**：用户确认“角色配置资源、成员勾选多个角色、账号在成员详情绑定、只读／读写／管理员作为模板”。[独立原型](design/prototypes/2026-10-30-data-access/README.md)已更新并完成浏览器模拟验证，三个Doris库的角色合并到一个成员账号；生产代码／真实授权仍未实施。当前UI依据为[设计9.12](design/2026-10-26-dataagent-datasource-identity-design.md#prototype-member-role-model)，下方单角色草案不再作为实施依据。

- **最新模型评审纠正（2026-10-30）**：用户提出同源三个Schema角色需要在同一连接合并访问，否定上一轮“角色等于登录账号／同源只分一个角色”简化。该草案与旧实施任务已在文档顶部标记失效，不能照此实施。当前建议为角色映射原生ROLE、用户一个账号持多个角色；无用户直接表授权。账号是否自动创建等尚未定稿，应用尚未实施。以下来源段保留上一轮状态供追溯，以本条和设计评审纠正为准。

来源：2026-10-29用户要求参考Metabase与数据库原生权限设计；2026-10-30先确认统一中文动作、Schema／表／视图、即时双写，随后授权实施并进一步精简为**数据源内置角色／自定义角色绑定数据库账号，用户仅加入角色**。应用尚未实施；原型已按上方最新模型更新，旧生产任务仍需在实施前完整收敛。见[设计第9节](design/2026-10-26-dataagent-datasource-identity-design.md#unified-access-design)、[计划](plans/2026-10-26-dataagent-datasource-identity-plan.md#unified-access-plan)。

- **已授权待实施闭环**：复用用户／源／目录，增加数据源角色、成员、直接绑定角色的资源动作与操作日志；新源初始化数据管理员／只读／读写，账号未配不放行；同用户同源一期一个角色，无用户单独授权。移除旧个人账号写入口与查询回退，不新增组、策略绑定、专属身份或跨源角色中心。人的写能力按原生能力提供，Agent只读。
- **即时双写**：成员变更只写平台；角色资源权限变更请求内GRANT／REVOKE并回读后保存。无后台权限job／全域待同步。部分成功／未知保留批准意图和步骤，不自动重放或重授已撤宽权限；仅当前异常角色临时保护。
- **可信用户身份延期（2026-11-01用户决定）**：先沿用现有用户＋智能体身份头跑通已实现的功能；签名身份、用户委托及按智能体签发Token另做，不作为本轮本机功能冒烟前置。固定测试用户只用于明确标记的本机验证，不写成全局默认或缺身份时的回退；本轮不宣称完成多用户可信隔离。见下方“门户内嵌问数的用户身份”。
- **真实验收**：角色共用账号、成员改配／移除、数据目录／SQL／Agent解析、MySQL8.0.45／PG16／实际Doris逐动作与双写故障恢复待测试；设计更新不等于实现或数据库授权已支持。
- **共享账号边界**（2026-10-30模型决策）：平台记录真实用户，数据库日志通常只识别角色账号；移除平台成员不能撤掉已经发给用户的共享数据库密码。当前只承诺平台内访问，不分发角色密码；个人直连隔离／逐人审计需后续独立需求。
- **明确延期**：多角色合并、用户组、用户级资源授权、个人数据库账号、字段／行级与脱敏、ABAC、审批、账号自动创建／所有权移交、PG按创建者配置未来默认权限、Dolphin身份统一、定时漂移同步和数据库全量直连审计。重复绑定同一物理账号的实例别名需要核实，不能只按sourceId宣称隔离。
- **原生名称授权限制**：删除重建若发生于两次观测间且引擎无可靠代际标识，目录快照无法识别；严格处理需DDL审计，不能承诺同名重建绝不继承旧权限。


</details>


### 采集账号一致性与局部导航整理

- **本地采集/真实问数缺口已补齐**（2026-10-29）：两个 dataagent 目标表补最小只读采集权限并成功落库，原源类型纠正为 MySQL；已选择现有助手、恢复本地 MCP/Skill/widget 接入，真实模型按城市聚合返回 12 单、668.90 元，与 SQL 一致。采集页改白底，独立 DataAgent 的初始化历史覆盖实时消息竞态已修复并补回归。结果见[追加验证](reports/2026-10-29-metadata-account-scope-verification.md#现有数据与真实问答追加验证)。
- **完成**（2026-10-29）：采集范围预览与执行统一用数据源配置账号；新增管理员采集页，集中手动范围、自动 Cron、比对、历史、待删除表。SQL 个人目录继续使用个人映射，采集深链新标签打开并校验目标可见性；单表成功还核对刷新后的平台目录，保留 FAILED/PARTIAL/超时与刷新异常的区别。
- **布局**：顶部数据开发/数据治理/智能问数/管理中心，开发/治理/管理用统一 Element Plus 左菜单，智能问数独立；数据集成移除源配置，管理中心统一维护连接。采集页按 DataWorks 的列表→详情结构组织，详情分基本信息/数据范围/运行记录，保留白底和库表深链。复用现有页面和主要路径，无数据迁移、资产目录占位或工作流重构。
- **验证**：前端定向测试、后端权限/配置/同步测试和真实 MySQL 双账号采集链路通过。见[设计](design/2026-10-29-portal-information-architecture-design.md)、[计划](plans/2026-10-29-portal-information-architecture-plan.md)、[验证报告](reports/2026-10-29-metadata-account-scope-verification.md)、[使用说明](handbook/features/metadata-collection.md)。未实现能力继续保留在上方。

### 主体数据库账号映射（原数据库账号映射与用户授权管理）

- **完成**（2026-10-27）：V54 主体/数据源映射、管理员管理页、人的账号访问 Data Studio 目录/查询/写入/结构编辑，数据源账号仅作同步/运维；旧三表、旧服务与权限接口直接删除。支持 `local:<用户名>` 和 `<provider>:<sub>`，缺映射或停用用户拒绝。沿用现有密码存储，读接口不回传密码。
- **结果**：[设计](design/2026-10-26-dataagent-datasource-identity-design.md)、[计划](plans/2026-10-26-dataagent-datasource-identity-plan.md)、[验证报告](reports/2026-10-26-dataagent-datasource-identity-verification.md)。

### DataAgent 数据范围改为数据库层隔离

- **完成**（2026-10-27）：人 EXPLAIN → 智能体只读执行，元数据对象/列交集；定时消息以会话所有者身份执行，没有独立模式（2026-10-27 删除 `X-Agent-Independent`）。服务令牌加用户/智能体标识由可信后端填写；CLI 通道固定身份，服务令牌与数据库密码不进入模型环境。删除 SQL 表引用授权检查、旧范围头/配置、平台库凭据旁路、Python 未使用直连代码；Alembic 20261027_000030 清理旧范围快照。
- **结果**：MySQL/PostgreSQL 真实 HTTP 权限矩阵及本地真实模型多轮问数通过；历史增加人/智能体/执行/检查账号，只有管理员和本人可看。匿名数据库访问直接拒绝，原“完全关闭认证时查询历史为空”不再通过 guest 历史解决。MySQL 仅视图和 Doris/生产拓扑等限制保留在上方。
- **链接**：[设计](design/2026-10-26-dataagent-datasource-identity-design.md)、[计划](plans/2026-10-26-dataagent-datasource-identity-plan.md)、[验证报告](reports/2026-10-26-dataagent-datasource-identity-verification.md)。


### 数据源适配器阶段一至三、Java 阶段四与连接字段扩展

- **完成**（2026-10-26）：阶段一、二由 cfa12bdd 提交；本轮续作统一连接获取、字符串编辑 handler、能力目录与前后端中性能力名、PG 参考结构 SPI、适配器对象缓存。Java agent 只读与范围守卫、用户映射拒绝保持。
- **连接字段扩展完成**：原 2026-10-25 复核确认的固定五字段限制已解除；V53 可空 connection_options、声明白名单/值校验、密码脱敏与保留、动态表单、TEST_DB 真实持久化到连接测试均实施。三个内置源不新增选项，旧配置无需改写。
- **结果**：[2026-10-26 验证章节](reports/2026-10-25-datasource-adapter-verification.md#2026-10-26阶段三java-阶段四与连接字段扩展)；[设计](design/2026-10-22-datasource-adapter-design.md)、[计划](plans/2026-10-22-datasource-adapter-plan.md)。外置加载、Python 与环境验证缺口保留在上方剩余事项，未删除。


### DataAgent 运行时、插件和前端待办已迁出

2026-10-27：上游 DataAgent 专属待办已迁往 opendataagent docs/TODO.md；含定时消息、运行时升级、ToolOutputRenderer 既有 10 项失败。见[迁移验证报告](reports/2026-10-27-dataagent-opendataworks-decoupling-verification.md)。

### website 中的 DataAgent 内部文档已移出

2026-10-27：智能查询架构、会话 API 与 Widget SDK 文档移到 opendataagent `docs/handbook/`（API 按现有路由重写）；本站 `architecture/dataagent.md` 改为「智能查询接入」，删除 `api/intelligent-query.md` 与 `guide/widget.md`，其余页面标明 DataAgent 单独部署。VitePress 构建通过。见[迁移验证报告](reports/2026-10-27-dataagent-opendataworks-decoupling-verification.md)。

### Go 版 opendataagent、根 skills 与 Gitee 发布同步已删除

2026-10-27：`opendataagent/`（Go 版）、只服务它的根 `skills/`（含旧版 `odw-cli` 拷贝）、其构建 workflow、Gitee 发布渲染脚本及测试一并删除。原 `test_gitee_sync_workflow_patches_release_body_after_upload` 在 main `828eb2f8` 上已因 workflow 不含 Gitee 步骤而失败，随脚本删除。见[迁移验证报告](reports/2026-10-27-dataagent-opendataworks-decoupling-verification.md)。
