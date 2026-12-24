# Doris 数据备份执行计划

> **规模**：PR 1 实测新增 3,628 行（后端生产 2,317、前端生产 518、测试 793），删除旧功能 2,125 行，净增 1,503 行。2026-12-22 用户确认旧「表结构备份」无在用数据直接删除；2026-12-23 用户确认取消容量预估、取消 MinIO 换仓、容量上限改为预警加新增/扩范围限制、WAITING 排队延至 PR 3。详见[设计](../design/2026-12-22-data-backup-design.md)。

## 交付顺序

按依赖拆四个 PR，合并后一次部署。以下为新增行数（PR 1 为实测，PR 2–4 为估计，后端含 SQL，测试含前后端）。每个 PR 描述逐项附锚点结果、证据和未运行原因。

| PR | 交付 | 后端生产 | 前端生产 | 测试 | 合计 | 锚点 |
|---|---|---:|---:|---:|---:|---|
| 1 | 配置、账表、全量与增量、删除旧功能（删旧 -2,125，净 +1,503） | 2,317 | 518 | 793 | 3,628 | U1、U2 |
| 2 | 记录、空间可见性、告警与首页 | 420 | 330 | 300 | 1,050 | U3、空间隔离（读） |
| 3 | 恢复、直接找回、WAITING 排队、调度保护与回滚 | 1,050 | 300 | 500 | 1,850 | U5、U6、空间隔离（写） |
| 4 | 整轮清理与完整恢复演练 | 200 | 0 | 150 | 350 | U4，复验 U1–U6 |
| **合计** | | **3,987** | **1,148** | **1,743** | **6,878** | |

文件位置沿用设计中的目录约定。测试用独立 MySQL 8 门户库、Doris 2.1.11、MinIO 测试桶、Dolphin 测试项目和两个空间。准备一个平台管理员、A/B 各一名空间管理员和一名开发。A 仅见 sales，B 仅见 finance。只在隔离环境中断服务、改表、清对象及推进业务日。

## PR 1　平台配置与每夜备份

- [ ] 合并前重查 main 的 Flyway 尾号。按设计在 `backend/app/src/main/resources/db/migration/V86__data_backup.sql` 建六表并删除 `schema_backup_config`。改 `backend/{pom.xml,core/pom.xml}` 锁定同步 S3 客户端。验证空库和 V85 升级。
- [ ] 新增 `DataBackupController`、`service/backup/` 下的策略、仓库、清单和运行服务及对应 mapper。在 `MinioConfigService`、`ComputeSourceService` 加引用保护。把旧服务的建仓判重和 S3 属性构造迁入新仓库服务。替换 `SchemaBackupAutoTask`，在 `DorisConnectionService` 补齐分区版本。实现分钟扫描、按库占用、重试、完成确认和重启对账。
- [ ] 删除 `SchemaBackupService`、`SchemaBackupAutoTask`、实体/mapper/DTO、两套 schema-backups 映射、`api/doris.js` 旧方法及 `SchemaBackupManager.vue` 展开行，更新引用它们的控制器和授权测试。改 `router/navigation.js`、`ConfigurationManagement.vue`，新增 `api/dataBackup.js`、`DataBackupSettings.vue`，完成图 11–11e。同步调整 `PlatformStatusService` 读数来源，避免继续报旧提交时间。
- [ ] **U1** 从平台设置选已建桶，sales 整库、finance 排除 tmp，每周日 01:00、窗口 01:00–06:00、保留两周。下一窗口查到一座写仓（`odw_backup_c<id>`）、两份 FINISHED 且 OK 的全量，核对 Details 没有 tmp。重复扫描不重复建仓或备份。缺桶、不可写保存失败；建仓后 MinIO/bucket 锁定不可修改；实占 ≥ 上限时禁止新增库或扩大范围，缩小范围与移出库不受阻，移出后历史仍在。
- [ ] **U2** 次夜仅写 p1222、覆盖写 p1221，另设未改表、新表、变化的非分区表和只加列的表。断言每库至多一条 BACKUP，目标表恰含两分区，未改表缺席，其余三张整表。再跑空日、失败后补差和提交后重启，验证空日有记录、失败未推进版本、重启不重发。

## PR 2　可见记录与告警

