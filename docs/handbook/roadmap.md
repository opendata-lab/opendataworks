# OpenDataWorks 路线图

最后更新：2026-12-24 · 当前版本：v2.3.0（[历次发布](https://github.com/opendata-lab/opendataworks/releases)）

OpenDataWorks 是面向离线数仓的一站式数据门户，服务两类需求：

- **数据开发**：面向数仓开发、运维和 DBA。数据怎么进来、怎么加工、按时跑完，出错能快速定位和恢复，质量有人兜底。
- **数据分析**：面向分析师、业务方和管理层。有哪些数据、哪张表能用、负责人是谁，并按所在空间的角色自己查数或用自然语言问数。

主线是：**业务源批入仓 → 数仓分层加工与调度 → 元数据、血缘与质量治理 → 结果批回写业务库 → 按空间权限查数与智能问数**。当前主力引擎为 Apache Doris，同时支持 MySQL 与 PostgreSQL 数据源。

本页列出已经交付的能力和接下来的计划。计划会根据用户反馈调整，不代表承诺的发布日期。已排期的事项链接到对应 Issue（标签 [`roadmap`](https://github.com/opendata-lab/opendataworks/issues?q=is%3Aissue+label%3Aroadmap)），可以在 Issue 里关注进展；还需要先明确使用场景的方向链接到 [Discussions](https://github.com/opendata-lab/opendataworks/discussions/categories/ideas)，欢迎在帖子里说说你的场景。每个版本的具体变化见 [CHANGELOG](../../CHANGELOG.md)。

**图例**：`[x]` 已交付（括号内为首个版本）· `[ ]` 计划中

---

## 数据开发

### 数据集成

- [x] SeaTunnel 批同步节点：MySQL / PostgreSQL ↔ Doris，追加、Upsert、按业务日期覆盖三种写入，表单与 YAML / JSON 编辑同一份定义（v1.8.0）
- [x] 批同步自动写入两头表级血缘，发布前预检，版本快照与运行态同步（v1.8.0）
- [ ] 同步节点只允许管理员创建和发布
- [ ] 多表同步作业与集群部署模式

### 开发与调度

- [x] 可视化工作流编排，深度集成 DolphinScheduler：发布预检、版本对比与回滚、补数、导入导出
- [x] 项目空间：工作流、任务和数据按空间隔离，成员分管理员、开发、只读（v2.0.0）
- [x] 工作流负责人，运行失败通知负责人（v2.1.0）
- [x] Data Studio：多数据源目录、SQL 编辑与执行、结果选区与「复制为」、长字段查看、结果导出（v1.8.0）
- [x] 门户数据源与调度数据源统一绑定，SQL 节点不再重复选择（v2.1.0，[#591](https://github.com/opendata-lab/opendataworks/issues/591)）

### 值班运维

- [x] 执行监控与工作流告警组绑定
- [x] 在门户内查看任务实例日志，无需跳转调度系统（v2.0.0，[#586](https://github.com/opendata-lab/opendataworks/issues/586)）
- [x] 失败节点重跑、整体重跑与强停（v2.0.0，[#587](https://github.com/opendata-lab/opendataworks/issues/587)）
- [x] 首页待处理、消息中心与运维概览（v2.1.0）
- [ ] 统一告警通道（飞书 / 钉钉 / 企业微信 / Webhook），承接质量、新鲜度、采集异常与上游表结构变化（[讨论 #595](https://github.com/opendata-lab/opendataworks/discussions/595)）
- [ ] 核心表与工作流的 SLA 基线预警（[讨论 #595](https://github.com/opendata-lab/opendataworks/discussions/595)）

### 数据质量

- [x] 表新鲜度监控
- [x] 表级质量规则：行数下限、新鲜度、自定义 SQL 断言（v2.2.0）
- [x] 质量关卡：发布工作流时在产出任务后插入检查节点，强规则失败阻断下游，弱规则触发告警（v2.2.0）
- [x] 数据总览清理候选（无人使用、已弃用仍被读取的表）与 Doris 集群健康（v2.2.0；取代原「巡检」）
- [x] 更多规则模板：行数波动、空值率、唯一性、取值范围（v2.2.0，[#647](https://github.com/opendata-lab/opendataworks/issues/647)）
- [x] 弱规则检查时机：产出任务成功后 / 每天定时，没跑起来的工作流也能通过定时新鲜度检查发现（v2.3.0）

### 数据血缘

- [x] 表级 SQL 血缘自动解析与交互式血缘图谱
- [x] 任务血缘一致性检查
- [ ] 变更影响分析：删表、改表结构、下线任务前列出受影响的下游表、任务与负责人（[#590](https://github.com/opendata-lab/opendataworks/issues/590)）
- [ ] 字段级血缘（远期）

---

## 数据分析

### 资产目录与检索

- [x] 多数据源元数据自动采集、差异比对与历史
- [x] AI 智能元数据：根据 DDL、SQL 和字段实测取值补全表与字段说明
- [x] 跨空间全局搜索：表、工作流、任务，按权限过滤（v2.0.0–v2.1.0，[#588](https://github.com/opendata-lab/opendataworks/issues/588)）
- [x] 数据目录：按数据源、数仓分层、业务域浏览（v2.1.0）
- [x] 只读表资产详情页：结构、负责人、血缘、新鲜度、质量与备份状态一页看全，可分享链接（v2.0.0，[#589](https://github.com/opendata-lab/opendataworks/issues/589)）
- [x] 收藏与最近访问（v2.1.0）
- [ ] 表的标签与热门排行（[讨论 #596](https://github.com/opendata-lab/opendataworks/discussions/596)）
- [ ] 字段剖析：空值率、去重基数与取值分布（[讨论 #599](https://github.com/opendata-lab/opendataworks/discussions/599)）

### 查数与智能问数

- [x] 空间数据源访问账号（Doris / MySQL / PostgreSQL）：每个空间按管理员、开发、只读三个账号查数，只读账号权限过宽时提示（v2.0.0）
- [x] 门户内嵌智能问数：配合 [OpenDataAgent](https://github.com/opendata-lab/opendataagent)，用自然语言生成 SQL、执行并展示图表
- [x] 内置 MCP 服务：查表、查血缘、只读查询、导出元数据，按空间权限执行，供外部智能体调用
- [ ] 按人授权的问数：在对话中完成 OAuth 授权，智能体以提问人本人的权限查数（[讨论 #597](https://github.com/opendata-lab/opendataworks/discussions/597)）

---

## 平台

- [x] 平台用户、服务账号与 OAuth / SSO 登录
- [x] Docker Compose 一键部署与离线部署包
- [x] 项目空间与空间角色（v2.0.0）
- [x] Doris 表的定期备份到 MinIO、按备份点恢复、回收站找回与过期清理（v2.2.0）
- [ ] 关键操作审计日志（[讨论 #598](https://github.com/opendata-lab/opendataworks/discussions/598)）
- [ ] 按需扩展更多数仓引擎（ClickHouse、OceanBase 等）

---

## 不在计划内

为了保持轻量、可落地，以下方向不纳入路线图：

- **实时流计算与 CDC**：交给独立的 Flink 集群。
- **自研同步引擎或调度引擎**：执行层复用 Apache SeaTunnel 与 Apache DolphinScheduler。
- **重型正向维度建模**（画 ER 图自动生成 ETL）：以分层规范、血缘和资产目录替代。
- **重型 DBA 工单平台**：线上业务库变更审批、慢 SQL 治理、跨引擎备份恢复（平台只做 Doris 表级备份与恢复）。

设计约束与多引擎能力分级见[产品边界与设计约束](product-boundaries.md)。

---

## 参与和反馈

- 对路线图和优先级的建议：在 [路线图 2026 讨论帖](https://github.com/opendata-lab/opendataworks/discussions/600) 回复。
- 新的功能想法：发到 [Discussions · Ideas](https://github.com/opendata-lab/opendataworks/discussions/categories/ideas)；确认要做的事项会转为 Issue。
- 缺陷报告：提交 [Issue](https://github.com/opendata-lab/opendataworks/issues)。
- 也可以在 [Slack 社区](https://opendataworkshq.slack.com/) 交流。
- 想参与开发：见[贡献指南](https://opendataworks.vercel.app/guide/contribution.html)。
