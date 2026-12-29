# OpenDataWorks Deployment Guide

This guide covers both Online (source code) and Offline (deployment package) deployment methods.

## 部署输入：默认优先

`deploy/.env.example` 只展开常规安装项。首次安装复制为 `.env`，设置数据库凭据、
JWT 密钥和共享服务令牌即可。密码须与实际 MySQL 用户一致；复用已有数据卷时，
修改 `.env` 不会重建用户或改写库内密码。

| 配置位置 | 内容 |
| --- | --- |
| `.env` | 凭据、镜像和必要部署选择 |
| Compose | 固定服务接线、只读挂载配置 |
| `docker/backend/application.yml` | 后端 Spring Boot 外部配置（OAuth2 Client 提供方；模板默认全部注释）。现场配置，见下方说明 |
| `docker/nginx/frontend.conf` | 门户 nginx（宿主机挂载），含 DataAgent 转发示例。现场配置，见下方说明 |

**现场配置不随升级覆盖**：仓库和离线包只带 `docker/nginx/frontend.conf.example` 与 `docker/backend/application.yml.example`；`scripts/start.sh`（离线包的 `load-package-and-start.sh` 也经由它）首次启动时缺哪个就从 `.example` 复制哪个，之后在现场修改。把新离线包同步到已有部署目录时，已有的 `frontend.conf`、`application.yml` 与 `.env` 一样保持不变。代价是模板的新改动不会自动进入现场：升级说明提到这两个模板有变化时，对照 `.example` 手工合并。
- **升级合并提示（Data Studio 导出接口）**：若已有部署需使用 Data Studio 结果导出（`POST /api/v1/data-query/export`），请从 `docker/nginx/frontend.conf.example` 将 `location = /api/v1/data-query/export` 段（`client_max_body_size 33m`、`proxy_read_timeout 330s`、`proxy_send_timeout 330s`）合并到现场 `docker/nginx/frontend.conf` 并重启 `frontend`，避免 1 MiB 默认请求体上限或 60s 默认反代超时拦截大导出。
| 代码默认 | 调度扫描、缓存/池、超时等策略 |

生产网络默认 `10.71.0.0/24`、网关 `10.71.0.1`，遇到 VPN/宿主网段冲突再修改；
dev 使用 Compose 默认网络。

MCP调用方使用账号管理生成的服务Token（`Authorization: Bearer`）；不再使用共享前门Token或自定义Token头。ODW MCP Server keep-alive
默认 600 秒（镜像入口维护），不要在 Compose 重复写默认。版本升级使用 `compose pull`
后重建对应服务。

<a id="project-spaces"></a>
## 项目空间升级（V71）

1. 暂停写入，备份门户库和 Flyway 历史。逐个核对既有流程的环境、项目、定义和调度编码，有冲突先对账。保留旧镜像和调度定义。同步部署匹配的 Java 后端、MCP、前端及技能。
2. V71 回填默认空间、历史工作流、任务、执行记录和存量账号。迁移期间不会新建 Dolphin 项目或重新发布。用原会话与服务 Token 对照流程、版本、执行历史和调度状态。按[验收计划](../docs/plans/2026-12-13-project-spaces-plan.md)核对后恢复写入。
3. 默认空间未绑定项目时可浏览目录、使用草稿。管理员配置启用的 Dolphin 环境后，以管理员会话调用 `POST /api/v1/spaces/default/binding`，提交 `{"dolphinConfigId":7,"createProject":false}`（替换为实际环境 ID）。确认项目确实缺失才传 `true` 创建。固定后不能改绑。切换默认环境不会迁移既有项目。
4. 管理员在「数据开发 → 切换」新建其他空间，每个空间创建一个 Dolphin 项目。环境凭据须能创建和读取项目。超时或核对失败先排查远端项目。按需给用户和服务账号分别授予空间角色和表权限。客户端新建工作流、任务和导入传 `spaceId`，读取任务日志另传 `instanceId`。
5. 回退时停写，恢复备份库与对应的旧版组件。逐项核对已生效的调度操作和物理 DDL，保留远端项目供人工对账。

<a id="space-db-accounts"></a>
## 空间数据源账号升级（V72–V75）

本版本用「空间 + 角色 → 数据源访问账号」取代按人建数据库账号。设计见[空间数据源账号设计](../docs/design/2026-12-16-space-db-accounts-design.md)，用户侧说明见[账号与数据权限](../docs/handbook/features/users-and-data-permissions.md)。

1. **升级前**：暂停写入，备份门户库（以及已配置的 `ODW_CREDENTIAL_KEY`）。建议请 DBA 预先为各空间准备只读、开发、管理员三个数据库账号（不需要细分时可以先不建）。同步部署匹配的 backend、frontend 和 `odw-skills`；Dolphin 调度不用暂停，已上线流程无需重新发布。
2. **Flyway V72–V75 自动执行**：默认空间原成员（含服务账号）全部降为只读并加入「所有用户 · 只读」，其他空间保留原角色；原 Doris 数据源原样成为**计算源**，原全局账号成为它的**平台账号**（启动时自动加密），只用于元数据采集、巡检、审计、表结构备份、到期表清理等后台作业；所有原数据源导入默认空间，原账号同时填入管理员、开发、只读三个访问账号并标「只读未隔离」。旧的按人授权表随 V73 删除，MySQL/PostgreSQL 源上的全局账号被清空。V75 清空已删除端点的密码和连接选项，并为慢查询巡检问题添加可空的执行登录名。
3. **启动后核对**：`SELECT COUNT(*) FROM space_datasource_import_pending;` 应为 0；「管理中心 → 平台设置 → 计算源」能看到原 Doris 源且「测试连接」成功；后台作业照常运行（采集历史、巡检记录有新记录）；后端日志有一次「旧个人账号清单」。
4. **恢复对外服务前必须完成——替换只读账号**：在 DBA 换掉只读访问账号之前，默认空间的所有成员（含「所有用户」）都用原账号，能写数据。请在「管理中心 → 空间设置 → 数据源」把导入的数据源换成只读、开发、管理员各自的账号（列表顶部的黄色提示与「只读未隔离」标记会随之消失），并核对默认空间的「所有用户」与成员角色；用一个只读成员验证 SELECT 成功、INSERT 被数据库拒绝后再开放。确需三个角色共用原账号的，请记录这一决定。
5. **智能问数**：先调用 `odw_list_my_spaces`，其余 MCP 工具均要求 `spaceId`。调用时以 `X-Agent-User-Name` 传 ODW 登录名，按用户的空间权限执行。请同步更新 DataAgent 中的技能（`odw-skills`）。
6. **回退**：停写，恢复升级前门户库和旧版镜像。Dolphin 定义未改动，无需处理；旧个人登录在 DBA 回收前仍可用。

