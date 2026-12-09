# 数据源唯一键设计（排除已删除记录并区分数据库）

## 1. 背景与现状

`doris_cluster` 表在 `V1__init.sql` 中定义了唯一索引 `uk_cluster_host_port (fe_host, fe_port)`，且使用 MyBatis-Plus 逻辑删除（`@TableLogic`，`deleted = 0` 表示活跃、`deleted = 1` 表示已删除）。`V16` 引入 `source_type`，`V52` 为 PostgreSQL 新增 `database_name` 列（`VARCHAR(255) DEFAULT NULL`），但唯一索引一直未调整，导致三个问题（对应 `docs/TODO.md` 2026-11-01 与 2026-11-06 两条待办）：

1. **软删除行占用坐标**：删除数据源后 `deleted` 置为 `1`，行仍留在 `doris_cluster` 中，无法用相同 `host:port` 重新添加。
2. **PostgreSQL 同实例多库冲突**：PostgreSQL 连接粒度是单个 database（`PostgresqlAdapter` 强制 `databaseName` 非空并在 JDBC URL 中固定连接该库），同一实例上的两个不同数据库无法分别登记为独立数据源。
3. **错误提示不明确**：`DorisClusterService` 未做冲突校验，数据库抛出 `DuplicateKeyException` 后 `GlobalExceptionHandler` 只返回笼统的「数据已存在」，不指明冲突的现有数据源名称。

## 2. 唯一性规则（已确认，可按需调整）

> 本节规则由协调方案确定，用户如希望调整可在评审时覆盖。

1. **仅约束未删除数据源**：唯一性只作用于 `deleted = 0` 的活跃数据源；已软删除（`deleted = 1`）的记录不再占用坐标，且允许存在多条同坐标的历史已删除记录。
2. **四元组唯一键**：活跃数据源按 `(source_type, fe_host, fe_port, endpoint_database_name)` 唯一：
   - `source_type`：数据源类型（统一大写去空白，如 `DORIS` / `MYSQL` / `POSTGRESQL`）。
   - `fe_host`：规范化后的主机地址（`JdbcUrlParts.requireHost` 去空白；MySQL 默认 `utf8mb4` 大小写不敏感，服务层查询同样按大小写不敏感匹配）。
   - `fe_port`：端口号（`1–65535`）。
   - `endpoint_database_name`：对需要配置默认连接数据库的引擎（当前为 `POSTGRESQL`，由适配器 `ConnectionField("databaseName").required` 声明）取去空白后的 `database_name`；对实例级引擎（`DORIS`、`MYSQL`，连接与采集均忽略 `database_name`）统一视为空串 `''`，避免历史或手工填入的可选值绕过唯一约束。
3. **删除后重建语义**：重新添加已软删除的坐标会新建一条 `doris_cluster` 记录并分配新的 `id`；**不复活**旧记录，也不继承旧数据源关联的权限角色、成员绑定、托管账号或元数据表记录。

## 3. 数据库迁移与索引方案（MySQL 8）

新增 Flyway 迁移 `V67__doris_cluster_active_endpoint_unique_key.sql`：

1. 删除旧索引 `uk_cluster_host_port`。
2. 新增两个 `VIRTUAL` 生成列（不改变 `DorisCluster` 实体映射，MyBatis-Plus 的 `INSERT` / `UPDATE` / `SELECT` 均不受影响）：
   - `active_flag TINYINT GENERATED ALWAYS AS (CASE WHEN deleted = 0 THEN 1 ELSE NULL END) VIRTUAL NULL`
     - 活跃行（`deleted = 0`）值为 `1`，已删除行值为 `NULL`。
     - MySQL `UNIQUE KEY` 将含 `NULL` 的键视为互不冲突，因此任意数量的已删除重复记录之间、以及已删除记录与活跃记录之间均不会触发冲突；两条活跃记录因 `active_flag = 1` 而受严格唯一保护。
   - `endpoint_database_name VARCHAR(255) GENERATED ALWAYS AS (CASE WHEN UPPER(TRIM(source_type)) = 'POSTGRESQL' THEN COALESCE(TRIM(database_name), '') ELSE '' END) VIRTUAL NOT NULL`
     - 保证索引中不会因 `database_name IS NULL` 导致活跃 MySQL / Doris 记录绕过唯一约束，同时不破坏既有行的 `database_name` 原始值。
3. 在独立 `ALTER TABLE` 语句中创建唯一索引：
   - `UNIQUE KEY uk_doris_cluster_active_endpoint (source_type, fe_host, fe_port, endpoint_database_name, active_flag)`
   - 索引总键长在 MySQL 8 InnoDB `utf8mb4` 下约 `80 + 400 + 4 + 1020 + 1 = 1505` 字节，远低于 `DYNAMIC` 行格式 3072 字节上限。
4. **存量库兼容性**：若存量库中已存在多条软删除重复记录（甚至与当前活跃记录同坐标），所有软删除行的 `active_flag` 均为 `NULL`，建索引必然成功；旧 `uk_cluster_host_port` 原本已保证存量活跃行 `(fe_host, fe_port)` 唯一，因此存量活跃行也不可能冲突。

## 4. 服务层校验与错误处理

1. **Mapper 冲突查询**：在 `DorisClusterMapper` 增加 `findActiveEndpointConflict(sourceType, feHost, fePort, databaseName, excludeId)`：
   - 过滤 `deleted = 0`、相同 `source_type`、`fe_host`（大小写不敏感）、`fe_port` 与规范化 `endpoint_database_name`，更新场景通过 `excludeId` 排除自身，返回命中的第一条记录（`id, cluster_name`）。
   - 查询 SQL 使用标准 SQL（无 XML `<script>`），可用内存 DuckDB 直接锁死生产注解 SQL 契约。
2. **Service 预检与并发兜底**：
   - `DorisClusterService.create` / `update` 在 `validate(cluster)` 之后、`handleDefaultFlag` 与写库之前调用 `ensureUniqueActiveEndpoint(cluster, excludeId)`。
   - 若命中冲突，抛出 `BusinessException("已存在相同地址的数据源：" + conflict.getClusterName())`，由 `GlobalExceptionHandler` 返回 **HTTP 400** 与原始业务消息（前端 `DataSourceManagement.vue` 经 Axios 拦截器单次提示该消息，无需前端改动）。
   - 若高并发下预检后仍触发数据库唯一索引 `DuplicateKeyException`：服务层捕获后回查冲突数据源名称并转为 `BusinessException`（若受事务快照隔离未查到，则返回 `BusinessException("已存在相同地址的数据源")`）；同时在 `GlobalExceptionHandler.handleDuplicateKeyException` 中对 `uk_doris_cluster_active_endpoint` / `uk_cluster_host_port` 增加兜底映射，返回「已存在相同地址的数据源」而非「数据已存在」。

## 5. 范围与权衡

- **本次不做**：不提供软删除数据源的恢复/复活能力；不改动前端表单字段（`DataSourceManagement.vue` 已自动透传后端 400 错误消息）；不清理历史软删除数据源关联的权限表或表元数据。
- **扩展说明**：当前仅 `POSTGRESQL` 需要连接级数据库；若未来新增同样要求连接数据库的适配器（`connectionDatabaseRequired(true)`），需在新的迁移及 `DorisClusterMapper#findActiveEndpointConflict` 的引擎判断中补充该 `source_type`。

见[实施计划](../plans/2026-12-09-datasource-unique-key-plan.md)。
