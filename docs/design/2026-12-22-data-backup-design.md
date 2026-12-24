# Doris 数据备份与按日恢复设计

> **规模**：PR 1 实测新增约 3,628 行（后端生产 2,317、前端生产 518、测试 793），删除旧功能 2,125 行，净增约 1,503 行。2026-12-22 用户确认旧「表结构备份」无在用数据，直接删除，不做迁移；2026-12-23 用户确认取消容量预估、取消 MinIO 换仓、容量上限改为预警加新增/扩范围限制、恢复排队 WAITING 延至 PR 3。见[执行计划](../plans/2026-12-22-data-backup-plan.md)。

## 目标与边界

平台管理员为每个 Doris 计算源选库、选表，统一设置 MinIO、全量周期、夜间窗口、保留周数和容量上限。每库每周一次范围内全量，其余夜晚只备变化部分。空间管理员可在原库原名恢复一张表到保留期内某天的备份状态，刚删除的表优先直接找回。日历上的日期对应一次夜间采集，不能推断漏跑当天的数据。

依据为 2026-12-22 确认的 `backup-spec.md`（U1–U6、空间隔离）、`prototype.html` 与截图 01/01b、11–18。下文 A 编号引用 `doris211-report.md` 的 Doris 2.1.11 实测。报告没有 A7，A11 是 Check 节点 SQL，与本功能无关。

仅覆盖 Doris 内表数据。无空间配额或自选计划，不做分区级、批量、任意时点、跨集群或平台代执行的异库异名恢复，不提供文件下载、机房容灾或 MySQL/PostgreSQL 备份。不改 DataAgent、MCP 或部署拓扑。

## 现状与接入点

行号基于 GitHub `main@faea44c8`。Java 默认相对 `backend/core/src/main/java/com/onedata/portal/`，控制器在 `backend/api/src/main/java/com/onedata/portal/controller/`，前端相对 `frontend/src/`。

| 环节 | 现状与取舍 |
|---|---|
| 旧入口 | `service/SchemaBackupService.java:418-446,724-731` 按库建仓，提交整库 BACKUP 即写最近时间。无在用数据，整体删除：`ComputeSourceController.java:174-222` 和 `DorisClusterController.java:254-301` 两套 schema-backups 接口、`api/doris.js:41-46,123-145` 和 `views/settings/DataSourceManagement.vue:34-39` 展开行一并删除。 |
| 作业 | `backend/app/src/main/java/com/onedata/portal/DataPortalApplication.java:15-16` 启用 Spring 调度及异步。用新的分钟任务取代 `scheduled/SchemaBackupAutoTask.java:27-45`，沿用 `service/InspectionService.java:71-77` 行锁模式。Dolphin 只负责受影响工作流。 |
| 数据源 | 选库表复用 `service/ComputeSourceService.java:286-301`。系统作业限定 `service/DatasourceSubjectAccessService.java:116-130,170-210` 的单一计算源。扩展 `service/DorisConnectionService.java:766-797` 的 SHOW PARTITIONS 读列，现有时间字段不足以判变。 |
| 存储 | `entity/MinioConfig.java:25-36`、`service/MinioConfigService.java:43-55,67-99` 提供环境、密钥和启停。把 `service/SchemaBackupService.java:457-472,491-534` 中 #685 的判重、地址核对和 S3 属性构造迁入新仓库服务。 |
| 首页 | `service/PlatformStatusService.java:75-92,193-221`、`views/home/HomeView.vue:295-299` 当前只统计配置和最近提交。改为成功时间、失败库数、用量与上限，跳到数据备份。 |

## 门户账表

GitHub main 与工作树一致，`backend/app/src/main/resources/db/migration/` 最高为 `V85__data_task_lineage_manual.sql`，新增 **`V86__data_backup.sql`**，同时删除旧表 `schema_backup_config`（V36/V37 建，无在用数据）。MySQL 8 中 ID、字节数用 BIGINT，物理名按源端大小写精确匹配。以下省略主键和通用时间列。

