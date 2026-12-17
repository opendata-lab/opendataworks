# 调度账号与数据源统一（#591）· 端到端验收报告（2026-12-17）

**结论：未通过（阻塞性缺陷 Bug #1）。** 在未修改产品代码的 #591 候选构建上，**所有 Doris 及未填库名的 MySQL 空间数据源都无法同步到 DolphinScheduler 3.2.2**——`DolphinDatasourceSyncService.buildPayload` 传出 `"database": ""`，被 DolphinScheduler 3.2.2 的 `AbstractDataSourceProcessor.checkDatabasePatter`（正则 `^[a-zA-Z0-9\_\-\.]+$`）以 `IllegalArgumentException: database name illegal`（API `10033: create datasource error`）拒绝。

在额外进行的**诊断性探针**中（不改产品代码，仅在库里将 `doris_cluster.database_name` 临时设为 `information_schema`，并向 stock `odw-acc-sp-dolphin` 补入 `mysql-connector-j-8.0.33.jar`），下游的 Dolphin 数据源创建（`odw_s2_ds2`）、原地密码轮换（`PUT /datasources/1`）、SQL 任务发布与运行（实际执行账号 `odw_acc_sp_sales_sched`）、跨库写入被 Doris 拒绝（`LOAD command denied`）、改密后不重发再次运行成功、以及停启 Dolphin 后的恢复同步均全部跑通，确认 **Bug #1 是唯一阻塞核心链路的后端产品缺陷**（另发现 2 处中/轻度缺陷，见下文）。

