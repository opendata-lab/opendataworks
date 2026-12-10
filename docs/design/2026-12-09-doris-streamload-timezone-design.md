# 批同步 Doris Sink Stream Load 时区透传设计

日期：2026-12-09
状态：设计确认，待实施
涉及：后端（`backend/core`）、运维文档（`deploy/README.md`）；无数据库迁移、无新增前端表单项或公共 API 变更。

关联文档：
- [实施计划](../plans/2026-12-09-doris-streamload-timezone-plan.md)
- [SeaTunnel 批同步设计](2026-11-30-seatunnel-batch-sync-design.md)
- [任务 9b/9c 验收报告](../reports/2026-12-01-seatunnel-batch-sync-verification.md)
- [待办清单](../TODO.md)

---

## 1. 现状与根因

任务 9b 验收（2026-12-07）在 Doris `2.0.15`（`@@global.time_zone = Etc/UTC`）、Dolphin Worker（`TZ = UTC`）、PostgreSQL `16` 环境下实测发现：

- PostgreSQL `TIMESTAMP` 直读直写 Doris `DATETIME` 无偏移（`2026-11-29 08:00:00` → `2026-11-29 08:00:00`）。
- PostgreSQL `TIMESTAMPTZ` 被 SeaTunnel `2.3.13` `connector-doris` 序列化为带偏移的 ISO-8601 字符串（如 `2026-11-29T08:00:00+00:00`）写入 Doris Stream Load 后，在 Doris 落库为 `2026-11-29 16:00:00`（偏移 +8 小时）。

### 源码与实测核实

1. **Doris 2.0 Stream Load 根因**（核对 Apache Doris `branch-2.0` `StreamLoadTask.java:74,375-377` 与 `TimeUtils.java:56`）：
   - `StreamLoadTask` 将默认 `timezone` 硬编码为 `TimeUtils.DEFAULT_TIME_ZONE`（`"Asia/Shanghai"`），不读取集群的 `@@global.time_zone`。
   - 仅当 HTTP 请求携带 `timezone` 头时，才执行 `TimeUtils.checkTimeZoneValidAndStandardize(request.getTimezone())` 覆盖该默认值。
   - 本机 Doris `2.0.15`（`@@global.time_zone = Etc/UTC`）实测确认：
     - 不传 `timezone` 头：`2026-11-29T08:00:00+00:00` 落库 `2026-11-29 16:00:00`；
     - 传 `timezone: Etc/UTC`：`2026-11-29T08:00:00+00:00` 与 `2026-11-29T16:00:00+08:00` 均正确落库 `2026-11-29 08:00:00`；无偏移本地时间字符串 `2026-11-29 08:00:00` 不受影响。
2. **SeaTunnel 2.3.13 `connector-doris` 透传机制**（核对 Apache SeaTunnel `2.3.13` `DorisSinkOptions.java`、`DorisSinkConfig.java`、`DorisStreamLoad.java`、`HttpPutBuilder.java`）：
   - `DorisSinkOptions.DORIS_SINK_CONFIG_PREFIX`（配置项 `doris.config`）以 `Map<String, String>` 读入，在 `DorisSinkConfig.parseStreamLoadProperties` 中将 key 转小写写入 `streamLoadProps`。
   - `DorisStreamLoad.startStreamLoad()` 调用 `HttpPutBuilder.addProperties(streamLoadProp)`，将每一项直接作为 Stream Load HTTP `PUT` 请求头发送。
   - 因此在渲染后的 HOCON `sink.Doris.doris.config` 中增加 `timezone = "<dorisTimeZone>"` 即可透传 `timezone` 请求头（注：SeaTunnel `2.3.13` 无 `sink.datetime-timezone` 配置项）。

---

## 2. 方案选型：目标 Doris 时区来源

对比两种可行来源：

| 方案 | 做法 | 优点 | 缺点 | 结论 |
| --- | --- | --- | --- | --- |
| **A. 发布/预览渲染时直读目标 Doris `@@global.time_zone`** | 在 `DorisConnectionService` 新增系统连接查询 `SELECT @@global.time_zone`，由 `WorkflowDeployService` 在预检/预览/部署阶段读取并缓存（复用 `PrecheckCacheScope`），传给 `SeaTunnelConfigRenderer` 渲染 `doris.config.timezone` | 单一事实来源，零手工配置，不会与集群实际时区漂移；无需 DB 迁移或前端数据源表单改动；现有所有 Doris 数据源升级即生效；发布预检本来已用系统元数据库连接目标 Doris 做物理表校验，不引入新的网络或账号前提 | 若运维日后在线修改 Doris `@@global.time_zone`，需重新发布受影响的工作流；若目标 Doris 不可达则发布预检本就会阻断 | **采用** |
| B. 在 Doris 数据源新增手工配置项 | 在 `DorisAdapter` `connectionOptions` 中新增时区字段 | 渲染期不依赖数据库查询 | 选填时已有非 `Asia/Shanghai` 集群仍静默漂移，必填时破坏存量数据源；人工配置易与实际 Doris 漂移；需新增前后端校验与说明 | 不采用 |

### 关键前提验证（Doris 2.0.15 实测）

