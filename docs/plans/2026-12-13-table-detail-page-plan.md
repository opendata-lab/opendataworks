# 表详情页执行计划（#589）

[设计与验收用例](../design/2026-12-13-table-detail-page-design.md)

1. 在 DataTableController 和 DataTableQueryService 增加只读聚合与投影，给 DataTableService 的一跳血缘加可见性过滤入口。用模拟账号、元数据、新鲜度和审计统计验证响应及拒绝路径。
2. 在 table API、路由和 TableDetail 视图接入，补数据开发、血缘节点链接。用 Vitest 核对展示、导航和切表拒绝。
3. 跑针对性测试，再按 CI 用独立 MySQL 8 跑后端非 integration 套件。切换仓库 Node 后跑前端测试和构建。协调者负责真实账号、审计变化及两个入口的端到端复核。
4. 前后端一起发布。回退时还原本次前后端变更，无需迁移数据。
