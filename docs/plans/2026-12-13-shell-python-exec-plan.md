# Shell 与 Python 脚本执行计划（#606）

[设计与验收用例](../design/2026-12-13-shell-python-exec-design.md)

1. 调整 DataTaskService 与 WorkflowDeployService 的脚本传参，移除 DolphinSchedulerService 的脚本包装。更新 CHANGELOG 和任务表单手册。
2. 在 DolphinRuntimeDefinitionService 核对导出解析，在 WorkflowRuntimeSyncService 对齐脚本血缘。检查发布预览、运行态差异、导入、快照和版本比较。
3. 用模拟 Dolphin 的单测覆盖两个入口、原文回读、旧包装差异和同步限制。运行聚焦测试，再按 CI 用 MySQL 8 执行 `backend/mvnw -B -ntp -f backend/pom.xml test -DexcludedGroups=integration`。协调者在真实 Dolphin 上按用例 1、2 验证状态与日志。
4. 升级前复核待发布范围内所有脚本，升级后重新部署生效。回退时先下线受影响的工作流，恢复旧后端和原 Dolphin 定义，核对后再上线。仅回退后端不会撤销已下发的脚本或执行结果。
