# 数据源与计算源表单重构 · 计划

设计：[2026-12-23-datasource-forms-design.md](../design/2026-12-23-datasource-forms-design.md)。

## 改动

- **后端**
  - `DorisCluster.boundSpaceCount`：只读，不落库。
  - `DorisClusterMapper.countBoundSpaces`。
  - `ComputeSourceService.testDraft` 和 `describe` 里填绑定空间数。
  - `ComputeSourceController`：`POST /test-draft`。
  - `DorisClusterService.describe(SpaceDatasource)`：继承计算源的 `feHttpPort`。
  - `SpaceDatasourceService`：
    - 保存时去掉空的同步用户名，非空的去掉首尾空格；
    - `accountSql(spaceId, type, AccountSqlRequest)`：校验库名和前缀，每个库生成 GRANT，带回的密码保持不变。
  - `SpaceDatasourceController`：account-sql 改成收请求体。
- **前端**
  - `DataSourceManagement.vue`：弹窗改成抽屉，按类型过滤字段，加批同步折叠、同一账号填充、建号脚本弹窗、计算源锁定和测试查询连接、绑定空间列。
  - `api/doris.js`：`accountSql(body)`、`testDraft`。

## 验证

- 后端单测：
  - `DorisClusterServiceTest`：继承 HTTP 端口但不继承同步用户名；
  - `SpaceDatasourceServiceTest`：建号脚本的多库 GRANT 和密码保持，非法库名和前缀被拒，空同步用户名不保存；
  - `ComputeSourceServiceTest`：草稿测试，含沿用已存密码和连接失败；绑定空间数。
- 前端单测 `DataSourceManagement.spec.js`：
  - 各类型显示哪些字段；
  - 批同步折叠、同步用户名、密码变量；
  - 计算源锁定和测试查询连接；
  - 同一账号填充、建号脚本覆盖确认和剪贴板兜底。
- 全量 vitest、`npm run build`、后端 core/api 单测。
- 用本地 Doris 2.0.15 和空库后端跑真实页面：新增计算源 → 测试查询连接 → 新增空间 Doris 数据源 → 建号脚本 → 保存。

## 回退

回退这个 PR 即可，没有表结构变更。
