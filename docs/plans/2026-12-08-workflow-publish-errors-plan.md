# 工作流发布错误处理实施计划

1. 按[设计](../design/2026-12-08-workflow-publish-errors-design.md)核对两个门户入口、工作流 API 和后端异常分支。
2. 在 `frontend/src/api/workflow.js` 设置请求提示选项。调整 `WorkflowDeployService` 和 `WorkflowPublishService` 的校验异常。
3. 用服务单测验证校验类型与远程故障，用 MockMvc 验证发布接口的 HTTP 400 与原消息，用 Vitest 验证页面和请求拦截器共同运行时只弹一次。按交接要求运行后端和前端验证，并检查本机门户冒烟环境。
4. 更新待办并通过 PR 交付。需要回退时撤销该 PR，无数据库变更。
