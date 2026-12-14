# 批量授权与「我的权限」页（#618）

## 已确认用例与验收

1. **数据源「成员」页批量授权**：在数据源「成员」页签一次选择多个平台用户／服务账号与一个或多个角色，点击一次提交。逐人执行、逐人显示结果，单人失败不影响其他人；每人保留各自独立数据库账号（首次授权沿用现有逻辑自动创建）。典型规模：5–10 人，每月数次。
   - 验收锚点：一次选中 3 个账号（其中 1 个已停用）授予角色 → 2 个成功，已停用账号显示失败原因（组件测试）。
2. **「我的权限」页**：右上角用户菜单进入「我的权限」页，展示当前用户的平台角色、各数据源已分配角色及个人数据库账号映射状态（正常／异常／未配置）。新增仅限本人访问的自查接口 `GET /v1/me/datasource-access`，只返回调用方自身数据，不返回其他用户、密码或管理连接信息。
   - 验收锚点：普通用户 alice 调用后看到其 PostgreSQL 只读角色且状态为正常；接口不接收任何 `id` 参数（后端测试 + 前端组件测试）。
3. **无权提示入口**：Data Studio 目录空态／搜索无结果及表详情「无权查看」页显示「查看我的权限 / 联系管理员」入口。
   - 验收锚点：表详情 `TableDetail` 在「无权查看」状态下渲染指向 `/my-access` 的「查看我的权限」链接与「联系管理员」提示（组件测试）。

不做：用户组、权限申请审批、在「我的权限」列出可访问的表。规模预计约 350–500 行含测试，超过约 700 行停下报告。

## 方案

### 1. 批量授权（前端逐人循环复用单成员授权接口）

后端 `PUT /v1/doris-clusters/{sourceId}/permissions/members/{type}/{subject}` 已持有同源串行锁并处理 revision 校验、停用账号拦截、自动建号与单人操作记录。批量场景每次仅 5–10 人，直接在前端 `usePermissionMembers` 中逐人顺序调用现有 `permissionsApi.assignMemberRoles` 更简单正确：

- 无需新增批量后端接口、DTO 或聚合错误协议，不改变现有单人授权并发与锁语义。
- 每个主体按当前 `overview.members` 取最新 `revision` 并追加所选角色（保留已有角色），互不阻塞：本地已知停用直接记为失败原因，服务端返回错误同样记入该主体结果，继续执行其余主体。
- 执行结束后统一刷新数据源概览（有失败时同步刷新授权记录），弹窗内保留逐人成功／失败列表。

### 2. 「我的权限」接口与页面

- 后端在 `SubjectAccessService` 增加 `selfAccess(Long userId)`，复用现有 `access(userId)` 数据源权限读取能力，并做严格白名单投影：
  - 仅输出当前用户的 `username`、`nickname`、`role`、`accountType` 及 `sources` 列表。
  - 每个数据源仅输出 `sourceId`、`clusterName`、`engine`、本人已分配角色（`id`、`name`、`template`，过滤掉未分配角色与原生角色名）及 `accountStatus`（`READY` 正常／`ERROR` 异常／`UNCONFIGURED` 未配置）。
  - 结合 `member.status`、`account.configured`、账号启用态与 `permissions.countUncertain` 判定 `accountStatus`，与查询侧 `DatasourceSubjectAccessService.require` 口径一致。
  - 绝不返回其他成员、未分配角色、密码、管理连接配置或原生授权 SQL。
- 新增 `MyAccessController`，暴露 `GET /v1/me/datasource-access`（无路径或查询 `id` 参数，仅从 `PrincipalContextHolder` 取当前登录用户，不加 `@RequireRole("admin")`）。
- 前端新增路由 `/my-access`（`MyAccessView.vue`，设置 `meta.refreshAuth = true`）与右上角用户菜单「我的权限」入口，按项目视觉规范以扁平的 `el-descriptions` + `el-table` 展示。

### 3. 无权提示入口

- `TableDetail.vue` 的 `无权查看` 空态补充 `<router-link to="/my-access">查看我的权限</router-link> / 联系管理员`。
- `DataStudioNew.vue` 目录树 `#empty` 插槽（覆盖无可见表与搜索无匹配结果）与 `GlobalTableSearch.vue` 空结果提示同样展示该入口（演示模式隐藏）。

无库表迁移、DataAgent 或部署配置变更。

[执行计划](../plans/2026-12-13-bulk-assign-my-access-plan.md)
