# 目录热度排序与字段剖析实施计划

2026-12-28 · [设计](../design/2026-12-28-catalog-heat-profiling-design.md)

## PR 与依赖

| PR | 可独立验收的范围 | 生产 / 测试 | 依赖 |
| --- | --- | ---: | --- |
| C1 目录热度 | 批量统计、筛选排序和目录 UI | 245 / 70 | 现有 V48 |
| C2 剖析接口 | 权限、SQL 预览、统计及取消 | 390 / 100 | 现有空间账号 |
| C3 剖析页签 | 表详情页签、选列、运行与结果 | 275 / 70 | C2 |

约 1,150 行，含测试，文档另计。C1 与 C2 相互独立。没有数据库迁移，不依赖操作审计、告警或同步向导。各 PR 更新 [权限与数据访问说明](../handbook/features/users-and-data-permissions.md)。

## 任务清单

1. **C1** 先在 `DorisAuditAccessSyncService` 跳过 `SHOW` 开头的语句（`DorisAuditAccessSyncServiceTest` 覆盖 `SHOW PARTITIONS` 不计数、`SELECT` 仍计数），合并后把待办对应条目移到已完成。后端 `PortalSearchController/PortalSearchService/PortalSearchDtos` 增加查询参数和本页统计。抽出 `DorisTableAccessService` 批读逻辑，共用 `TableAccessDailyMapper.xml` 原聚合。前端改 [portalSearch.js](../../frontend/src/api/portalSearch.js)、[DataCatalog.vue](../../frontend/src/views/discovery/DataCatalog.vue)、`router/spaceScope.js` 的目录参数保留逻辑。沿用 `TableResultRow.vue` 现有对象跳转和收藏语义。`PortalSearchServiceTest` 固定日期、模拟跨空间同表和两个来源，覆盖 30 日边界、零次、无覆盖、部分覆盖、同分、第二页最高热表、收藏与字段命中不在同一空间，检查批量调用次数。`DataCatalog.spec.js` 覆盖五种排序、树和下拉同步、后退和清空。
2. **C2** 在 `DataTableController` 增加四个端点，core 新增 `TableProfileService`、请求响应 DTO、列统计器。给 `DatasourceSubjectAccessService` 增加明确的当前空间 VIEWER 连接入口，复用 `DorisConnectionService` 分区结果读取。预览和运行只走一套生成器。实现时用宽文本夹具核定内存预算并写明上限。`TableProfileServiceTest` 用模拟 JDBC 检查实际选择的账号、字段与分区引用、最多 10,000 行、预览不读数据、断连和超时释放、跨用户及跨空间取消无效。`TableProfileStatsTest` 覆盖下表数值、精度、同频、空串、全 NULL、日期和唯一值。
3. **C3** 改 `api/table.js`、`views/TableDetail.vue`，新增 `views/TableProfile.vue`。复用表详情路由的明确空间和表 ID。`TableDetail.spec.js` 回归收藏、质量、备份、血缘、任务和编辑入口。`TableProfile.spec.js` 校验搜索过滤不清掉选择，选满五列、禁用列、查看 SQL、空分区、取消、重试、切表和旧响应。确认页面不把返回值放进持久化 store。

## 端到端与检查

| 用例锚点 | 本地入口、输入和预期 | 负责 |
| --- | --- | --- |
| 目1 分析师每天找表 | 准备约千张目录表，业务域内含已知读 3 写 2、零次、未采集源和无权高频表。`/catalog` 筛域后降序为 5、0、未知，升序为 0、5、未知。无权项不计数。翻页、只看收藏、点详情核对同一表次数 | C1 |
| 目2 开发每天看 1–3 列 | 表详情选择 100 行分区的 status，10 个 NULL、60 个 A、30 个 B。查看 SQL 后运行，显示 100 行、空值率 10%、去重 2、A 60、B 30。加入金额、日期列核对同一样本的统计 | C2、C3 |
| 目3 开发每周看大表 | Doris 中准备 10,001 行唯一 ID 和一列仅开发账号可读的字段。页面显示“样本 10,000 行”、样本内去重 10,000，受限列禁选。对预览和运行伪造该列、跨表列、6 列、其他空间及非法分区都拒绝。慢查询点取消，确认数据库执行终止且无迟到结果 | C2、C3 |

实施时从根按 PR 运行 `backend/mvnw -o -f backend/pom.xml -pl core,api -am -Dtest=PortalSearchServiceTest,TableProfileServiceTest,TableProfileStatsTest -Dsurefire.failIfNoSpecifiedTests=false test`，只选已涉及的类。前端从根加载 nvm，`nvm use` 成功后运行 `npm --prefix frontend test -- DataCatalog TableDetail TableProfile --cache=false` 对应子集。启动本地应用、MySQL、Doris 和前端，核对实际分区语法、VIEWER 身份、取消效果与响应，检查门户查询历史、日志和浏览器存储无样本值。每个锚点在 PR 报通过、失败或未跑，模拟 JDBC 不能替代 Doris 验证。

## 发布与撤回

应用和前端按依赖配套发布，不涉及部署参数或后台任务。目录可单独撤回 C1。剖析先移除 C3 页签、取消在途查询，再撤回 C2 接口和只读入口，保留原枚举接口、权限及访问日汇总。没有剖析数据要清理。
