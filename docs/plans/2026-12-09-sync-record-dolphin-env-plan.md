# 运行态同步基线按 Dolphin 环境隔离实施计划

> Design: [运行态同步基线按 Dolphin 环境隔离设计](../design/2026-12-09-sync-record-dolphin-env-design.md)

**Goal:** 完成 `workflow_runtime_sync_record.dolphin_config_id` 迁移、写入持久化、基线按环境隔离查询及 DuckDB/服务层回归测试。
**Tech Stack:** Backend (`Java 17`, `Spring Boot 3.5`, `MyBatis-Plus`, `MySQL 8`, `Flyway`, `DuckDB` SQL 单测)。

## Architecture Summary

在 Flyway V66 新增可空列 `dolphin_config_id` 及复合索引，并对 `(workflow_id, project_code, workflow_code)` 仍与 `data_workflow` 当前绑定一致的存量行做保守回填；实体、DTO、成功/失败写入路径同步持久化该列；基线回退查询下沉至 `WorkflowRuntimeSyncRecordMapper` 的两条显式 `@Select` SQL，严格要求 `dolphin_config_id = #{dolphinConfigId}` 且 `status = 'success'`。

## Task 1: Flyway 迁移与实体/DTO 更新

**Files:**
- `backend/app/src/main/resources/db/migration/V66__add_sync_record_dolphin_config_id.sql`
- `backend/core/src/main/java/com/onedata/portal/entity/WorkflowRuntimeSyncRecord.java`
- `backend/core/src/main/java/com/onedata/portal/dto/workflow/runtime/RuntimeSyncRecordListItem.java`
- `backend/core/src/main/java/com/onedata/portal/dto/workflow/runtime/RuntimeSyncRecordDetailResponse.java`

**Steps:**
1. 新增 `V66__add_sync_record_dolphin_config_id.sql`：添加 `dolphin_config_id` 列、创建两个复合索引、仅对 `r.project_code = w.project_code AND r.workflow_code = w.workflow_code AND w.dolphin_config_id IS NOT NULL` 的存量记录执行回填。
2. 在 `WorkflowRuntimeSyncRecord`、`RuntimeSyncRecordListItem`、`RuntimeSyncRecordDetailResponse` 中新增 `dolphinConfigId` 字段。

**Expected Result:**
- Schema 迁移可安全升级存量数据，无法推导环境的旧行保留 `NULL`；实体与 DTO 字段一致。

## Task 2: Mapper SQL 与服务层读写隔离

**Files:**
- `backend/core/src/main/java/com/onedata/portal/mapper/WorkflowRuntimeSyncRecordMapper.java`
- `backend/core/src/main/java/com/onedata/portal/service/WorkflowRuntimeSyncService.java`

**Steps:**
1. 在 `WorkflowRuntimeSyncRecordMapper` 新增 `@Select` 方法 `selectLatestSuccessByWorkflowAndConfig` 与 `selectLatestSuccessByCodeAndConfig`。
2. 在 `WorkflowRuntimeSyncService.buildPreviewContext` 尽早设置 `context.setDolphinConfigId(resolveEffectiveDolphinConfigId(dolphinConfigId))`。
3. 在 `doSyncInTransaction` 与 `saveFailedSyncRecord` 持久化 `dolphinConfigId`，并在 `toSyncRecordListItem` 与 `getSyncRecordDetail` 填充该字段。
4. 重写 `findLatestSyncRecord`：取 `workflow.getDolphinConfigId()`（为空时回退 `dolphinConfigId`），环境 ID 为空时直接返回 `null`；有本地工作流时调用 `selectLatestSuccessByWorkflowAndConfig`，无本地工作流时调用 `selectLatestSuccessByCodeAndConfig`，并保留状态与环境 ID 校验。

**Expected Result:**
- 所有新写入的同步记录均记录 `dolphin_config_id`；`findLatestSyncRecord` 彻底消除跨环境基线串读与 N+1 反查。

## Task 3: DuckDB SQL 契约测试与服务单测

**Files:**
- `backend/core/src/test/java/com/onedata/portal/mapper/WorkflowRuntimeSyncRecordMapperSqlTest.java`
- `backend/core/src/test/java/com/onedata/portal/service/WorkflowRuntimeSyncServicePreviewTest.java`

**Steps:**
1. 新增 `WorkflowRuntimeSyncRecordMapperSqlTest`：反射获取两条 `@Select` 注解 SQL 在内存 DuckDB 执行，覆盖同环境最新成功记录命中、跨环境隔离、`dolphin_config_id IS NULL` 永不命中、`failed` 记录排除及同时间戳按 `id DESC` 稳定排序。
2. 更新 `WorkflowRuntimeSyncServicePreviewTest` 中受旧查询方式影响的桩与断言，新增用例覆盖：
   - 切换 Dolphin 环境且未在新环境重新发布（`lastPublishedVersionId == null`）时，`preview`/`runtimeDiff` 按工作流当前环境过滤，不命中旧环境同步记录；存在当前环境成功记录时正常作为基线。
   - 成功同步（含保留未发布草稿分支）与失败同步（含导出前失败与校验失败）写入记录均携带 `dolphinConfigId`。

**Expected Result:**
- 新增与既有定向测试全部通过。

## Verification

- 定向测试：`backend/mvnw -f backend/pom.xml -o -pl core -Dtest=WorkflowRuntimeSyncRecordMapperSqlTest,WorkflowRuntimeSyncServicePreviewTest test`
- 模块全量测试：`backend/mvnw -f backend/pom.xml -o -pl core,api test`

## Rollout / Backout

- 随 PR 合并并由 Flyway 自动执行 V66 迁移；列可空且向下兼容，无需停机。
- 如需回退应用代码，直接回滚该 PR 即可（新增可空列不影响旧版本 MyBatis-Plus 读写）；若需清理 Schema，按运维流程在确认无依赖后删除新增索引与 `dolphin_config_id` 列。
