# 调度账号与数据源统一（#591）实施计划

设计见[调度账号与数据源统一设计](../design/2026-12-17-scheduler-account-design.md)。一个 PR 完成。

## 任务

1. **迁移**（`backend/app/src/main/resources/db/migration`，V77）：`space_datasource` 加 `default_database`、`dolphin_datasource_id`、`dolphin_sync_status`、`dolphin_sync_error`；`data_task` 加 `space_datasource_id`；为每个空间数据源复制 DEVELOPER 行为 SCHEDULER；建一次性标记表 `scheduler_account_migration`（单行）。
2. **账号**：`SpaceDatasourceService` 的 `ROLES` 加 `SCHEDULER`，请求必须含四个账号；`SpaceAccountGrants.roleLabel` 加「调度账号」，期望档位同开发；`CredentialKeyRotationRunner`、默认空间导入器（`SpaceDatasourceImportRunner`）同步写 SCHEDULER 行。
3. **同步**：新增 `DolphinDatasourceSyncService`（core），在保存提交后（事务事件）按设计同步，写回 id 和状态；`DolphinOpenApiClient` 补创建、更新、按名查找数据源。保存接口返回中带同步结果，列表视图带 `dolphinSyncStatus`、`dolphinSyncError`。
4. **任务**：`DataTask` 加 `spaceDatasourceId`；`DataTaskService` 保存 SQL 节点时校验必填与归属，服务端写 `datasourceName` / `datasourceType`；`WorkflowDeployService` 与 `DolphinRuntimeDefinitionService` 优先用 `space_datasource_id` 对应的 `dolphin_datasource_id`，未同步时报「数据源未同步到 Dolphin，请在数据源页重新保存」。
5. **迁移器**：`SchedulerAccountMigrationRunner`（ApplicationRunner，标记表保证一次）：同步全部空间数据源，再按设计匹配存量 SQL 任务，未匹配的 WARN 打印一次。
6. **MCP**：`odw_create_task` / `odw_update_task` 的 `datasourceName` 解释为本空间数据源名；更新 `tools.json` 说明、`odw-skills` 的技能与配方文档、`odw-skills/tests/test_mcp_contract.py`。
7. **前端**：`views/settings/DataSourceManagement.vue` 第四个账号「调度」（必填）与「调度未同步」标签；`components/TaskEditDrawer.vue`、`components/taskEditForm.js`、相关 API：SQL 节点单一数据源下拉（本空间数据源），去掉 Dolphin 数据源选择。
8. **文档**：手册 `docs/handbook/features/users-and-data-permissions.md`（调度账号一节）、`deploy/README.md`（升级说明：自动迁移、手动重新发布、日志中的未匹配任务）、`docs/TODO.md` 中 #591 条目移到已完成。

## 验证

- 单测：保存四个账号与必填校验；同步服务（创建、按 id 更新、按名找回、失败只记状态）；任务保存的归属校验；发布时未同步报错与用 `dolphin_datasource_id`；迁移器匹配规则（按表 cluster、单一同类型兜底、未匹配只打印、只跑一次）；MCP 契约。
- 全量后端测试、前端测试与构建。
- 端到端（Claude 负责）：v1.9.0 升级到候选版本，Compose 部署 Dolphin，按用例 1–6 在页面操作，包括改密码后已上线流程下次运行成功、Dolphin 停机时保存标「调度未同步」且发布报错。

## 回退

恢复升级前门户库与旧镜像。平台在 Dolphin 中建的 `odw_s*` 数据源保留，不影响旧版本（旧版本按名称引用手工数据源）。