| 表 | 关键字段与约束 |
|---|---|
| `backup_policy` | 单行 id=1，minio_config_id、bucket、full_weekday/time、window_start/end、retention_weeks、cap_bytes、used_bytes、measured_at、warning_since。未配置不调度。 |
| `backup_repository` | cluster_id、repo_name、minio_config_id、bucket、base_path、状态 ACTIVE/RETIRED、实测字节。唯一 (cluster_id, repo_name)，按计算源串行建仓，每源固定一仓 `odw_backup_c<id>`。 |
| `backup_scope` | 唯一 (cluster_id, db_name)，mode=ALL/EXCLUDE/ONLY、tables_json、enabled、active_run_id。移出置停用并保留行，历史恢复仍用此行互斥。库不挂 space_id。 |
| `backup_run` | scope_id、repo_id、业务日、类型 FULL/DELTA/RESTORE/RECOVER、尝试号、round_id、snapshot、backup_timestamp、Doris job_id、状态/步骤、起止/预计结束、实际字节、脱敏原因。索引 (scope_id,业务日,类型,尝试号)，新快照名按 run_id 唯一生成。恢复另存发起人、空间、表、目标日、原表 ID、保留名、链和当前位置，以及本步提交时间（V90 `step_submitted_at`，按应用时钟写，判断作业迟迟不出现）。状态另有 DELETING / EXPIRED 表示整轮过期后的清理中和已清理。 |
| `backup_item` | 主键 (run_id,table_name)，表 ID、WHOLE/PARTITIONS/ABSENT、结构哈希、当日整表单副本字节、分区 JSON（名、范围、PartitionId、VisibleVersion、字节、副本数、是否入快照）。按表名索引。ABSENT 只记移出或消失的边界。 |
| `backup_pause` | (run_id,workflow_id)，Dolphin 环境、项目、工作流编码、schedule_id、原状态和暂停、恢复进度。仅保留尚在保护的行，以 workflow_id 唯一约束防止并发恢复提前启用调度。 |

有快照的成功全量以 run.id 为轮号。增量引用同库同仓最近成功全量。只把成功项并入变化基准，先按轮内表名找最近整表，再按日覆盖分区。无变化日记成功空运行，不造快照。范围为空不切轮。删除或退出范围后不再给出新的日期，重新出现从整表起算。记录失败、等待、过期状态，避免将不可用快照列入恢复链。

## 存储与备份流程（U1、U2）

