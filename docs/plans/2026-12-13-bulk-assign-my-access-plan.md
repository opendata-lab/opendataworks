# 批量授权与「我的权限」页执行计划（#618）

[设计与验收用例](../design/2026-12-13-bulk-assign-my-access-design.md)

1. **后端自查接口与测试**：在 `SubjectAccessService` 新增 `selfAccess(Long userId)`，新增 `MyAccessController`（`GET /v1/me/datasource-access`，无 `id` 参数），补全 `SubjectAccessServiceTest` 与 `MyAccessControllerTest` 验证 alice 正常状态、异常／未配置状态及敏感字段过滤。
2. **前端「我的权限」与无权提示**：在 `usersApi` 增加 `myDatasourceAccess`，新增 `/my-access` 路由与 `MyAccessView.vue`，在 `Layout.vue` 右上角用户菜单添加入口，在 `TableDetail.vue`、`DataStudioNew.vue`、`GlobalTableSearch.vue` 补充「查看我的权限 / 联系管理员」链接。
3. **前端批量授权**：在 `usePermissionMembers.js` 增加逐人顺序批量授权逻辑，新增 `BulkAssignRolesDialog.vue`，在 `PermissionMembersPanel.vue` 与 `DatasourcePermissionCenter.vue` 接入「批量授权」按钮与弹窗。
4. **测试与构建验证**：
   - 前端：补充 `DatasourcePermissionCenter.spec.js`（选中 3 人含 1 停用）、`MyAccessView.spec.js`、`Layout.spec.js`、`TableDetail.spec.js`；切换 `.nvmrc` Node 后跑完整 Vitest 与 `vite build`。
   - 后端：先跑聚焦单测，最后起独立临时 MySQL 8 容器按 CI 口径跑全量非 `integration` 单元测试并清理容器。
5. **发布与回退**：前后端一同发布，无数据迁移；回退直接还原本次提交即可。
