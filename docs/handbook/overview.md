# 产品概览

OpenDataWorks 是一个统一的数据资产门户，聚合了数据表建模、任务编排、血缘可视化与执行治理能力。GitHub 仓库、镜像命名均沿用 `opendataworks`，确保生态统一。

## 愿景与价值

- **统一资产视角**：让表、任务、血缘、执行状态在一个界面中被创建、被引用和被追踪。
- **降低调度门槛**：用表驱动任务定义，通过 Portal 一键下发到 DolphinScheduler。
- **治理即服务**：表质量规则、清理候选、集群健康、领域划分，减少重复劳动并保留审计线索。
- **开箱即用**：提供数据库脚本、Docker Compose、站点文档与演示数据，开发者 30 分钟即可完成端到端验证。

## 角色画像

| 角色 | 关心点 | 对应能力 |
| --- | --- | --- |
| 数据开发 | 表/字段规范、SQL 模板、任务生命周期 | 表管理、任务建模、代码片段库 |
| 调度/运维 | 稳定部署、容器镜像、监控告警 | Docker Compose、systemd、健康检查、日志目录 |
| 数据治理/质量 | 质量规则结果、清理候选、执行回溯 | 表质量规则与检查节点、执行日志、血缘视图 |
| 管理者/产品 | 路线图、交付物、价值指标 | 阶段性目标、功能矩阵、质量报告 |

## 版本节奏

| 阶段 | 交付能力 | 主要内容 |
| --- | --- | --- |
| **Phase 1 (当前)** | 批任务统一管理 | 数据表/字段/任务建模、DolphinScheduler 集成、血缘图、执行监控、基础巡检 |
| **Phase 2** | 调度与治理扩展 | 血缘自动生成、任务策略增强、数据质量监控、Cron 可视化 |
| **Phase 3** | 治理与协作 | RBAC、多租户、审批流、告警中心、指标看板、AI SQL 辅助 |

## 术语对齐

| 概念 | 说明 | 备注 |
| --- | --- | --- |
| **数据门户 (Portal)** | Spring Boot + Vue3 主应用，保存所有表/任务元数据 | repo: `opendataworks` |
| **DolphinScheduler (OpenAPI)** | 调度引擎，由 Java 后端直接调用 OpenAPI 完成工作流管理 | 外部部署的 DolphinScheduler 集群 |
| **OpenDataWorks DB** | 统一数据库 `opendataworks`，默认账号 `opendataworks/opendataworks123` | Docker 部署时自动初始化数据库和用户；Flyway 首次启动自动建表；账号配置见 `deploy/.env.example` |
| **业务域** | 组织视角 (tech、crm、trade …) | 写入 `business_domain` 表 |
| **数据域** | 数据主题视角 (ops、user …) | 与业务域多对一关联 |
| **数据分层** | ODS/DWD/DIM/DWS/ADS | 决定命名、统计周期、指标粒度 |

## 快速进场指南

1. **了解故事线**：阅读本文件 + [architecture.md](architecture.md)。
2. **初始化数据库**：
   - **Docker 部署**：数据库和用户会自动创建，无需手动操作（见 [quick-start](../guide/start/quick-start.md)）
   - **手动部署**：在 MySQL 中创建 `opendataworks` 库和账号（参考 quick-start），后端启动时由 Flyway 自动建表
3. **启动服务**：按照 [development-guide.md](development-guide.md) 依次启动后端、前端（DolphinScheduler 需要单独部署或指向现有集群）。
4. **加载演示案例**：打开前端直接体验表-任务-血缘的全链条；当前默认启用匿名访问，无需单独登录。
5. **扩展/定制**：参考 [operations-guide.md](operations-guide.md) 建立自己的部署方式，再查看 [features](features/) 下的专题文档做二次开发。
