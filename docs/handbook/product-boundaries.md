# 产品边界与设计约束

最后更新：2026-12-24。从[路线图](roadmap.md)拆出，记录做设计时要遵守的边界：与配套仓库的分工、多引擎能力分级、Data Studio 前台编辑边界和明确不做的事项。路线图只写对用户可见的规划。

## 与 OntoFoundry、DataAgent 的三件套边界

参考 Microsoft Fabric（OneLake + Fabric IQ + Data Agent）与 Palantir（Pipeline Builder + Ontology + AIP）的分层实践，三个独立仓库各守唯一真相、通过 **MCP + 统一 OAuth SSO** 协同，**不做代码层面强行合并**：

| 仓库 / 子产品 | 职责定位（唯一真相来源） | 面向人群 |
| --- | --- | --- |
| **OpenDataWorks**（本仓库） | **物理数据与工程底座**：多源连接与空间数据源账号、SeaTunnel 批同步、Dolphin 调度、血缘、DQC 质量、物理资产目录、受控只读查数 MCP | 数仓开发 / 运维 / DBA |
| **OntoFoundry**（独立仓库） | **统一语义层**：业务本体（对象/属性/关系/Action）、业务术语（Glossary）、指标口径、语义数据集与物理表映射、语义版本发布与语义 MCP | 业务架构师 / 数据产品 / 分析师 |
| **DataAgent（opendataagent）**（独立仓库） | **智能体编排与交互层**：无状态编排，问数期先查 OntoFoundry MCP 锁定口径与目标表，再调 OpenDataWorks MCP 按空间角色取数 | 业务方 / 管理层 / 运营 |

## 核心边界（做什么 / 不做什么）

- **正交拆分「引擎类型」与「平台角色」**：通过 `DatasourceAdapter` 与 `capabilities` 兼容多引擎，但在产品语义上明确区分 **数仓底座（Warehouse Engine）** 与 **外围业务源（External Source / Sink）**。
- **能力三层分级（L1 / L2 / L3）**：
  - **L1（所有数据源）**：连接测试、元数据采集、受控查询、AI 问数（MCP）、批同步（SeaTunnel）Source / Sink、空间数据源访问账号（管理员 / 开发 / 只读，现支持 Doris / MySQL / PostgreSQL）。批同步首发组合为 MySQL / PG ↔ Doris，数据源需配置同步专用账号。
  - **L2（数仓底座引擎）**：DolphinScheduler 离线 SQL 调度、SQL 血缘解析、表级质量规则与检查节点（现支持 Doris / MySQL）。
  - **L3（仅保留主力底座 Doris 已有实现）**：可视化物理属性编辑、集群健康、审计日志接入、数据备份与恢复；**不向新引擎横向复制**。
- **前台编辑边界**：见下文[前台展示与编辑边界](#前台展示与编辑边界)。
- **不做实时流计算与 CDC**：实时 CDC 与复杂流处理交由独立 Flink 集群；本平台保持 DolphinScheduler 单调度内核，批同步由 SeaTunnel（Zeta Local 起步）承接。

## 前台展示与编辑边界

针对 Data Studio 右侧面板（`DataStudioRightPanel.vue` / `DataStudioRightPanelDoris.vue` / `CreateTableDrawer.vue`）的引擎耦合，约定：

1. **新引擎不做可视化物理表编辑器**：不为 PostgreSQL、ClickHouse、OceanBase 等写可视化建表 / 改表表单或 `TableEngineHandler`。建表改表以 Data Studio 的 SQL DDL 为准，平台最多提供「按命名规范生成表名和 DDL 骨架到编辑器」。
2. **业务元数据编辑与物理结构变更分开**：分层、业务域、数据域、负责人、业务口径、智能元数据是平台元数据，和引擎无关，所有已采集表都能编辑，只写平台库；表名、注释、字段、分桶、副本是数据库 DDL，不和业务元数据放在同一次保存里。
3. **引擎物理信息改为后端数据驱动的只读展示**：保留 DDL Tab（`SHOW CREATE TABLE`）；「引擎属性」区由 Adapter 返回通用的「名称-值」列表和分区列表，前端不再按引擎分支，也不再新增引擎专属组件。
4. **现有 Doris 能力不删**：Doris 物理编辑、建表抽屉、集群健康继续可用，但不向新引擎复制。

## 明确不做的事项（反模式清单）

以下方向投入产出比低或与轻量离线数仓定位冲突，原则上不纳入路线图：

1. **不在本仓库重复建设重型正向建模或语义/本体/指标系统**：业务术语、指标口径、本体对象与语义映射统一由独立仓库 OntoFoundry 承接；OpenDataWorks 聚焦物理分层规范、血缘与物理资产目录，不做重型 ER 画图自动生成 ETL。
2. **不做实时流计算 / CDC 平台**；流计算与 Binlog CDC 交由独立 Flink 集群。
3. **不做重型多源 DBA 工单平台**（复杂线上业务库变更审批、慢 SQL 治理、跨引擎全量物理备份恢复；平台只做 Doris 表级备份与恢复）。
4. **不自研数据同步引擎或通用调度引擎**；执行层坚定复用 Apache SeaTunnel 与 Apache DolphinScheduler。
