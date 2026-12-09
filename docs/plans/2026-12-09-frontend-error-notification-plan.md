# 前端错误通知统一实施计划

按[设计](../design/2026-12-09-frontend-error-notification-design.md)一次提交完成请求层、调用点和验证。设计文档（含盘点明细附录）与本实施计划已分别放进 `docs/design/` 和 `docs/plans/`。涉及门户前端源码与前端 PR 检查。

## 实施顺序

1. 新增 `frontend/src/utils/errorNotification.js`，改造 `utils/request.js` 的两个失败分支。先固定 HTTP 状态、信封错误、取消、401 以及 `rawResponse` 的行为，用真实 Axios adapter 锁定。按原对象继续 reject，保证导出和权限逻辑仍可读取 HTTP 状态和响应内容。
2. 同一变更迁移全部旧配置。移除 `api/workflow.js` 发布、预览和元数据修复的静默开关，交回默认通知。将 `api/query.js` 的导出指定为 `caller`，在 `DataStudioExportDialog.vue` 用原错误对象和 `readBlobErrorMessage` 显示一次。查询分析、执行、停止，以及 `api/auth.js` 的选项/会话/登出、`api/doris.js` 的采集范围、`api/task.js` 的 SQL 解析、`api/table.js` 的字段分布、`DataStudioRightPanelDoris.vue` 的分区改为 `silent`。核对对外转发配置、调用者和对应断言，移除两个旧配置名。任务抽屉 `applyMatchedSuggestions` 的本地 `silent` 仍控制该函数自己的行为。
3. 根据[盘点明细](../design/2026-12-09-frontend-error-notification-design.md#附录盘点明细)迁移所有直接 catch toast。工作流先覆盖 `WorkflowList.vue`、`WorkflowDetail.vue`、`WorkflowCreateDrawer.vue`、`WorkflowBackfillDialog.vue`、`WorkflowTaskManager.vue`、`WorkflowImportDialog.vue` 和工作流 composables，再改任务抽屉、巡检、设置、血缘、执行监控、仪表盘与 Data Studio。纯请求 catch 去掉额外 toast，保留日志、回滚、清空列表和 loading 清理。对混合 catch 使用共享入口，或缩小 try 的范围。清理由 `workflowDisplay.js`、列表、补数定义的三个旧函数，以及 `useScheduleForm.js` 中的注入和旧函数测试。
4. 审核专用展示和本地错误。让 `TaskTable.vue` 仅在删除调用传 `caller`，保留 6 秒和可关闭选项。数据源权限移除在 `usePermissionMembers.js` 的现有有效性检查后通知，请求的配置通过 `api/permissions.js` 已有参数透传。权限表单的行内错误、建表 DDL 预览等已知仍有 toast 的行内路径按调用点确认后改为 `silent`，保留错误显示和状态恢复。将成功信封里的预览阻断、Dolphin/数据源连通性失败、权限下发结果、剪贴板、导入文件及前端校验的直调改为共享入口，保留现有文案和交互。仅含弹窗确认的 catch 保留取消路径，工作流发布/修复仍保留原有预览弹窗与关闭行为。
5. 在 `frontend/src/utils/__tests__/errorNotificationGuard.spec.js` 增加静态守卫，利用现有 `vue/compiler-sfc` 和 ESLint 解析 JS 与 SFC 脚本，限定错误 toast 只能从共享模块发出。覆盖标准成员调用、导入别名和对象式错误调用；用小样例检查成功/警告、确认框和共享模块正常通过。守卫失败输出 `文件:行号`，同时查找旧请求开关的生产用法。当前仓库的 GitHub Actions 原未接前端 Vitest，新增仅针对前端路径的 PR 检查，用 `.nvmrc` 指定 Node；按 2026-12-09 用户决定，该 PR 检查运行全部前端 Vitest 套件（`npm --prefix frontend test`，含静态守卫及通知相关回归用例）。沿用现有 lint 基线。

## 自动化验证

- `utils/__tests__/request.spec.js` 覆盖成功解包、HTTP 400 加 `code: 500`、HTTP 200 加非 200 信封状态、无响应网络错误、超时、401 跳转与探测、主动取消、原始文件响应和 Blob 错误；对三个展示模式断言次数、文案、reject 形状与原对象身份。还原测试 adapter，避免串用。
- 共享模块测试覆盖同一错误从内外两层传递只显示一次，两个独立同文案错误各显示一次，静默或已跳转的错误无法补弹，非请求异常仍能显示。检查行内调用的文案读取不触发 toast。
- 扩展 `WorkflowDetail.smoke.spec.js` 已有的发布/修复 adapter 回归，覆盖执行或保存失败；列表或补数至少取一个入口接实际 `workflowApi` 和 `request`，验证一次提示与 loading 恢复。现有组件测试若 mock 掉 API，只用来验证组件状态。保留 `DataStudioExportDialog.spec.js` 的 Blob 文案及请求层与页面合计一次的回归；用查询和分区现有用例验证只显示行内错误，并为权限移除验证过期响应零 toast、当前响应一次。
- 实施时，在仓库根目录先按项目规则加载 nvm 并运行 `nvm use`。先跑 `npm --prefix frontend test -- request.spec.js errorNotification errorNotificationGuard WorkflowDetail WorkflowBackfillDialog DataStudioExportDialog useQueryExecution DataStudioRightPanel DatasourcePermissionCenter`，再跑一次 `npm --prefix frontend test`。

## 浏览器冒烟

用已有测试用户与工作流，在本地 QA 环境用受控失败响应执行，记录路由、HTTP 状态、错误原文、toast 数和最终界面状态。

| 场景 | 验收 |
| --- | --- |
| 工作流列表和详情加载、执行；详情保存/切换调度器/删除；补数提交 | 每次失败一次提示。按钮退出 loading，失败后仍可操作。确认框取消和关闭无 toast。 |
| 两页发布、预览、修复；任务创建或编辑抽屉加载/保存 | 后端可操作文案各出现一次。发布预检阻断仍按界面原有流程显示。任务抽屉保持原有失败状态。 |
| 会话过期和匿名探测 | 普通 401 只跳转一次，无错误 toast。探测 401 无跳转、无 toast。错误登录凭据仍有提示。 |
| Data Studio 查询、分区和 Blob 导出 | 查询/分区失败保留行内结果，取消查询无错误 toast。导出业务错误和代理 413 各有一次可读提示，正常下载保留文件名。 |

## 交付与回退

重点检查迁走页面 toast 后的静默风险。每个 `caller` 要找到负责展示的 catch，每个 `silent` 要找到现有行内提示或明确的降级点；发布相关请求与页面必须一起迁移。避免把已完成的保存误报成失败，确认独立的后续刷新或发布失败按各自操作显示。检查任务表和设置页的默认文案仍能定位操作。静态守卫和请求、页面回归全部通过后随单个 PR 交付。需要回退时整笔撤销该 PR，配置和调用者一起恢复。