**旧个人账号清单**：升级到空间数据源账号版本后，首次启动时 backend 日志以 WARN 打印一次平台以前自动创建的个人数据库账号（不含密码，可能含建号失败的记录），交 DBA 核对后自行回收；之后可随时在门户库查询：`SELECT source_type, fe_host, fe_port, database_name, username, host, status FROM legacy_managed_login;`。

启用[告警通道](../docs/handbook/features/alert-channels.md)或测试发送前，在 `.env` 中设置 `ODW_PORTAL_BASE_URL` 为收件人访问门户的绝对根地址（例如 `https://odw.example.org`，不含 `/api`、凭据、查询串或片段），并重建 backend。独立启动时设置同名环境变量。未配置时仍可启动或保存停用的通道。V96 创建通道、规则和发送记录表，原站内消息继续使用。接收端须能从 backend 经 HTTPS 访问。地址、可选签名密钥和请求头作为整体使用下述凭据密钥加密，随启动轮换。

空间数据源的访问账号密码用 `ODW_CREDENTIAL_KEY`（AES-256-GCM，`openssl rand -base64 32` 生成）加密保存。未配置时使用内置默认密钥，升级和保存都能正常进行，但所有安装共用同一个默认密钥，生产环境建议在 `.env` 配置自有密钥。Compose 开发／生产配置均传给 backend；独立 Java 启动时同样设置该环境变量。密钥不得提交版本库或发到前端，备份时与平台库分开保管。更换密钥无需重填密码：从默认密钥换成自有密钥，配置后重启即可；以后再换，把原密钥填入 `ODW_CREDENTIAL_KEY_PREVIOUS`（可逗号分隔多个）后重启。启动时平台会自动用当前密钥重新加密旧密文。非空的 `ODW_CREDENTIAL_KEY` 格式无效时，后端启动失败。修正密钥后重启并核对导入队列。

<a id="scheduler-account"></a>
## 调度账号与数据源统一升级（V77）

本版本为空间数据源新增第四个账号「调度账号」（`SCHEDULER`）和可选「默认数据库」（`default_database`），保存时自动同步到本空间 Dolphin 环境（固定名 `odw_s<spaceId>_ds<spaceDatasourceId>`），SQL 节点统一只选本空间数据源。设计见[调度账号与数据源统一设计](../docs/design/2026-12-17-scheduler-account-design.md)，实施计划见[实施计划](../docs/plans/2026-12-17-scheduler-account-plan.md)。

1. **升级前**：暂停写入，备份门户库；同步部署匹配的 backend、frontend 和 `odw-skills`。Dolphin 调度不用暂停，已有手工建的 Dolphin 数据源不会被删除或接管。
2. **Flyway V77 自动执行**：为 `space_datasource` 新增 `default_database`、`dolphin_datasource_id`、`dolphin_sync_status`、`dolphin_sync_error`；为 `space_datasource_account` 扩展 `SCHEDULER` 角色并直接复制现有 `DEVELOPER` 密文行；为 `data_task` 新增 `space_datasource_id`；创建一次性标记表 `scheduler_account_migration`。
3. **首次启动自动迁移（一次性）**：后端扫描 `space_datasource_id` 为空的存量 SQL 任务，在工作流 Dolphin 环境与空间绑定环境一致的前提下，按输入输出表 `cluster_id` 唯一匹配（无表关联且该空间仅有一个同类型源时兜底匹配）自动绑定空间数据源；并根据各空间数据源所绑定存量任务原使用的 Dolphin 数据源查得数据库，若全部一致自动填入 `default_database`（不覆盖已有值），不一致或未找到时在启动日志 WARN 列出候选库。随后自动为全部空间数据源同步一次 Dolphin（失败只记状态「调度未同步」或「尚未绑定调度环境」，不阻塞启动）。未能自动匹配或环境不一致的任务保持原样，启动日志以 WARN 一次性打印任务 ID、名称、空间、原 Dolphin 数据源名及原因。
4. **手动重新发布**：迁移不改动已上线流程的 Dolphin 定义，已上线流程照常按原数据源运行。运维可先在「管理中心 → 空间设置 → 数据源」为各源替换为独立的调度账号（保存后原地更新 Dolphin 数据源），再按需**手动**重新发布工作流以切换到调度账号执行。
5. **回退**：停写，恢复升级前门户库与旧版镜像。平台在 Dolphin 中创建的 `odw_s*_ds*` 数据源保留，不影响旧版本（旧版本仍按名称引用原手工数据源）。

## Deployment Topology

