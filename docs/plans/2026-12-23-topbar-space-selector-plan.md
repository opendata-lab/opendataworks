# 顶栏统一空间选择器 · 计划

设计：[2026-12-23-topbar-space-selector-design.md](../design/2026-12-23-topbar-space-selector-design.md)。只改前端。

## 改动

- `router/spaceScope.js`（新增）：汇总页的 `read` / `write`，以及判断「空间设置」路由的函数。
- `views/Layout.vue`：顶栏选择器分单空间、汇总、空间设置三种模式，各自的选项、选中值和切换逻辑。
- `stores/spaces.js`：新增 `adminSpaces`、`adminSelected`。
- 去掉页内空间选择器：`ConfigurationManagement.vue`、`OpsOverview.vue`、`RunsPanel.vue`、`DataCatalog.vue`、`SearchResults.vue`、`MessageCenter.vue`、`PendingList.vue`。

## 验证

- vitest：
  - `Layout.navigation.spec.js`：三种模式下的可见性和选项；各汇总页切换时改写的 query；
  - 更新 OpsOverview、SearchResults、ConfigurationManagement、PendingList 的用例。
- `npm run build`。
- 用本地验收后端跑真实页面：6 个汇总页都有「全部空间」；空间设置只列可管理空间；计算源页不显示选择器；在运行记录选「全部空间」后 URL 变成 `scope=all`。

## 回退

回退这个 PR 即可，没有数据或接口变更。
