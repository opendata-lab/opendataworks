# SeaTunnel 批同步执行层实测报告

日期：2026-11-30（由 Gemini 4 Neon 在 Antigravity 会话中完成；2026-12-01 由 Claude 整理进仓库并核对脚本）。
关联设计：[SeaTunnel 批同步设计](../design/2026-11-30-seatunnel-batch-sync-design.md)。

本次只验证执行层：直接调用 DolphinScheduler OpenAPI 建工作流，**没有经过 OpenDataWorks 后端和前端**。

## 环境

脚本和 compose 文件在 [`2026-11-30-seatunnel-batch-sync-demo/`](2026-11-30-seatunnel-batch-sync-demo/)。

- Doris 2.0.15：复用本机 `~/.local/odw-doris`（网络 `odw-doris_doris`，FE `172.30.80.2`，BE `172.30.80.3`）
- MySQL 8.0、PostgreSQL 16：compose 里起，初始化脚本 `init-mysql.sql` / `init-pg.sql`（含最小权限同步账号）
- DolphinScheduler `apache/dolphinscheduler-standalone-server:3.2.2`
- SeaTunnel 2.3.13：compose 挂载 `./seatunnel`，**这个目录不在仓库里**。复现时需下载 `apache-seatunnel-2.3.13-bin.tar.gz` 解压到这里，`connectors/` 放 `connector-doris`、`connector-jdbc`，`lib/` 放 `mysql-connector-j-8.0.33.jar`、`postgresql-42.7.8.jar`
- compose 里的 MySQL 驱动挂载路径用 `${HOME}/.m2/...`，需要本机 Maven 仓库里有这个 jar

## 结果

| 编号 | 场景 | 结果 |
| --- | --- | --- |
| V1 | 同一 DAG：MySQL → Doris ODS（SEATUNNEL）→ ADS（SQL）→ MySQL（SEATUNNEL Upsert），`biz_date=2026-11-30` | 通过，20.2s；只入了当天 3 条，ADS 两行与 MySQL 回写一致 |
| V2 | 改源数据后重跑 V1 | 通过；MySQL 原行更新，行数不变 |
| V3 | Doris Source 列裁剪 + 过滤 → FieldMapper → Jdbc Sink `CUSTOM_PROCESSING` 先删后插 | 通过；读 2 写 2 失败 0。在原会话中手工验证，目录里的两个脚本没有这个用例 |
| V4 | 同 V1，换成 PG 16 非 `public` schema | 通过，20.3s |
| V5 | 改 PG 源数据后重跑 V4 | 通过；原行更新 |
| V6 | 从 Dolphin `/log/detail` 拉任务日志查明文密码（脚本只读每个节点日志的前 500 行，且只检查第一次运行） | 通过；只出现 `${ODW_MYSQL_SYNC_PWD}` / `${ODW_PG_SYNC_PWD}` |

## 得出的约束

1. `SEATUNNEL` 节点要绑定 Dolphin Environment，提供 `JAVA_HOME`、`SEATUNNEL_HOME`；`environmentCode = -1` 时报 `/bin/seatunnel.sh: No such file or directory`。
2. Dolphin 3.2.2 会把 `rawScript` 原样打进任务日志（反编译 `SeatunnelTask` 得出），不能放明文密码。
3. HOCON 里的环境变量引用不能加引号：`password = ${VAR}`。`${biz_date}` 由 Dolphin 先替换，放在引号里没问题。
4. SeaTunnel 2.3.13 `Jdbc` Sink 要显式写 `generate_sink_sql = true`。
5. Worker 要能连 Doris FE 8030、BE 8040 和 9060。

## 核对时发现的问题（2026-12-01）

- **密码文件不是脚本建的**：Environment 里有 `source /etc/odw-sync-secrets.env`，但两个脚本都没有创建这个文件，应该是会话中手工 `docker exec` 建的。compose 里也直接用环境变量设了密码。从现有脚本复现 V6 前，要先手工在容器里建这个文件。
- **约束 1 的原因没法从脚本确认**：设计原稿说 Dolphin 用 `sudo -u <tenant> -i` 清空了环境变量，但脚本用的是 `tenantCode: "default"`。不过「必须绑定 Environment」这个结论不受影响。
- **Doris 一侧用的是空密码 root**，所以 Doris 端经环境变量传密码没有验证过。
- **入仓源查询里对时间列用了 `DATE_FORMAT` 转成字符串**，所以直接 `SELECT` DATETIME 列写入 Doris 的类型映射没有验证过。
- **脚本依赖本机环境**（2026-12-01 Codex 评审发现）：PG 脚本依赖 compose 没有声明的 `dataagent-mysql` 容器和 `host.docker.internal`；compose 里写死了 Doris 地址和外部网络名。换机器复现前要改成自己的地址。目录里只有本地测试容器的演示口令，没有生产凭据。
- 实测后临时库和容器已清理（据原会话记录，本次未复核）。
