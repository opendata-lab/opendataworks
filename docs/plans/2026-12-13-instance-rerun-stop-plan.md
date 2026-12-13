# 实例操作与节点历史实施计划

[#587](https://github.com/opendata-lab/opendataworks/issues/587) · [设计和六个测试锚点](../design/2026-12-13-instance-rerun-stop-design.md)

1. 在 core 的任务 DTO 和监控映射中补齐 flag，在实例列表返回工作流上线状态。
2. 在 TaskExecutionController 和 WorkflowExecutionMonitorService 校验动作及工作流，通过 DolphinSchedulerService 核对实例，DolphinOpenApiClient 按动作提交表单。
3. 在 execution.js 和 WorkflowInstanceTable.vue 接入确认、操作与历史，ExecutionMonitor 和 WorkflowDetail 监听刷新。
4. 用模拟 Dolphin 的后端测试核对表单、状态、身份校验与 flag。用 Vitest 验证按钮、取消、两种范围、历史及刷新。
5. 聚焦测试后按 CI 跑 Maven 全量测试（排除 integration，独立 MySQL 8），前端 nvm use 后跑全量测试和构建。协调者在真实 Dolphin 上按设计表逐项验收。

前后端一起发布，回退时撤销本次变更。已提交的 Dolphin 操作不会随版本回退撤销。