本目录只部署 OpenDataWorks 门户：MySQL、backend 与 frontend（原 `log-collector` 已移除）。DataAgent（智能问数）由独立仓库
[opendataagent](https://github.com/opendata-lab/opendataagent) 单独部署，可以在另一台机器上；
接入方式见文末“接入 DataAgent”。

## Directory Contents

- `../scripts/start.sh`: Starts the application. Checks for `.env` and creates it if missing.
- `../scripts/stop.sh`: Stops all services.
- `../scripts/restart.sh`: Restarts all services.
- `../scripts/load-images.sh`: Loads Docker images from `docker-images/` (Offline mode).
- `../scripts/create-offline-package.sh`: Utility to generate an offline deployment package.
- `docker-compose.prod.yml`: Production configuration.
- `.env.example`: Template for environment variables.

---

## 1. Online Deployment (From Source)

Use this method if you have internet access and are deploying directly from the source code repository.

### Prerequisites
- Docker and Docker Compose installed.
- Internet access to pull images from Docker Hub.

### Steps
1. **Navigate to deploy directory**:
   ```bash
   cd deploy
   ```

2. **Configure Environment**:
   ```bash
   cp .env.example .env
   # Edit .env for database credentials; DolphinScheduler config is set in System Settings after startup
   vim .env
   ```
   后端主库连接由 Compose 从 `.env` 的 `MYSQL_DATABASE`、`MYSQL_USER`、`MYSQL_PASSWORD` 推导，默认连接 `mysql:3306`。外部 MySQL 仍可显式填写 `SPRING_DATASOURCE_URL`、`SPRING_DATASOURCE_USERNAME`、`SPRING_DATASOURCE_PASSWORD`，三项优先于推导值。

3. **Start Services**:
   ```bash
   ../scripts/start.sh
   ```

   主链路默认地址：
   - 门户首页: `http://localhost:8081/`
   - 主前端智能问数入口: `http://localhost:8081/intelligent-query`（需先接入 DataAgent）
   - ODW MCP Server Health: `http://localhost:8080/api/v1/health`
   - ODW MCP Server Streamable HTTP: `http://localhost:8080/api/mcp/`

## 2. Offline Deployment (Using Package)

Use this method for isolated environments without internet access. You will use the `opendataworks-deployment-*.tar.xz` package.

### Prerequisites
- Docker or Podman installed on the target machine.
- `xz`/`xz-utils` installed on the target machine (used to decompress the package).
- The offline deployment package (`opendataworks-deployment-*.tar.xz`).

### Steps
1. **Extract Package**:
   ```bash
   # 新版离线包为 xz 压缩
   tar -xJf opendataworks-deployment-*.tar.xz
   # 若某些精简系统的 tar 未链接 xz，可改用管道：
   #   xz -dc opendataworks-deployment-*.tar.xz | tar -xf -
   cd opendataworks-deployment
   ```
   新版离线包只包含 `deploy/.env.example`，不会携带打包机的
   `deploy/.env`。升级时即使把包内容同步到已有部署目录，也不会覆盖服务器现有的
   `deploy/.env`。

2. **Load Images**:
   This loads all required Docker images from the local archive. 新版离线包将全部镜像去重保存为单个 `deploy/docker-images/all-images.tar`，加载脚本会自动识别（旧版逐镜像 `*.tar` 也兼容）。
   ```bash
   scripts/load-images.sh
   ```

3. **Configure Environment**:
   ```bash
   # 仅首次安装、deploy/.env 不存在时执行
   test -f deploy/.env || cp deploy/.env.example deploy/.env
   # Edit .env and configure settings
   vim deploy/.env
   ```
   后端主库连接由 Compose 从 `deploy/.env` 的 `MYSQL_*` 推导。仅当使用外部 MySQL 时，显式填写优先级更高的三项 `SPRING_DATASOURCE_*` 覆盖。

4. **Start Services**:
   ```bash
   scripts/start.sh
   ```

   离线包中的地址同上。

   > **💡 数据库自动初始化**: MySQL 容器首次启动时，会自动执行 `deploy/database/mysql/` 目录下的初始化脚本，创建 `opendataworks` 数据库和用户。保留旧的 `mysql-data` volume 升级时初始化脚本不会重跑。

---

## SeaTunnel 批同步 Worker 准备与运维

批同步任务以 DolphinScheduler 原生 `SEATUNNEL` 节点执行（取代已下线的 `DATAX` 节点；仓库内参考：[批同步设计](../docs/design/2026-11-30-seatunnel-batch-sync-design.md)、[执行层实测报告](../docs/reports/2026-11-30-seatunnel-batch-sync-demo.md)、[编码前实测报告](../docs/reports/2026-12-01-seatunnel-batch-sync-precode-checks.md)，离线发布包不含 `docs/reports/`，以下已内联必需命令与配置片段）。门户 `deploy/docker-compose.prod.yml` **不包含 DolphinScheduler**，平台本身也不内置 SeaTunnel 运行时、不保存同步账号密码；启用批同步前须按以下步骤准备 DolphinScheduler 容器/Worker 及门户配置。

### 1. 已实测版本与未测边界

- **已实测组合**：
  - Apache SeaTunnel `2.3.13`（Zeta local 模式，`deployMode: "local"`，`startupScript: "seatunnel.sh"`）
  - Apache DolphinScheduler `3.2.2`（独立容器 `apache/dolphinscheduler-standalone-server:3.2.2`，通过卷挂载 `/opt/seatunnel` 与 `/opt/dolphinscheduler/conf/dolphinscheduler_env.sh`）
  - 业务库与数仓：Doris `2.0.15`、MySQL `8.0`、PostgreSQL `16`
  - 连接器与驱动：`connector-doris-2.3.13.jar`、`connector-jdbc-2.3.13.jar`、`mysql-connector-j-8.0.33.jar`、`postgresql-42.7.8.jar`
- **当前未实测项（上生产前须按需自测）**：独立分布式多节点 Dolphin Worker 集群或宿主机裸机部署、宿主机 bind-mount `/etc/odw-sync-secrets.env` 在容器重建后的持久化行为、非 `root` / 多 OS 租户下的凭据文件权限隔离、不挂载 `dolphinscheduler_env.sh` 仅依赖 Dolphin Environment 的组合、多 Worker 滚动轮换密码、Doris 同步账号不含 `ALTER/CREATE/DROP` 的更小权限集、Doris **分区表**上的 `overwrite`（`DELETE`）实测、SeaTunnel `deployMode: "cluster"`、千万级大表的 Worker 内存与限速配置，以及其他 SeaTunnel / Dolphin / JDBC 驱动版本。（注：宿主机 bind-mount `/etc/odw-sync-secrets.env` 权限 `0600` 在运行态读取、以及工作流全局参数 `biz_date=$[yyyy-MM-dd-1]` 2 天补数 + 单日重跑已于 2026-12-07 任务 9b 实测通过。）

### 2. Worker 容器安装 SeaTunnel、连接器与 JDBC 驱动

> 门户自身的 `deploy/docker-compose.prod.yml` 只启动 `mysql`、`backend`、`frontend`，**不启动 DolphinScheduler**。已实测拓扑为 DolphinScheduler 运行在独立容器中（`apache/dolphinscheduler-standalone-server:3.2.2`），SeaTunnel 必须安装在 **Dolphin Worker 容器内部**或以**卷挂载到容器内 `/opt/seatunnel`**，否则执行 `SEATUNNEL` 节点时找不到 `/opt/seatunnel/bin/seatunnel.sh`。独立分布式 Worker 或宿主机裸机部署**未实测**。

1. **准备 SeaTunnel `2.3.13` 目录（宿主机准备后挂载到容器 `/opt/seatunnel`，或直接打入 Worker 镜像）**：
   ```bash
   mkdir -p ./seatunnel
   # 1) 解压 apache-seatunnel-2.3.13-bin.tar.gz 到 ./seatunnel
   tar -xzf apache-seatunnel-2.3.13-bin.tar.gz --strip-components=1 -C ./seatunnel
   chmod +x ./seatunnel/bin/seatunnel.sh

   # 2) 将两个连接器 JAR 放入 ./seatunnel/connectors/
   #    - connector-doris-2.3.13.jar
   #    - connector-jdbc-2.3.13.jar
   cp connector-doris-2.3.13.jar connector-jdbc-2.3.13.jar ./seatunnel/connectors/

   # 3) 将两个 JDBC 驱动放入 ./seatunnel/lib/
   #    - mysql-connector-j-8.0.33.jar
   #    - postgresql-42.7.8.jar
   cp mysql-connector-j-8.0.33.jar postgresql-42.7.8.jar ./seatunnel/lib/
   ```
   > **Dolphin `SQL` 节点驱动补充**：`apache/dolphinscheduler-standalone-server:3.2.2` 官方镜像默认**不自带** MySQL JDBC 驱动（受 GPL 协议限制）。若工作流包含 `SEATUNNEL → SQL → SEATUNNEL` 混排或任何对接 Doris / MySQL 的 `SQL` 节点，仅将 `mysql-connector-j-8.0.33.jar` 放入 `./seatunnel/lib/` 仍会导致 Dolphin `SQL` 节点报 `No suitable driver found` / `ClassNotFoundException`，须同时将其挂载到 `/opt/dolphinscheduler/libs/standalone-server/mysql-connector-j-8.0.33.jar:ro`（分布式部署对应 Worker 的 `libs/` 目录）。
2. **准备 `dolphinscheduler_env.sh`**（随容器挂载到 `/opt/dolphinscheduler/conf/dolphinscheduler_env.sh`）：
   ```bash
   cat > ./dolphinscheduler_env.sh <<'EOF'
   export SEATUNNEL_HOME=/opt/seatunnel
   export PATH=$SEATUNNEL_HOME/bin:$PATH
   EOF
   ```
3. **在 DolphinScheduler 容器的 Compose 中挂载 SeaTunnel、Dolphin JDBC 驱动、`dolphinscheduler_env.sh` 与宿主机凭据文件**（仓库内参考：[setup_seatunnel.sh](../docs/reports/2026-12-01-seatunnel-batch-sync-precode-checks/setup_seatunnel.sh)、[docker-compose.yml](../docs/reports/2026-12-01-seatunnel-batch-sync-precode-checks/docker-compose.yml)、[docker-compose.acc-infra.yml](../docs/reports/2026-11-30-seatunnel-batch-sync-demo/docker-compose.acc-infra.yml)）：
   ```yaml
   services:
     dolphinscheduler:
       image: apache/dolphinscheduler-standalone-server:3.2.2
       ports:
         - "12345:12345"
       environment:
         SEATUNNEL_HOME: /opt/seatunnel
       volumes:
         - ./seatunnel:/opt/seatunnel
         # 供 Dolphin SQL 节点连接 Doris / MySQL（镜像默认不含 MySQL 驱动）
         - ./seatunnel/lib/mysql-connector-j-8.0.33.jar:/opt/dolphinscheduler/libs/standalone-server/mysql-connector-j-8.0.33.jar:ro
         - ./dolphinscheduler_env.sh:/opt/dolphinscheduler/conf/dolphinscheduler_env.sh:ro
         # 凭据文件须从宿主机只读挂载，勿用 docker exec 写入容器内部（容器重建会丢失）
         - /path/to/odw-sync-secrets.env:/etc/odw-sync-secrets.env:ro
   ```

### 3. 网络连通要求

- **门户 `backend` 必须可达 DolphinScheduler OpenAPI**：
  - `deploy/docker-compose.prod.yml` 不在 `.env` 中配置 Dolphin 地址，DolphinScheduler 的 OpenAPI 地址（如 `http://<dolphin-host>:12345/dolphinscheduler`）、Token 与项目名由平台库 `dolphin_config` 表管理，在门户「管理中心 → 调度引擎」配置。
  - 若门户与 Dolphin 同机以不同 Compose 运行，需通过共享 Docker 网络或可达的宿主机 IP/端口互通，**不能**填写容器自身的 `127.0.0.1`/`localhost`。
- **每台批同步 Worker 必须直连**：
  - 业务库：MySQL（默认 `3306`）、PostgreSQL（默认 `5432`）
  - Doris FE：HTTP 端口（默认 `8030`，对应数据源 `feHttpPort`）与查询端口（默认 `9030`，对应数据源 `fePort`，Doris Source/Sink 的 `query-port` 实测会连接 `information_schema`）
  - Doris BE：`8040`（Stream Load 重定向写入）与 `9060`（Doris Source 直读 BE）
- **门户后端**在发布预检时会用数据源的平台元数据账号核验源/目标物理表存在性，须保持门户后端可达各数据源查询端口。

### 4. Worker 凭据文件与 Dolphin Environment

DolphinScheduler `3.2.2` 会把 `SEATUNNEL` 节点的 `rawScript` 原文打印到任务日志，因此平台渲染的 HOCON 绝不写入明文密码，而是固定输出不带引号的 `password = ${ODW_DS_<clusterId>_SYNC_PWD}`（编码前实测 28 份成功/失败任务全量分页日志，明文密码出现 `0` 次）。

1. **在宿主机创建凭据文件并只读挂载到 Worker 容器 `/etc/odw-sync-secrets.env`**（属主为 Dolphin Worker 容器内实际执行任务的运行用户，权限严格设为 `0600`；**不要**通过 `docker exec` 直接在容器内写入，否则容器重建后文件丢失）：
   ```bash
   cat > /path/to/odw-sync-secrets.env <<'EOF'
   export ODW_DS_<dorisClusterId>_SYNC_PWD='<Doris 同步账号密码>'
   export ODW_DS_<mysqlClusterId>_SYNC_PWD='<MySQL 同步账号密码>'
   export ODW_DS_<pgClusterId>_SYNC_PWD='<PostgreSQL 同步账号密码>'
   EOF
   chown <dolphin_run_user>:<dolphin_run_group> /path/to/odw-sync-secrets.env
   chmod 600 /path/to/odw-sync-secrets.env
   ```
   - 变量名固定为 `ODW_DS_<clusterId>_SYNC_PWD`，其中 `<clusterId>` 为门户 `doris_cluster.id`（可在数据源编辑页直接复制占位符模板）。
   - 说明：编码前实测在 `dolphinscheduler-standalone-server:3.2.2` 中以 `default` 租户、`root` 运行，验证了 `/etc/odw-sync-secrets.env` 权限 `0600` 下 `source` 加载；上述宿主机 bind-mount 在容器重建后的持久性，以及生产启用多 OS 租户隔离（非 `root` 运行）时的文件可读性均为**未实测**，上线前须在目标环境验证。
2. **在 DolphinScheduler「安全中心 → 环境管理」创建专用 Environment**（关联执行批同步的 Worker 分组，如 `default`）：
   ```bash
   export JAVA_HOME=/opt/java/openjdk
   export SEATUNNEL_HOME=/opt/seatunnel
   export PATH=$JAVA_HOME/bin:$SEATUNNEL_HOME/bin:$PATH
   export TZ=Asia/Shanghai
   source /etc/odw-sync-secrets.env
   ```
   - **如何加载**：Dolphin 执行绑定了该 Environment 的 `SEATUNNEL` 任务时，会先加载 Environment 脚本并 `source /etc/odw-sync-secrets.env`，从而将 `ODW_DS_<clusterId>_SYNC_PWD` 注入 SeaTunnel 进程环境。实测中不绑定 Environment（`environmentCode=-1`）会直接报 `/bin/seatunnel.sh: No such file or directory`。
   - **关于 `dolphinscheduler_env.sh`**：实测 Docker Compose 环境同时将上文第 2 节中的 `dolphinscheduler_env.sh` 挂载到了 `/opt/dolphinscheduler/conf/dolphinscheduler_env.sh`（仓库内参考：[dolphinscheduler_env.sh](../docs/reports/2026-11-30-seatunnel-batch-sync-demo/dolphinscheduler_env.sh)）；仅靠容器环境变量不绑定 Dolphin Environment 实测会失败，不挂载 `dolphinscheduler_env.sh` 的情况**未实测**。
   - **`JAVA_HOME`**：按实际 Worker 宿主机/镜像 JDK 路径填写（`standalone-server:3.2.2` 镜像内实测为 `/opt/java/openjdk`）。
   - **`TZ` 时区**：必须与 Doris 的 `time_zone` 一致。实测表明：MySQL JDBC URL 不带 `serverTimezone`（若与 Worker JVM 时区不一致，连 `DATETIME` 也会静默偏移）；时区一致时 MySQL `DATETIME`/`TIMESTAMP` 与 PostgreSQL `TIMESTAMP` 直读直写无偏移。**PostgreSQL `TIMESTAMPTZ` 与 Doris Stream Load `timezone`**：Doris `2.0.15` Stream Load HTTP 接口在未显式传 `timezone` 请求头时默认按 `Asia/Shanghai`（`+08:00`）解析带偏移的 ISO-8601 字符串；平台在发布/渲染 Doris 目标批同步任务时会自动读取目标 Doris 的 `@@global.time_zone`，并通过 `doris.config.timezone` 透传给 Stream Load（无需在数据源额外手工填写）。若日后在线修改目标 Doris 集群的 `@@global.time_zone`，须重新发布以该 Doris 为目标的批同步工作流。
3. **凭据轮换**：修改数据库同步账号密码后，更新宿主机挂载源 `/path/to/odw-sync-secrets.env`（同步覆盖所有接单 Worker）；无需重启 Worker 或重新发布工作流，下一次任务启动会重新 `source`（注意：若使用编辑器原子替换 inode，宿主机单文件 bind-mount 可能看不到新文件，建议原地覆写内容或挂载目录；多 Worker 滚动更新**未实测**，建议避开在途任务窗口）。平台无法提前检测 Worker 上的文件，漏配或密码不一致会在任务运行时报认证失败。

### 5. 门户配置（数据源与调度引擎）

1. **配置数据源（「管理中心 → 数据源」）**：
   - 仅 `MYSQL`、`POSTGRESQL`、`DORIS` 支持批同步（`batchSync`），允许方向为 `MySQL / PostgreSQL → Doris` 与 `Doris → MySQL / PostgreSQL`。
   - 为源、目标数据源填写「同步用户名」（`syncUsername`）。批同步**只**使用 `syncUsername`，不会回退到平台采集/运维账号；未填写的数据源不能选作同步的源或目标。
   - Doris 数据源确认「FE HTTP 端口」（`feHttpPort`，默认 `8030`，范围 `1–65535`）和查询端口（`fePort`，默认 `9030`）。
   - PostgreSQL 数据源必须填写连接数据库（`databaseName`）；同步定义中的表名使用 `schema.table`。
   - 数据源保存后，再次打开编辑抽屉即可复制 `export ODW_DS_<clusterId>_SYNC_PWD='<替换为同步账号密码>'` 模板（仅含占位符），填入真实密码后写入 Worker 的 `/etc/odw-sync-secrets.env`。
2. **绑定 SeaTunnel Environment（「管理中心 → 调度引擎」）**：
   - 先保存 DolphinScheduler 配置（OpenAPI 地址、Token、项目名），再编辑该配置，在「SeaTunnel 环境」下拉框中选择第 4 步创建的 Dolphin Environment 并保存。
   - 只有 `SEATUNNEL` 节点的任务级 `environmentCode` 使用该值；其他节点保持 `-1`，不影响工作流定时调度的 `scheduleEnvironmentCode`。未配置时发布含批同步节点的工作流会被预检拒绝。

### 6. 目标表预建、账号授权与写入模式

- **目标表必须预建且已采集**：两类 Sink 均固定输出 `schema_save_mode = "ERROR_WHEN_SCHEMA_NOT_EXIST"`，**不会自动建表**（实测缺表时报 `API-11 The sink table not exist` 且不建表）。源表与目标表均须先通过 DDL 建好，并在门户完成元数据采集（`is_synced = 1`）。
- **同步账号授权参考**（基于实测 SQL，生产按库/表及写入模式最小化收紧）：
  - **MySQL / PostgreSQL 源表**：`SELECT`（PostgreSQL 另须授予源/目标 Schema 的 `USAGE`）。
  - **MySQL / PostgreSQL 目标表（按写入模式最小权限）**：
    - `append`：`INSERT`（及 `SELECT`）
    - `upsert`：`INSERT, UPDATE`（及 `SELECT`）
    - `overwrite`：`DELETE, INSERT`（及 `SELECT`，因执行先删后插）
    - 若同一账号需同时覆盖上述模式，授予 `SELECT, INSERT, UPDATE, DELETE`（PostgreSQL 新表可配 `ALTER DEFAULT PRIVILEGES`）。
  - **Doris**：实测使用 `GRANT SELECT_PRIV, LOAD_PRIV, ALTER_PRIV, CREATE_PRIV, DROP_PRIV ON <db>.* TO '<syncUser>'@'%'`；仅授予 `SELECT_PRIV, LOAD_PRIV` 的更小权限集**尚未单独实测**。
- **当前实现的写入模式约束**：
  - **Doris 目标**：支持 `append` 与 `overwrite`，拒绝 `upsert`（请用 `UNIQUE` 模型表配合 `append`），拒绝 `AGGREGATE` 及未知模型表：
    - `append`：目标表采集模型必须为 `UNIQUE`。
    - `overwrite`：目标表采集模型必须为 `UNIQUE` 或 `DUPLICATE`（`DUPLICATE` 模型表仅支持 `overwrite`）；必填单切片列 `target.partitionColumn`（源/目标同名映射且两端同为 `DATE` 族或同为字符族），渲染为 Doris Sink `data_save_mode = "CUSTOM_PROCESSING"` + `custom_sql = "DELETE FROM ... WHERE <partitionColumn> = '${biz_date}'"`。额外约束：① 目标表为 `UNIQUE` 模型时，`partitionColumn` 必须是该表 Unique Key 列之一（依据已采集的 `keyColumns` 校验，缺少主键元数据时拒绝保存并提示重新采集），避免同主键写入覆盖其他业务日期；② 目标表为分区表时，`partitionColumn` 必须与表的单分区列一致（多列或表达式分区拒绝保存，非分区表不受限），避免因 Doris 默认 `delete_without_partition=false` 导致运行期删除失败。
  - **MySQL / PostgreSQL 目标**：支持 `append`、`upsert`（必填 `target.primaryKeys`）、`overwrite`（必填 `target.partitionColumn`，源/目标同名映射且两端同为 `DATE` 族或同为字符族）。
  - **PostgreSQL `upsert` 唯一约束要求**：SeaTunnel Jdbc Sink 会生成 `ON CONFLICT (<primaryKeys>) DO UPDATE ...`，因此 PostgreSQL 目标表必须在**与 `target.primaryKeys` 完全一致的列组合**上存在 `PRIMARY KEY` 或 `UNIQUE` 约束，否则运行时报错失败。

### 7. 运行期约束与故障恢复

- **禁止手工启动传入 `ODW_` 参数**：平台在工作流保存时会拒绝全局参数（`globalParams`）中任何以 `ODW_`（不区分大小写）开头的参数名，任务本地参数（`localParams`）中的 `ODW_` 参数名则在**发布预检**时拒绝（保存工作流阶段不校验 `localParams`）；平台均无法拦截运维在 DolphinScheduler 界面手工触发时填写的启动参数（Start Params）。**手动运行或补数时严禁传入任何 `ODW_` 开头参数**。
- **`biz_date` 来源与时区注意**：`${biz_date}` 来自工作流全局参数（`data_workflow.global_params`），必须使用 Dolphin 3.2.2 Property 数组格式，例如 `[{"prop":"biz_date","direct":"IN","type":"VARCHAR","value":"$[yyyy-MM-dd-1]"}]`，由 Dolphin 按实例调度时间求值（使用 `$[yyyy-MM-dd-1]` 进行 2 天门户补数 + 单日重跑已于 2026-12-07 任务 9b 在 `fdf96221` / V65 实测通过）。含 `overwrite` 模式或在 `source.where` 中引用 `${biz_date}` 的工作流缺少该全局参数会被发布预检拒绝。**注意调度时区（`schedule_timezone`）**：DolphinScheduler 按工作流调度配置中的时区求值 `$[yyyy-MM-dd-1]`，而门户定时配置表单默认取浏览器时区；若浏览器时区相对 Dolphin 服务 `TZ` 为负偏移（例如 `America/Los_Angeles` 对比 `UTC`），补数区间填 `YYYY-MM-DD 00:00:00` 会在换算后回退 1 天（实测 `2026-11-30 00:00:00` 求值为 `2026-11-28`）。生产应将工作流 `schedule_timezone` 与 Dolphin 服务 `TZ` 保持一致，或在跨时区操作补数时显式对齐时刻。
- **覆盖写（`overwrite`）失败恢复**：无论目标为 Doris 还是 MySQL / PostgreSQL，`overwrite` 均通过 `data_save_mode = "CUSTOM_PROCESSING"` 先执行 `DELETE FROM <目标表> WHERE <partitionColumn> = '${biz_date}'` 再写入，删除与写入**分开提交、不在同一事务中**。若删除后写入失败（已在非分区 Doris Duplicate Key / Unique Key 表实测复现，含任务 9b 门户端到端验证），该业务日期切片在目标表中可能为空或残缺、其他日期不受影响；恢复方式为定位原因后通过 Dolphin 重试或按该 `biz_date` 重跑（必要时先按备份恢复该日切片）。注：Doris **分区表**上的 `DELETE` 尚未实测（当前仅按元数据在保存期校验切片列与单分区列一致，已记入 `docs/TODO.md`）。
- **避免同表同日并发**：禁止对同一目标表的同一业务日期并发运行两个同步实例（例如补数与例行调度重叠），防止先删后写互相覆盖或写入残缺。
- **成环约束**：同一工作流中若入仓节点读某业务表、出仓节点又写回同一张表，表级血缘推导出的 DAG 边会成环并被发布拒绝，需拆分为两个工作流。

### 8. 上线与回退要点

> 迁移说明：`V62` 新增 `dolphin_config.seatunnel_environment_code`，`V63` 新增 `data_task.sync_config_json`，`V64` 不可逆删除 V7 四个 DataX 旧列（`target_datasource_name`、`source_table`、`target_table`、`column_mapping`）并将 `data_task.task_sql` 放宽为 `TEXT NULL`，`V65` 将 `task_execution_log.trigger_type` 从 `ENUM('manual','schedule','api')` 放宽为 `VARCHAR(20)` 以支持门户补数写入 `'backfill'`（均已就位）。完整清单见[SeaTunnel 批同步实施计划](../docs/plans/2026-12-01-seatunnel-batch-sync-plan.md#上线与回退)。

1. **上线前**：确认候选镜像来自同一通过 CI 的提交；在生产主库执行 `SELECT COUNT(*) FROM data_task WHERE dolphin_node_type = 'DATAX';`（含软删记录）确认结果为 `0`；冻结写入并保留可恢复的平台库完整备份、Flyway 历史、旧镜像及受影响的 Dolphin 工作流定义；使用覆盖写的目标表另备份受影响的业务日期切片。
2. **部署顺序**：先在全部会接单的 Dolphin Worker 上完成 SeaTunnel、连接器/驱动、`/etc/odw-sync-secrets.env`、Dolphin Environment 与网络验证 → 启动匹配版本的门户后端与前端并核对 Flyway 迁移成功、既有 SQL 工作流读写正常 → 在门户配置数据源 `syncUsername` 与调度引擎 SeaTunnel Environment → 验收后再启用批同步调度。
3. **回退**：执行 `DROP COLUMN` 删除 DataX 旧列后 **Flyway 迁移不可逆**（不可通过修改 `flyway_schema_history` 找回旧列数据）。如需回退，先冻结写入并停用新批同步调度、等待在途 Worker 任务结束或停止，使用发版前完整库备份连同原 Flyway 历史恢复独立数据库并切回旧版前后端；恢复受影响的 Dolphin 定义与上线状态；业务库被覆盖写影响的日期切片按备份恢复或用已验证作业重跑。

<a id="users-and-data-permissions"></a>

## Shell / Python 节点的 Worker 准备

Shell 和 Python 节点的「脚本内容」会原样交给 DolphinScheduler 执行（#606 之前 Shell 脚本只被打印、Python 节点会失败）。**升级后重新发布前，请先检查已有的 Shell 和 Python 任务**。

Python 节点由 Dolphin Worker 以 `${PYTHON_LAUNCHER} 脚本文件` 运行。官方镜像 `apache/dolphinscheduler-standalone-server:3.2.2` 不带 Python，变量也默认不生效，需要：

1. Worker 安装 Python 3（例如 `apt-get install -y python3`，或在自建镜像里装好）。
2. 在 `dolphinscheduler_env.sh` 中加一行 `export PYTHON_LAUNCHER=/usr/bin/python3`。
3. 让 Worker 执行任务时加载这个文件：在 `conf/common.properties` 设置 `shell.env_source_list=/opt/dolphinscheduler/conf/dolphinscheduler_env.sh`，然后重启 Worker。Dolphin 3.2.2 只在这项配置了路径时才会 `source` 它。

未配置时，Python 任务日志里会出现 `py_*.py: Permission denied`（退出码 126）。以上步骤已于 2026-12-13 在 Dolphin 3.2.2 standalone 上实测：`print(1+1)` 成功并输出 `2`，`echo hi; exit 3` 的 Shell 任务输出 `hi` 并以失败结束。

## 账号类型与服务Token（V57）

V57增加USER／SERVICE及用途字段和Token摘要表。账号创建时选择类型，之后不可转换；普通用户可登录，服务账号无密码／网页会话或平台admin权限。服务账号可以生成多个Token（有效期1～365天，默认90），明文只返回一次，平台只存摘要；生命周期时间按UTC保存与比较，API返回带Z时间，页面按本地时区展示；停用／删除立即阻止后续Token请求。平台账号与数据库账号分开：数据访问按空间成员角色使用该空间数据源的访问账号。

升级前备份平台库及调用方MCP配置，发布匹配Java／MCP／Vue。既有AGENT绑定按旧ID去重迁移为平台服务账号，保留原生角色与数据库账号，不自动签发Token。管理员在账号管理找到迁移账号并生成Token，更新调用方Authorization头。旧共享前门Token及外部agent_id不能继续认证，无旧协议回退；原始ODW_MCP_SERVER_TOKEN及TOKEN_HEADER_NAME环境项停止使用。内部共享服务Token已移除，调用方 URL 切换到 `/api/mcp/` 并刷新工具 Schema 缓存；工具固定参数统一 camelCase、直接顶层 arguments，预览不签发凭据，发布 confirmDiff 缺省 false。

Token明文只存外部应用的安全配置；平台记录名称、前缀、到期／撤销／最后使用时间。轮换时先创建新Token并更新调用方，验证后撤销旧Token，不需要改角色或数据库账号。已签发Token不允许再次查看。停用／删除服务账号不改动任何数据库账号。

服务Token只用于 MCP 入口，23 个工具按空间角色和表权限校验。数据访问使用当前空间对应角色的访问账号和领域预检，operator来自已认证主体，不能沿用可伪造operator头执行。回滚需同时恢复平台备份、旧版本和调用方旧凭据，不能只回退前端。操作见[账号手册](../docs/handbook/features/users-and-data-permissions.md)。

## Common Operations

### Stop Services
```bash
# Online (from root)
scripts/stop.sh
# Offline (from package root)
scripts/stop.sh
```

### Restart Services
```bash
# Online (from root)
scripts/restart.sh
# Offline (from package root)
scripts/restart.sh
```

### Check Logs / 日志排障

所有服务统一使用 `json-file` 日志驱动并轮转（单服务上限 `20m × 5 = 100MB`），容器重启不丢、磁盘不被撑爆：

```bash
# 实时查看某个服务日志（例如 backend）
docker-compose -f docker-compose.prod.yml logs -f backend
```

#### 宿主机日志文件（方便排障/打包带走）

- **后端日志**：写在 `deploy/logs/opendataworks-backend/`（[日志统一标准](../docs/design/2026-11-19-logging-standard-design.md)）。
  - `app.log` 每行一条 JSON，时间为 UTC；每天 UTC 零点轮转为 `app.log.YYYY-MM-DD.0.gz`，保留 30 天。
  - 每个请求有 `request_id`，响应头 `X-Request-ID` 返回同值；查找：`zgrep '"request_id":"<值>"' deploy/logs/opendataworks-backend/app.log*`。
  - 级别由 `ODW_LOG_LEVEL` 控制（`com.onedata.portal` 包），默认 `info`；排查 SQL 时临时设为 `debug`。
  - MySQL 与前端只用 Docker 日志（每个容器最多约 30 MB），需要时用下面的脚本导出。原 `log-collector` 服务已移除；升级后执行一次 `docker rm -f opendataworks-log-collector` 停掉旧容器（Compose 不会自动删除它）。旧的 `deploy/logs/opendataworks-backend.log` 不再追加，可自行归档或删除。
- **一键汇总/导出**：
  ```bash
  scripts/dump-logs.sh
  # 产物：deploy/logs/services/<service>.log
  # 打包带走：tar -czf odw-logs.tgz -C deploy logs
  ```


## 接入 DataAgent

DataAgent 镜像由 [opendataagent](https://github.com/opendata-lab/opendataagent) 构建和部署（`oda-frontend`、`oda-backend`、`oda-runner`），
本仓库不编排它。两边可以在不同机器上，下文 `<DataAgent 主机>`、`<OpenDataWorks 主机>` 填对方可访问的地址。

1. 按 opendataagent 的 `deploy/README.md` 部署 DataAgent。从旧版本（DataAgent 跟随本目录部署）升级时，按其中“从 OpenDataWorks 内置部署迁移”导出旧 `dataagent` 库和 Skill 卷；本目录升级不会删除这些数据。
   迁移需在升级本目录之前读取旧容器的 Skill 挂载；完成后再升级本目录，并用 `up -d --remove-orphans` 清掉旧的 `opendataworks-dataagent-*` 容器。
2. 门户内嵌 widget：编辑 `docker/nginx/frontend.conf`（首次启动由 `.example` 生成），把 DataAgent 转发段中的 `<DataAgent 主机>` 改成实际地址并取消注释，重启 `frontend`。未接入 DataAgent 时保持注释，门户其他功能不受影响。
   在 DataAgent「Widget 接入」中登记与后端环境变量 `ODW_DATAAGENT_WEBSITE_ID` 一致的站点标识（默认 `opendataworks-portal`）。允许来源（`allowed_origins`）填门户的访问地址（如 `https://portal.example.com`），无需配置访问密钥。
   DataAgent 信任「已登记站点 + Origin 白名单 + 纯用户名」：门户前端直接发送 `/auth/me` 的 `username`（不再拼 `local:` 前缀；SSO 用户名与 DataAgent 同规则），DataAgent 绑定或自动注册同名账号，并使门户与 DataAgent 网页共用同一套个人会话。
   注意：因为没有站点访问密钥，浏览器或任何能访问 DataAgent API 的内网调用方都可为已登记站点宣称任意用户名（仅影响 DataAgent 会话归属，不影响 ODW MCP 的服务账号数据权限）。只在可信内网使用，并保证 DataAgent 的 8900 端口不对外暴露（风险已记入 `docs/TODO.md`）。
3. 在 OpenDataWorks「管理中心 → 平台设置 → 账号管理」创建服务账号并生成 Token。DataAgent 或其他外部应用配置普通 HTTP MCP，URL 为 `http://<OpenDataWorks 主机>:8080/api/mcp/`，认证头为 `Authorization: Bearer <服务账号Token>`。DataAgent 调用时以 `X-Agent-User-Name` 传用户登录名。智能体先调用 `odw_list_my_spaces` 取得本人可用空间，再带 `spaceId` 调用其他工具。某人查不到空间时，检查该用户的用户名、启用状态和空间成员关系。
4. 用 DataAgent 已有的 Skill 导入功能导入并启用本仓库 `odw-skills/` 下所需目录；新建智能体并绑定 MCP 与 Skills。
   在 `deploy/.env` 中配置 `ODW_DATAAGENT_BASE_URL=http://<DataAgent 主机>:8900`（并重启 `backend`），使门户后端可达 DataAgent；随后在门户「配置管理 → 智能助手」填写「智能问数助手」与「智能元数据助手」ID 并保存，后端会在保存时向 DataAgent 校验助手存在性（未配置或 DataAgent 不可达时拒绝保存非空 ID）。未配置时，门户问数页会提示先配置，不会自动挑选。
5. `X-Agent-User-Name` 须为 ODW 登录名，即 SSO 的 `preferred_username`。用户不存在时自动创建普通用户，昵称为用户名，无显式空间成员关系。停用、已删除或与服务账号同名的用户返回 403。省略用户名头时，按服务账号自己的显式空间成员关系执行。用户名头重复或格式无效时返回 400。MCP 忽略旧 `X-Agent-User-Id` 头。`X-Agent-Id`（智能体 ID）仅用于审计。用户头不签名，只适合可信内网调用方。谁可以使用哪个智能体仍由 DataAgent 的智能体可见范围和 Widget 站点登记控制。
6. DataAgent侧应使用普通可编辑的HTTP MCP记录（configured），管理员更新MCP地址、Authorization头和提示词中的工具名。本机旧portal种子仍标记为plugin，需由DataAgent运维备份并转为configured后再编辑；不要通过平台访问外部助手目录或修改DataAgent源码来鉴别服务账号。

服务账号Token由平台管理，可到期或单独撤销，账号停用后所有Token失效；两边跨机器时后端 8080 端口的 MCP 入口需通过内网对 DataAgent 主机可达，门户不代理此入口。

## 配置 OAuth 单点登录

OAuth2 / OIDC 使用 Spring Boot 标准属性配置，不通过 `.env` 环境变量注入：

1. 编辑 `deploy/docker/backend/application.yml`（首次启动由 `.example` 生成，升级不覆盖；只读挂载到容器 `/app/config/application.yml`，默认全部注释即仅保留本地密码登录），取消注释并填写 `spring.security.oauth2.client.registration.<id>.*` 与 `provider.<id>.*`（完整字段与规则见 [认证手册](../docs/handbook/authentication.md)）。
2. 在身份提供方（IdP）登记回调地址：`https://<浏览器访问的域名>/api/login/oauth2/code/<registration id>`，并将同一绝对地址写入 `redirect-uri`（不要使用 `{baseUrl}`，后端不启用 `server.forward-headers-strategy`）。
3. `registration id` 仅限 1～32 位，以字母或数字开头，仅含字母、数字、`.`、`_`、`-`（不含 `:`），且不区分大小写不可为 `local`、`service`、`anonymous`。建议与 DataAgent 中的 provider `name` 一致；修改已有部署的 id 等于切换用户命名空间。
4. 使用 `issuer-uri` 时 Spring Boot 会在启动阶段请求 IdP 发现文档，IdP 不可达会导致后端无法启动；如 IdP 可用性无保障，或容器内后端地址与浏览器访问地址不同（Compose 内部网络 vs 宿主机地址），请改写显式 `authorization-uri` / `token-uri` / `user-info-uri` / `user-name-attribute`（OIDC 场景含 `openid` scope 时同时填写 `jwk-set-uri`）。
5. 修改后执行 `scripts/restart.sh` 重启 `backend` 生效。回退只需注释 `spring.security.oauth2.client` 并重启 `backend`（已建 OAuth 用户保留在 `sys_user`）。
