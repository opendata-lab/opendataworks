# 执行监控中的实例操作与节点历史

[#587](https://github.com/opendata-lab/opendataworks/issues/587) · [实施计划](../plans/2026-12-13-instance-rerun-stop-plan.md)

## 使用场景与测试锚点（2026-12-13 用户确认）

值班开发在内网 DolphinScheduler 3.2.2 环境按需处理单个实例，入口为执行监控和工作流详情的执行历史。

| 场景 | 测试锚点 |
|---|---|
| 从失败处重跑 | A → B 中 B 失败，修复后确认操作，A 保持原记录，B 成功 |
| 全部重跑 | 成功、失败或停止的实例点「重跑」，每个节点产生新记录 |
| 停止 | 运行中的实例确认「停止」，状态变为已终止 |
| 运行单节点 | 已结束实例中选 A，「只跑本节点」只运行 A，「加下游」运行 A 和 B |
| 折叠历史 | 多次运行后默认只显示当前节点，展开「历史」可以查看旧日志 |
| 状态与确认 | 运行中只可停止，只有失败时可从失败处重跑，取消确认不提交，提交后刷新 |

不做暂停、恢复、跳过、批量操作、上游选项或新权限模型。预计实现和测试约 +400 行，超过约 800 行先停下报告。

## 接口与取舍

- 共用的 `WorkflowInstanceTable` 已按需读取任务，但没有区分历史。沿用列表接口，透传 Dolphin 的 `flag`，仅把 NO 收入每个实例的「历史」，历史行保留日志入口。实例行增加 `workflowOnline`。
- 新增 `POST /v1/executions/workflows/{workflowId}/instances/{instanceId}/execute?action=…[&taskCode=…]`，成功返回 `Result<Void>`。动作限于 REPEAT_RUNNING、START_FAILURE_TASK_PROCESS、STOP、TASK_ONLY、TASK_POST。只有后两者需要正数任务编码。
- 复用工作流运行接口的登录保护和上线条件。停止只要求实例仍在运行。按日志接口的方式解析配置和项目，写操作前多读一次实例，核对工作流编码与实时状态，避免误操作其他实例。最终执行结果由 Dolphin 决定。
- 按交接中核对的 3.2.2 协议，重跑与停止向项目下的 `executors/execute` 提交 processInstanceId、executeType，节点操作向 `executors/execute-task` 提交 processInstanceId、startNodeList（任务编码）、taskDependType。
- 共用表格按状态展示操作，节点范围在确认框中选择。提交成功后通知父页面重查当前列表，清除旧任务缓存。两秒后若仍显示原记录或正在停止，再刷新一次。无需改库或部署。
