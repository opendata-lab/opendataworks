# 工作流修复门户冒烟报告（#556、#558）

2026-12-08（PST）在候选提交 `c42dbba6f7415829696a9714c9911b9bb4351314` 上完成 8 项检查，全部通过。Gemini 4 Neon 执行第 1–3 项，Codex 接手运行中的环境并执行第 4–8 项。[PR #556](https://github.com/opendata-lab/opendataworks/pull/556) · [PR #558](https://github.com/opendata-lab/opendataworks/pull/558)

门户通过本机 Compose 全新部署，使用 `odw-wf-{backend,frontend}:c42dbba6`、MySQL 8 和 Playwright Chromium。两个 DolphinScheduler 3.2.2 实例提供独立项目和数据源目录。A 的 `ds_shared`、`ds_only_a` 分别为 ID 1、2。B 的 `ds_shared` 为 ID 3，B 的 ID 2 属于另一个数据源。SQL 写入 Doris 2.0.15 的专用测试库。 [环境配置截图](2026-12-08-workflow-fixes-smoke/00-setup-dolphin-envs.png)

## 验证结果

| 检查 | 执行 | 结果和证据 |
| --- | --- | --- |
| 1. 修改 SQL 任务描述 | Neon | **PASS**。任务 6 的 PUT 发送 `task.workflowId: 7`。`wf_smoke_w1` 的任务列表仍有该任务，重开抽屉仍显示 W1。另用 REST 省略该键，返回的绑定仍为 7。 [W1 任务列表](2026-12-08-workflow-fixes-smoke/01a-check1-w1-dag-keeps-node.png) · [重开的抽屉](2026-12-08-workflow-fixes-smoke/01b-check1-reopened-drawer-shows-w1.png) |
| 2. 清空工作流 | Neon | **PASS**。PUT 显式发送 `task.workflowId: null`，任务从 W1 列表移除，数据库关联数为 0。 [解绑截图](2026-12-08-workflow-fixes-smoke/02-check2-w1-node-unbound.png) |
| 3. 选择 W2 | Neon | **PASS**。PUT 发送 `task.workflowId: 8`，W2 任务列表显示该任务，数据库关系指向 8。 [W2 任务列表](2026-12-08-workflow-fixes-smoke/03-check3-w2-bound.png) |
| 4. 修改批同步任务 | Codex | **PASS**。在 W2 创建 `t_smoke_st_1`（节点类型 `SEATUNNEL`），从任务列表编辑描述并保存。PUT 返回 HTTP 200，发送 `task.workflowId: 8`，重开抽屉和数据库关系均确认仍绑定 W2。两个 Dolphin 容器均未配置 `SEATUNNEL_HOME`，本项按交接范围验证保存与绑定。 [W2 任务列表](2026-12-08-workflow-fixes-smoke/04-check4-seatunnel-stays-bound.png) · [重开的批同步抽屉](2026-12-08-workflow-fixes-smoke/04a-check4-seatunnel-drawer-shows-w2.png) |
| 5. 在 A 发布、上线和执行 | Codex | **PASS**。门户发布并执行工作流 9。Dolphin A 项目 `191864642185856` 的流程 `191866240476800` 使用数据源 ID 1、2，实例 1 返回 `SUCCESS`。Doris 中两个任务各写入 1 行。 [A 上线截图](2026-12-08-workflow-fixes-smoke/05-check5-env-a-published-and-run.png) |
| 6. 切换到 B，验证缺源时阻止发布 | Codex | **PASS**。切换后草稿中 `t_env_shared` 的 `datasourceId` 和 `datasource` 均为 3，`t_env_only_a` 的两个 ID 字段均为空，保留源名称 `ds_only_a`。预检点名任务和源，选择「修复元数据并重试」或「继续发布」均收到带任务名和源名的 HTTP 500，门户仍无 B 流程编码。 [预检](2026-12-08-workflow-fixes-smoke/06a-check6-publish-preview-repair-block.png) · [修复拦截](2026-12-08-workflow-fixes-smoke/06b-check6-repair-retry-blocked.png) · [发布拦截](2026-12-08-workflow-fixes-smoke/06c-check6-deploy-blocked-toast.png) |
| 7. 改用共有源后在 B 发布、上线和执行 | Codex | **PASS**。把 `t_env_only_a` 改为 `ds_shared`，Dolphin B 项目 `191864642294976` 的新流程 `191866304891072` 中两个任务均使用 ID 3，实例 1 返回 `SUCCESS`。Doris 中两个任务的累计行数都从 1 增至 2。 [B 执行历史](2026-12-08-workflow-fixes-smoke/07-check7-env-b-published-and-run.png) |
| 8. 再次选择 B | Codex | **PASS**。门户提示「目标环境与当前绑定环境一致」。补充调用相同目标的 `PUT /api/v1/workflows/9/scheduler-engine` 返回 HTTP 200。配置 ID、项目与流程编码、状态、当前版本、更新时间及定义 SHA-256 前后一致。 [同环境切换截图](2026-12-08-workflow-fixes-smoke/08-check8-same-env-noop.png) |

## 发现的问题

发布拦截和元数据修复失败时，每次请求均弹出两条相同的错误提示。复现方式为切换到缺少 `ds_only_a` 的 B，在「发布」对话框中选择「修复元数据并重试」或「继续发布」。疑似请求拦截器与详情页 `handleDeploy` 的异常处理各弹一次。已登记待办。[请求拦截器](../../frontend/src/utils/request.js#L60) · [详情页](../../frontend/src/views/workflows/WorkflowDetail.vue#L1866) · [待办](../TODO.md#工作流发布)