- **最小权限验证**：在本地 Doris `2.0.15` 创建无任何额外授权的新用户执行 `SELECT @@global.time_zone`，直接成功返回 `Etc/UTC`；不提升数据源元数据账号权限。
- **JDBC URL 模板兼容性**：仓库默认 `doris.jdbc.url-template` 携带 `serverTimezone=Asia/Shanghai`；使用该完整 URL 连接本地 `Etc/UTC` Doris 执行 `SELECT @@global.time_zone`，仍准确返回 `Etc/UTC`（不受客户端会话或驱动参数干扰）。
- **合法性**：Doris `SessionVariable.timeZone` 固定存储标准化后的时区 ID 或偏移量（`TimeUtils.getSystemTimeZone().getID()` 或经 `checkTimeZoneValidAndStandardize` 校验的值），不会返回 MySQL 式的 `"SYSTEM"` 字面量，可直接作为 Stream Load `timezone` 头传入。

---

## 3. 详细设计与接口变更

### 3.1 `DorisConnectionService`

新增系统查询方法（与 `tableExistsAsSystem` 同一边界）：

```java
public String queryDorisTimeZoneAsSystem(Long clusterId)
```

- 校验 `clusterId` 非空、数据源存在且归一化引擎类型为 `DORIS`。
- 使用 `getSystemConnection(cluster, null)` 执行 `SELECT @@global.time_zone`（`queryTimeout = 10s`）。
- 去除首尾空白；结果为空或 `SQLException` 时抛出带数据源名称的明确异常（绝不静默回退到猜测时区）。

### 3.2 `SeaTunnelConfigRenderer`

保持渲染器纯函数、无状态（不注入 JDBC/Mapper 依赖）：

- 新增重载方法：
  ```java
  public String render(
          Long taskId,
          BatchSyncConfigService.ResolvedBatchSyncConfig resolved,
          String targetDorisTimeZone)
  ```
- 保留 2 参 `render(taskId, resolved)` 委托给 `render(taskId, resolved, null)`：对 `DORIS -> MYSQL/POSTGRESQL`（非 Doris 目标）无需传时区；对 `MYSQL/POSTGRESQL -> DORIS` 若未传或传空白时区，直接抛出 `IllegalArgumentException("Doris 目标缺少目标库时区(timezone)")`，防止调用方遗漏导致静默回退。
- 校验 `targetDorisTimeZone`：拒绝 `${...}` / `$[...]` 调度参数占位符，拒绝 `\r` / `\n` 等控制字符（防止 HTTP 头注入或 HOCON 结构破坏）。
- 在 `appendDorisSink` 中输出：
  ```hocon
    doris.config {
      format = "json"
      read_json_by_line = "true"
      timezone = "<targetDorisTimeZone>"
    }
  ```

### 3.3 `WorkflowDeployService` 与 `WorkflowPublishService`

- **缓存复用**：扩展 `WorkflowDeployService.PrecheckCacheScope`（现有 `ThreadLocal` 缓存），在保留 `tableExists` 缓存的基础上增加 `dorisTimeZones`（`Map<Long, String>`，按 `targetCluster.getId()` 缓存）。
- **预览阶段复用**：`WorkflowPublishService.previewPublish` 打开 `PrecheckCacheScope`，使 `previewBatchSyncPayloads` 与随后 `precheckBatchSync` 共用同一份 `@@global.time_zone` 查询结果；`publish(deploy)` 已开启该 scope，预检、预览比对与实际部署全流程对同一目标 Doris 只查询一次 `@@global.time_zone`。
- **一致性**：`previewBatchSyncPayloads` 与 `prepareBatchSyncTasks`（`precheckBatchSync` / `deploy`）走同一 `resolveTargetDorisTimeZone` 逻辑，保证发布预览差异快照与实际下发到 Dolphin 的 `rawScript` 完全一致。
- **失败处理**：
  - 在 `prepareBatchSyncTasks` 中，仅当目标引擎为 `DORIS` 时查询时区；若该目标表物理存在性探测已因连接异常失败，则跳过重复建连查询时区以免重复触发连接超时；若查询时区失败，记入 `CODE_BATCH_SYNC_PRECHECK_ERROR` 阻断发布，并继续校验 `biz_date` 等其余预检项。
  - 在 `previewBatchSyncPayloads` 中维持既有捕获跳过语义，由紧随其后的 `precheckBatchSync` 汇报明确错误。

### 3.4 运维文档同步

更新 `deploy/README.md` 批同步 §4.2 `TZ` 时区说明：说明平台在发布时自动读取目标 Doris `@@global.time_zone` 并通过 `doris.config.timezone` 透传给 Stream Load；若日后调整 Doris 全局时区，需重新发布以该 Doris 为目标的批同步工作流。

---

## 4. 风险与边界

- **既有已发布工作流**：本改动上线后，已发布到 Dolphin 的历史入仓工作流在下次发布预览时会提示 `rawScript` 摘要变化（新增 `timezone` 配置），重新发布后即对齐。
- **Doris 集群修改 `@@global.time_zone`**：HOCON 为发布期静态渲染产物，修改 Doris 全局时区后需重新发布相关工作流。
- **本 PR 覆盖范围**：聚焦 Doris Sink Stream Load `timezone` 透传；不改变 MySQL/PG JDBC 源读取方式（Worker `TZ` 仍须与 Doris `time_zone` 一致以保证无偏移时间语义一致）。
