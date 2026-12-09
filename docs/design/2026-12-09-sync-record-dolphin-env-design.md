# 运行态同步基线按 Dolphin 环境隔离设计

**Date:** 2026-12-09
**Goal:** 为 `workflow_runtime_sync_record` 增加 `dolphin_config_id` 列并在写入与基线回退查询中严格按 Dolphin 环境隔离，避免工作流切换环境后未重新发布时命中旧环境同步记录。
**Tech Stack:** Backend (`Java 17`, `Spring Boot 3.5`, `MyBatis-Plus`, `MySQL 8`, `Flyway`, `DuckDB` SQL 契约单测)。无前端或部署拓扑变更。

## Scope

- 为 `workflow_runtime_sync_record` 新增 `dolphin_config_id` 列及查询索引，并安全回填可确定的存量记录。
- 每次运行态同步（成功与失败记录）持久化 `dolphin_config_id`，同步记录列表与详情 DTO 透传该字段。
- 重构 `WorkflowRuntimeSyncService.findLatestSyncRecord` 为 `WorkflowRuntimeSyncRecordMapper` 上的显式 `@Select` SQL，按当前 Dolphin 环境过滤；无明确环境或仅存在 `NULL`/跨环境记录时拒绝命中。
- 补充 DuckDB Mapper SQL 契约测试与服务层切换环境未重发布单测。

不修改 `WorkflowRuntimeSyncService` 优先使用 `lastPublishedVersionId` 发布基线的策略，不改动 `listSyncRecords` 返回工作流完整历史记录的语义。

## Current State

- `workflow_runtime_sync_record` 仅记录 `workflow_id`、`project_code`、`workflow_code`，缺少 `dolphin_config_id`。
- `WorkflowRuntimeSyncService.buildPreviewArtifacts` 优先以 `lastPublishedVersionId` 对应的发布快照作差异基线；当工作流无发布基线（例如通过 `WorkflowExecutionService.switchSchedulerEngine` 切换 Dolphin 环境清空 `lastPublishedVersionId` 后尚未在新环境发布）时，回退调用 `findLatestSyncRecord`。
- `findLatestSyncRecord` 在存在本地工作流时仅按 `(workflow_id, status='success')` 查最新一条记录；在无本地工作流时查 `(project_code, workflow_code, status='success') LIMIT 10` 后逐条反查 `data_workflow.dolphin_config_id`。

## Problem

1. 工作流切换 Dolphin 环境后，`lastPublishedVersionId` 被清空；若尚未在新环境重新发布即触发运行态同步预览/比对，按 `workflow_id` 回退查询会命中旧环境的成功同步记录作为差异基线。
2. 本地工作流未命中时，反查 `data_workflow.dolphin_config_id` 反映的是工作流**当前**所属环境而非同步记录生成时的环境，切换环境后会误判历史记录归属，且 `LIMIT 10` 在多环境重号时可能截断目标环境记录。

## Design

### 1. Schema 与存量数据回填策略

新增 Flyway 迁移 `V66__add_sync_record_dolphin_config_id.sql`：

- 在 `workflow_runtime_sync_record` 新增 `dolphin_config_id BIGINT DEFAULT NULL COMMENT 'Dolphin 环境ID'`（位于 `workflow_id` 之后）。
- 新增两个索引覆盖基线查询路径：
  - `idx_sync_record_workflow_dolphin_created (workflow_id, dolphin_config_id, created_at)`
  - `idx_sync_record_dolphin_project_workflow_created (dolphin_config_id, project_code, workflow_code, created_at)`
- **存量行回填选择**：仅当记录关联的本地工作流 `data_workflow` 具有非空 `dolphin_config_id`，且记录的 `(project_code, workflow_code)` 与工作流当前 `(project_code, workflow_code)` 完全一致时，才回填 `r.dolphin_config_id = w.dolphin_config_id`。
  - 若工作流已切换环境（`switchSchedulerEngine` 已清空 `workflow_code` 或已在目标环境生成新 `workflow_code`）、记录无 `workflow_id`、或工作流自身 `dolphin_config_id` 为空，则归属不可安全推导，**保留 `NULL`**。
  - 查询端统一使用严格等值 `dolphin_config_id = #{dolphinConfigId}`，SQL 三值逻辑保证 `NULL` 行永远不会匹配任何具体环境，也不会污染其他环境基线。

