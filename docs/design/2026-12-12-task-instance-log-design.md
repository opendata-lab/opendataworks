# 门户内查看任务实例日志 设计

日期：2026-12-12 · Issue：[#586](https://github.com/opendata-lab/opendataworks/issues/586) · 计划：[2026-12-12-task-instance-log-plan.md](../plans/2026-12-12-task-instance-log-plan.md)

## 使用场景与测试锚点（2026-12-12 用户确认）

| # | 场景 | 测试锚点 |
|---|---|---|
| 1 | 值班开发每天几次，在内网的执行监控里展开失败的工作流实例，点任务的「日志」，直接看到报错 | 端到端：在 Compose 部署的 Dolphin 3.2.2 上跑一个 SQL 错误的工作流，门户日志弹窗里显示的报错和 Dolphin 界面一致 |
| 2 | 批同步日志可能上万行，分段加载 | 单测：分段参数正确传给 Dolphin，`hasMore` 和 `nextSkipLineNum` 计算正确；端到端：长日志能翻到末尾 |
| 3 | 任务运行中可以看已输出的日志，手动刷新拿新内容 | 端到端：运行中的任务点刷新后行数增加 |
| 4 | 权限和执行监控一致：登录用户都能看 | 单测：未登录访问日志接口返回 401 |

不做的事：不做实时推送，不做搜索和下载，不做重跑和强停（#587），平台不保存日志，不做脱敏。

规模估计：后端约 +150 行，前端约 +150 行（都含测试）。超过约 600 行时先停下来报告。

## 现状

- 执行监控（`ExecutionMonitor.vue`）和工作流详情（`WorkflowDetail.vue`）共用 `components/WorkflowInstanceTable.vue`。展开实例行时调用 `GET /v1/executions/workflows/{workflowId}/instances/{instanceId}/tasks`，按需加载任务实例，返回的 `WorkflowTaskInstanceExecution` 带有 `taskInstanceId`。
- `WorkflowExecutionMonitorService.listTaskInstances` 通过工作流的 `dolphinConfigId` 找到 Dolphin 配置，调用 `DolphinSchedulerService.listTaskInstances`，最终由 `DolphinOpenApiClient.listTaskInstances` 请求 `/projects/{projectCode}/task-instances`。
- `DolphinOpenApiClient` 还没有读日志的方法。

## Dolphin 3.2.2 日志接口（已核对源码 `LoggerController`、`LoggerServiceImpl`，tag 3.2.2）

- `GET /log/{projectCode}/detail?taskInstanceId=&skipLineNum=&limit=`，返回 `Result<String>`，`data` 就是日志文本。
- `skipLineNum == 0` 时，Dolphin 会在正文前面加一行头：`[LOG-PATH]: <path>, [HOST]:  <host><换行>`。
- 正文由 API 通过 RPC 从 worker 读取。任务没有派发、`logPath` 为空时返回错误（`QUERY_TASK_INSTANCE_LOG_ERROR`）。

## 方案

### 后端

新增接口，和任务列表接口放在同一个控制器：

```
GET /v1/executions/workflows/{workflowId}/task-instances/{taskInstanceId}/log?skipLineNum=0&limit=1000
→ Result<TaskInstanceLogChunk>
TaskInstanceLogChunk { String content; int nextSkipLineNum; boolean hasMore; }
```

- 用 `workflowId` 定位 Dolphin 配置和 projectCode，做法和 `listTaskInstances` 相同。工作流不存在或还没部署时，报错文案和现有接口保持一致。
- `DolphinOpenApiClient.getTaskInstanceLog(config, projectCode, taskInstanceId, skipLineNum, limit)`：调用上面的 Dolphin 接口，返回 `data` 文本，null 当作空串。
- 行数计算放在服务层：把返回文本按 `\r?\n` 统计行数，`skipLineNum == 0` 时减去头部那一行，得到本段正文行数 `n`。然后 `nextSkipLineNum = skipLineNum + n`，`hasMore = n > 0`。不能用 `n >= limit` 判断：Dolphin 的 `LogUtils.rollViewLogLines` 在一段累计约 64 KB 时就停止，返回的行数可能少于 limit，日志却还没读完。只有返回 0 行才表示到了末尾，代价是读到末尾时要多请求一次。
- 参数校验：`skipLineNum >= 0`；`limit` 默认 1000，最大 5000，超出时截到 5000。
- 不保存日志，也不缓存。

### 前端

- 在 `WorkflowInstanceTable.vue` 展开后的任务子表里加一列「操作」，放「日志」按钮；`taskInstanceId` 为空时不显示。
- 新组件 `TaskInstanceLogDialog.vue`：
  - 用 `el-dialog` 加等宽 `<pre>`，标题显示任务名称和状态。
  - 打开时用 `skipLineNum=0` 请求一次。
  - `hasMore` 为 true 时底部显示「加载更多」，用 `nextSkipLineNum` 继续请求并追加内容。
  - 「刷新」按钮从当前的 `nextSkipLineNum` 继续请求并追加，所以运行中的任务能拿到新输出（场景 3），已结束的任务刷新时没有新内容。
  - 请求失败时在弹窗里显示后端返回的错误。
- 在 `api/execution.js` 新增 `getTaskInstanceLog(workflowId, taskInstanceId, params)`。
- 执行监控和工作流详情都使用这个表格组件，所以两处同时获得这个功能。

### 权限

接口位于 `/v1/**` 下，沿用现有登录拦截，不额外加权限判断（场景 4）。

## 取舍

- 不校验 `taskInstanceId` 是否属于 URL 里的工作流实例：可见范围和执行监控一致，校验要多一次 Dolphin 调用，没有对应的使用场景。
- 行数由后端计算，前端只用 `nextSkipLineNum` 和 `hasMore`，Dolphin 头部行的特殊处理只出现在一个地方。
- 没有用 `/log/detail`（不带 projectCode），因为平台的其他调用都按项目走。
