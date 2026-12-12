# 门户内查看任务实例日志 计划

设计：[2026-12-12-task-instance-log-design.md](../design/2026-12-12-task-instance-log-design.md) · Issue：[#586](https://github.com/opendata-lab/opendataworks/issues/586)

涉及：后端 `core`、`api` 模块，前端执行监控组件。不改数据库，不改部署。

## 任务

1. **Dolphin 客户端**：`backend/core/.../service/dolphin/DolphinOpenApiClient.java` 新增 `getTaskInstanceLog(DolphinConfig, long projectCode, long taskInstanceId, int skipLineNum, int limit)`，用 `getWithParams` 请求 `/log/{projectCode}/detail`，返回 `data` 文本，null 时返回空串。
2. **DTO**：`backend/core/.../dto/execution/TaskInstanceLogChunk.java`，字段为 `content`、`nextSkipLineNum`、`hasMore`。
3. **服务**：`DolphinSchedulerService` 增加按配置读取日志的薄封装（参照 `listTaskInstancesAtTarget` 取 projectCode）；`WorkflowExecutionMonitorService.getTaskInstanceLog(workflowId, taskInstanceId, skipLineNum, limit)` 负责工作流和部署状态校验（与 `listTaskInstances` 一致）、参数校验（skip ≥ 0，limit 默认 1000，最大 5000）和行数计算（skip 为 0 时扣掉 Dolphin 的头部行）。
4. **接口**：`TaskExecutionController` 新增 `GET /workflows/{workflowId}/task-instances/{taskInstanceId}/log`。
5. **前端 API**：`frontend/src/api/execution.js` 新增 `getTaskInstanceLog`。
6. **前端组件**：新建 `frontend/src/components/TaskInstanceLogDialog.vue`，在 `WorkflowInstanceTable.vue` 的任务子表加「操作」列和「日志」按钮。
7. **文档**：TODO 不需要改（#586 本身就是 Issue）；`docs/handbook/roadmap.md` 等 #582 合并后再勾选。

## 验证

| 锚点 | 方式 |
|---|---|
| 2 | 后端单测：客户端请求路径和参数；服务层在 skip=0（带头部行）和 skip>0 两种情况下，`nextSkipLineNum` 和 `hasMore` 的计算；limit 截断 |
| 4 | 控制器测试：未登录访问返回 401（参照现有控制器测试的做法） |
| 2/3 | 前端单测：打开弹窗请求 skip=0；有更多时「加载更多」使用 `nextSkipLineNum` 并追加内容；「刷新」从当前位置继续请求 |
| 1/2/3 | 端到端（协调者执行）：Compose 部署的 Dolphin 3.2.2，分别验证失败 SQL 任务、长日志任务和运行中任务 |

命令：
- `backend/mvnw -B -ntp -f backend/pom.xml -pl core,api -am test -Dtest='<新测试类>' -Dsurefire.failIfNoSpecifiedTests=false`，最后跑一次全量 `test -DexcludedGroups=integration`
- 前端先 `nvm use`，再跑 `npm --prefix frontend run test -- <新 spec>`，最后跑全量 `npm --prefix frontend run test` 和 `npm --prefix frontend run build`

## 上线与回退

纯新增接口和按钮，没有迁移。回退方式是 revert 这个 PR。