- [x] 新增 `BackupVisibility`：空间可见库按当前空间账号枚举（`DatasourceSubjectAccessService.databases`），通知收件范围按各空间数据源管理员账号反查（`visibleSpaceIdsByDatabase`）。`NotificationModels` 启用 BACKUP 类别（空间管理员与平台管理员都可收），`ObjectRef` 增加 `BACKUP_RUN`、`BACKUP_CAPACITY`。`BackupExecutionService` 在备份失败提交后发事件，`BackupCapacityService` 首次越过 80% 发事件（时间取整秒，与秒级 `warning_since` 一致）。`NotificationService` 按库失败分别投递平台级与各可见空间的消息，读取时复查空间管理员身份和库可见性；容量只给平台管理员。`PendingService` 由未解决失败和当前容量计算待处理，平台管理员不加入空间也有。首页卡片 `PlatformStatusService` 已在 PR 1 提供用量、上限与失败数，本次 `HomeView.vue` 改为按原型 01 显示并跳到数据备份。
- [x] 新增 `SpaceBackupController`（`/spaces/{spaceId}/data-backup/summary|runs|runs/{id}`，当前空间 ADMIN），表状态接口放在 `DataTableController`（`/tables/{id}/backup-status`，由 `DataSpaceAdvice` 绑定空间）。前端新增 `views/backup/BackupRecords.vue`（`/backup`，仅当前空间管理员有菜单）和共用的 `components/backup/BackupRunsTable.vue`（平台「运行记录」改用它），`TableDetail.vue` 显示备份状态，`utils/objectLocation.js` 映射备份消息。空间页不提供重试，恢复入口在 PR 3。
- [x] **U3**（2026-12-23 本地实测，PR 构建 + MySQL 8 空库 + Doris 2.0.15 + MinIO）：停 MinIO 后 bk2_sales 首次全量失败，原因「在 Doris 中创建备份仓库 odw_backup_c2 失败，请检查 FE 到 MinIO 的连通性与权限」不含密钥；未加入任何空间的平台管理员与 A 管理员各收到消息和待处理，B 管理员和开发没有。恢复 MinIO 后平台重试成功，两人的待处理消失、消息显示已恢复。上限调到实占恰好 80%（22,438 / 28,047 B），仅平台管理员收到容量消息；再次采样不重复发；设置页、首页卡和空间记录页都显示 80%。实测发现并修复：秒级 `warning_since` 被 MySQL 进位导致新消息显示为已恢复；表状态接口未绑定空间。
- [x] **复审修正**（2026-12-23 Astra）：库可见后再逐表过滤（搜索只用看得到的表名、展开明细只列看得到的表、空间看到的失败原因换掉看不到的表名）；重试排队或运行中不算恢复，只看最近一次有结果的备份；容量实测加锁且先写状态再通知；改上限后按已存用量立即重算预警；平台管理员兼任空间管理员只收一条；视图在表详情显示不在备份范围；首页待处理移出「有空间」分支，没加入空间的平台管理员也能看到。
- [x] **空间隔离（读）**：A 管理员只看到 bk2_sales；搜 B 的表名 `ledger`、库名 `fin` 总数为 0；打开 B 的运行 ID 与不存在的 ID 同样返回「运行记录不存在」；访问 B 空间页 403；开发访问记录页 403、菜单无「备份」、直链显示无权限，表详情仍显示该表备份状态。撤销 A 管理员账号对 bk2_sales 的授权后，A 的记录为 0、运行明细不存在、此前的备份消息不再显示。

## PR 3　按日恢复与找回

- [x] 读写保护 `RestoreProtectionService`：按目录反查直接读写该表的工作流（含原库原名的已删表），用现有 `listWorkflowInstancesAtTarget` 查实例（非终态或查询失败都拦），只暂停原本在线的定时调度并记 `backup_pause`，结束后只恢复这些；保护中 `WorkflowExecutionService`、`WorkflowExecutionMonitorService`（停止除外）、`WorkflowScheduleService` 拒绝运行、补数、重跑和上线调度。磁盘用质量 PR 3 的 `DorisBackends`（#691 同一解析）。
- [x] `RestoreChain`（账表算链与可选日期）、`RestoreService`（预检、手动 SQL、状态推进、回滚、回收站找回、平台管理员解除人工处理）、`BackupRecords.vue` 接入 `RestoreTableDialog.vue`，平台运行记录可解除需要人工处理的恢复；恢复结果复用 PR 2 的消息与待处理。实测中修正：回放作业按提交前的 JobId 基线识别（同一快照 Label 会被多次恢复复用）、Doris 拒绝提交按失败回滚；回收站剩余时间按 Doris FE 时钟算；读 FE 配置改用 `SHOW FRONTEND CONFIG`。
- [x] **U5**（2026-12-24 本地实测，PR 构建 + MySQL 8 空库 + Doris 2.0.15 + MinIO）：12-23 全量（p1221=2、p1222=1）、12-24 增量（p1222=3）。往 p1221 插入 3 行脏数据后恢复到 12-23：原名逐分区为 2/1，原表保留为 `orders_bak_20261224`（5/3）；保留表名被占用时预检拦截。恢复到 12-24 两步回放后为 2/3。手动 SQL 按真实时间戳、原名和 reserve_replica 顺序生成（单元测试）；未勾选确认不能提交。未实测：Dolphin 调度暂停/恢复（本地无 Dolphin，由单元测试覆盖），空日与加列后日期（由链计算单元测试覆盖）。
- [x] **U5 保护与回滚**：删掉 12-24 增量快照的 MinIO 对象后再恢复到 12-24：第二步被 Doris 拒绝，删掉回放半成品、保留表改回原名，原名物理 ID 与恢复前相同（27388）、数据不变，记录为失败并注明已回滚。容量低于 20%、单盘 ≥ 80%、实例运行、调度查询失败、同库备份中（带预计结束时间）的拦截，原表已删时失败转人工处理并保持暂停，均由单元测试覆盖，未在本地逐一实测；重启后按 JobId 基线对账，不重复改名或回放。
- [x] **U6**：最后一次快照后加一行，普通 DROP 后在回收期内直接找回：原名回来、新增行在（3 行），没有任何 RESTORE 作业；剩余时间约 24 小时。
- [x] **空间隔离（写）**：看不到的库、看不到的现存表、伪造的表名，日期、预检、手动 SQL、发起恢复和找回都回答「没有找到这张表的备份」，且没有 Doris 或 Dolphin 写操作；别的空间的工作流在预检里只显示「其他空间的工作流」（单元测试）。