### 2. 写入路径

- 在 `WorkflowRuntimeSyncService.buildPreviewContext` 入口处即解析并设置 `context.setDolphinConfigId(resolveEffectiveDolphinConfigId(dolphinConfigId))`，保证即便在导出定义前失败也能保留环境 ID。
- `doSyncInTransaction`（成功记录）与 `saveFailedSyncRecord`（失败记录）均写入 `dolphinConfigId`（优先 `context.getDolphinConfigId()`，为空时回退本地工作流的 `dolphinConfigId`）。
- `RuntimeSyncRecordListItem` 与 `RuntimeSyncRecordDetailResponse` 补充 `dolphinConfigId` 字段并在转换方法中填充。

### 3. 基线查询隔离

在 `WorkflowRuntimeSyncRecordMapper` 新增两条显式 `@Select` 查询，取代原有 Lambda 查询与 `LIMIT 10` N+1 反查：

- `selectLatestSuccessByWorkflowAndConfig(workflowId, dolphinConfigId)`：按 `workflow_id = #{workflowId} AND dolphin_config_id = #{dolphinConfigId} AND status = 'success'`，按 `created_at DESC, id DESC LIMIT 1` 取最新成功记录。
- `selectLatestSuccessByCodeAndConfig(dolphinConfigId, projectCode, workflowCode)`：按 `dolphin_config_id = #{dolphinConfigId} AND project_code = #{projectCode} AND workflow_code = #{workflowCode} AND status = 'success'`，按 `created_at DESC, id DESC LIMIT 1` 取最新成功记录。

`WorkflowRuntimeSyncService.findLatestSyncRecord` 解析目标环境 ID 的规则为：`workflow != null && workflow.getDolphinConfigId() != null ? workflow.getDolphinConfigId() : dolphinConfigId`。若目标环境 ID 仍为 `null`，直接返回 `null`（fail-closed，绝不盲查无环境归属的历史记录）。命中记录后继续校验 `status = 'success'` 与 `Objects.equals(targetDolphinConfigId, record.getDolphinConfigId())`。本地工作流存在但当前环境无成功记录时，仍直接返回 `null`，不回落到 `(projectCode, workflowCode)` 分支。

## Interfaces / Data Model

- 表变更：`workflow_runtime_sync_record.dolphin_config_id BIGINT DEFAULT NULL` 及两个复合索引。
- 实体变更：`WorkflowRuntimeSyncRecord.dolphinConfigId`。
- DTO 增量字段（向后兼容）：`RuntimeSyncRecordListItem.dolphinConfigId`、`RuntimeSyncRecordDetailResponse.dolphinConfigId`。
- Mapper 新增方法：`selectLatestSuccessByWorkflowAndConfig`、`selectLatestSuccessByCodeAndConfig`。

## Risks / Alternatives

- **替代方案（仅按 `workflow_id` 全部回填）**：若某工作流在迁移前已切换过环境，按 `workflow_id` 盲目回填会把旧环境记录错标为新环境，直接触发本问题。增加 `r.project_code = w.project_code AND r.workflow_code = w.workflow_code` 约束后，已切环境或已改绑的旧记录保持 `NULL` 且永不误匹配。
- **风险（历史未回填的 `NULL` 记录不再作为基线）**：这些记录所属环境已不可证明，将其视为“无基线”（按全新快照展示差异）比拿错环境作基线更安全；下一次在该环境成功同步后会写入带 `dolphin_config_id` 的新基线。

## Verification

- DuckDB Mapper SQL 契约单测：反射读取 `WorkflowRuntimeSyncRecordMapper` 两条 `@Select` 注解 SQL，在内存 DuckDB 上验证跨环境隔离、`dolphin_config_id IS NULL` 永不命中、`failed` 记录排除以及 `(created_at DESC, id DESC)` 排序。
- 服务单测（`WorkflowRuntimeSyncServicePreviewTest`）：验证工作流切换环境未重发布时按当前环境过滤基线、同环境成功记录正常命中、跨环境重号无本地工作流时直查隔离，以及成功/失败同步记录均写入 `dolphinConfigId`。
- 全量回归：`backend/mvnw -f backend/pom.xml -o -pl core,api test`。

见[实施计划](../plans/2026-12-09-sync-record-dolphin-env-plan.md)。
