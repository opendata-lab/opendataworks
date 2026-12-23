# 产品演进路线与能力边界（Roadmap）

最后更新：2026-12-01。
关联文档：
- [产品概览](overview.md)
- [SeaTunnel 同步设计](../design/2026-11-30-seatunnel-batch-sync-design.md)
- [数据源适配器架构设计](../design/2026-10-22-datasource-adapter-design.md)
- [待办清单](../TODO.md)

---

## 1. 产品定位

> **OpenDataWorks = 面向多引擎可插拔底座（当前主力 Doris，可扩展 ClickHouse / OceanBase / PostgreSQL 等）的轻量一站式离线数仓 DataOps & 智能问数平台。**

围绕离线数仓核心主线：**业务源批入仓 → 数仓分层加工与调度 → 元数据/血缘/质量治理 → ADS 批回写业务库 → 原生权限管控下的查数与智能问数**。

### 与 OntoFoundry、DataAgent 的三件套边界

参考 Microsoft Fabric（OneLake + Fabric IQ + Data Agent）与 Palantir（Pipeline Builder + Ontology + AIP）的分层实践，三个独立仓库各守唯一真相、通过 **MCP + 统一 OAuth SSO** 协同，**不做代码层面强行合并**：

| 仓库 / 子产品 | 职责定位（唯一真相来源） | 面向人群 |
| --- | --- | --- |
| **OpenDataWorks**（本仓库） | **物理数据与工程底座**：多源连接与原生权限、SeaTunnel 同步、Dolphin 调度、血缘、DQC 质量、物理资产目录、受控只读查数 MCP | 数仓开发 / 运维 / DBA |
| **OntoFoundry**（独立仓库） | **统一语义层**：业务本体（对象/属性/关系/Action）、业务术语（Glossary）、指标口径、语义数据集与物理表映射、语义版本发布与语义 MCP | 业务架构师 / 数据产品 / 分析师 |
| **DataAgent（opendataagent）**（独立仓库） | **智能体编排与交互层**：无状态编排，问数期先查 OntoFoundry MCP 锁定口径与目标表，再调 OpenDataWorks MCP 按原生权限取数 | 业务方 / 管理层 / 运营 |

### 核心边界（做什么 / 不做什么）

- **正交拆分「引擎类型」与「平台角色」**：通过 `DatasourceAdapter` 与 `capabilities` 兼容多引擎，但在产品语义上明确区分 **数仓底座（Warehouse Engine）** 与 **外围业务源（External Source / Sink）**。
- **能力三层分级（L1 / L2 / L3）**：
  - **L1（所有数据源）**：连接测试、元数据采集、受控查询、AI 问数（MCP）、SeaTunnel 同步 Source / Sink、原生账号与表级权限中心（按引擎能力提供，现支持 Doris / MySQL / PostgreSQL）。SeaTunnel 同步首发组合为 MySQL / PG ↔ Doris，数据源需配置同步专用账号。
  - **L2（数仓底座引擎）**：DolphinScheduler 离线 SQL 调度、SQL 血缘解析、质量巡检。
  - **L3（仅保留主力底座 Doris 已有实现）**：可视化物理属性编辑、Tablet 巡检、审计日志接入、Schema 备份；**不向新引擎横向复制**。