1. **保存**。管理员在 MinIO 手建 bucket。现有 `backend/pom.xml:28-38`、`backend/core/pom.xml:10-96` 未声明 S3 客户端。core 新增 AWS SDK for Java 2.x 同步 `software.amazon.awssdk:s3`，父 POM 锁版。可沿用 endpoint、region、path-style 和凭据，直接分页列举、批删及检查逐项错误。保存时 HeadBucket、列前缀、写删唯一探针，不建桶。凭据不进账表、响应、日志或错误 SQL。
2. **建仓**。首次使用先 SHOW REPOSITORIES，核对名字和 Location，缺失才 CREATE REPOSITORY WITH S3，使用 `s3.*`（失败回退 `AWS_*`），不带 IF NOT EXISTS（A1）。每计算源固定一仓 `odw_backup_c<id>` → `s3://<bucket>/c<id>/`。同名异址拒绝。锁定已引用环境地址，防止停用、删除或改指计算源（扩展 `service/ComputeSourceService.java:168-170,197-205`）。一旦存在备份仓库，全局设置中的 MinIO 环境与 bucket 锁定不可更换（2026-12-23 用户确认，不做换仓和代次仓库）。
3. **调度**。按后台统一时区，以窗口开始日为业务日，支持跨零点，全量时刻须落窗内。每分钟扫描，首次或上次应做全量未成功的库在下个可用窗口做全量，正常全量日等到设定时刻，其余日窗口开始做增量。窗口只限制启动。短事务锁 scope 行，检查当天记录与占用，自动触发只建一次，重试另记尝试并按当前成功基准重算。显式重试也走相同互斥，窗口外拒绝重试。
4. **串行**。同库 BACKUP/RESTORE 共用一个占用，覆盖恢复整条链及回滚（A9，[Doris BackupHandler:323–329](https://github.com/apache/doris/blob/2.1.11-rc01/fe/fe-core/src/main/java/org/apache/doris/backup/BackupHandler.java#L323-L329)）。提交前再查 SHOW BACKUP/RESTORE，外部作业同样阻挡。PR 1 中目标库被占用时直接记 SKIPPED 并写明原因，下次窗口补差；备份在恢复后排队的 WAITING 状态延至 PR 3 随恢复一并实现。不同库独立推进。
5. **生成清单**。每晚重列库表后应用三种范围，ONLY 不能为空。全量显式列全部入选表。增量按分区名比较 `(PartitionId, VisibleVersion) != 上次成功值`，包含覆盖写换 ID 且版本回退。结构哈希覆盖列、键、分区定义和分桶，剔除具体分区枚举，避免新增分区引发整表。新增表、加列、同名重建、删除分区或范围改变、变化的非分区表做整表基线（A8）。单库合并为一条 `BACKUP SNAPSHOT db.s TO r ON (t PARTITION (p1221,p1222), dim)`（A2、A9）。清单空则不发 SQL，严禁省略 ON 意外备全库。
6. **确认结果**。先落提交意图及采样值，再由有并发上限的异步任务执行。每次扫描只推进就绪步骤，外部等待不占数据库事务或调度线程。按库、标签和新 job_id 跟踪 SHOW BACKUP 到 FINISHED，再从 SHOW SNAPSHOT 取 OK 的真实时间戳并核对清单（A2）。提交前采样值随成功事务生效，不用完成后读到的更高版本。失败记录原因且整条作业不推进基准。重启先查已提交作业，同一步条件更新只认领一次，结果不明时保留占用并告警，不盲重发。

## 容量与过期（U3、U4）

- **用量与上限控制**取所有活跃仓独立前缀的对象字节和，按快照归库，含移出后的留存。备份、清理后及定时重算，失败保留上次值并显示采样时间。不做容量预估（2026-12-23 用户确认）：首次达到或超过 80% 触发预警，降至 80% 以下后重置；当实测用量达到或超出上限时，拒绝新增备份库或扩大范围（如由排除/指定改为整库、增加指定表、减少排除表），已有备份继续运行，缩小范围与移出库始终不受阻。
- **清理**以当天减 `7W−1` 天为最早日。仅当同库有更新的成功全量且旧轮最后覆盖日早于最早日才整轮清理，包含无变化日，绝不按全量创建日单删。已移出库以停止覆盖日封轮，整轮到期可清。锁库检查恢复引用、Doris 活动作业和仓归属，标记 DELETING 后逐份删 `<base>/__palo_repository_<repo>/__ss_<snapshot>/` 下对象，复列为空才记 EXPIRED。部分失败按原前缀重试。不得删 `__repo_info`、根前缀或未归属对象，不用生命周期规则或 DROP SNAPSHOT（A4）。

## 接口、可见性与页面

路径相对 `/api/v1`，沿用 Result 和分页结构。标识符只从已校验的源、账表及可见对象取值，逐段引用。禁止请求指定仓、快照链、执行 SQL 或调度 ID。

| 权限及路径 | 合约和入口 |
|---|---|
| 平台 `@RequireRole("admin")`，`/data-backup` | GET/PUT `/settings`（建仓后锁定 MinIO/bucket），GET/PUT `/scopes`（按源筛选，以源+库保存；实占 ≥ 上限时禁新增/扩范围），DELETE `/scopes/{id}`，GET `/runs`、`/runs/{id}`，POST `/runs/{id}/retry`。选项复用 `ComputeSourceController.java:97-101` 和 `api/settings.js:84-93`。 |
| 当前空间 ADMIN，`/spaces/{spaceId}/data-backup` | GET `/summary`、`/runs?status=&keyword=&page=&size=`、`/runs/{id}`、`/tables`、`/dates`。POST `/preview` 返回链摘要、占用、预计时间、直接读写任务、拦截原因和找回选项。POST `/manual-sql` 另收目标库仅生成文本。POST `/restores` 收源、库、表、模式和日期，历史恢复必传 confirmed=true。重查权限与条件，返回 runId，记录页轮询。 |
| 有表访问权的所有角色 | GET `/tables/{id}/backup-status`，仅返回范围、最近成功时间和类型。复用 `service/TableVisibility.java:9-17`，在 `views/TableDetail.vue:12-24` 显示最近备份、尚待首备或未纳入范围，无操作。 |

- `service/SpaceAccessService.java:122-150` 绑定当前空间并调用 requireTableWriter。用 `service/DataTableService.java:192-193` 同一路径 `DatasourceSubjectAccessService.databases(clusterId)`（:348-371）判库，现存表再查 isVisible（:240-275）。已删表须由后台确认物理不存在且来自该可见库的账表或 Doris 回收站，不能拿空间账号查不到表当作已删。不可连接则拒绝。筛选在计数、分页、展开、搜索、手动 SQL 和恢复前执行，异步改表前复核。平台配置与通知反查各 active 空间数据源，以其 ADMIN 账号枚举同一 namespaces（:35-43,213-223），不使用平台账号推断空间权限。
- `router/navigation.js:11-21,37-57,66-86`、`views/settings/ConfigurationManagement.vue:26-32,55-60` 增加 `/settings?tab=backup`。按图 11–12 展示只读设置和编辑抽屉、80% 用量线、失败重试、备份对象与运行记录。对象每库一行，列可见空间、范围、最近全量/增量、实占、最近结果，添加/编辑共用抽屉，移出确认保留至到期。数据开发 `/backup` 仅当前空间 ADMIN 可见，图 13 单页展示用量与周期、失败筛选、库表搜索、分页、每库每次运行及展开明细，含恢复与回滚结果。开发无菜单及直达权限。
- 启用 `dto/portal/NotificationModels.java:14-28` 的 BACKUP 占位，按事件分收件人。复用 `service/NotificationService.java:246-259,273-290,416-433` 的偏好、去重和收件人查询。备份失败按运行及接收范围通知平台和可见空间管理员，容量仅平台管理员，恢复 NEEDS_ATTENTION 通知平台管理员和发起人并在解除前每天重发。消息读取时复查可见性。扩展 `dto/portal/ObjectRef.java:7-16`、`utils/objectLocation.js:13-41`。待处理由未解决失败和当前容量计算，成功或回落消除。调整 `service/PendingService.java:25-55` 与 `views/home/HomeView.vue:27,85,243-245,312-314` 的空间前置条件，确保无空间成员身份的平台管理员也能收到。

## 整表恢复状态机（U5、U6）

1. **预检 → 占库**。图 14–16 从账表取保留期内的成功日期。按目标日定位轮，取该表在轮内最近 WHOLE（通常为该轮全量，新增或加列后从新的整表起），顺序应用截至当日所有该表增量。空日沿用前一状态，失败/漏跑日标示不可选，链缺件拒绝，不扫 MinIO。弹窗列停用时间、保留名和核对后删除提示。用历史耗时估计，冷启动参考 A5 的单 BE 速率和每步固定耗时。未勾选不得启动。手动命令用同一链和自选目标库，提示 DBA 用 ADMIN 账号逐步等完成，平台不执行。
2. **容量复核**。与 #691 共用 SHOW BACKENDS 解析，替换 `service/HealthCheckService.java:257-280` 的 DiskUsage 默认零。按 A10 仅计 Alive、非 SystemDecommissioned、TotalCapacity>0 的 BE，统一单位。新增占用 R 为链回放峰值的各分区单副本大小乘原副本数之和。原表改名保留，合计占用为原表加 R，当前 AvailCapacity 已扣原表，不能再扣一次。若 `(ΣAvailCapacity−R)/ΣTotalCapacity < 20%`、任一 MaxDiskUsedPct ≥80%（低于 Doris 2.1.11 默认 storage_high_watermark_usage_percent=85%；95% 的 storage_flood_stage_usage_percent 会拒绝恢复；用户 2026-12-23 确认）或数据不完整则拒绝。取单副本量参考 `service/DorisConnectionService.java:234-266` 按 tablet 去重，避免把 [分区 DataSize](https://github.com/apache/doris/blob/2.1.11-rc01/fe/fe-core/src/main/java/org/apache/doris/common/proc/PartitionsProcDir.java#L373) 的[副本总和](https://github.com/apache/doris/blob/2.1.11-rc01/fe/fe-core/src/main/java/org/apache/doris/catalog/Tablet.java#L499-L502) 再乘一次。
3. **保护 → 暂停**。反向查询 `mapper/TableTaskRelationMapper.java:21-30,49-57` 的表、read/write 任务和工作流关联，含原库原名的已删表引用。保护全部直接关联工作流，界面隐藏无权查看的任务名。按 workflow 的目标环境、项目和编码分页查实例与调度，非终态或查询不确定均阻断。使用 `service/dolphin/DolphinOpenApiClient.java:633-659,776-802` 增设严格读，避免空页吞错和 `service/DolphinSchedulerService.java:1068-1089` 的最近 100 条限制。
4. 先持久化保护清单，只暂停原 ONLINE 定时调度，回读后再次检查实例。抽取 `service/WorkflowScheduleService.java:198-238` 中调用 `service/DolphinSchedulerService.java:548-595` 的定向上下线及本地状态更新，保留用户入口鉴权。保护期阻止手动启动、补数、重跑和重新上线（`service/WorkflowExecutionService.java:36-51,68-88`、`service/WorkflowExecutionMonitorService.java:163-173`）。暂停部分失败且未动表时撤销已做的暂停。外部直连读写无法由血缘阻止，确认前提示维护期停读写（A10）。
5. **改名 → 回放 → 核对**。原表在则记录物理 ID，确认 `t_bak_yyyyMMdd` 空闲后执行 `ALTER TABLE db.t RENAME t_bak_yyyyMMdd` 并核实 ID。原表已删则跳过。每步执行 `RESTORE SNAPSHOT db.s FROM r ON (t) PROPERTIES ("backup_timestamp"="<账表值>", "reserve_replica"="true")`，增量只列该表对应 PARTITION。每步等 SHOW RESTORE 对应作业 FINISHED，禁止 AS、只回最后增量或写死三副本（A3、A6、A9、A10）。核对原名、结构、分区清单，发布 `service/MetadataRefresh.java:9`，由 `scheduled/DataSourceMetadataAutoSyncTask.java:152-162` 采集原表及保留表。
6. **直接找回分支**。候选表为可见库的账表和 [SHOW CATALOG RECYCLE BIN](https://github.com/apache/doris/blob/2.1.11-rc01/fe/fe-core/src/main/java/org/apache/doris/analysis/ShowCatalogRecycleBinStmt.java#L41-L63) 中的表。原名空闲且库 ID 和表匹配时优先展示找回，按 DropTime 和实际 catalog_trash_expire_second（默认 86400）估剩余时间。无备份配置的库仅建停用的 scope 行用于互斥。共用读写保护，跳过下载容量与改名，重查回收项后执行 `RECOVER TABLE db.t`，核对找回对象并采集（A6）。过期后有历史备份才提示重选日期，不静默回放。门户回收站为改名机制（`service/DataTableService.java:734-751,765-795`），沿用原入口。
7. **失败 → 回滚或人工处理**。先确认 Doris 作业已终止，只删能确认属于本次回放的原名半成品。将保留表改回，验证原名物理 ID 与恢复前一致才恢复调度。原表本已删除且回放失败、归属不清、回滚失败均保留暂停和占用，记录 NEEDS_ATTENTION 并通知发起人和平台管理员。连接中断或重启先对账作业、原表及保留表身份，不能把超时当终止。
8. **恢复调度 → 完成**。成功或已验证回滚才逐个恢复本次暂停的调度，核对线上状态后释放保护和库占用，通知发起人，回滚同时通知平台管理员。恢复调度失败仅重试未成功项并告警，不重复回放。人工处理时由平台管理员按手册核实原名数据、Doris 作业终态及调度清单后解除保护，禁止自动解锁；解除前首页待处理一直保留，每天提醒平台管理员和发起人。

## 旧功能删除

2026-12-22 用户确认旧「表结构备份」没有在用的数据，不做迁移和旧快照导入。同一变更删除 `SchemaBackupService`、`SchemaBackupAutoTask`、`SchemaBackupConfig` 及其 mapper/DTO、两套 schema-backups 接口、`api/doris.js` 旧方法、`SchemaBackupManager.vue` 和相关测试，V86 删除 `schema_backup_config`。旧命名的 Doris 仓库（`repo_<计算源>_<库>`）不由平台接管，需要时由 DBA 手动处理。
