# Changelog

本文件记录 OpenDataWorks 的对外版本变更。

格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循 [Semantic Versioning](https://semver.org/lang/zh-CN/)。

## [Unreleased]

### Fixed

- MCP 按 `X-Agent-User-Name` 中的 ODW 登录名匹配用户和空间权限。旧 `X-Agent-User-Id` 头会被忽略，新查询记录的 `reported_user_id` 留空。缺省用户名头时按服务账号自身的显式空间成员关系执行。
- MCP 代用户调用时，空间列表和工具访问范围均取用户可访问空间与助手服务账号显式空间的交集，并按较低的空间角色执行。升级前请将已有助手的服务账号加入所需空间。
- MCP 任务血缘、SQL 表匹配、SeaTunnel 配置和 DDL 名称查找按当前空间角色的表可见范围解析。

## [2.1.0] - 2026-12-17

首页发布：登录后进入首页，全局搜索、数据目录、收藏、消息中心与待处理、数据总览和运维概览，任务调度改为独立分组，页面去掉重复标题。另含 #591 调度账号。

### Added
- **首页**（#670）：大搜索框与快捷操作（浏览数据目录、新建查询、创建工作流），「最近访问 | 我的收藏」左右并排（各有「查看全部」），待处理（开发和空间管理员，最多 5 条），我的空间卡片（角色与未解决问题数），平台状态（平台管理员：计算源连通、元数据采集、调度环境、备份，只显示最近一次测试结果，首页不发起测试）。没有空间的用户只看到「请联系空间管理员」。
- **全局搜索**（#666）：顶栏搜索框直接输入，下拉显示结果（不弹窗），⌘K / Ctrl+K 聚焦；跨用户所在的全部空间搜索表、工作流、任务，结果标出空间，同一张表只一行，按各空间权限过滤字段命中。首页和搜索结果页不显示顶栏搜索框。
- **数据目录**（#666）：数据治理 → 数据地图 → 数据目录，按数据源/库、数仓分层、业务/数据域三种树浏览可见表，卡片列表。
- **收藏与最近访问**（#666、#670）：表、工作流、任务可加星；表详情、工作流详情、任务抽屉和查询历史记录最近访问。
- **消息中心与待处理**（#668）：顶栏铃铛显示未读数（进入页面时和每 60 秒刷新，不弹窗），消息中心与通知设置；消息类别为运行失败、质量问题、数据源同步失败、元数据采集失败、只读未隔离、成员变更（备份类别待接入）。待处理列出仍未解决的问题，与是否已读无关，问题恢复后自动消失，消息标「已恢复」。
- **数据总览、运维概览与运行记录**（#667）：原控制台拆为「数据治理 → 数据总览」和「任务调度 → 运维概览」，只统计本人所在空间。数据总览新增存储占用与前 10 张表、近 30 天存储趋势、元数据完整度；运维概览新增今日与近 7 日平均完成趋势、最慢 10 次运行、失败最多的 5 个工作流。「执行监控」改名「运行记录」，状态计数替代统计卡片。
- **工作流负责人**（#665）：工作流详情可指定负责人，默认创建人。
- **#591 调度账号**（#658）：空间数据源新增调度账号与「默认数据库」，SQL 节点各用一个 Dolphin 数据源。

### Changed
- **升级须知**：包含数据库迁移 V76–V81，升级前请完整备份门户库。
  - **运行失败只通知工作流负责人**（#669）。旧版门户没有记录真实创建人，**升级后多数老工作流没有负责人，补上之前不会有失败提醒**；请空间管理员到工作流详情页补上负责人。失败仍可在运维概览和运行记录查看。
  - **默认空间没有空间管理员**（2.0 起所有成员只读），它的数据源出问题（只读未隔离、同步失败、采集失败）时消息无人接收。请平台管理员给默认空间指定一位空间管理员。
  - 质量问题（巡检）消息发给规则负责人，未指定时发给空间管理员；巡检的「任务失败」问题不再单独发消息（同一次失败已通知工作流负责人）。
- 侧栏「任务调度」改为分组：运维概览、工作流、任务、运行记录；旧链接自动跳转（`/monitor` → `/runs`，`/workflows?tab=tasks` → `/tasks`，`/dashboard` → `/home`）。
- 页面去掉标题行和标题卡片，不再重复菜单名、空间名和页签名，去掉刷新按钮（规则写入 AGENTS.md）。
- 计算源与 Dolphin 配置记录最近一次测试结果，连接配置改变时清空。
- 发布后评审积压（#660、#661）：界面中文化与空状态、标签、列宽、成员访问提示；元数据按数据源记录采集历史；回收站与 MCP `spaceId` 提示等。

### Fixed
- 1280–1440px 宽度下顶栏工具遮挡导航菜单（#671）。

### Known limitations
- 运行失败的待处理只在同一次运行后来成功时消失；改好脚本后重新运行产生的是新运行，旧失败会留在待处理里（「从失败处重跑」沿用实例启动时的脚本版本，这是 Dolphin 的行为）。
- 运行记录的「今日」「近 7 天」按浏览器本地日期计算，浏览器与服务器不在同一时区时会差一天。其余已知后续项见 `docs/TODO.md`（首页发布 PR0、PR3 后续项，巡检拆分）。

## [2.0.0] - 2026-12-17

主版本升级：数据访问模型由「按人建数据库账号」改为「空间 + 角色 → 数据源访问账号」，按人授权模块与旧权限接口移除，MCP 工具须传 `spaceId`。升级前请阅读下方「升级须知」。

### Added
- **项目空间与空间数据源账号**（#635、#652–#654）：工作流、任务和数据按空间隔离，每个空间对应一个 Dolphin 项目；空间成员分管理员、开发、只读，内置成员「所有用户」（仅只读）。数据访问改为「空间 + 角色 → 数据源访问账号」：每个空间数据源配管理员、开发、只读三个访问账号（DBA 建号，可选生成 Doris 建号 SQL），保存时逐个核验，只读账号权限过宽时标「只读未隔离」。顶栏空间切换；智能问数全局可用，按用户身份和其各空间角色执行。
- **计算源**：Doris 由平台管理员在「管理中心 → 平台设置 → 计算源」登记，平台账号只用于元数据采集、巡检、审计、表结构备份、到期表清理；空间数据源中 Doris 从计算源选择，MySQL/PostgreSQL 自填地址，保存后自动采集并每日采集。
- 管理中心分「空间设置」（成员、数据源）与「平台设置」；元数据采集页对空间管理员只显示其空间的数据源；账号页显示所在空间与来源。
- MCP：全部数据工具必传 `spaceId`，新增 `odw_list_my_spaces`；带 `X-Agent-User-Id` 时按该用户执行，未知用户按 SSO 首登规则自动建号，非成员返回 403「你还不是空间 X 的成员，请联系空间管理员」。
- 巡检规则：新增表、查询和字段注释等五条规则，规则配置编辑仅限管理员（#644、#645）。
- 执行实例：门户查看任务实例日志，支持重跑、从失败处重跑、停止和单节点运行（#605、#609）；只读表详情页与按权限过滤的全局表搜索（#611、#612）。
- 元数据：默认自动采集、DDL 后刷新（#627）；元数据接口按用户自身可见性过滤（#626）。
- **回收站**：「数据开发 → 回收站」列出本空间删除的 Doris 表，30 天内空间管理员可一键恢复结构和数据（#657）。

### Changed
- **升级须知**：包含数据库迁移 V68–V75，升级前请完整备份门户库。默认空间原成员（含服务账号）统一降为只读并加入「所有用户 · 只读」；原数据源导入默认空间，三个访问账号均为原全局账号并标「只读未隔离」——**在替换只读账号前，默认空间所有成员都能写数据**，请尽快在「空间设置 → 数据源」替换。原 Doris 源成为计算源，原账号成为平台账号。按人授权模块（权限中心、管理连接、托管登录）移除，旧托管登录清单在首次启动日志打印一次。详见 [deploy/README.md](deploy/README.md)「空间数据源账号升级（V72–V74）」。
- 访问账号密码使用 `ODW_CREDENTIAL_KEY` 加密；未配置时使用内置默认密钥，更换密钥无需重填密码（`ODW_CREDENTIAL_KEY_PREVIOUS`）。
- 发布前评审修复（#657）：后台新鲜度检查不再用平台账号执行用户写的查询（改用工作流所在空间的只读账号）；普通改表接口不能写入删除状态，到期清理前复核；多个浏览器标签页各自按当前空间执行；成员接口不再返回计算源地址；配置了无效的 `ODW_CREDENTIAL_KEY` 时拒绝启动；V75 清除已删除旧数据源的明文密码；页面按钮按当前空间的角色显示；高风险 SQL 点取消不再执行。
- 慢查询巡检问题只显示在执行该查询的账号所属空间；删除被引用的数据源会被阻止（#628）；移除未使用的发布审批骨架与 Dinky 残留（#593、#620）。

### Fixed
- 修复 Shell 任务只打印脚本、Python 任务收到 Bash 代码的问题（#606）。**重新发布前请先检查所有受影响的 Shell 和 Python 脚本**，尤其是原本只想打印的命令。已有 Dolphin 定义在重新部署前保持原样，重新部署后脚本会实际执行。Python 节点需要 Worker 安装 Python 并配置 `PYTHON_LAUNCHER`，见 [deploy/README.md](deploy/README.md) 的「Shell / Python 节点的 Worker 准备」。
- 平台触发的运行状态跟随 Dolphin 实例（#617）；同一数据源采集进行中时手动同步不再失败（#632）；血缘匹配遵循 PostgreSQL 标识符引用（#631）；MCP 查询结果保留同名列（#623）；Doris 审计窗口时区与默认审计表识别（#603、#607）；Data Studio 报错原文完整显示（#592）。

## [1.8.1] - 2026-12-10

### Added
- Data Studio 结果网格支持按住鼠标拖动框选单元格、整行与整列（#580）。

### Changed
- 发布渠道：Docker `latest` 只指向最新稳定版（另打 `X.Y` 标签），`main` 构建改推 `:main` 镜像并发布为 `nightly` 预发布，不再抢占 GitHub Latest 标记（#578）。
- 版本号与 Compose 默认镜像更新为 1.8.1；1.7.0/1.8.0 发布时这些字段遗留为 1.6.0。

### Fixed
- MCP 只读查询、读取 DDL、建表与更新表元数据遇到数据库报错时附带数据库原始原因，不再只返回「主体数据库查询失败」（#577）。

## [1.8.0] - 2026-12-10

### Added
- SeaTunnel 批同步：支持数据源批同步能力声明、Dolphin SeaTunnel Environment 绑定、HOCON 渲染与发布预检、Doris 目标覆盖写（overwrite）模式、版本快照与运行态同步（#530–#544）。
- Data Studio 结果区增强：修复同名列与结果元数据，新增网格选区与「复制为」、长字段值查看器、结果导出接口与导出对话框，以及 DDL 页签刷新（#546–#554、#573）。
- 平台配置与隔离：新增 `ODW_DATAAGENT_BASE_URL` 校验智能助手 ID（#569）；Data Studio 草稿按平台用户隔离（#568）。

### Changed
- **升级须知**：包含数据库迁移 V62–V67，升级前请完整备份平台库；迁移 V64 移除 DataX 旧列（#541）。
- **行为与配置变更**：DataAgent Widget 站点标识改为由后端按 `ODW_DATAAGENT_WEBSITE_ID` 下发（#575）；数据源唯一键排除已删除记录并按数据库区分（#567）；Data Studio、导出重查与 MCP 只读查询被拒时直接显示数据库原始报错（#574）。
- 统一前端错误提示避免重复弹窗（#562–#564）；运行态同步基线按 Dolphin 环境隔离（#566）；Dolphin 任务编码改用 Dolphin 同款生成算法（#553）。

### Fixed
- 修复 Doris 目标批同步 Stream Load 未透传目标 Doris 时区导致 PostgreSQL `TIMESTAMPTZ` 偏移 8 小时的问题（需重新发布对应工作流生效，#570）。
- 修复切换 Dolphin 环境时数据源按名称解析、省略 `workflowId` 时保留工作流绑定、工作流补数记录 `trigger_type` 与 Doris 审计访问同步连接问题（#529、#542、#556、#558、#572）。

## [1.7.0] - 2026-11-27

### Added
- 支持基于 Spring Security OAuth2 Client 的 OAuth/SSO 登录，按 OIDC `name` claim 填充显示名并向 DataAgent Widget 透传当前登录用户名（#517、#520–#522）。
- 全部内置 MCP 工具补齐中文 `title`（#525）；后端引入 Maven Wrapper（固定 Maven 3.9.11，#524）。

### Changed
- 后端日志改为单行 JSON 输出至 `deploy/logs/opendataworks-backend`，移除 `log-collector` 组件（#518）。

### Fixed
- 修复升级时保留站点 Nginx 与 OAuth 配置（#523）、演示模式 Data Studio 与 Widget 处理（#516），以及 CI 后端 Docker 构建依赖拉取稳定性（#519）。

## [1.6.0] - 2026-11-10

### Added
- 数据源原生权限中心：按数据源管理角色，表格式授权矩阵（库／Schema、表、视图），预览 SQL 后生效；成员分配角色时才在该数据源创建托管登录；支持 MySQL 8、PostgreSQL、Doris 2.0。Schema 授权逐行平铺，可逐个修改。
- 平台账号与服务账号：账号管理区分普通用户与服务账号，服务账号可签发／撤销 Token；一个账号跨全部数据源的访问可集中查看；成员实际权限可回读诊断。
- 数据源列表新增「数据权限」列（成员数、角色数、失败数），点击直达权限配置。
- 内置 MCP（`/api/mcp/`）：后端合并为 core / api / mcp-server / app 四模块，MCP 不再单独部署。
- Data Studio 改为编辑器式工作区；工作流新鲜度检查纳入读取表。
- 「管理中心 / 智能助手」直接填写助手 ID，不再请求 DataAgent 助手目录。

### Changed
- **行为变更**：MCP 只按服务账号 Token 授权。`X-Agent-User-Id`／`X-Agent-Id` 只作为未认证的上报值写入查询历史（`reported_agent_id`／`reported_user_id`，迁移 V59），不再按人收窄范围；依赖按人收窄的部署升级后看到的是服务账号的完整范围。
- **部署变更**：DataAgent 源码与运行时迁往独立仓库 [opendataagent](https://github.com/opendata-lab/opendataagent)；本仓库发布包移除 Redis 与 Opik。
- 统一认证：门户与 MCP 共用一套主体与认证过滤。

### Fixed
- 数据库拒绝读取时提示「无权限」并给出表名（含 Doris 2.0 `default_cluster:` 前缀）。
- Doris 2.0 建／删角色使用标识符引用，授权与身份回读正确处理集群前缀和空格分隔权限。
- 查询结果的日期时间按 `java.time` 返回，不再受 JVM 时区偏移影响。

## [1.5.0] - 2026-09-08

### Added
- 新增类 dbt 的数据新鲜度（freshness）检查：**表级契约**（时间字段取值方式 + warn/error 两级阈值 + 可选 filter，每张表各自声明），支持 `column` / `custom_sql` / `partition` / `metadata` 四种取值模式；检查结果留痕并可查询历史；提供表级契约 REST 接口、Data Studio「数据新鲜度」页签与巡检页只读新鲜度视图。
- 新鲜度检查采用**事件驱动**：工作流执行成功后即检查其写出的表（回答「任务报成功了，数据真的到了吗」；补数不触发），另提供页面按需触发。检查绑定到「运行」，不设时钟轮询。检查结果带触发实例ID，可按「每次运行」聚合并反查执行。
- 工作流详情页新增「数据新鲜度」页签：一眼看出该工作流写出表每次运行有几张表出问题，及逐表最新状态。

### Changed
- 数据新鲜度不再作为巡检规则。**行为变更**：`data_freshness` 巡检规则移除，freshness 成为独立的事件驱动子系统——不产生 `inspection_issue`、不参与每日巡检，红/黄状态活在 `table_freshness_result` 与 `data_table.freshness_status`（对齐 dbt 只写 `sources.json`、不建"问题"）。原规则从未随迁移种子化、也无配置入口，存量影响为零。

## [1.4.0] - 2026-06-26

### Changed
- 按照版本发布流程，发布 1.4.0 版本。

## [1.3.0] - 2026-06-04

### Changed
- 按照版本发布流程，发布 1.3.0 版本。

## [1.2.0] - 2026-05-11

### Added
- 新增 DolphinScheduler 引擎切换能力，支持 Dolphin 配置作用域隔离与发布链路适配。
- 新增主前端智能问数 Widget，并重组智能问数导航入口。

### Changed
- 简化 DataAgent Skill 运行时，统一 agent 查询限制与系统提示词方法论。
- 优化 `opendataagent` 导航、业务蓝配色、Skill 卡片密度与提供商配置交互。

### Fixed
- 修复 Dolphin 引擎切换后的发布导出、配置作用域与任务组 ID 失效问题。
- 修复只读聚合 SQL 校验、CSV 导出编码、DataAgent 运行目录权限与模型检测可选化相关问题。
- 修复 `opendataagent` 模型流错误暴露、管理员 token 代理、Compose 项目隔离与提供商弹窗操作可见性问题。

## [1.1.1] - 2026-04-24

### Fixed
- 修复 `opendataagent-web` 多架构 Docker 构建在 `linux/arm64` QEMU 环境执行 `npm ci` 时卡死并导致 Release 被取消的问题。

## [1.1.0] - 2026-04-21

### Added
- 新增独立 `opendataagent` 平台，包含 Go 后端、Vue 控制台、Skill / MCP / 模型设置与本地 Skill 市场能力。
- 新增 `opendataagent` 离线部署包与 Docker 镜像发布链路，GitHub Release 随版本同时发布 `opendataagent-server`、`opendataagent-web` 与离线包。
- 新增共享平台 Skill 源码目录与 `odw-cli`，供 `opendataagent` 复用 OpenDataWorks 元数据、血缘与只读 SQL 能力。
- 新增 DataAgent Skill 上传、卸载、多启用状态与运行时管理能力。

### Changed
- 重构智能问数 agent runtime 与 provider 配置保存流程，收敛运行时环境注入和模型服务配置体验。
- 优化主前端 Skill 管理页面、详情页、文件树与配置管理交互。
- 完善并行智能问数与 `opendataagent` 的部署边界说明，主部署继续保留现有 DataAgent 与 Portal MCP 链路。

### Fixed
- 修复 `opendataagent` Release 资产与镜像链接发布问题。
- 修复 issue #155，并补齐工作流元数据持久化与发布同步相关测试覆盖。

## [1.0.0] - 2026-04-14

### Added
- 新增 Portal MCP 服务与查询 API，并将其纳入 Docker 发布矩阵与离线部署包。
- 新增智能问数 mcp-first / backend-routed 执行链路，增强 lineage 工具优先与防护能力。
- 新增 DolphinScheduler 任务级 `flag` 全链路同步能力。

### Changed
- 重构智能问数运行时、历史恢复与工具轨迹 UI，提升话题恢复、活动展示与交互体验。
- 增强工作流发布预览与原始 JSON 差异展示，提升发布前可读性。
- 发布产物扩展为 frontend、backend、dataagent-backend、portal-mcp 四个镜像，并在离线包中包含 Redis 镜像。
- 项目许可证切换为 GPL-3.0-only。

### Fixed
- 修复 DataAgent 部署环境下 `odw-cli` 权限、可执行位与 Python 依赖相关问题。
- 修复管理员设置代理与遗留 provider 配置加载问题。
- 修复 Dolphin 发布链路 project code 持久化与 DDL copy fallback 问题。

## [0.8.0] - 2026-02-27

### Added
- 新增工作流软删除能力，支持可选级联处理任务关系。
- 新增 DataStudio schema 计数预加载与软删除对象过滤。
- 新增数据源创建后元数据同步提示，并支持空密码数据源创建。
- 新增同步历史详情中新增/修改/删除明细展示。

### Changed
- 解耦工作流保存流程与 Dolphin 元数据依赖，降低保存链路耦合。
- 增强工作流发布预览与元数据修复流程，统一任务组映射与差异行为。
- 改进工作流差异可读性：差异摘要可点击、同步 UX 简化并支持以 Dolphin 导入新工作流。

### Fixed
- 修复发布预览中的调度噪声与任务组解析问题。
- 修复 syncWorkflow 路径中工作流描述必填校验缺失问题。
- 修复 DataStudio 树展开稳定性、SQL 高亮范围异常与任务抽屉异常关闭问题。

## [0.7.1] - 2026-02-24

### Fixed
- 修复 V37 迁移脚本在 MySQL 上 `ADD COLUMN IF NOT EXISTS` 语法不兼容导致的 Flyway 执行失败问题。
- 调整 MinIO 关联字段与索引迁移为基于 `INFORMATION_SCHEMA` 的幂等条件执行。

## [0.7.0] - 2026-02-24

### Added
- 新增 MinIO 环境管理能力。
- 新增 Schema 备份配置、备份快照与恢复能力。
- 新增自动备份任务与配置项，支持备份流程集成。

### Changed
- 配置管理页面接入 MinIO 管理与 Schema 备份管理面板。

## [0.6.2] - 2026-02-24

### Changed
- 支持 `update-only` SQL lineage 更新策略。
- 加严 Dolphin 边关系校验逻辑，提升运行时同步一致性检查。

## [0.6.1] - 2026-02-13

### Changed
- 对齐 workflow version compare 与 export parity sync 逻辑。
- 增强版本比对持久化与运行时同步相关测试覆盖。

## [0.6.0] - 2026-02-13

### Added
- 完成 runtime sync 与版本治理端到端能力（预览、执行、差异、记录等）。

### Changed
- 工作流版本管理、回滚与比对链路增强。

## [0.5.0] - 2026-02-12

### Added
- DataStudio 新增 SQL 信息面板与语句级风险执行能力。

## [0.4.2] - 2026-02-12

### Fixed
- 修复分区元数据同步与超时相关问题。
- 统一分区命名字段，减少前后端字段不一致问题。

## [0.4.1] - 2026-02-12

### Changed
- 改进 DataStudio 血缘交互体验。
- 优化 Doris 元数据同步流程。

## [0.4.0] - 2026-02-11

### Added
- 新增以任务表为中心的血缘图视图能力。

### Changed
- 优化任务 SQL 自动解析与高亮交互。

### Fixed
- 支持手动 SQL 重新分析与表详情相关修复。

## 早期版本

- `0.3.7`、`0.3.6`、`0.3.5`、`0.3.4`、`0.3.3`、`0.3.2`、`0.3.1`、`0.3.0`
- `0.2.1`、`0.2.0`、`0.1.0`、`0.0.5`、`0.0.4`、`0.0.3`、`0.0.2`、`0.0.1`

以上早期版本请参考 GitHub Releases 与 Git tags 历史记录。

[Unreleased]: https://github.com/opendata-lab/opendataworks/compare/v1.5.0...HEAD
[1.5.0]: https://github.com/opendata-lab/opendataworks/releases/tag/v1.5.0
[1.4.0]: https://github.com/opendata-lab/opendataworks/releases/tag/v1.4.0
[1.3.0]: https://github.com/opendata-lab/opendataworks/releases/tag/v1.3.0
[1.2.0]: https://github.com/opendata-lab/opendataworks/releases/tag/v1.2.0
[1.1.1]: https://github.com/opendata-lab/opendataworks/releases/tag/v1.1.1
[1.1.0]: https://github.com/opendata-lab/opendataworks/releases/tag/v1.1.0
[1.0.0]: https://github.com/opendata-lab/opendataworks/releases/tag/v1.0.0
[0.8.0]: https://github.com/opendata-lab/opendataworks/releases/tag/v0.8.0
[0.7.1]: https://github.com/opendata-lab/opendataworks/releases/tag/v0.7.1
[0.7.0]: https://github.com/opendata-lab/opendataworks/releases/tag/v0.7.0
[0.6.2]: https://github.com/opendata-lab/opendataworks/releases/tag/v0.6.2
[0.6.1]: https://github.com/opendata-lab/opendataworks/releases/tag/v0.6.1
[0.6.0]: https://github.com/opendata-lab/opendataworks/releases/tag/v0.6.0
[0.5.0]: https://github.com/opendata-lab/opendataworks/releases/tag/v0.5.0
[0.4.2]: https://github.com/opendata-lab/opendataworks/releases/tag/v0.4.2
[0.4.1]: https://github.com/opendata-lab/opendataworks/releases/tag/v0.4.1
[0.4.0]: https://github.com/opendata-lab/opendataworks/releases/tag/v0.4.0
