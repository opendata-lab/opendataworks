# MCP 任务与表可见性实施计划

按 [设计](../design/2026-12-22-mcp-table-visibility-design.md) 验证 U6 销售助手每天编辑任务的场景，并保留 U1/U2 只读助手行为。

1. 在 `DataTaskService` 对 MCP 任务创建及部分更新写入的血缘表做可见性检查，覆盖 A1。
2. 在 `TaskLineageConsistencyChecker` 的主体请求中复用可见表匹配，测试发布预检、严格保存和门户分析，覆盖 A2。
3. 在 `BatchSyncConfigService` 校验可见性后解析表和字段，隐藏包含不可见表的存量配置，覆盖 A3。
4. 在 `DataTableQueryService` 按名查 DDL 时将不可见记录视为未匹配，覆盖 A4。
5. 更新权限手册和 Unreleased 记录。用 Maven Wrapper 离线运行定向测试及完整后端测试，报告 A1–A4、U1/U2 和系统路径的验证结果。

沿用当前后端镜像交付方式。回退可还原本次代码与文档变更，数据库无需迁移。

## 验收（2026-12-22）

- 离线定向测试 224 个通过（A1–A4、U1/U2、系统路径）。
- 隔离环境实测（本分支镜像 + MySQL，销售与财务两个空间共用同一 MySQL 端点）：应用正常启动；U1/U2/U2b/U5 回归 20/20 通过；销售助手提升为 DEVELOPER 后，A1 创建与部分更新带财务表 ID 均被拒绝且未写入血缘，带本空间表 ID 正常保存；A2 SQL 引用财务表时严格保存按未匹配处理，返回中不含其表 ID；A4 不可见与不存在的表返回相同错误。
- 未实测：A3 SeaTunnel 只支持 MySQL/PostgreSQL 与 Doris 之间同步，环境中没有 Doris，只由单元测试覆盖。