- 设计：[调度账号与数据源统一（#591）设计](../design/2026-12-17-scheduler-account-design.md)
- 被测版本：`feat/591-scheduler-account` @ `676f6fb5`（PR #658 draft），候选镜像 `odw-backend:591-cand` / `odw-frontend:591-cand`
- 基线：2.0 候选镜像 `odw-backend:space-cand3` / `odw-frontend:space-cand2`（Flyway V75），升级执行 V76
- 环境：Compose 验收栈 `odw-acc-sp`（门户前端 `127.0.0.1:18381`，后端 `127.0.0.1:18382`，MySQL `odw-acc-sp-mysql`）、本机 Doris 2.0.15（`172.30.80.2:9030`）、DolphinScheduler 3.2.2 standalone（`odw-acc-sp-dolphin`，`127.0.0.1:18312`）
- 证据：[Playwright 脚本](2026-12-17-scheduler-account-acceptance/scripts/)、[页面截图](2026-12-17-scheduler-account-acceptance/screenshots/)。验收结束已恢复 2.0 门户库备份与 2.0 镜像，并清理验收期间新建的 Doris 账号与测试行。

## 逐锚点结论（基于未修改的 #591 构建）

| # | 验收锚点 | 方式 | 未改代码结果 | 诊断探针结果（绕过 Bug #1 + 补齐 JDBC 驱动） | 说明与关键证据 |
|---|---|---|---|---|---|
| 1 | 升级：V76 生效；存量空间数据源带调度账号（复制自开发账号）；一次性迁移日志列出绑定/未绑定 SQL 任务 | 升级 + DB + 日志 + 页面 | **NOT PASSED**（升级/任务迁移通过，初始 Dolphin 同步失败） | N/A | V76 成功（`75 -> 76`，0.102s）；`主 Doris`/`sales_doris`/`crm_mysql` 均生成 `SCHEDULER` 行（`sales_doris` 编辑弹窗预填 `odw_acc_sp_sales_rw`，见 `02-upgrade-sales-doris-dialog.png`）。因 2.0 基线库 `data_task` 为空，备份后在升级前预置 2 条存量 SQL 任务：`acc591_legacy_bound`（关联 `odw_acc_sp_sales.orders`）自动绑定到 `space_datasource_id=2`（`odw_s2_ds2`）并记录 INFO；`acc591_legacy_unbound`（无表关联且空间有 2 个源）保持 `NULL` 并输出 WARN（`reason=未能唯一匹配本空间数据源`），UI 显示原 Dolphin 数据源提示（`06-a1-legacy-unbound-drawer.png`）；`scheduler_account_migration.completed=1`。但初始同步阶段 `sales_doris` 与 `crm_mysql` 因 **Bug #1** 均报 `API Error 10033: create datasource error`（`01-upgrade-sales-datasources.png`）。 |
| 2 | alice 编辑 `sales_doris`：调度账号必填（留空被拒）；设为 `odw_acc_sp_sales_sched` 保存；Dolphin 列表出现 `odw_s2_ds2` 且用户为该账号 | 页面 + Dolphin API | **NOT PASSED**（门户校验/保存通过，Dolphin 创建失败） | **PASS**（`id=1`，`name=odw_s2_ds2`，`user=odw_acc_sp_sales_sched`） | 清空调度用户名点击「验证并保存」被拒：`参数错误: 请填写调度账号`（`03-a2-empty-scheduler-rejected.png`）。填入 `odw_acc_sp_sales_sched` / `SalesSched_2026` 通过 Doris 身份校验并保存到门户库（`roIsolated: true`），但同步 Dolphin 因 **Bug #1** 失败（`04-a2-after-save-sales-doris.png`），Dolphin `GET /datasources` 为空。诊断探针中设 `database_name='information_schema'` 后重保存即成功同步并创建 `odw_s2_ds2`（`20-probe-a2-sales-doris-synced.png`）。 |
| 3 | bob 创建 SQL 任务（单一数据源下拉，仅含「销售分析」源，显示「使用调度账号运行」），写入 `odw_acc_sp_sales`，发布并运行 → Dolphin SUCCESS；Doris 验证由调度账号写入 | 页面 + API + Dolphin + Doris | **NOT PASSED**（UI 与草稿保存通过；发布被 Bug #1 阻塞；执行还受环境缺 MySQL 驱动阻塞） | **PASS**（Dolphin `inst id=1` `SUCCESS`，Doris 写入 `CURRENT_USER()` 为 `odw_acc_sp_sales_sched`） | UI 确认单一「数据源」下拉仅列 `crm_mysql`、`sales_doris`（`08-a3-a4-bob-datasource-dropdown.png`），显示「使用调度账号运行」；DataStudio 选中 `sales_doris` 后点击「存为任务」正确预选 `sales_doris`（`21-probe-studio-save-as-task-preselected.png`）；缺 `spaceDatasourceId` 的 SQL 任务 API 返回 `400: 参数错误: SQL 任务必须选择本空间数据源`；草稿保存写入 `spaceDatasourceId=2`、`datasourceName=odw_s2_ds2`（`10-a3-bob-saved-draft-task.png`）。诊断探针下 deploy/online 生成 `taskParams.datasource=1, type=DORIS`，运行 `SUCCESS`，`odw_acc_sp_sales.orders` 新增行 `99591` 记录 `SUBSTR(CURRENT_USER(),18,20) || SUBSTR(CURRENT_USER(),38,20) = "odw_acc_sp_sales_sched'@'%'"`。 |
| 4 | 隔离：不能选「财务」源（UI 下拉无、API 强传 id 被拒）；调度账号无 `fin` 权限 → 写 `fin` 的任务在 Dolphin 报 Doris 权限错误 | 页面 + API + Dolphin + Doris | **NOT PASSED**（UI 与 API 隔离通过；Dolphin 运行被 Bug #1 阻塞） | **PASS**（Dolphin `inst id=3` `FAILURE`，报 `LOAD command denied ... odw_acc_sp_sales_sched ... odw_acc_sp_fin: ledger`） | 在空间 3（「财务」）建 `fin_doris`（id=4）后，bob 在「销售分析」下拉不可见 `fin_doris`（`08-a3-a4-bob-datasource-dropdown.png`）；API：`GET /v1/spaces/3/datasources/options` 返回 `403 无权访问或修改该空间`；`POST/PUT /v1/tasks?spaceId=2` 强传 `spaceDatasourceId=4` 均返回 `403 数据源不属于当前空间`。诊断探针下任务 `acc591_fin_write_denied` 用 `sales_doris` 写 `odw_acc_sp_fin.ledger`，Dolphin 运行 `FAILURE`，日志含 Doris `SQLSyntaxErrorException: LOAD command denied to user 'default_cluster:odw_acc_sp_sales_sched'@... for table 'internal: default_cluster:odw_acc_sp_fin: ledger'`，`ledger` 表无写入。 |
| 5 | 修改调度账号密码（Doris 与门户）→ 原 Dolphin 数据源 id 原地更新；已发布工作流不重发再次运行成功 | 页面 + API + Dolphin + Doris | **NOT PASSED**（被 Bug #1 阻塞） | **PASS**（Dolphin `id=1` 原地更新 `same_id=True`，不重发运行 `inst id=2` `SUCCESS`） | 诊断探针中在 Doris 修改 `odw_acc_sp_sales_sched` 密码并在门户 UI 更新保存后，Dolphin `PUT /datasources/1` 原地更新（`id` 保持 `1`，`updateTime` 刷新，`33-probe-a5-rotated-v4.png`）；不重新发布工作流直接执行 `acc591_sales_wf`，Dolphin `inst id=2` `SUCCESS`，`odw_acc_sp_sales.orders` 写入第 2 行 `99591`。 |
| 6 | 停止 Dolphin 容器 → 保存数据源仍成功且列表标「调度未同步」；发布引用它的流程失败并提示「数据源未同步到 Dolphin，请在数据源页重新保存」；重启 Dolphin 后重保存恢复同步 | 页面 + API + Docker | **NOT PASSED**（停机保存/标记/发布拦截通过；重启后恢复被 Bug #1 与 Bug #2 阻塞） | **PASS**（重启且清掉旧连接池后，带 `information_schema` 重保存恢复 `SYNCED`） | 停止 `odw-acc-sp-dolphin` 后，alice 保存 `sales_doris` 仍 HTTP 200，提示 `数据源已保存，但调度未同步：I/O error ...`，列表标红色「调度未同步」（`30-a6-dolphin-stopped-saved.png`）；UI 与 API 发布 `acc591_sales_wf` 均失败并精准返回 `数据源未同步到 Dolphin，请在数据源页重新保存`（`12-a6-ui-publish-unsynced-error.png`）。重启 Dolphin 后，未改代码因 Bug #1 仍报 10033；另首次 1–2 次请求因旧 HTTP keep-alive 连接池触发 **Bug #2**。 |
| 7 | 面向开发者：无管理权限的 bob 看到提示其联系空间管理员的未同步报错 | 页面 | **PASSED**（存在 1 处轻度排版缺陷 Bug #3） | N/A | bob（DEVELOPER）选择未同步的 `sales_doris` 时显示 `数据源 sales_doris 未同步到 Dolphin，请联系空间管理员`，无管理员跳转按钮（`09-a7-bob-developer-unsynced-warning.png`）；alice（ADMIN）显示 `数据源 sales_doris 未同步到 Dolphin，请在数据源页重新保存（可先保存草稿，发布前须完成同步）。` 与「前往数据源页」链接（`07-a7-alice-admin-unsynced-warning.png`）。 |

## 发现的缺陷与复现步骤

### Bug #1（阻塞 / P0）：`DolphinDatasourceSyncService.buildPayload` 传空 `database` 导致所有 Doris 与无库名 MySQL 源同步 Dolphin 3.2.2 必败

- **位置**：`backend/core/src/main/java/com/onedata/portal/service/DolphinDatasourceSyncService.java:190`（及 `SpaceDatasourceService.java:152` 仅 PostgreSQL 写入 `databaseName`）
- **现象**：同步 Doris（如 `sales_doris`、`fin_doris`）或未填库名的 MySQL（如 `crm_mysql`）空间数据源时，DolphinScheduler 3.2.2 返回 `API Error 10033: create datasource error`，数据源永久处于 `FAILED`（「调度未同步」），进而阻塞所有引用它的 SQL 工作流发布。
- **根因**：
  1. OpenDataWorks 中 Doris 计算源（`doris_cluster`）无 `database_name`（为 `NULL`），MySQL 空间数据源在 `SpaceDatasourceService.java:152` 也不写 `database_name`。
  2. `DolphinDatasourceSyncService.buildPayload` 发送 `"database": ""`：
     ```java
     payload.put("database", StringUtils.hasText(endpoint.getDatabaseName()) ? endpoint.getDatabaseName().trim() : "");
     ```
  3. DolphinScheduler 3.2.2 `AbstractDataSourceProcessor.checkDatabasePatter` 使用正则 `^[a-zA-Z0-9\_\-\.]+$`（要求至少 1 个字符）校验 `database`，空字符串直接抛 `java.lang.IllegalArgumentException: database name illegal`。
- **复现步骤**：
  1. 在 `odw-acc-sp` 启动 `odw-backend:591-cand`（存在默认 Doris 空间数据源 `sales_doris`，`doris_cluster.database_name IS NULL`）。
  2. 观察启动迁移日志或以 `alice` 在「销售分析 → 数据源」编辑保存 `sales_doris`。
  3. 门户返回 `dolphinSyncStatus=FAILED`、`dolphinSyncError=API Error 10033: create datasource error`；`docker logs odw-acc-sp-dolphin` 出现 `java.lang.IllegalArgumentException: database name illegal at AbstractDataSourceProcessor.checkDatabasePatter(AbstractDataSourceProcessor.java:85)`。
- **修复建议（已通过诊断探针验证）**：对 `DORIS` / `MYSQL` 当 `endpoint.getDatabaseName()` 为空时，默认传 `"information_schema"`（所有 Doris/MySQL 账号均有 `information_schema` 查询权限；探针已验证用 `odw_acc_sp_sales_sched` 连接 `jdbc:mysql:loadbalance://172.30.80.2:9030/information_schema` 可正常跨库执行 `INSERT INTO odw_acc_sp_sales.orders ...` 且写 `odw_acc_sp_fin.ledger` 仍被 Doris 拒绝）。

### Bug #2（中 / P2）：Dolphin 重启后 `DolphinOpenApiClient` 复用陈旧 HTTP/1.1 Keep-Alive 连接导致前 1–2 次重保存仍失败

- **位置**：`backend/core/src/main/java/com/onedata/portal/service/dolphin/DolphinOpenApiClient.java`（缓存的 `RestClient`）
- **现象**：停止并重启 `odw-acc-sp-dolphin` 容器且确认 Dolphin 健康就绪后，alice 在数据源页立即点击「验证并保存」，前 2 次同步报错 `I/O error on GET request for "http://odw-acc-sp-dolphin:12345/dolphinscheduler/datasources": HTTP/1.1 header parser received no bytes`，直到旧连接被驱逐后第 3 次才成功。
- **复现步骤**：
  1. 正常同步过一次数据源后执行 `docker stop odw-acc-sp-dolphin && docker start odw-acc-sp-dolphin`。
  2. 等待 `/dolphinscheduler/actuator/health` 返回 200 后，立即在数据源页保存 `sales_doris`。
  3. 观察报错 `HTTP/1.1 header parser received no bytes`；再重复保存 1–2 次后恢复正常。
- **建议**：在 `DolphinOpenApiClient` 对幂等 `GET` 或连接复位/EOF 异常做一次重建连接重试，或为连接池配置更短的空闲校验/关闭策略。

### Bug #3（轻 / UI 排版）：任务抽屉中开发者的未同步红色警告与「使用调度账号运行」同行粘连

- **位置**：`frontend/src/components/TaskEditDrawer.vue:124-137`
- **现象**：`bob`（非管理员）选择未同步的 `sales_doris` 时，`.query-target-hint` 与 `.error-text` 同处 Element Plus flex 容器 `.el-form-item__content` 内且未设 `width: 100%`，当警告文案较短（开发者版）时两者拼在同一行且无间距，渲染为 `使用调度账号运行数据源 sales_doris 未同步到 Dolphin，请联系空间管理员`（见 `09-a7-bob-developer-unsynced-warning.png`）。管理员版因文案较长碰巧折到下一行（`07-a7-alice-admin-unsynced-warning.png`）。
- **建议**：为 `.query-target-hint` 与 `.error-text` 增加 `width: 100%;` 或 `flex-basis: 100%;`。

## 验收环境偏差与说明

1. **存量 SQL 任务预置**：2.0 基线库 `data_task` 为 0 行；为真实覆盖锚点 1 的「自动绑定 / 未匹配告警」两条迁移路径，在备份 2.0 数据库之后、升级 591 之前向 `data_task` 写入了 2 条模拟存量 SQL 任务（`acc591_legacy_bound` 与 `acc591_legacy_unbound`）。恢复 2.0 时已完整还原至 0 行。
2. **Stock Dolphin 3.2.2 镜像缺少 MySQL JDBC 驱动（环境问题，非产品缺陷）**：`apache/dolphinscheduler-standalone-server:3.2.2` 因 GPL 协议未内置 `mysql-connector-j`，执行 `DORIS` SQL 任务时 Dolphin worker 报 `ClassNotFoundException: com.mysql.cj.jdbc.Driver`。诊断探针中临时将本机 Maven 仓库的 `mysql-connector-j-8.0.33.jar` 拷入容器完成实测，验收后已重建纯净 `odw-acc-sp-dolphin` 容器并恢复原 token。
3. **Dolphin standalone H2 内存状态**：锚点 6 停止 `odw-acc-sp-dolphin` 会清空其内存 H2 数据；验收结束后已按规范重建容器并重新写入原 `/Users/miliguo/project/odw-acc-space/dolphin-token` 令牌值。
4. **未覆盖项**：
   - 未实测「空间 `dolphin_config_id IS NULL`（尚未绑定调度环境 → `UNBOUND`）」路径（2.0 验收库中默认空间的 `dolphin_config_id=1` 指向不可达的 `http://localhost:12345/dolphinscheduler`，表现为 `FAILED`）。
   - 未实测 MCP `odw_create_task` / `odw_update_task` 传本空间数据源名称路径。
