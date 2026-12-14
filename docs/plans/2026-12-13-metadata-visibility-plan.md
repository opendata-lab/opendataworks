# 平台表元数据可见性执行计划

按[设计与四项验收用例](../design/2026-12-13-metadata-visibility-design.md)执行。

1. 在 DataTableService 和 DataTableQueryService 中复用托管账号权限，先过滤再分页，保护字段、血缘与 MCP 读写。保留内部 getById、listFields 和后台解析调用。
2. 在 DataTableController、版本、血缘、仪表盘和 SQL 选表入口校验。过滤巡检和工作流新鲜度中的表，TaskEditDrawer 单独处理每个选项的 403，不动同步服务和迁移。
3. 用 MockMvc 和模拟的数据源权限验证四项用例，补充 MCP 和间接入口检查。执行聚焦测试、后端非 integration 套件（临时 MySQL）、前端测试和构建。协调者负责端到端验证。
4. 随后端一次发布，无配置或数据变更。回退使用上一版后端，届时目录将恢复原可见范围。
