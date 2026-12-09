# 前端错误通知统一设计

## 背景与范围

门户主 API 的 Axios 拦截器在 HTTP 请求失败或 HTTP 200 信封的 `code !== 200` 时弹错。许多页面在捕获同一次失败后又弹一次。#562 给发布、预览和修复请求加了 `skipErrorMessage`，解决了这三条请求在工作流发布流程中的重复提示。列表、详情、执行、保存、切换调度器、删除、任务抽屉和补数仍有重复路径。基线为 `d23f80d7`，89 个直接调用 `ElMessage.error` 的 catch 中，71 个有重复路径，9 个处理本地或独立客户端错误，9 个已有跳过配置。[盘点明细](#附录盘点明细)

本次调整门户前端错误提示的归属。保留工作流预览中 `canPublish=false` 的业务结果处理、表单校验、页面状态恢复和登录跳转。DataAgent 的独立 Axios 客户端继续解析裸 JSON，门户侧的错误提示接入同一个展示入口。后端接口、数据与部署契约沿用现状。依据 `frontend/src/utils/request.js:31–67`、`frontend/src/api/nl2sql.js:1–42` 和工作流发布预览代码。

## 方案取舍

| 方案 | 取舍 |
| --- | --- |
| 全部交给拦截器 | 普通页面接入最省事。导出 Blob、权限切换时丢弃过期结果、查询结果面板这类场景仍需要调用端决定时机和位置。 |
| 每个特殊请求加 `skipErrorMessage` | #562 用它修复了发布链路里的重复提示。这个布尔值同时覆盖面板反馈、后台静默和页面弹错，漏加会重复，漏接会静默，两个位置还要一起查。 |
| 拦截器默认通知，调用端显式接管，共用通知入口 | 普通请求沿用兜底。只有确实需要局部展示的调用声明归属。同一个错误向外传播时，共用入口可以抑制重复提示。**推荐。** |

## 通知规则

一次请求失败有一个展示责任方。主 API 默认由拦截器显示一次 Element Plus toast。页面 catch 负责日志、清理、回滚和流程控制。调用点只有需要自己的展示时机、文案或容器时才设置请求配置。共享 API 有多个调用场景时，从调用点传配置。固定用途的 API 可以在封装里统一设置。

| 请求配置 | 行为 | 示例 |
| --- | --- | --- |
| 省略 `errorNotification` | 拦截器调用共享通知入口。 | 工作流列表、详情、发布/修复、执行、保存、删除、补数。 |
| `errorNotification: 'caller'` | 拦截器继续拒绝 Promise，调用端按当前状态调用共享通知入口。 | SQL 导出解读 Blob 后提示，任务删除保留较长显示时间，权限移除先判断数据源是否仍是当前选项。 |
| `errorNotification: 'silent'` | 无 toast。调用端保留行内反馈，或按原有容错静默处理。 | 登录探测、查询结果面板、分区加载失败、采集范围与任务 SQL 解析的行内错误、可缺省的字段分布。 |

受保护请求的 HTTP 401 优先走现有会话跳转，并禁止后续 catch 补弹。保留 `skipAuthRedirect` 和演示模式的现有判断。Axios 主动取消同样禁止补弹，超时照常报错。确认框的取消和关闭由交互代码先处理，避免把正常退出当作错误，也保留删除范围选择中 `cancel` 的业务含义。

## 实现接口

- 新增 `frontend/src/utils/errorNotification.js`，提供 `getErrorMessage(error, fallback)`、`notifyError(error, options?)` 及供拦截器使用的 `suppressErrorNotification(error)`。通过模块内 `WeakSet` 记录已展示或明确禁止 toast 的错误对象。每个请求失败保留该次失败的错误对象，传到外层也继续用原对象。两个独立请求报相同文案时各自计数，重试的新失败仍可提示。
- `getErrorMessage` 统一取非空的后端 `response.data.message`、错误自身消息和兜底。允许局部展示提供最终 `message`、`fallback` 和已有的 Element Plus 显示选项。异步解析 Blob 后把原错误对象与解析出的消息一起传入；独立 DataAgent 的 `detail` 解读留在其客户端。局部错误也由这个入口展示，可以保留剪贴板、文件读取和前端校验的专用提示。
- `request.js` 两个失败分支交给同一个通知决策。HTTP 错误保留 Axios 原有对象、`response`、`config`、错误码以及现有的后端消息写回行为。HTTP 200 里的业务失败生成一个 Error，传同一个给通知入口和拒绝分支。HTTP 状态与信封状态各自判断。成功继续解包 `res.data`，`rawResponse` 继续返回含头部的原响应。
- 迁移后移除旧的 `skipErrorMessage`、请求配置上的 `silent` 别名以及三个工作流 `getErrorMessage` 实现和调度表单的函数透传。普通请求优先展示后端原文，保留有助于操作的上下文和专用反馈。混合 catch 在确实需要兜住本地异常时可调用共享入口，已经由拦截器处理的对象会被跳过。
- 用 Vitest 静态守卫解析生产 JS 和 Vue 的脚本，约束 Element Plus 错误 toast 只从共享模块发出。覆盖 `ElMessage.error`、导入别名和 `ElMessage({ type: 'error' })`，成功、警告和 `ElMessageBox` 继续走原有渠道。静态检查约束调用入口，真实 Axios adapter 回归用例验证展示次数、静默和错误传播；前端 PR 检查按 2026-12-09 用户决定运行全部前端 Vitest 测试套件（包含上述静态守卫与回归用例）。

## 后端响应

