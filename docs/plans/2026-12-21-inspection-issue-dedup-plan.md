# 巡检问题去重与复查自动消除实施计划（#675）

关联设计：[巡检问题去重设计](../design/2026-12-21-inspection-issue-dedup-design.md) · [Issue #675](https://github.com/opendata-lab/opendataworks/issues/675)。

## 任务清单

1. **Flyway 迁移**（`backend/app/src/main/resources/db/migration/V82__deduplicate_inspection_issues.sql`）
   - 清理 `inspection_issue` 中 `status IN ('open', 'acknowledged')` 的历史重复行（按指纹保留最大 `id`）。
   - 添加索引 `idx_inspection_issue_type_status (issue_type, status)`。
2. **去重上下文与 upsert**（`backend/core/src/main/java/com/onedata/portal/service/inspection/InspectionSupport.java`）
   - 实现 `fingerprint(InspectionIssue)`（含 `resourceId` 优先与 `doris_node_resources` 磁盘/内存区分）。
   - 实现 `RuleRunContext` 与 `withRuleRun(List<InspectionIssue> existingActive, Supplier<T> action)`。
   - 改造 `insertIssue(InspectionIssue)`：上下文激活时按指纹 upsert（`open`/`acknowledged` 原地更新且不重复发通知，`ignored` 保持忽略不重开，新问题/复发正常插入并按原条件发通知）；无上下文时保持原行为兼容单测。
3. **巡检编排与复查自动消除**（`backend/core/src/main/java/com/onedata/portal/service/InspectionService.java`）
   - `runFullInspection` 对每条启用规则加载 `status IN ('open', 'acknowledged', 'ignored')` 问题，包在 `support.withRuleRun` 中执行 `ruleRegistry.dispatch`。
   - 规则成功返回后，除 `slow_large_query` 外，自动将未命中的既有 `open`/`acknowledged` 问题更新为 `resolved`（`resolvedBy = "system"`，`resolutionNote = "巡检复查已消除"`）。
   - `record.issueCount` 排除 `ignored` 问题。
4. **单元测试**（`backend/core/src/test/java/com/onedata/portal/service/InspectionDeduplicationTest.java`）
   - 覆盖：重复巡检不新增行且不重复发通知、复查自动消除、`ignored` 不重开、`resolved` 复发新建并通知、`doris_node_resources` 磁盘/内存不互覆、`slow_large_query` 去重但不自动消除、规则抛异常时不误消除、以及 V82 SQL 清理逻辑校验。

## 验证

- `backend/mvnw -f backend/pom.xml -pl core -am test -Dtest="Inspection*,*RuleHandlerTest"`
- 确认所有既有巡检规则与通知测试全绿。

## 回退

- 回滚代码提交即可恢复原插入逻辑；V82 仅删除历史重复的冗余 `open`/`acknowledged` 行与新增索引，无破坏性表结构变更。
