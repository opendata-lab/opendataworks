# 批同步 Doris Sink Stream Load 时区透传实施计划

日期：2026-12-09
对应设计：[2026-12-09-doris-streamload-timezone-design.md](../design/2026-12-09-doris-streamload-timezone-design.md)
分支：`fix/doris-streamload-timezone`

---

## 1. 改动范围与涉及文件

后端（`backend/core`）与文档（无 Flyway 迁移、无前端/API 变更）：

1. `backend/core/src/main/java/com/onedata/portal/service/DorisConnectionService.java`
   - 新增 `queryDorisTimeZoneAsSystem(Long clusterId)`，通过系统元数据库连接查询 `SELECT @@global.time_zone`。
2. `backend/core/src/main/java/com/onedata/portal/service/SeaTunnelConfigRenderer.java`
   - 新增 `render(Long taskId, ResolvedBatchSyncConfig resolved, String targetDorisTimeZone)` 重载，原 2 参方法委托传 `null`。
   - 对 Doris 目标强制校验 `targetDorisTimeZone` 非空、无调度参数占位符、无控制字符，并在 `doris.config` 中输出 `timezone = "<targetDorisTimeZone>"`。
3. `backend/core/src/main/java/com/onedata/portal/service/WorkflowDeployService.java`
   - 扩展 `PrecheckCacheScope` 同时缓存目标 Doris `clusterId -> timeZone`。
   - 在 `previewBatchSyncPayloads` 与 `prepareBatchSyncTasks` 中对 Doris 目标解析时区并传入 `seaTunnelConfigRenderer.render(...)`；目标物理表存在性探测已连接失败时避免重复建连，时区查询失败记入阻断预检错误。
4. `backend/core/src/main/java/com/onedata/portal/service/WorkflowPublishService.java`
   - 在 `previewPublish` 中打开 `PrecheckCacheScope`，让 `previewBatchSyncPayloads` 与 `precheckBatchSync` 复用同一份时区/表存在性缓存。
5. `deploy/README.md`
   - 更新 §4.2 关于 PostgreSQL `TIMESTAMPTZ` 与 Doris Stream Load `timezone` 的说明，补充修改 Doris 全局时区后需重发工作流的运维提示。
6. `docs/TODO.md`
   - PR 创建后将对应待办项移至「已完成」并附上 PR 链接。

---

## 2. 测试与验证计划

1. **渲染器单元测试（`SeaTunnelConfigRendererTest`）**：
   - 验证 `MySQL -> Doris`、`PostgreSQL -> Doris`（`append` / `overwrite`）均在 `doris.config` 中输出 `timezone = "<dorisTimeZone>"`（如 `Etc/UTC`、`Asia/Shanghai`、`+08:00`）。
   - 验证 Doris 目标缺少时区、空白时区、包含 `${...}`/`$[` 或换行/控制字符时拒绝渲染。
   - 验证 `Doris -> MySQL` / `Doris -> PostgreSQL` 不要求目标 Doris 时区，且输出不含 `doris.config`。
2. **部署与发布单测（`WorkflowDeployServiceTest`、`WorkflowPublishServiceTest`、`DorisConnectionServiceTest`）**：
   - 验证 `deploy`、`precheckBatchSync`、`previewBatchSyncPayloads` 均读取并传递目标 Doris 时区，渲染出的 `rawScript` 含 `timezone = "..."`。
   - 验证同一 `publish(deploy)` 与 `previewPublish` 作用域内对同一目标 Doris 只查询一次 `@@global.time_zone`。
   - 验证读取目标 Doris 时区失败时，预检/部署明确报错并阻断发布，且目标表存在性探测已连接失败时不重复触发时区查询。
   - 验证 `DorisConnectionService.queryDorisTimeZoneAsSystem` 校验非 Doris 源拒绝及 SQL 查询路径。
3. **全量后端测试**：
   - 执行 `backend/mvnw -f backend/pom.xml -o -pl core,api,mcp-server -am test` 确保全模块绿灯。
4. **本地真实 Doris `2.0.15` 核验（使用独立临时库 `odw_tz_*`，验证后立即删除，不改全局配置）**：
   - 验证 `DorisConnectionService.queryDorisTimeZoneAsSystem` 逻辑与 `SELECT @@global.time_zone` 对本地 `Etc/UTC` Doris（含无额外权限账号与仓库默认 `url-template`）均返回 `Etc/UTC`。
   - 验证 Stream Load HTTP 请求不带 `timezone` 头与携带 `timezone: Etc/UTC` 时对 `+00:00` / `+08:00` 及无偏移时间字符串的落库结果。
   - 若本地未具备 SeaTunnel + PostgreSQL 端到端执行环境，在结果中明确记录合并后综合验收待覆盖的完整 `PG TIMESTAMPTZ -> SeaTunnel 2.3.13 -> Doris 2.0.15` 回归项。

---

## 3. 上线与回退

- **上线**：无数据库迁移、无配置项变更；升级后端后，重新发布以 Doris 为目标的批同步工作流即可生效。
- **回退**：直接回退镜像或本 PR 提交并重新发布对应工作流即可恢复原 HOCON，无持久化数据结构变化。