统一通知无需修改后端信封。当前 `BusinessException` 由 HTTP 400 进入 Axios 拒绝分支，`Result.fail(message)` 的信封仍为 `code: 500`。例如 `WorkflowController.freshness` 直接返回 `Result.fail` 时由 HTTP 200 信封分支识别。只需把两个分支交给同一通知决策。在本次方案里，401 跳转依据真实 HTTP 状态，业务文案从信封消息读取。依据 `GlobalExceptionHandler.java:56–62`、`Result.java:35–46` 和 `WorkflowController.java:70–78`。

[实施计划](../plans/2026-12-09-frontend-error-notification-plan.md)

## 附录：盘点明细

基线为 `main` 提交 `d23f80d7`（合入 #562）。扫描生产 JS 和 Vue 的脚本中 catch 内的直接 `ElMessage.error` 调用，共 **89 处、30 个文件**，每个命中 catch 有一处直调，未命中直接在 Promise `.catch()` 回调内的调用。下列行号指向基线 `d23f80d7` 中的 toast 调用本身。四类互斥取数：**23 处直接重复 + 48 处用页面文案或展示配置形成的重复 + 9 处本地或独立客户端 + 9 处配置已跳过**。

另有 20 处直接调用在 catch 之外，其中 2 处在 `request.js:42、60`，18 处用于校验、成功信封中的业务拒绝等。行内文案、`ElMessage.warning`、成功提示、弹窗及通过其他函数间接展示的错误不计入 89。

### 直接重复后端错误（23 处，14 个文件）

页面再次提取或显示错误原文，包含只在缺文案时兜底的写法。混合 catch 只要同一个主 API 失败能到达此处，就按该 API 路径归类。

- `frontend/src/views/datastudio/CreateTableDrawer.vue` · 567
- `frontend/src/views/datastudio/composables/useCatalogTree.js` · 98、265
- `frontend/src/views/datastudio/composables/useMetadataGeneration.js` · 392
- `frontend/src/views/settings/AgentSettings.vue` · 93
- `frontend/src/views/settings/composables/permissions/usePermissionMembers.js` · 491、528
- `frontend/src/views/workflows/WorkflowBackfillDialog.vue` · 195
- `frontend/src/views/workflows/WorkflowCreateDrawer.vue` · 342
- `frontend/src/views/workflows/WorkflowDetail.vue` · 1336、1477、1885、2017
- `frontend/src/views/workflows/WorkflowList.vue` · 775
- `frontend/src/views/workflows/WorkflowTaskManager.vue` · 257
- `frontend/src/views/workflows/composables/useInlineFieldEditing.js` · 56、112、145
- `frontend/src/views/workflows/composables/useScheduleForm.js` · 288、323
- `frontend/src/views/workflows/composables/useVersionCompare.js` · 70
- `frontend/src/views/workflows/composables/useVersionMutations.js` · 68、107

### 页面自定文案或展示选项（48 处，18 个文件）

页面固定替换文案、给原文加操作前缀或自定显示时长。当前主 API 请求未关闭拦截器提示，正常报错路径仍会出现两条。实施时统一普通错误的文案来源，业务需要的局部展示显式接管。

- `frontend/src/components/TaskEditDrawer.vue` · 2012、2270
- `frontend/src/views/dashboard/Dashboard.vue` · 337
- `frontend/src/views/datastudio/composables/useCatalogTree.js` · 295、751
- `frontend/src/views/datastudio/composables/useTableActions.js` · 122、181
- `frontend/src/views/datastudio/composables/useTableMetaEditing.js` · 222、378
- `frontend/src/views/executions/ExecutionMonitor.vue` · 185
- `frontend/src/views/inspection/InspectionView.vue` · 675、688、710、728、757、808、831、870
- `frontend/src/views/lineage/LineageView.vue` · 562
- `frontend/src/views/settings/DolphinConfig.vue` · 305、385、408、425、438、454、475
- `frontend/src/views/settings/MetadataSync.vue` · 602、621、645、673
- `frontend/src/views/settings/MinioConfigManagement.vue` · 173、236、249、270
- `frontend/src/views/settings/components/SchemaBackupManager.vue` · 288、356、390、409、458
- `frontend/src/views/tasks/TaskTable.vue` · 482
- `frontend/src/views/workflows/WorkflowCreateDrawer.vue` · 225、302
- `frontend/src/views/workflows/WorkflowDetail.vue` · 1375、2047
- `frontend/src/views/workflows/WorkflowImportDialog.vue` · 401、559
- `frontend/src/views/workflows/WorkflowList.vue` · 313
- `frontend/src/views/workflows/WorkflowTaskManager.vue` · 148

### 前端错误或独立客户端（9 处，8 个文件）

包括复制、读文件、确认框、已由内层处理网络失败的外层 catch、独立 DataAgent 请求及本地生成流程异常。

- `frontend/src/views/datastudio/components/DataStudioResultGrid.vue` · 449、461
- `frontend/src/views/datastudio/composables/useCatalogTree.js` · 198
- `frontend/src/views/datastudio/composables/useMetadataGeneration.js` · 316
- `frontend/src/views/datastudio/composables/useTableActions.js` · 224
- `frontend/src/views/inspection/InspectionView.vue` · 779
- `frontend/src/views/settings/DataSourceManagement.vue` · 267
- `frontend/src/views/workflows/WorkflowDetail.vue` · 1979
- `frontend/src/views/workflows/WorkflowImportDialog.vue` · 446

### 已有 skipErrorMessage（9 处，3 个文件）

标出已有跳过配置的请求所到达的页面 catch。一个 catch 如果还处理本地异常，仍计在这一类。

- `frontend/src/views/datastudio/components/DataStudioExportDialog.vue` · 196
- `frontend/src/views/workflows/WorkflowDetail.vue` · 1803、1866、1927、1952
- `frontend/src/views/workflows/WorkflowList.vue` · 566、752、825、854