- **前台编辑边界**：见下方[前台展示与编辑边界](#前台展示与编辑边界)。
- **不做实时流计算与 CDC**：实时 CDC 与复杂流处理交由独立 Flink 集群；本平台保持 DolphinScheduler 单调度内核，批量数据同步由 SeaTunnel（Zeta Local 起步）承接。

### 前台展示与编辑边界

针对 Data Studio 右侧面板（`DataStudioRightPanel.vue` / `DataStudioRightPanelDoris.vue` / `CreateTableDrawer.vue`）的引擎耦合，约定：

1. **新引擎不做可视化物理表编辑器**：不为 PostgreSQL、ClickHouse、OceanBase 等写可视化建表 / 改表表单或 `TableEngineHandler`。建表改表以 Data Studio 的 SQL DDL 为准，平台最多提供「按命名规范生成表名和 DDL 骨架到编辑器」。
2. **业务元数据编辑与物理结构变更分开**：分层、业务域、数据域、负责人、业务口径、智能元数据是平台元数据，和引擎无关，所有已采集表都能编辑，只写平台库；表名、注释、字段、分桶、副本是数据库 DDL，不和业务元数据放在同一次保存里。
3. **引擎物理信息改为后端数据驱动的只读展示**：保留 DDL Tab（`SHOW CREATE TABLE`）；「引擎属性」区由 Adapter 返回通用的「名称-值」列表和分区列表，前端不再按引擎分支，也不再新增引擎专属组件。
4. **现有 Doris 能力不删**：Doris 物理编辑、建表抽屉、Tablet 巡检继续可用，但不向新引擎复制。

---

## 2. 当前能力基线（2026-11-30 盘点）

| 能力域 | 已建成能力 | 主要缺口 |
| --- | --- | --- |
| **元数据采集** | 多源（Doris/MySQL/PG）手动与自动全源采集、差异比对、历史、待删除表、AI 智能元数据 | 定时采集白名单范围持久化、字段级数据剖析（Profiling）、上游 Schema 变更漂移通知 |
| **资产目录与检索** | 底层表/字段/血缘/新鲜度/访问统计数据已落库；Data Studio 单源实时树 | 跨源跨库全局检索、面向分析师/业务方的独立只读表资产详情页、标签/收藏/热门排行 |
| **数据集成（SeaTunnel）** | SeaTunnel 同步设计待评审；执行层已通过 Docker Compose 实测（Doris 2.0.15 ↔ MySQL 8.0 / PostgreSQL 16，[报告](../reports/2026-11-30-seatunnel-batch-sync-demo.md)） | 平台后端/前端闭环落地（替换未验证的 DataX 与外部 Dinky 批导出） |
| **数据质量（DQC）** | 15 条平台治理与运维巡检规则（命名/注释/负责人/分层/孤儿表/数据量突增/Doris Tablet 与副本）+ 表新鲜度 | 表内业务数据质量校验（唯一性/非空率/值域/表间对账/自定义 SQL 断言）与调度强阻断熔断 |
| **数据血缘** | 表级 SQL 解析、任务血缘一致性检查、可视化血缘画布 | 变更影响分析报告、SeaTunnel 两头血缘贯通、跨引擎 SQL 方言补强、字段级血缘（远期） |
| **任务调度与运维** | 工作流版本 Diff/回滚、发布预检与审批、Dolphin 导入导出、Cron、补数 | 门户原生任务日志查看、单节点重跑/跳过/强停、统一告警中心、核心表 SLA 基线预警 |
| **数据建模与语义联动** | 业务域/数据域维护、分层标签（ODS/DWD/DWS/ADS）、命名规范校验 | 与 OntoFoundry 统一语义层（本体/术语/指标）的轻耦合协议联动、双向跳转与套件导航 |
| **安全与权限治理** | 数据源原生多角色权限中心、自动托管数据库登录、回读诊断、服务账号 Token、OAuth 登录、内置 MCP | 平台级功能权限（项目/空间 RBAC）、OAuth 按人问数闭环、平台关键操作审计日志 |

---

## 3. 分阶段演进路线

> 以下所有中大型事项启动前，均按 `AGENTS.md` 先在 `docs/design/` 与 `docs/plans/` 编写设计与实施计划。

### P0：补齐开源离线数仓完整闭环（最高优先级）

1. **SeaTunnel 数据集成（SeaTunnel Zeta）**
   - 落地 [SeaTunnel 同步设计](../design/2026-11-30-seatunnel-batch-sync-design.md)：引用门户数据源和已采集库表、表单与 YAML / JSON 编辑同一份同步定义（参照 DataWorks）、同步专用账号、Dolphin Environment 绑定、三种写入模式（追加 / Upsert / 按业务日期覆盖）、任务定义和日志里没有明文密码、自动写两头表级血缘（同时决定 DAG 边）；同一变更删除未验证的 DataX 分支。上线后把独立 Dinky 平台上的批作业重建为 SeaTunnel 节点；平台代码里从未使用的 Dinky 字段另行清理。
2. **资产目录与跨源全局检索**
   - 补齐「数据治理 → 数据地图」下延期的**资产目录**与**元数据检索**（见 [TODO.md](../TODO.md)）：支持按表名、字段名、注释、分层、业务域/数据域、负责人、数据源跨源检索，提供独立只读表资产详情页（聚合结构、统计、血缘、新鲜度、热度、样例数据），服务非研发角色；
   - 表的标签、收藏与热门排行（热度复用已落库的访问统计）。
3. **值班运维闭环（统一告警 + 门户日志/节点重跑）**
   - 建设统一告警通道（飞书 / 钉钉 / 企微 / Webhook），统一承接任务失败、质量告警、新鲜度超时、采集异常，以及采集时发现的上游源表结构变化；
   - 在执行监控中补齐门户原生日志查看、单节点重跑 / 跳过 / 强停与运行快照，减少跳转 DolphinScheduler 原生 UI；
   - 增加核心表/工作流轻量 SLA 基线预警。
4. **表内数据质量（DQC）与调度阻断**
   - 在现有治理巡检之上扩展表/字段级数据质量规则（非空率、主键唯一性、枚举/数值范围、上下游行数与金额对账、自定义 SQL 断言）；
   - 支持作为工作流质量关卡运行：**强规则失败阻断下游加工与 MySQL 出仓回写，弱规则触发告警**。

### P1：强化多底座治理与 AI-Native 差异化

5. **与 OntoFoundry 统一语义层的轻耦合联动（不重复造轮子）**
   - 业务术语（Glossary）、指标口径、本体对象与语义数据集统一由独立仓库 **OntoFoundry** 承接；OpenDataWorks 不再重复建设指标与术语目录；
   - 提供套件级可选入口（配置 OntoFoundry 地址后显示，共用 OAuth SSO），并在表资产详情页按 `db.table` 展示关联的语义对象/指标卡片（只读反查 + 一键跳转），同时向 OntoFoundry 暴露表的新鲜度、质量与血缘深链；
   - 配合 DataAgent 走「先查 OntoFoundry MCP 定口径 → 再调 OpenDataWorks MCP 按原生权限取数」的双 MCP 协同路径；
   - 套件一体感：统一登录后顶栏提供「数据开发 / 语义建模 / 智能问数」应用切换（未部署的模块自动隐藏）；Docker Compose 增加可选 `semantic` profile，一键拉起 OntoFoundry；
   - 带上下文问数：在表资产页（以及 OntoFoundry 的指标 / 对象页）点「问数」，带上当前表或指标唤起 DataAgent；
   - OntoFoundry 可选复用本平台已采集的表结构与数据源，避免同一批库在两边各配一次账号。
6. **Data Studio 前台展示与编辑收敛**
   - 落地本文 [前台展示与编辑边界](#前台展示与编辑边界)（启动前另写设计）：解耦平台业务元数据编辑与物理 DDL 编辑；将右侧引擎物理信息演进为后端驱动的通用只读 KV + 分区列表，为无可视化建表器的引擎提供「规范命名 + DDL 骨架生成到编辑器」。
7. **元数据剖析（Profiling）与变更影响分析**
   - 按需采集表字段的空值率、去重基数与采样分布，同时服务资产理解和 AI 问数；
   - 删表、改表结构或下线任务前提供下游影响清单（受影响表、任务与责任人）。
8. **平台级功能权限（RBAC）与 OAuth 按人问数**
   - 补齐门户用户与服务账号对工作流、任务、SeaTunnel 同步、数据源、元数据的平台级功能权限与操作审计（见 [TODO.md](../TODO.md#权限与数据源)）；
   - 落地 MCP OAuth 访问令牌模式，实现聊天问数按人隔离权限；
   - 打通门户数据源与 Dolphin 调度数据源的显式绑定，消除 SQL 节点双份选择。

### P2：按实际业务需求扩展，明确不盲目堆砌

- **多底座扩展（ClickHouse / OceanBase 等）**：有真实业务选型时按 L1 → L2 分级接入（基础 Adapter + SeaTunnel 连接器 + SQL 血缘/权限方言），不补 L3 可视化物理编辑器。
- **字段级血缘（Column-level Lineage）**：待表级血缘与影响分析稳定、且跨引擎 SQL 解析架构统一后再单独立项。
- **跨引擎 SQL 方言补强**：血缘解析与查询页语句切分对 PostgreSQL 等方言的已知问题（美元引号、大小写敏感标识符等，见 [TODO.md](../TODO.md#postgresql-数据源的后续支持)），在 PG 等成为数仓底座时再做。
- **保存定时采集范围**：当前自动采集按源全量、手动范围只对本次生效（见 [TODO.md](../TODO.md)），有需要时再设计范围与多采集器。

---

## 4. 明确不做的事项（反模式清单）

以下方向投入产出比低或与轻量离线数仓定位冲突，原则上不纳入路线图：

1. **不在本仓库重复建设重型正向建模或语义/本体/指标系统**：业务术语、指标口径、本体对象与语义映射统一由独立仓库 OntoFoundry 承接；OpenDataWorks 聚焦物理分层规范、血缘与物理资产目录，不做重型 ER 画图自动生成 ETL。
2. **不做实时流计算 / CDC 平台**；流计算与 Binlog CDC 交由独立 Flink 集群。
3. **不做重型多源 DBA 工单平台**（复杂线上业务库变更审批、慢 SQL 治理、跨引擎全量物理备份恢复）。
4. **不自研数据同步引擎或通用调度引擎**；执行层坚定复用 Apache SeaTunnel 与 Apache DolphinScheduler。
