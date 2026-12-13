# 跨数据源全局搜索实施计划

[设计及验收场景](../design/2026-12-13-global-search-design.md)

1. 在 DataTableMapper 查询元数据候选，DataTableQueryService 校验表和字段权限并合并结果，DataTableController 提供登录接口。用 DuckDB 执行生产 SQL，覆盖四种命中、排除项、主体隔离和 5,000 表 / 50,000 字段耗时。
2. 在 table.js 和 Layout.vue 接入全局搜索组件。用 Vitest 检查字段命中展示、筛选、两个路由和过期请求。
3. 运行后端非 integration 测试（临时 MySQL 8）、前端测试和构建。协调者在门户用两个不同授权的账号核对上述场景及端到端耗时。
4. 一起发布后端和前端。回退时恢复上一版镜像。无需迁移、DataAgent 或基础设施改动。
