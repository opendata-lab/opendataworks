# SeaTunnel 批同步任务 9b 验收报告（模拟上线后真实操作）

- **日期**：2026-12-07
- **验收标准**：遵循 [批同步实施计划](../plans/2026-12-01-seatunnel-batch-sync-plan.md) 任务 9「验收标准：模拟上线后的真实操作」「本地端到端」「上线与回退」，基于 Docker Compose 部署的门户（`deploy/docker-compose.prod.yml` + `deploy/.env`）、DolphinScheduler `3.2.2`、SeaTunnel `2.3.13`、MySQL `8.0`、PostgreSQL `16` 与 Doris `2.0.15`，全部门户操作经 Playwright 驱动真实浏览器界面完成。
- **基线版本（`v1.7.0`）**：Docker Hub 已发布镜像 `mikefan2019/opendataworks-backend:1.7.0`、`mikefan2019/opendataworks-frontend:1.7.0`（Flyway `V61`）。
- **候选版本**：
  - 首轮构建：`a8529a29`（本地构建镜像 `odw-acc-backend:a8529a29`、`odw-acc-frontend:a8529a29`，Flyway `V62–V64`）——完成步骤 1–6，期间暴露 **BUG-1**（门户 UI 补数在 MySQL 8 下报 HTTP 500）。
  - 9b 复测候选：`fdf96221`（PR #542 修复 BUG-1，新增 Flyway `V65`；本地构建镜像 `odw-acc-backend:fdf96221`、`odw-acc-frontend:fdf96221`）——原地升级运行中门户并核验 `V65`，在门户 UI 复跑全部 3 条工作流的 2 天动态补数与单日重跑全部通过，随后执行真实 Dolphin 集成测试（暴露 **BUG-2**）与步骤 7 回退演练。
  - **9c 修复候选**：基于 `origin/main`（`56895fa2`）的分支 `fix/batch-sync-runtime-baseline-normalize`（[PR #544](https://github.com/opendata-lab/opendataworks/pull/544)，代码提交 `d464f6b0`；本地构建镜像 `odw-acc-backend:9c-fix`、`odw-acc-frontend:9c-fix`）——统一运行态基线对齐与差异快照规范化修复 **BUG-2**，复跑真实 Dolphin 3.2.2 集成测试通过，并在候选镜像上补齐 Doris `RANGE` 分区表（`DUPLICATE` / `UNIQUE`）覆盖写全链路实测。
- **总体结论**：**通过（PASSED — 9b 遗留的 BUG-2 已在 9c 修复并经真实 Dolphin 3.2.2 复验通过，Doris 分区表覆盖写已补齐实测通过）**。
  - 9b 阶段结果：步骤 1–5、步骤 6 门户 UI 检查、Addendum（`fdf96221` / V65 门户动态补数复验）及步骤 7 回退演练均 **PASS**；步骤 6e 命中 BUG-2 且 Doris 分区表覆盖写未覆盖，故 9b 阶段记为 NOT PASSED；
  - 9c 复验结果：步骤 6e `WorkflowRuntimeSyncRealIntegrationTest#shouldComparePublishedSeaTunnelWithoutOverwritingDraft` 在真实 DolphinScheduler 3.2.2 下 **PASS**（且 `diffSummary.changed == false`）；Doris `RANGE` 分区 `DUPLICATE` / `UNIQUE` 表覆盖写（含切片列≠分区列保存期拒绝、2 天补数、单日重跑、他日分区完好）**PASS**。详见第 7 节。

---

## 1. 验收结论总表

| 验收项 | 候选提交 | 结论 | 关键证据与备注 |
| --- | --- | --- | --- |
| 步骤 1：v1.7.0 基线部署与 SQL 工作流 | `v1.7.0` | **PASS** | 3 个数据源（id `2,3,4`）测试+采集通过；Dolphin `acc_dolphin`（`191724157083328`）；SQL 工作流 `acc_v170_sql_wf`（id `1`，code `191724690956992`）实例 `1` `SUCCESS`，Doris 基线表 2 日 3 行和 `50.00` |
| 步骤 2：上线前检查、备份与升级到候选版本 | `a8529a29` | **PASS** | `DATAX` 计数 `0`；V61 备份 `174K` 经隔离恢复核验（`max_flyway=61, wf=1, task=1`）；Flyway `V62–V64` 全 `success=1`；旧 SQL 工作流编辑/重发/运行实例 `2` `SUCCESS` |
| 步骤 3：管理员配置（`syncUsername` / 凭据 / Environment） | `a8529a29` | **PASS** | 3 个数据源设置 `syncUsername` 且展示占位符模板无明文密码；宿主机 bind-mount `/etc/odw-sync-secrets.env` 容器内 `600 root:root`；Dolphin Environment `odw_acc_seatunnel_env`（`191724832934592`）绑定 |
| 步骤 4（首轮）：开发态批同步全链路 | `a8529a29` | **PARTIAL** | MySQL 表单 DAG（`15–18`）、版本对比与回滚、定时调度自动触发、PG 非 public YAML DAG（`19–22`）、Doris Duplicate/Unique 覆盖写（`23–25`）、数据集成页全部 PASS；门户 UI 补数命中 **BUG-1** 报 HTTP 500 |
| Addendum：升级 `fdf96221`（V65）并复验门户动态补数 | `fdf96221` | **PASS** | Flyway `V65` `success=1`（`trigger_type` 扩为 `varchar(20)`）；门户 UI `biz_date=$[yyyy-MM-dd-1]` 2 天补数 + 单日重跑在 MySQL（`42–44`）、PG（`45–47`）、Doris 覆盖写（`48–50`）全部通过，落库 7 条 `trigger_type='backfill'` |
| 步骤 5：异常场景与全量分页日志密钥扫描 | `a8529a29` + `fdf96221` | **PASS** | 5a 缺目标表（`33`，不自动建表）、5b 缺密码变量（`34`）、5c 源表改名（`35`）、5d 覆盖写中段失败保他日切片并恢复（`36–39`）均通过；扫描 **77 个任务实例、316 页、42,825 行，0 次明文密码泄露** |
| 步骤 6a–6d：门户血缘、版本对比、导入拒绝、受控运行态差异 | `a8529a29` | **PASS** | 血缘链路完整；版本对比 0 明文 `rawScript`；JSON 与 From Dolphin 导入均按任务名/code 拒绝全部 3 个 `SEATUNNEL` 节点；远端受控改注释被识别为 `taskModified` 且 0 明文脚本泄露 |
| 步骤 6e：`WorkflowRuntimeSyncRealIntegrationTest` | `fdf96221` → 9c 修复分支 | **PASS（9c 复验）** | 9b 在 `fdf96221` 命中 **BUG-2**；9c 统一规范化修复后在真实 Dolphin 3.2.2 下复跑 `shouldComparePublishedSeaTunnelWithoutOverwritingDraft` **1/1 PASS**（`diffSummary.changed == false`，0 报错，未发布草稿保留） |
| 步骤 7：回退演练（恢复 V61 备份 + 切回 `v1.7.0`） | `v1.7.0` | **PASS** | 恢复发版前 V61 备份（`max_ver=61`，61 条迁移）；切回 `v1.7.0` 镜像后通过 UI 执行 `acc_v170_sql_wf` 实例 `51` `SUCCESS`，Doris 基线表完好 |
| 覆盖边界：Doris 分区表 `overwrite`（`DELETE`） | 9c 修复分支 | **PASS（9c 复验）** | 在 Doris 2.0.15 新建 `RANGE(biz_date)` 分区 `DUPLICATE` 与 `UNIQUE`（含 `biz_date` 键）表；验证切片列≠分区列保存期拒绝（`29`），门户 UI 创建任务（`30`）、2 天补数（`31`，`#3/#4`）+ 源改后单日重跑（`32`，`#5`），`p20261129` 完好 `2/200.50`、`p20261130` 更新 `3/621.00` 且 0 重复，10 个任务实例 50 页 6,385 行日志 0 泄露 |

---

## 2. 拓扑、可复跑脚本与环境偏差

### 2.1 部署资产与复跑入口

全部可复跑编排、初始化 SQL、环境变量模板与 Playwright 冒烟脚本已落盘到 [2026-11-30-seatunnel-batch-sync-demo/](2026-11-30-seatunnel-batch-sync-demo/)：

- 基础设施 Compose（独立源 MySQL 8、PostgreSQL 16、DolphinScheduler `3.2.2` standalone + SeaTunnel `2.3.13` 卷挂载）：[docker-compose.acc-infra.yml](2026-11-30-seatunnel-batch-sync-demo/docker-compose.acc-infra.yml)
- 门户叠加层（基于正式 `deploy/docker-compose.prod.yml` 与 `deploy/.env`，仅做端口绑定 `127.0.0.1`、容器名前缀与接入 Doris 网络）：[docker-compose.portal-override.yml](2026-11-30-seatunnel-batch-sync-demo/docker-compose.portal-override.yml)
- 门户 `.env` 模板（占位符，无真实口令）：[acc-portal.env.example](2026-11-30-seatunnel-batch-sync-demo/acc-portal.env.example)
- 业务源/目标初始化 SQL：[acc-init-mysql.sql](2026-11-30-seatunnel-batch-sync-demo/acc-init-mysql.sql)、[acc-init-pg.sql](2026-11-30-seatunnel-batch-sync-demo/acc-init-pg.sql)
- Playwright 全步骤端到端脚本（退出码由真实检查结果决定，支持单步或 `all` 复跑）：[run_portal_smoke.py](2026-11-30-seatunnel-batch-sync-demo/run_portal_smoke.py)

复跑核心命令示例：

```bash
# 1. 启动隔离基础栈（MySQL 8 / PostgreSQL 16 / DolphinScheduler 3.2.2 + SeaTunnel 2.3.13）
docker compose -p odw-acc-infra \
  -f docs/reports/2026-11-30-seatunnel-batch-sync-demo/docker-compose.acc-infra.yml up -d

# 2. 按正式 deploy/docker-compose.prod.yml + deploy/.env 启动门户（叠加本地端口与网络覆盖）
cp docs/reports/2026-11-30-seatunnel-batch-sync-demo/acc-portal.env.example deploy/.env
# （填写口令、JWT 密钥、ODW_CREDENTIAL_KEY 与镜像标签后启动）
docker compose -p odw-acc-portal \
  -f deploy/docker-compose.prod.yml \
  -f docs/reports/2026-11-30-seatunnel-batch-sync-demo/docker-compose.portal-override.yml \
  --env-file deploy/.env up -d

# 3. 经 Playwright 驱动门户 UI 执行步骤（可选 step1..step7 / addendum_v65 / all）
~/.agents/venvs/webapp-testing/bin/python \
  docs/reports/2026-11-30-seatunnel-batch-sync-demo/run_portal_smoke.py step1
```

### 2.2 环境与执行偏差说明

1. **复用既有 Doris 实例**：本机磁盘余量不足以再起第二套 Doris，按任务要求复用运行中的 `odw-doris-fe-1` / `odw-doris-be-1`（`172.30.80.2:9030/8030`，Doris `2.0.15`，`@@global.time_zone = Etc/UTC`），仅新建专用库 `odw_acc_dw` 与专用账号 `odw_acc_doris_meta`、`odw_acc_doris_sync`（验收结束已全部清理删除）。为与该 Doris 时区对齐，Dolphin Environment 中设置 `export TZ=UTC`。
2. **门户 Compose 端口与网络叠加**：门户主文件直接采用 `deploy/docker-compose.prod.yml`、`deploy/.env` 及 `scripts/lib/site-config.sh:ensure_site_configs` 生成现场配置，但额外叠加最小 `docker-compose.portal-override.yml` 将宿主机端口映射到 `127.0.0.1:13306 / 18080 / 18081`、容器前缀设为 `odw-acc-portal-*`，并把 `backend` 接入 `odw-doris_doris` 外部网络（未改动 `deploy/docker-compose.prod.yml`）。
3. **集成测试运行容器**：为使容器内主机名（`odw-acc-dolphin`、`odw-acc-mysql`、`172.30.80.2`）与门户后端完全一致，`WorkflowRuntimeSyncRealIntegrationTest` 在接入 `odw-doris_doris` 网络的 `maven:3.9-eclipse-temurin-17` 容器中执行；执行期间短暂暂停 `odw-acc-portal-backend/frontend` 以保持本机剩余内存高于 Doris BE 阈值，测试完成后立即恢复。
4. **Doris 分区表覆盖写未测**：本轮未在 Doris 上创建 `RANGE` 分区表执行 `overwrite`；仅完成了非分区 Doris `DUPLICATE KEY`、`UNIQUE KEY`（切片列在键内）与 JDBC 覆盖写，已明确标为 `NOT COVERED`。

---

## 3. 分步骤验收证据

### 步骤 1：v1.7.0 线上基线（PASS）

- 启动 `mikefan2019/opendataworks-backend:1.7.0` 与 `mikefan2019/opendataworks-frontend:1.7.0`，Flyway 停留在 `V61`。
- 通过门户 UI 创建并测试 3 个数据源：`acc_doris`（id=`2`，DORIS，`172.30.80.2:9030`）、`acc_mysql`（id=`3`，MYSQL，`odw-acc-mysql:3306`）、`acc_pg`（id=`4`，POSTGRESQL，`odw-acc-pg:5432/odw_acc_pgdb`）；均经门户 UI 完成元数据采集。
- 通过门户 UI 配置并测试 DolphinScheduler：`acc_dolphin`（`http://odw-acc-dolphin:12345/dolphinscheduler`，项目 `odw-acc-project`，code `191724157083328`）。
- 通过门户 UI 新建既有 SQL 工作流 `acc_v170_sql_wf`（id=`1`，code=`191724690956992`，任务 `acc_v170_sql_agg`），发布、上线并执行：
  - Dolphin 实例 `1`：`SUCCESS`
  - Doris `odw_acc_dw.dws_sql_baseline` 校验：`2026-11-29` 1 行金额和 `10.50`；`2026-11-30` 2 行金额和 `39.50`（合计 3 行 `50.00`）。
- 截图：
  - [01-v170-dashboard.png](2026-12-01-seatunnel-batch-sync-verification/01-v170-dashboard.png)
  - [02-v170-datasources.png](2026-12-01-seatunnel-batch-sync-verification/02-v170-datasources.png)
  - [03-v170-metadata-sync.png](2026-12-01-seatunnel-batch-sync-verification/03-v170-metadata-sync.png)
  - [04-v170-dolphin-config.png](2026-12-01-seatunnel-batch-sync-verification/04-v170-dolphin-config.png)
  - [05-v170-sql-workflow-run.png](2026-12-01-seatunnel-batch-sync-verification/05-v170-sql-workflow-run.png)

### 步骤 2：上线前检查、备份与升级到候选版本（PASS）

- 上线前 SQL 核对：`SELECT COUNT(*) FROM data_task WHERE dolphin_node_type = 'DATAX'` 返回 `0`。
- 停止 `backend`/`frontend`，使用 `mysqldump` 导出发版前完整 V61 备份（`174K`），并在隔离库执行恢复演练确认 `max_flyway = 61`、`workflows = 1`、`tasks = 1`，随后删除演练库。
- 切换 `deploy/.env` 镜像至候选构建 `a8529a29` 启动：
  - Flyway `V62`（`dolphin config seatunnel environment`）、`V63`（`data task sync config`）、`V64`（`drop data task datax columns`）全部 `success = 1`。
  - 表结构核对：`data_task.task_sql` 为可空 `TEXT`、`sync_config_json` 已新增、4 个旧 DataX 列已删除、`dolphin_config.seatunnel_environment_code` 已新增。
- 通过门户 UI 编辑 `acc_v170_sql_agg` 描述、重新发布并手动触发执行：Dolphin 实例 `2` `SUCCESS`，Doris `dws_sql_baseline` 数据与步骤 1 一致。
- 截图：[06-candidate-upgrade-sql-wf.png](2026-12-01-seatunnel-batch-sync-verification/06-candidate-upgrade-sql-wf.png)

### 步骤 3：管理员配置（PASS）

- 通过门户 UI 为 3 个数据源配置 `syncUsername`：`acc_doris` → `odw_acc_doris_sync`（确认 `feHttpPort = 8030`）、`acc_mysql` → `odw_acc_mysql_sync`、`acc_pg` → `odw_acc_pg_sync`；打开编辑抽屉确认展示可复制的 `export ODW_DS_<clusterId>_SYNC_PWD=...` 占位符模板且不含明文密码。
- 在宿主机原地写入只读挂载文件（权限 `0600`），容器 `odw-acc-dolphin` 内核对 `/etc/odw-sync-secrets.env` 权限为 `600 root:root` 且包含 `ODW_DS_2_SYNC_PWD`、`ODW_DS_3_SYNC_PWD`、`ODW_DS_4_SYNC_PWD`。
- 在 DolphinScheduler 创建 Environment `odw_acc_seatunnel_env`（code=`191724832934592`，含 `JAVA_HOME`、`SEATUNNEL_HOME`、`TZ=UTC` 与 `source /etc/odw-sync-secrets.env`），并通过门户 UI「管理中心 → 调度引擎」绑定到 `acc_dolphin`。
- 截图：
  - [07-admin-doris-sync-config.png](2026-12-01-seatunnel-batch-sync-verification/07-admin-doris-sync-config.png)
  - [08-admin-dolphin-seatunnel-env.png](2026-12-01-seatunnel-batch-sync-verification/08-admin-dolphin-seatunnel-env.png)

### 步骤 4：开发态批同步全链路与 Addendum（`fdf96221` / V65）复验（PASS on `fdf96221`）

#### 4.1 MySQL → Doris → MySQL 表单 DAG（`acc_mysql_dag_wf`，id=`2`，code=`191725234818752`）

- 全部 4 个节点经门户表单搭建并由血缘推导 `SEATUNNEL → SQL → SEATUNNEL × 2` DAG：
  1. `acc_mysql_to_doris_uq`（`append`，MySQL `orders` → Doris `ods_mysql_orders_uq`）
  2. `acc_mysql_doris_agg`（Dolphin `SQL`，汇总写入 Doris `dws_mysql_order_summary`）
  3. `acc_doris_to_mysql_upsert`（`upsert`，Doris `dws_mysql_order_summary` → MySQL `ads_mysql_order_upsert`，字段映射 `total_amount → total_amt`）
  4. `acc_doris_to_mysql_ow`（`overwrite`，`where: order_cnt >= 1`，Doris `dws_mysql_order_summary` → MySQL `ads_mysql_order_overwrite`，字段映射 `total_amount → total_amt`）
- **首轮运行与重跑（`a8529a29`）**：
  - Day 1（`biz_date=2026-11-29`，实例 `15`）与 Day 2（`biz_date=2026-11-30`，实例 `16`）均 `SUCCESS`；核对 MySQL `DATETIME`/`TIMESTAMP` 直写零漂移（`order_id=1001` 落库 `2026-11-29 10:00:00`）。
  - 修改源表 `order_id=1003` 金额 `200.00 → 260.00`，重跑 `2026-11-30`（实例 `17`）：`ads_mysql_order_upsert` 与 `ads_mysql_order_overwrite` 中 `2026-11-30` Beijing 金额由 `250.25` 更新为 `310.25`（当日总和 `621.00`，0 重复行），`2026-11-29` 保持 `200.50` 未受影响。
- **修改 + 重发 + 版本对比 + 回滚**：
  - 通过门户 UI 将 `batchSize` 从 `1000` 改为 `500` 并重新发布；在版本对比页核对差异且响应中无明文 `rawScript` / `ODW_DS_`（仅 `rawScriptHash`）；回滚至上一版本后确认 `batchSize=1000` 恢复。
- **定时调度自动触发**：
  - 通过门户 UI 配置 CRON `0 */1 * * * ? *` 并上线调度，等待 Dolphin 自动触发 `SCHEDULER` 实例 `18` `SUCCESS`，`biz_date=$[yyyy-MM-dd-1]` 求值为 `2026-12-06`（写入 `2026-12-06` 2 行金额和 `200.00`，`11-29`/`11-30` 未受影响），随后下线调度。
- **门户 UI 补数（BUG-1 发现与 `fdf96221` / V65 复验）**：
  - 在 `a8529a29` 上点击门户补数触发 HTTP 500（`Data truncated for column 'trigger_type' at row 1`），定位为 **BUG-1**。
  - 按 Addendum 升级运行中门户至 `fdf96221`（PR #542），核实 Flyway `V65`（`task execution log trigger type varchar`）`success = 1` 且 `task_execution_log.trigger_type` 变为 `varchar(20)`。
  - 通过门户 UI 对 `acc_mysql_dag_wf` 执行 2 天补数（`biz_date=$[yyyy-MM-dd-1]`，调度区间 `2026-11-30 12:00:00,2026-12-01 12:00:00`，产出实例 `42, 43`），随后修改源表 `order_id=1003`（`200.00 → 260.00`）并通过门户 UI 单日补数重跑（`2026-12-01 12:00:00`，实例 `44`）：
    - 2 天补数后：`2026-11-29` 2 行 `200.50`，`2026-11-30` 2 行 `561.00`；
    - 单日重跑后：`2026-11-29` 保持 2 行 `200.50` 未变，`2026-11-30` 更新为 2 行 `621.00`（`upsert` 与 `overwrite` 两表均一致，0 重复行）。
- 截图：
  - [09-dev-mysql-form.png](2026-12-01-seatunnel-batch-sync-verification/09-dev-mysql-form.png)
  - [10-dev-mysql-backfill.png](2026-12-01-seatunnel-batch-sync-verification/10-dev-mysql-backfill.png)
  - [11-dev-version-compare.png](2026-12-01-seatunnel-batch-sync-verification/11-dev-version-compare.png)
  - [12-dev-version-rollback.png](2026-12-01-seatunnel-batch-sync-verification/12-dev-version-rollback.png)
  - [13-dev-scheduled-trigger.png](2026-12-01-seatunnel-batch-sync-verification/13-dev-scheduled-trigger.png)
  - [26-addendum-fdf96221-mysql-backfill.png](2026-12-01-seatunnel-batch-sync-verification/26-addendum-fdf96221-mysql-backfill.png)

#### 4.2 PostgreSQL（非 `public` schema）→ Doris → PostgreSQL YAML DAG（`acc_pg_dag_wf`，id=`3`，code=`191737585605312`）

- 源表 `biz_schema.pg_sales`、目标表 `app_schema.ads_pg_sales_upsert` / `app_schema.ads_pg_sales_overwrite` 全部使用非 `public` schema，3 个 `SEATUNNEL` 节点在门户 YAML 视图中编写并混排 1 个 Doris `SQL` 节点 `acc_pg_doris_agg`。
- 首轮 Day 1（`19`）、Day 2（`20`）、源表修改 `sale_id=2002: 180.50 → 230.50` 后单日重跑（`21`：`2026-11-30` East `300.00 → 350.00`、`2026-11-29` `99.00` 未变）以及动态表达式 `$[yyyy-MM-dd-1]` 执行（`22`：`2026-12-06` North `210.00`）全部 `SUCCESS`。
- **时间列实测观测**：`biz_schema.pg_sales` 中 `sale_id=2001` 的 `TIMESTAMP`（`2026-11-29 08:00:00`）直写 Doris 无偏移；但 `TIMESTAMPTZ`（`2026-11-29 08:00:00+00`）在 Doris `@@global.time_zone=Etc/UTC` 且 Worker `TZ=UTC` 下落库为 `2026-11-29 16:00:00`——直接 curl Stream Load 复测证实 **Doris 2.0.15 Stream Load 未显式传 `timezone` 头时默认按 `Asia/Shanghai`（`+08:00`）解析带偏移的 ISO-8601 时间串**（已作为文档缺陷 #2 修正 `deploy/README.md` 并记入 `docs/TODO.md`）。
- **Addendum（`fdf96221` / V65）门户 UI 动态补数**：2 天补数（实例 `45, 46`）+ 源表编辑后单日重跑（实例 `47`）全部 `SUCCESS`；`2026-11-29` 保持 1 行 `99.00` 未变，`2026-11-30` East 由 `300.00` 更新为 `350.00`（West `420.00` 保持不变）。
- 截图：
  - [14-dev-pg-yaml.png](2026-12-01-seatunnel-batch-sync-verification/14-dev-pg-yaml.png)
  - [15-dev-pg-dag-run.png](2026-12-01-seatunnel-batch-sync-verification/15-dev-pg-dag-run.png)

#### 4.3 Doris Duplicate Key & Unique Key（切片列在键内）覆盖写 + 数据集成页（`acc_doris_overwrite_wf`，id=`4`，code=`191738207667904`）

- 节点 `acc_mysql_to_doris_dup_ow`（表单，目标 Doris `DUPLICATE KEY` 表 `ods_mysql_orders_dup_ow`）与 `acc_mysql_to_doris_uq_ow`（YAML，目标 Doris `UNIQUE KEY (biz_date, order_id)` 表 `ods_mysql_orders_uq_ow`）。
- 首轮 Day 1（`23`）、Day 2（`24`）、Day 2 幂等重跑（`25`）全部 `SUCCESS`，两张表均为 `2026-11-29`: 2 行 `200.50`、`2026-11-30`: 3 行 `621.00`，Duplicate Key 表 **0 重复行**。
- **Addendum（`fdf96221` / V65）门户 UI 动态补数**：2 天补数（实例 `48, 49`）+ 单日重跑（实例 `50`）全部 `SUCCESS`，结果一致且 0 重复行；平台库 `task_execution_log` 共落库 `7` 条 `trigger_type='backfill'` 记录。
- 门户「数据集成」（`/integration`）页正常展示上述 `SEATUNNEL` 任务。
- 截图：
  - [16-dev-doris-overwrite.png](2026-12-01-seatunnel-batch-sync-verification/16-dev-doris-overwrite.png)
  - [17-dev-data-integration.png](2026-12-01-seatunnel-batch-sync-verification/17-dev-data-integration.png)
  - [27-addendum-fdf96221-backfill-history.png](2026-12-01-seatunnel-batch-sync-verification/27-addendum-fdf96221-backfill-history.png)

### 步骤 5：异常场景与全量分页日志扫描（PASS）

- **5a 目标表不存在**（`acc_fail_missing_tgt_wf`，wf#`5`，code=`191738366319296`，实例 `33`）：发布后先删除物理目标表再运行，MySQL（`ads_missing_target`）与 Doris（`ods_doris_missing_target`）两个 `SEATUNNEL` 节点均 `FAILURE`，任务日志均报可读错误 `API-11 The sink table not exist`，库内核验两张表均**未被自动建表**。
  - 截图：[18-fail-missing-target.png](2026-12-01-seatunnel-batch-sync-verification/18-fail-missing-target.png)
- **5b Worker 缺少密码变量**（实例 `34`）：从宿主机凭据文件临时移除 `ODW_DS_3_SYNC_PWD` 后触发 `acc_doris_overwrite_wf`，两个节点均 `FAILURE` 且日志明确报数据库认证失败；随后恢复该变量。
  - 截图：[19-fail-missing-secret.png](2026-12-01-seatunnel-batch-sync-verification/19-fail-missing-secret.png)
- **5c 源表改名**（`acc_fail_rename_wf`，wf#`6`，code=`191738690422464`，实例 `35`）：将 `orders_rename_src` 改名后执行，任务 `FAILURE` 且日志报可读 `Table '...orders_rename_src' doesn't exist`；随后改回原名。
  - 截图：[20-fail-source-renamed.png](2026-12-01-seatunnel-batch-sync-verification/20-fail-source-renamed.png)
- **5d 覆盖写中段失败与恢复**（`acc_fail_ow_midwrite_wf`，wf#`7`，code=`191738797245120`）：
  - 先成功写入 `2026-11-29`（实例 `36`，2 行 `300.00`）与 `2026-11-30`（实例 `37`，2 行 `700.00`）。
  - 向 `2026-11-30` 源数据注入超过目标 `VARCHAR(16)` 长度的 `city` 值后重跑 `2026-11-30`（实例 `38`）：在 `DELETE` 完成后 Doris Stream Load 报 `DATA_QUALITY_ERROR` 失败；核对目标表确认 `2026-11-29` **完整保留（2 行 `300.00`）**、`2026-11-30` 为空（0 行）。
  - 修正源表该行后重跑 `2026-11-30`（实例 `39`）：`SUCCESS`，目标表恢复为 `2026-11-29`（2 行 `300.00`）与 `2026-11-30`（2 行 `700.00`）。
  - 截图：[21-fail-overwrite-midwrite.png](2026-12-01-seatunnel-batch-sync-verification/21-fail-overwrite-midwrite.png)
- **全量分页任务日志明文密码扫描**：
  - 扫描范围：步骤 4、步骤 5 及 Addendum（`fdf96221`）全部工作流实例（Process Instance `15–25`、`33–39`、`42–50`），覆盖全部 **77 个 Task Instance**（Task Instance ID `51–88`、`108–109`、`112–113`、`115–117`、`119–120`、`129–158`，含成功与失败节点、全部 `SEATUNNEL` 与 `SQL` 节点）。
  - 扫描统计：**共 316 页、42,825 行日志**（逐页翻至空页），对全部 6 个同步与元数据明文密码做精确子串匹配，**检出泄露 `0` 次**。

### 步骤 6：门户检查与真实 Dolphin 运行态同步集成测试

- **6a 血缘（PASS）**：门户「血缘分析」（`/lineage`）完整展示 `orders → ods_mysql_orders_uq → dws_mysql_order_summary` 链路。
  - 截图：[22-portal-lineage.png](2026-12-01-seatunnel-batch-sync-verification/22-portal-lineage.png)
- **6b 版本对比无明文脚本（PASS）**：页面与 `POST /api/v1/workflows/2/versions/compare` 响应均不含 `rawScript` HOCON 原文或 `ODW_DS_` 文本（仅含 6 处安全摘要键 `rawScriptHash`）。
- **6c 导入拒绝 `SEATUNNEL` 节点（PASS）**：
  - 门户「JSON 导入」与「从 Dolphin 导入」均明确拒绝工作流中的全部 3 个 `SEATUNNEL` 节点，并在提示中列出节点名称与 `taskCode`。
  - 截图：[23-portal-import-reject-json.png](2026-12-01-seatunnel-batch-sync-verification/23-portal-import-reject-json.png)、[24-portal-import-reject-dolphin.png](2026-12-01-seatunnel-batch-sync-verification/24-portal-import-reject-dolphin.png)
- **6d 远端受控修改后的运行态差异（PASS）**：
  - 通过 Dolphin API 仅向 `acc_mysql_to_doris_dup_ow` 的 `rawScript` 末尾追加一行注释 `# controlled_dolphin_remote_edit_acc_step6`；门户发布预览/运行态差异准确识别 `taskModified: acc_mysql_to_doris_dup_ow`，响应中不含任何 HOCON 原文、注释内容或 `ODW_DS_`（同期在响应中观察到 `workflowFieldChanges` 出现 `workflow.description` `before: null, after: ""`）。
  - 截图：[25-portal-runtime-diff-controlled-edit.png](2026-12-01-seatunnel-batch-sync-verification/25-portal-runtime-diff-controlled-edit.png)
- **6e `WorkflowRuntimeSyncRealIntegrationTest#shouldComparePublishedSeaTunnelWithoutOverwritingDraft`（NOT PASSED — BUG-2）**：
  - 在 `fdf96221` 上对接隔离 MySQL 8 与真实 DolphinScheduler `3.2.2` 运行：
    ```bash
    ./mvnw -f pom.xml -pl app -am -Dtest=WorkflowRuntimeSyncRealIntegrationTest#shouldComparePublishedSeaTunnelWithoutOverwritingDraft \
      -Dsurefire.failIfNoSpecifiedTests=false test \
      -Dodw.it.runtime-sync.enabled=true ...
    ```
  - 结果：**FAILED**（`AssertionFailedError` at `WorkflowRuntimeSyncRealIntegrationTest.java:424`）：平台在发布 v1 后仅在平台侧修改批同步配置生成未发布草稿 v2，Dolphin 侧未做任何手改，但 `workflowRuntimeSyncService.runtimeDiff(workflowId)` 返回 `ERROR` 级 `PLATFORM_DRAFT_UNPUBLISHED`（`平台存在未发布草稿且 Dolphin 运行态与已发布基线存在差异，请先发布或放弃平台草稿后再执行同步`），而非预期的无错误/告警放行。详见第 5 节 BUG-2。

### 步骤 7：回退演练（PASS）

- 停止 `fdf96221` 门户服务，将步骤 2 保留的发版前 V61 完整备份恢复至门户数据库，校验 `flyway_schema_history` 共 `61` 条记录、`max_ver = 61`。
- 将 `deploy/.env` 镜像切回 `mikefan2019/opendataworks-backend:1.7.0` 与 `mikefan2019/opendataworks-frontend:1.7.0` 并启动。
- 通过 `v1.7.0` 门户 UI 登录并执行原有 SQL 工作流 `acc_v170_sql_wf`：Dolphin 实例 `51` `SUCCESS`，Doris `dws_sql_baseline` 数据完好。
- 截图：[28-rollback-v170-verified.png](2026-12-01-seatunnel-batch-sync-verification/28-rollback-v170-verified.png)

---

## 4. `deploy/README.md` 文档缺陷与本 PR 修正

按 `deploy/README.md`「SeaTunnel 批同步 Worker 准备与运维」实操时发现以下 3 处文档缺陷，已在本 PR 一并修正：

1. **§2 遗漏 Dolphin `SQL` 节点的 MySQL JDBC 驱动挂载**：`apache/dolphinscheduler-standalone-server:3.2.2` 默认不含 `mysql-connector-j`，仅挂入 `./seatunnel/lib/` 时 `SEATUNNEL → SQL → SEATUNNEL` 混排中的 Doris/MySQL `SQL` 节点会缺少驱动；已补充同时挂载到 `/opt/dolphinscheduler/libs/standalone-server/mysql-connector-j-8.0.33.jar:ro` 的说明与 Compose 示例。
2. **§4.2 `TZ` 时区对 PostgreSQL `TIMESTAMPTZ` 的表述与 Doris 2.0.15 实测不符**：实测证明 `connector-doris` 序列化带偏移的 ISO-8601 字符串，Doris `2.0.15` Stream Load 默认按 `Asia/Shanghai` 解析（即使 Doris `@@global.time_zone=Etc/UTC` 且 Worker `TZ=UTC`）；已更正说明并指引至 `docs/TODO.md`。
3. **§1 / §7 / §8 状态与时区补充**：更新 `$[yyyy-MM-dd-1]` 2 天动态补数与宿主机 `0600` 凭据挂载的实测状态；在 §7 补充 `schedule_timezone` 与 Dolphin 服务 `TZ` 不一致时午夜补数区间偏移 1 天的运维注意事项（实测浏览器 `America/Los_Angeles` 对比 Dolphin `UTC` 下 `2026-11-30 00:00:00` 求值为 `2026-11-28`）；在 §8 补入 `V65` 迁移说明。

---

## 5. 发现的产品缺陷与非阻断部署观察

> 按任务要求，本 PR 不修改产品代码，全部缺陷仅做复现记录与 TODO 登记，留待独立 PR 修复。

1. **BUG-1（已由 PR #542 / `fdf96221` 修复并在本轮复验 PASS）**：
   - **现象**：在 `a8529a29` 上通过门户 UI 触发工作流补数时，MySQL 8 报 HTTP 500 `SQLException: Data truncated for column 'trigger_type' at row 1`。
   - **根因**：`WorkflowExecutionService.java:83` 写入 `trigger_type = "backfill"`，但 `V1__init.sql` 定义该列为 `ENUM('manual','schedule','api')`。
   - **验证**：升级至 `fdf96221`（Flyway `V65` 将 `task_execution_log.trigger_type` 扩宽为 `VARCHAR(20)`）后，3 条工作流的门户 UI 2 天补数 + 单日重跑全部 PASS。
2. **BUG-2（9b 暴露；已在 9c 修复并复验 PASS，见第 7 节）**：
   - **现象**：在 `fdf96221` 上运行 `WorkflowRuntimeSyncRealIntegrationTest#shouldComparePublishedSeaTunnelWithoutOverwritingDraft` 对接隔离 MySQL 8 + 真实 DolphinScheduler `3.2.2` 时，在 `WorkflowRuntimeSyncRealIntegrationTest.java:424` 断言失败：Dolphin 侧未做任何手改，但 `workflowRuntimeSyncService.runtimeDiff(workflowId)` 返回 `ERROR` 级 `PLATFORM_DRAFT_UNPUBLISHED`（`平台存在未发布草稿且 Dolphin 运行态与已发布基线存在差异，请先发布或放弃平台草稿后再执行同步`）。
   - **根因与修复**：实测导出对比证实两处并行规范化逻辑缺失导致误报（`workflow.globalParams` 基线 `null` vs Dolphin `"[]"`、`task.taskPriority` 平台数字 `"5"` vs Dolphin `"MEDIUM"`、`task.taskGroupId` 基线 `null` vs Dolphin `0`，以及 `workflow.description` / `task.description` 的 `null` vs `""`）。已在 9c 将规范化收口至 `WorkflowRuntimeDiffService` 单一来源并由 `WorkflowRuntimeSyncService` 复用，真实 Dolphin 3.2.2 集成测试复跑通过（见第 7 节）。
3. **非阻断部署观察（已记入 `docs/TODO.md`）**：
   - `deploy/docker-compose.prod.yml` 的 `frontend` healthcheck 使用 `wget -q -O /dev/null http://localhost/`，在 `nginx:1.30.3-alpine` 仅监听 IPv4 `:80` 而 BusyBox `wget` 优先解析 `localhost` 为 IPv6 `::1` 时会持续显示 `unhealthy`（实际 IPv4 门户访问正常），建议改为 `http://127.0.0.1/`。

---

## 6. 清理确认

验收全部完成后已执行以下清理并核验：
- 在共享 `odw-doris-fe-1` 上删除专用库 `odw_acc_dw` 及专用用户 `odw_acc_doris_meta`、`odw_acc_doris_sync`；
- 使用 `docker compose down -v` 完整销毁 `odw-acc-portal` 与 `odw-acc-infra` 栈及匿名/命名卷，删除本地构建的 `odw-acc-backend` / `odw-acc-frontend` 临时镜像，移除工作树内运行期生成的 `deploy/.env`、`deploy/logs`、`deploy/docker/nginx/frontend.conf`、`deploy/docker/backend/application.yml`；
- 确认宿主机所有原有容器（`odw-doris-*`、`librechat-*`、`dataagent-*`、`ontofoundry-*` 等）均未受影响。

---

## 7. 复验（9c）：BUG-2 修复与 Doris 分区表覆盖写实测

- **日期**：2026-12-07
- **候选分支 / 提交 / 镜像**：`fix/batch-sync-runtime-baseline-normalize`（[PR #544](https://github.com/opendata-lab/opendataworks/pull/544)，代码提交 `d464f6b0`，基于 `origin/main` `56895fa2`；本地构建候选镜像 `odw-acc-backend:9c-fix`、`odw-acc-frontend:9c-fix`，Flyway `V1–V65` 全通过 `65/65`）
- **复验结论**：**PASS（BUG-2 修复验证通过 + Doris `RANGE` 分区 `DUPLICATE` / `UNIQUE` 表覆盖写实测通过）**

### 7.1 BUG-2 逐字段对比与统一规范化修复（PASS）

#### 实测逐字段差异清单（已发布基线快照 vs 真实 DolphinScheduler 3.2.2 导出）

在隔离 MySQL 8 + 真实 DolphinScheduler 3.2.2 上复现 `shouldComparePublishedSeaTunnelWithoutOverwritingDraft`，导出发布快照（`WorkflowVersion.structureSnapshot`）与 Dolphin 3.2.2 真实 `exportDefinitionByCode` 解析后的 `RuntimeWorkflowDefinition`，逐字段对比结果如下：

| 层级与字段 | 已发布基线快照（平台） | 真实 Dolphin 3.2.2 运行态 | 差异原因 | 修复前影响 |
| --- | --- | --- | --- | --- |
| `workflow.globalParams` | `null` | `"[]"` | `DolphinOpenApiClient.createOrUpdateProcessDefinition` 在 `globalParams` 为空时向 Dolphin 提交 `"[]"`，Dolphin 导出恒返回 `"[]"`；平台无全局参数时快照存 `null` | `isRuntimeHeaderAlignedWithBaseline` 返回 `false` → 误报 `PLATFORM_DRAFT_UNPUBLISHED` `ERROR`；`buildDiff` 误报 `workflow.globalParams: null -> []` |
| `workflow.description` / `task.description` | `null`（或 `""`） | `""`（导出解析为 `null`） | `DolphinSchedulerService` 部署时将 `null` 转 `""`，`WorkflowPublishService.buildPlatformDefinition` 透传原值，而 `WorkflowRuntimeDiffService` 未做空白归一 | 9b 步骤 6d 观测到虚假 `workflow.description: null -> ""` |
| `task.taskPriority` | `"5"`（数字 `5`） | `"MEDIUM"` | `WorkflowDefinitionAssembler` 写入 `DataTask.priority` 原数字（`5`），部署时 `WorkflowDeployService.mapPriority(5)` 转为 `"MEDIUM"`；基线与 diff 均未归一化 | `isRuntimeAlignedWithPublishedBaseline` 返回 `false` → 误报 `PLATFORM_DRAFT_UNPUBLISHED` `ERROR`；`buildDiff` 误报 `task.taskPriority: 5 -> MEDIUM` |
| `task.taskGroupId` | `null`（缺省） | `0` | `DolphinSchedulerService` 未绑定任务组时提交 `0`，Dolphin 导出恒返回 `0` | `buildDiff` 误报 `task.taskGroupId: null -> 0` |
| `task.flag` | `null` / `"YES"` | `"YES"` | `DolphinSchedulerService` 默认补 `"YES"`，原 `WorkflowRuntimeDiffService` 未做默认归一 | 差异快照未与对齐检查统一默认值 |
| `workflowName` / `taskName` / `nodeType` / `timeout` (`300`) / `failRetryTimes` (`1`) / `failRetryInterval` (`1`) / `environmentCode` / SEATUNNEL `taskParams` (`useCustom`/`startupScript`/`deployMode`/`rawScript`/`others`/`localParams`/`resourceList`) / `inputTableIds` / `outputTableIds` / `edges` (`0->taskCode`) / `schedule` | 一致 | 一致 | 无差异 | 正常对齐 |

#### 修复方案（单一规范化来源）

- 将全部字段规范化收口到 `WorkflowRuntimeDiffService` 的 `buildWorkflowSnapshot`、`buildSingleTaskSnapshot`、`buildEdgeSnapshot`：
  - 空白字符串归一为 `null`（`workflowName`、`description`、`taskName`、`datasourceName`、`taskGroupName`）；枚举文本统一去空白大写（`releaseState`、`nodeType`、`datasourceType`）；
  - `workflow.globalParams` 将 `null`/空白/`"[]"` 统一为 `"[]"`，非空 JSON 经 `JsonCanonicalizer.canonicalize` 按键排序紧凑序列化；
  - `task.taskPriority` 按与 `WorkflowDeployService.mapPriority` 一致的映射将平台数字优先级（1–10）与 Dolphin 枚举统一为 `LOWEST/LOW/MEDIUM/HIGH/HIGHEST`；
  - `task.taskGroupId` 与 `task.datasourceId` 将 `<= 0` 归一为 `null`；`task.flag` 空白默认 `"YES"`；`buildEdgeSnapshot` 去重并排序；`compareFlatFields` 与 `collectChangedTaskFields` 共用 `isSemanticallyEqual`。
- 在 `WorkflowRuntimeDiffService` 新增 `isRuntimeAlignedWithPublishedBaseline(...)`，直接复用上述 `buildWorkflowSnapshot`/`buildSingleTaskSnapshot`/`buildEdgeSnapshot` 结果做基线对齐；删除 `WorkflowRuntimeSyncService` 中原有 120+ 行平行规范化与手工比对代码，改为单点委托。
- 在 `WorkflowRuntimeDiffServiceTest` 与 `WorkflowRuntimeSyncServicePreviewTest` 补充基于真实 Dolphin 3.2.2 脱敏载荷的单元测试（含正反回归），并在 `WorkflowRuntimeSyncRealIntegrationTest#shouldComparePublishedSeaTunnelWithoutOverwritingDraft` 补充 `diffSummary.changed == false` 断言。

#### 自动化测试与真实 Dolphin 3.2.2 集成测试结果

- 任务 5 定向单测（`DolphinExportDefinitionParserTest,WorkflowRuntimeDiffServiceTest,WorkflowRuntimeSyncServicePreviewTest,WorkflowVersionOperationServiceTest,WorkflowDefinitionLifecycleServiceTest,WorkflowPublishServiceTest`）：**`Tests run: 138, Failures: 0, Errors: 0, Skipped: 0`**（PASS）。
- 全量后端单测（`backend/mvnw -f backend/pom.xml -o -pl core,api,mcp-server -am test`）：
  - `opendataworks-core`：`Tests run: 728, Failures: 0, Errors: 0, Skipped: 10`（10 个 skipped 均为既有外部库/环境可选假设用例）
  - `opendataworks-api`：`Tests run: 21, Failures: 0, Errors: 0, Skipped: 0`
  - `opendataworks-mcp-server`：`Tests run: 10, Failures: 0, Errors: 0, Skipped: 0`
  - 合计：**`759 run, 0 failures, 0 errors, 10 skipped`**（PASS）。
- 真实 DolphinScheduler 3.2.2 + MySQL 8 集成测试（`WorkflowRuntimeSyncRealIntegrationTest#shouldComparePublishedSeaTunnelWithoutOverwritingDraft`）：**`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`**（`runtimeDiff` 0 报错且 `diffSummary.changed == false`，`preview` 报 `PLATFORM_DRAFT_UNPUBLISHED` `WARNING` 且 `canSync=true`，`sync` 成功保留未发布草稿与待发布差异，不泄露 `ODW_DS_`）。

### 7.2 Doris `RANGE` 分区表覆盖写实测（PASS）

在候选镜像（`odw-acc-backend:9c-fix`、`odw-acc-frontend:9c-fix`）+ `odw-acc-infra` + 共享 `odw-doris-fe-1`（Doris `2.0.15`，专用库 `odw_acc_dw`）上全程经 Playwright 驱动门户 UI 完成：

- **表结构与元数据采集**：
  - MySQL 源表 `odw_acc_biz.orders_date`（`biz_date DATE NOT NULL`）：`2026-11-29` 2 行金额和 `200.50`，`2026-11-30` 3 行金额和 `561.00`。
  - Doris `RANGE(biz_date)` 分区 `DUPLICATE KEY(order_id, biz_date)` 表 `odw_acc_dw.ods_mysql_orders_part_dup`（分区 `p20261129`、`p20261130`、`p20261206`）。
  - Doris `RANGE(biz_date)` 分区 `UNIQUE KEY(order_id, biz_date)` 表 `odw_acc_dw.ods_mysql_orders_part_uq`（`biz_date` 在 Unique Key 内，同分区）。
  - 门户 UI 元数据采集核实：`ods_mysql_orders_part_dup`（`DUPLICATE` / `partition_column=biz_date` / `key_columns=\`order_id\`, \`biz_date\``）、`ods_mysql_orders_part_uq`（`UNIQUE` / `partition_column=biz_date` / `key_columns=\`order_id\`, \`biz_date\``）。
- **保存期切片列≠分区列拒绝（PASS）**：
  - 在门户任务抽屉对 `ods_mysql_orders_part_dup` 选择 `切片覆盖 (overwrite)` 并将切片列设为 `city`（非分区列），点击保存被拦截并明确报错：`Doris 分区目标表 odw_acc_dw.ods_mysql_orders_part_dup 使用 overwrite 模式时，切片列 city 必须与表的分区列一致（当前分区列：biz_date）`。
  - 对 `ods_mysql_orders_part_uq` 将切片列设为 `city` 同样被拦截，报错：`Doris UNIQUE 模型目标表 odw_acc_dw.ods_mysql_orders_part_uq 使用 overwrite 模式时，切片列 city 必须是该表 Unique Key 列之一（当前 Unique Key 列：order_id, biz_date）`。
- **任务创建、2 天动态补数与单日重跑（PASS）**：
  - 工作流 `acc_doris_part_ow_wf`（id=`1`，code=`191741837657024`，全局参数 `biz_date=$[yyyy-MM-dd-1]`），在门户 UI 创建表单任务 `acc_mysql_to_doris_part_dup_ow` 与 YAML 任务 `acc_mysql_to_doris_part_uq_ow`，发布并上线。
  - **2 天补数**（调度时间列表 `2026-11-30 12:00:00,2026-12-01 12:00:00`，分别求值为 `2026-11-29` 与 `2026-11-30`；Dolphin 实例 `#3, #4` 均 `SUCCESS`）：
    - `ods_mysql_orders_part_dup`：`2026-11-29` `2` 行金额和 `200.50`；`2026-11-30` `3` 行金额和 `561.00`。
    - `ods_mysql_orders_part_uq`：`2026-11-29` `2` 行金额和 `200.50`；`2026-11-30` `3` 行金额和 `561.00`。
  - **修改源数据并单日重跑**（更新 MySQL `order_id=1003` 金额 `200.00 → 260.00`，门户 UI 触发 `2026-12-01 12:00:00` 补数；Dolphin 实例 `#5` `SUCCESS`）：
    - `ods_mysql_orders_part_dup`：`2026-11-29`（`PARTITION(p20261129)`）**完好未变** `2` 行 `200.50`；`2026-11-30`（`PARTITION(p20261130)`）更新为 `3` 行 `621.00`（`DELETE` 生效，**0 重复行**）。
    - `ods_mysql_orders_part_uq`：`2026-11-29`（`PARTITION(p20261129)`）**完好未变** `2` 行 `200.50`；`2026-11-30`（`PARTITION(p20261130)`）更新为 `3` 行 `621.00`（`DELETE` 生效，**0 重复行**）。
- **全量分页日志扫描**：扫描全部 `5` 个工作流实例（`#1–#5`）、`10` 个任务实例（`Task Instance 1–10`）、`50` 页、`6,385` 行日志，明文密码泄露 **`0` 次**。
- **9c 截图**：
  - [29-9c-partition-col-mismatch-reject.png](2026-12-01-seatunnel-batch-sync-verification/29-9c-partition-col-mismatch-reject.png)
  - [30-9c-doris-partition-task-form.png](2026-12-01-seatunnel-batch-sync-verification/30-9c-doris-partition-task-form.png)
  - [31-9c-doris-partition-backfill.png](2026-12-01-seatunnel-batch-sync-verification/31-9c-doris-partition-backfill.png)
  - [32-9c-doris-partition-rerun-history.png](2026-12-01-seatunnel-batch-sync-verification/32-9c-doris-partition-rerun-history.png)
- **9c 清理确认**：已从共享 `odw-doris-fe-1` 删除 `odw_acc_dw` 及 `odw_acc_doris_meta` / `odw_acc_doris_sync`，销毁 `odw-acc-portal` 与 `odw-acc-infra` 栈及卷、删除 `odw-acc-{backend,frontend}:9c-fix` 镜像与工作树临时运行文件；原有容器均未受影响。
