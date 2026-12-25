# Backend 本地运行与验证

后端使用 Java 17、Spring Boot 3.5.7、MCP Java SDK 0.18.5、NetworkNT JSON Schema 2.0.0。`backend/pom.xml` 是唯一 Maven Reactor，依次构建 `core`、`api`、`mcp-server`、`app`；只有 `app` 生成可运行 jar。需要 MySQL 8，工作流操作另外需要 DolphinScheduler。

## 源码运行

```bash
# JAVA_HOME 指向 JDK 17；Maven 由 backend/mvnw 固定为 3.9.11，无需另装
backend/mvnw -B -ntp -f backend/pom.xml -DskipTests package

# 与 deploy/.env.example 使用相同的数据库环境变量
export SPRING_DATASOURCE_URL='jdbc:mysql://localhost:3306/opendataworks?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai'
export SPRING_DATASOURCE_USERNAME=opendataworks
export SPRING_DATASOURCE_PASSWORD=opendataworks123
# 权限管理凭据使用持久的 32 字节 Base64 密钥；重启时继续使用同一个值
export ODW_CREDENTIAL_KEY='<持久保存的32字节随机密钥Base64>'
export ODW_HTTP_ALLOWED_ORIGINS='http://localhost:3000,http://127.0.0.1:3000'
java -jar backend/app/target/opendataworks-app-2.4.0.jar --server.port=8082
```

另开终端，在仓库根目录启动前端：

```bash
export NVM_DIR="$HOME/.nvm"
. "$NVM_DIR/nvm.sh"
nvm use
npm --prefix frontend ci
VITE_BACKEND_PROXY_TARGET=http://localhost:8082 npm --prefix frontend run dev -- --host 127.0.0.1 --port 3000
```

访问 `http://127.0.0.1:3000/`，本地初始账号 `admin / admin123`。后端健康检查为 `http://127.0.0.1:8082/api/v1/health`。Flyway 启动时校验并迁移平台库，不需要独立认证或 Python MCP 服务。

## 内置 MCP 与访问身份

MCP Streamable HTTP 地址为 `http://127.0.0.1:8082/api/mcp/`，无尾斜杠的 `/api/mcp` 也直接接受 POST，无重定向和会话状态；GET / DELETE 返回 405。请求使用 `Accept: application/json, text/event-stream` 和 `Authorization: Bearer <odw_sa_服务账号Token>`。管理员在账号管理中创建 SERVICE 并签发 Token；同一 Token 不允许访问门户 USER API。先用 `odw_list_my_spaces` 获取可用空间，其余 23 个工具须在 `arguments` 顶层传正整数 `spaceId`。参数使用 camelCase，未知参数拒绝。表／数据源／血缘导出超过5000行明确失败，需缩小范围。预览不产生凭据，发布差异确认需要显式 `confirmDiff: true`。

服务账号 Token 认证调用方。携带 `X-Agent-User-Name` 时，MCP 校验该单值头并按 ODW 登录名识别执行用户。目录、查询和 DDL 按执行用户的空间角色和访问账号处理。缺省用户名头时，使用服务账号自身的显式空间成员关系。用户名头非法或重复时返回 400。MCP 忽略旧 `X-Agent-User-Id` 头。`X-Agent-Id`（智能体 ID）写入查询历史的 `reported_agent_id`，新记录的 `reported_user_id` 留空。详见[账号与数据权限](features/users-and-data-permissions.md#智能问数与-mcp)。

独立 DataAgent 需要在其仓库启动并把 MCP URL 更新为上述后端地址，同时刷新工具 Schema；智能问数还需要其模型及助手配置。本仓库不启动独立 DataAgent。门户 Nginx 拒绝 `/api/mcp` 及其子路径，外部 MCP 使用受限后端入口。MCP 默认仅允许私网客户端，受信代理必须显式列出，解析转发链时从右向左剥离受信地址。

## 验证

```bash
backend/mvnw -B -ntp -f backend/pom.xml \
  -Dtest='*Test,!*IntegrationTest' -Dsurefire.failIfNoSpecifiedTests=false test

export NVM_DIR="$HOME/.nvm"
. "$NVM_DIR/nvm.sh"
nvm use
npm --prefix frontend test
npm --prefix frontend run build

python3.12 -m venv .venv-validation
.venv-validation/bin/pip install -r odw-skills/requirements.txt -r backend/app/src/test/scripts/requirements.txt pytest PyYAML
.venv-validation/bin/python -m pytest tests odw-skills/tests -q
```

Python 打包测试需要 `xz`。工作流集成测试只在自有可丢弃的数据库与 Dolphin 环境执行：

```bash
# DS_TOKEN 只放私有环境配置，IT_MYSQL_HOST 从 Dolphin worker 所在网络可达
export DS_BASE_URL=http://127.0.0.1:12345/dolphinscheduler
export DS_PROJECT_NAME=it_consolidation
export IT_MYSQL_HOST=host.docker.internal
backend/scripts/run-integration-test.sh
```

MCP 空间 smoke 使用 Python 3.10+ 标准库，直接连接后端的 `/api/mcp/`。准备两个可丢弃的空间及同一 MySQL 端点上的两个数据库，例如 `sales.orders` 与 `finance.payroll`。财务空间初始不设「所有用户」，两空间均不应已有指向该端点的数据源。先在 MySQL 中准备表和每个空间的四个账号。各角色账号应能读取本空间的测试表，仅授权本空间的库，VIEWER 只授予读取权限。

```bash
# 在私有运行环境中设置 ODW_ADMIN_PASSWORD
export ODW_DB_DSN='mysql://127.0.0.1:3306'
export ODW_ACCOUNTS_FILE=/private/mcp-smoke-accounts.json
# 将 2 和 3 换成两个测试空间的 ID
python3 backend/app/src/test/scripts/backend_mcp_smoke.py \
  --base-url http://127.0.0.1:8082/api --space-id 2 --finance-space-id 3
```

私有账号文件有 `sales` 和 `finance` 两个键。每项包含 `table`（`库名.表名`）和 `accounts`（`ADMIN`、`DEVELOPER`、`VIEWER`、`SCHEDULER` 四个键，每项含 `username` 和 `password`）。完整参数见 `--help`。提供 `--dolphin-config-id` 时，脚本可通过 HTTP 创建缺少的空间，需可用的 Dolphin 环境。清理会撤销临时令牌并删除临时成员、用户、任务和空间数据源。创建的空间、Dolphin 对象和平台的审计记录保留。

脚本通过个人查询历史核对普通用户和服务账号的身份。若要核对自动建号用户的审计行，设置 `ODW_AUDIT_DSN` 为平台库的 MySQL DSN，并备好 `mysql` 客户端和可读 `data_query_history` 的账号。账号文件和含密码的环境配置应存仓库外并限制访问。

Dolphin 3.2.2 standalone 镜像默认缺少 MySQL 驱动，先前的真实工作流验收将 Connector/J 8.0.33 放到镜像 `libs/standalone-server/` 后重启，再生成 Token。

本轮验证结果及已知外部覆盖边界见[实施报告](../reports/2026-11-03-backend-consolidation-validation.md)。

V58 为自动创建的数据库登录增加 managed 标记。新托管映射必须使用本版本后端及原有 ODW_CREDENTIAL_KEY；降级前须处理托管账号与加密映射，不能直接让旧版本读取这些密码。自动创建的真实 MySQL／PostgreSQL 验证见[本轮报告](../reports/2026-11-04-managed-database-accounts-validation.md)。
