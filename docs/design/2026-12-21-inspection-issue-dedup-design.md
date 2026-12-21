# 巡检问题去重与复查自动消除设计（#675）

2026-12-21。关联 [Issue #675](https://github.com/opendata-lab/opendataworks/issues/675)，计划见 [实施计划](../plans/2026-12-21-inspection-issue-dedup-plan.md)。

## 现状与问题

- `InspectionService.runFullInspection` 每次全量巡检（定时或手动）创建新 `inspection_record` 并分发启用规则；20 个 `InspectionRuleHandler` 全部通过 `InspectionSupport.insertIssue` 无条件 `INSERT` 新行。
- `InspectionService.getInspectionIssues`（不传 `recordId`）、`InspectionController.getInspectionOverview`、`DashboardController`、`PendingMapper` 都直接统计所有 `status = 'open'` 的历史记录。
- 结果：单次全量巡检仅检出约 29 条问题，反复运行后膨胀至 6,000+ 条重复 `open` 问题，且每次重复插入都会再触发站内质量通知；手动忽略的问题下次巡检也会重新插出 `open` 行。

## 用例与测试锚点

1. **反复巡检不重复累加**：同一问题连续两次全量巡检均检出 → 仅保留 1 条 `open`（或 `acknowledged`）记录，原地更新 `record_id`、当前值、描述与建议，不新增行、不重复触发 `InspectionIssueCreatedEvent`。
2. **修复后复查自动消除**：某启用规则上次检出的 `open`/`acknowledged` 问题本次未再检出 → 自动标记为 `resolved`（`resolved_by = 'system'`，`resolution_note = '巡检复查已消除'`）。规则执行抛异常时不触发自动消除。
3. **人工忽略不被反复重开**：管理员标为 `ignored` 的问题在后续巡检中再次命中 → 保持 `ignored`，不新建 `open` 行、不发通知。
4. **修复后复发重新告警**：已 `resolved` 的问题若再次违规 → 新建一条 `open` 问题并正常发通知。
5. **多维度规则不误合并**：`doris_node_resources` 同一节点的磁盘告警与内存告警共存不互相覆盖；`slow_large_query` 按 `queryId` 去重（同查询不重复插入），但不因 24h 审计窗口滑出而自动标为已解决。
6. **存量升级收敛**：Flyway `V82` 清理历史重复的 `open`/`acknowledged` 行，按指纹仅保留最新一条（最大 `id`）。

### 非目标

- 不改动 20 个 `InspectionRuleHandler` 的检测逻辑和既有单元测试契约。
- 不做长期「巡检拆分」（保留在 `docs/TODO.md` 另行推进），本次只聚焦解决 6,000+ 累加缺陷。

## 方案

### 1. 问题指纹（`InspectionSupport.fingerprint`）

将同一规则对同一对象的告警映射为稳定键：
- `issueType`（小写去空白）
- `clusterId`（空归一化为 `0`）
- `dbName`（去空白，空为 `""`）
- `resourceType`（小写去空白）
- 资源标识：`resourceId != null` 时取 `id:<resourceId>`（覆盖所有 `table` / `task` 规则，改名不漂移）；否则取 `name:<normalized(resourceName)>`（覆盖 `service`、`doris_node`、`query`）
- `doris_node_resources` 附加指标维度：`issueDescription` 含「磁盘」为 `disk`，含「内存」为 `memory`，其余为空串

### 2. 单次巡检内的去重与自动消除

- 在 `InspectionService.runFullInspection` 中，对每条启用的规则先按 `issue_type = rule.ruleType` 一次性查询既有 `status IN ('open', 'acknowledged', 'ignored')` 问题（按 `id DESC` 排序），通过 `InspectionSupport.withRuleRun(...)` 绑定到当前线程上下文（与现有 `CURRENT_RULE_ID` 模式一致，零 N+1 查询，不修改 20 个 handler）。
- `InspectionSupport.insertIssue(issue)` 在存在运行上下文时执行 upsert：
  - 命中 `ignored`：保持原行不变，不插入、不发通知，回填 `issue.id` 与 `status = "ignored"`。
  - 命中 `open` / `acknowledged`：原地更新 `recordId`、`ruleId`、`severity`、`dbName`、`resourceName`、`executionUser`、`issueDescription`、`currentValue`、`expectedValue`、`suggestion`，保留原 `status` 与 `createdTime`，不发重复通知。
  - 未命中（新问题或已 `resolved` 后复发）：正常 `INSERT`、登记到当前上下文防单次内重复，并按既有规则发布 `InspectionIssueCreatedEvent`。
- 规则 `dispatch` 无异常完成后，除 `slow_large_query` 外，将上下文中本次未被命中的既有 `open`/`acknowledged` 行（含任何残留重复行）批量更新为 `resolved`（`resolvedBy = "system"`，`resolutionNote = "巡检复查已消除"`）。
- `record.issueCount` 仅计入非 `ignored` 问题数。

### 3. 数据迁移（`V82__deduplicate_inspection_issues.sql`）

- 删除 `status IN ('open', 'acknowledged')` 中同指纹的旧重复行（保留 `MAX(id)`），并新增复合索引 `idx_inspection_issue_type_status (issue_type, status)`。

## 规模与风险

后端约 +180–260 行（含单测与迁移），零前端改动、零接口契约破坏。
