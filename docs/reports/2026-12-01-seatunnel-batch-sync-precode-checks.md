# SeaTunnel 批同步编码前实测（2026-12-01）

对应[批同步设计](../design/2026-11-30-seatunnel-batch-sync-design.md)第 7 节的三项编码前检查，外加设计新定的 Sink 默认值。上一轮执行层实测见[实测报告](2026-11-30-seatunnel-batch-sync-demo.md)。

- 执行：Gemini 4 Neon；核对：Claude（抽查日志原文与清理结果）。
- 环境：DolphinScheduler 3.2.2 standalone + SeaTunnel 2.3.13（Zeta local，`connector-doris`、`connector-jdbc`、`mysql-connector-j 8.0.33`、`postgresql 42.7.8`）+ Doris 2.0.15 + MySQL 8.0 + PostgreSQL 16。每项都通过 Dolphin OpenAPI 创建并运行真实的 `SEATUNNEL` 节点。
- 密码文件 `/etc/odw-sync-secrets.env` 这次由脚本创建（`setup_secrets.sh`），Doris 一侧使用有密码的专用账号。
- 脚本在同名目录 [`2026-12-01-seatunnel-batch-sync-precode-checks/`](2026-12-01-seatunnel-batch-sync-precode-checks/)，只含本地测试容器的演示口令。完整任务日志留在仓库外的交接目录 `~/.agents/handoffs/2026-12-01-neon-batch-sync-precode-checks/work/logs/`。

## 结果

| 检查 | 结果 | 要点 |
| --- | --- | --- |
| 1. Doris 密码经环境变量 | 通过 | Doris Source、Doris Sink 都用不带引号的 `password = ${ODW_DS_<id>_SYNC_PWD}`，成功和失败（缺表、错账号）共 5 次运行。分页拉取 28 份任务日志全部内容：只出现变量名和 SeaTunnel 自己的 `"password" : "******"`，测试密码明文 0 次 |
| 2. 时间类型直读 | 有条件通过 | MySQL `DATETIME` / `TIMESTAMP`、PG `TIMESTAMP` 不做格式转换写入 Doris `DATETIME`，值一致。**两种情况会静默偏移**：MySQL URL 的 `serverTimezone` 与 Worker JVM 时区不同（实测 +8h，`DATETIME` 也受影响）；PG `TIMESTAMPTZ` 按 Worker JVM 时区转成本地时间写入（Worker 为 `Asia/Shanghai`、PG / Doris 为 UTC 时 +8h） |
| 3. Doris Sink 覆盖写 | 通过 | `data_save_mode = "CUSTOM_PROCESSING"` + `custom_sql = "DELETE ... WHERE biz_date = '${biz_date}'"`，Duplicate Key 和 Unique Key 表结果相同：同日重跑无重复，其他日期不动。删除后写入失败（严格模式下类型不符）时，任务失败，**当天为 0 行**，其他日期完好 |
| 4. Sink 默认值 | 通过 | Doris / MySQL / PG Sink 设 `schema_save_mode = "ERROR_WHEN_SCHEMA_NOT_EXIST"`：表存在时正常，缺表时报 `API-11 The sink table not exist` 且不建表。Jdbc Sink `enable_upsert = false` 生成纯 `INSERT`，重跑撞主键失败，不会重复写。Doris Sink 的 `query-port` 确实被使用（错端口时连接 `jdbc:mysql://<fe>:<port>/information_schema` 失败） |

## 对设计的影响

- **Doris 目标开放 `overwrite`**，Duplicate Key 和 Unique Key 表都可以。删除后写入失败时当天为空，与设计 4.3 的已知限制一致。
- **时区**：Environment 固定 `TZ`，与 Doris 的 `time_zone` 一致；渲染器不给 MySQL URL 加 `serverTimezone`；设计里写明 PG `TIMESTAMPTZ` 按 Worker 时区转成本地时间。

## 复现

前提：本机 Doris 2.0.15 在运行，`~/.m2/repository` 里有上述两个 JDBC 驱动。在脚本目录下：

```bash
./up.sh                          # MySQL + PG + Dolphin，并创建密码文件；SeaTunnel 不存在时自动下载
python3 check1_doris_password.py
python3 check2_time_types.py
python3 check3_doris_overwrite.py
python3 check4_sink_defaults.py
./down.sh
```

脚本里写死了本机 Doris 的地址（`common.py` 的 `DORIS_FE_HOST`）和它的 Docker 网络名（`docker-compose.yml` 的 `odw-doris_doris`），换环境前先改。测试库和用户（前缀 `odw_pc_`）在 Doris 里需手工清理：`DROP DATABASE IF EXISTS odw_pc_db; DROP USER IF EXISTS 'odw_pc_doris_sync'@'%';`。