## PR 4　整轮清理与上线演练

- [x] 在 `service/backup/` 的仓库服务和分钟任务接入清理，逐份校验归属、活动引用和前缀。更新 `docs/handbook/features/users-and-data-permissions.md` 及备份操作说明，写明失败处置、手动命令与回退边界。
- [x] **U4** 用可控时钟生成多轮真实小快照，令最早保留日落在一轮中间。新全量失败或恢复占用时不删。成功且整轮过期后核对旧轮目录清空、实际用量下降、相邻前缀和 `__repo_info` 完整。通过空间页实际恢复最早日，逐分区对照留存行数。覆盖批删部分失败重试、移出库、换仓及未知对象不删。
- [x] 用发布组合复跑 U1–U6 和空间隔离，留存脱敏的运行 ID、Doris 终态、对象字节、调度前后状态与行数对照。（2026-12-24 在 Doris 2.1.11 上复跑 U1/U2/U4/U5/U6，见 [2.1.11 报告](../reports/2026-12-23-doris-2.1.11-compat.md)「2.2 发布前复查」；U3 与空间隔离不依赖 Doris 版本，沿用 2.0.15 结果）

PR 4 实施记录（2026-12-24）：清理在 `BackupCleanupService`，由 `DataBackupScheduler` 分钟任务调用；没有改仓库服务，归属校验放在清理服务里（仓库属于同一计算源、快照名对得上运行 ID、前缀必须是单个快照目录）。U4 在 Doris 2.0.15 + MinIO 上实测，运行日期改写成过去的日期来模拟多轮，没有用可控时钟；部分删除失败重试、库被占用或有 Doris 活动作业时不删由单测覆盖；换仓已于 2026-12-23 取消，不再验证。U4 实测中发现恢复的两个问题并在本 PR 修复：判断「提交后 10 分钟看不到作业」用了 MySQL 生成的 `updated_at`，时区不一致时提交后马上误判（新增 V90 `step_submitted_at`）；回滚把看不到的作业当成已取消，Doris 作业随后完成并覆盖了已改回原名的原表（回滚前改为等作业出现或结束）。

## 验证、上线与回退

每个 PR 按改动选最小集合。后端用 `backend/mvnw -f backend/pom.xml -pl core,api -am -Dtest='*Backup*Test,*Restore*Test' -Dsurefire.failIfNoSpecifiedTests=false test`，按 PR 追加通知、待处理、平台状态、血缘及调度测试类，核对实际执行数。Mapper SQL 反射生产注解在 DuckDB 验证，行锁、迁移用 MySQL 8。前端从仓库根执行：

```sh
export NVM_DIR="$HOME/.nvm" && [ -s "$NVM_DIR/nvm.sh" ] && . "$NVM_DIR/nvm.sh" && nvm use &&
  npm --prefix frontend test -- --cache=false Backup RestoreTable HomeView TableDetail &&
  npm --prefix frontend run build
```

**上线**：确认当前提交 CI 通过，检查门户、FE/BE 到存储的连通性、平台账号权限和 Dolphin 测试结果。备份门户库，统一部署后端、前端并执行 Flyway。管理员保存统一设置后检查首窗全量、可恢复日期与用量。

**回退**：停止新提交和清理，先处理在途作业。核对原表、保留表和调度清单，未确认恢复或回滚成功时保持暂停。保留新账表及仓库，回退应用版本。已清理的过期对象不能靠回退应用找回。

## 发布前补充（2026-12-24，#674）

- 用户确认：平台设置的每个备份库加「立即备份」（夜间窗口外可点，有全量时只备变化部分，业务日为当天）；空间备份记录加「操作」列，成功的备份可点「恢复」；恢复从「按日期」改为「按备份点」（某一次成功备份），同一天多次备份只回放到所选那次；记录列表显示开始时间、结束时间和耗时。
- 接口：`POST /v1/data-backup/scopes/{id}/run`；`GET /spaces/{id}/data-backup/restore-points` 取代 `restore-dates`；恢复请求用 `targetRunId` 取代 `targetDate`；V91 给 `backup_run` 加 `target_run_id`、`target_backup_at`。
- 同类产品对照：AWS RDS、ClickHouse Cloud、PolarDB 都在备份列表每行提供「恢复」，阿里云 RDS 库表恢复另有单独表单，与本设计「记录行恢复 + 顶部恢复表」一致。

