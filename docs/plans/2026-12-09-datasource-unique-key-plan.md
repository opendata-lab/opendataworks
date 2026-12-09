# 数据源唯一键实施计划

对应设计：[数据源唯一键设计](../design/2026-12-09-datasource-unique-key-design.md)。

## 1. 改动范围与文件

- **数据库迁移（`backend/app`）**：
  - 新增 `backend/app/src/main/resources/db/migration/V66__doris_cluster_active_endpoint_unique_key.sql`：删除 `uk_cluster_host_port`，新增 `active_flag`、`endpoint_database_name` 两个 `VIRTUAL` 生成列，并创建 `uk_doris_cluster_active_endpoint`。
- **后端核心与异常映射（`backend/core`、`backend/api`）**：
  - `backend/core/src/main/java/com/onedata/portal/mapper/DorisClusterMapper.java`：新增 `findActiveEndpointConflict` `@Select` 查询。
  - `backend/core/src/main/java/com/onedata/portal/service/DorisClusterService.java`：在 `create` / `update` 中校验活跃端点唯一性、处理并发 `DuplicateKeyException`，统一抛出带冲突数据源名称的 `BusinessException`。
  - `backend/api/src/main/java/com/onedata/portal/exception/GlobalExceptionHandler.java`：为 `uk_doris_cluster_active_endpoint` / `uk_cluster_host_port` 增加 `DuplicateKeyException` 兜底提示。
- **测试（`backend/core`、`backend/api`）**：
  - 新增 `backend/core/src/test/java/com/onedata/portal/mapper/DorisClusterEndpointSqlTest.java`：用内存 DuckDB 锁死 `DorisClusterMapper#findActiveEndpointConflict` 生产 SQL，并验证 `V66` 迁移 SQL 结构与生成列/唯一索引语义（含存量已删除重复行、重建、同实例多 PG 库、MySQL/Doris 忽略可选库名）。
  - 扩充 `backend/core/src/test/java/com/onedata/portal/service/DorisClusterServiceTest.java`：覆盖新建冲突、更新自身与更新冲突、软删除后重建（新建记录不复活旧记录）、PostgreSQL 同实例双库共存与同库冲突、MySQL/Doris 忽略 `databaseName`、并发 `DuplicateKeyException` 转换。
  - 扩充 `backend/api/src/test/java/com/onedata/portal/controller/DorisClusterControllerTest.java`（及/或 `GlobalExceptionHandlerRoutingTest.java`）：MockMvc 验证 `POST/PUT /v1/doris-clusters` 冲突返回 HTTP 400 与「已存在相同地址的数据源：<name>」及 `DuplicateKeyException` 兜底。
- **文档与待办**：
  - 更新 `docs/TODO.md`，将 2026-11-06「数据源 host+port 唯一键含已删除记录」与 2026-11-01「源软删除端点唯一键」两条待办合并迁至「已完成」并附 PR 链接。

## 2. 执行步骤

1. 编写 `V66__doris_cluster_active_endpoint_unique_key.sql`。
2. 实现 `DorisClusterMapper#findActiveEndpointConflict`、`DorisClusterService` 冲突校验与 `GlobalExceptionHandler` 兜底。
3. 编写并运行定向单测与 DuckDB SQL 测试，迭代修正任何边界问题。
4. 运行 `backend/mvnw -f backend/pom.xml -o -pl core,api test` 全量通过。
5. 提交变更、推送分支、创建 PR，更新 `docs/TODO.md` 附 PR 链接并二次推送。

## 3. 验证策略

- 定向测试：`DorisClusterEndpointSqlTest`、`DorisClusterServiceTest`、`DorisClusterControllerTest`、`GlobalExceptionHandlerRoutingTest`。
- 模块全量测试：`backend/mvnw -f backend/pom.xml -o -pl core,api test`。
- 说明：按任务约束本轮不启动本地 Docker Compose 或接触共享容器；真实 MySQL 8 的 Flyway V66 执行与门户端到端验收随合并后联合验收完成。

## 4. 上线与回退

- 上线：随应用启动由 Flyway 自动执行 V66，无停机数据迁移。
- 回退：如出现问题可回退代码 PR；若尚未写入新规则允许的重复坐标（如已删除同坐标重建或 PG 同实例多库），可反向删除 `uk_doris_cluster_active_endpoint` 及两个虚拟列并重建 `uk_cluster_host_port`；若已写入多条同 `host:port` 记录，则需先清理或保持仅代码回退而不恢复旧索引。
