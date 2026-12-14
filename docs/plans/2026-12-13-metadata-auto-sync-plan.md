# 元数据自动采集执行计划

按[设计和六项验收](../design/2026-12-13-metadata-auto-sync-design.md)执行。

1. V69 修正唯一键和默认调度。修改 DorisClusterService、统计调度和 DorisMetadataSyncService，模拟清单新增、消失、重建、失权。
2. 接入 DataQueryService 和门户物理 DDL 事件，验证成功后刷新。增加可见性受限的单表接口和 Studio 刷新、缓存失效，测试允许和拒绝。
3. 检查血缘读取和任务关系。任务编辑提示失效引用，保存、发布重新匹配并测试。
4. 运行聚焦测试、排除 integration 的后端套件、前端测试和构建。协调者验证真实端到端时延和界面。
5. 部署时由 Flyway 执行迁移。异常时管理员关停自动采集，回退应用保留新索引与历史行，避免恢复旧唯一键与重名历史冲突。
