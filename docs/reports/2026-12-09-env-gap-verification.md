# 环境缺口待办专项验收报告（2026-12-09）

- **验收日期**：2026-12-09
- **候选版本**：基于 `origin/main` HEAD `c367dea7933a6fdbb523eca91856cc9ae740b5f5`（PR #570）本地构建 `odw-acc-env-backend:c367dea7` 与 `odw-acc-env-frontend:c367dea7`
- **部署形态**：全新 Docker Compose 独立验收栈（前缀 `odw-acc-env-`，宿主机端口仅绑定 `127.0.0.1:183xx–184xx` 与 `127.0.0.1:18180`），所有门户操作均通过 Playwright 无头 Chromium 浏览器在 `http://127.0.0.1:18381` 执行，MCP 回归直接请求后端 `http://127.0.0.1:18380/api/mcp/`
- **复现资产目录**：[2026-12-09-env-gap-verification/](2026-12-09-env-gap-verification/)（含 Compose/环境配置、Nginx/OAuth 挂载配置、可复跑脚本、结构化证据 JSON 与 40 张分步截图）

---

## 1. 结论总览与 TODO 映射

| 验收项 | 对应 `docs/TODO.md` 条目 | 结论 | 本次验证摘要 | 仍未覆盖 / 后续 |
|---|---|---|---|---|
| 1. Doris 原生权限 | 「**Doris原生验收**」、「**Doris 内网验证**」、「**托管数据库登录的部署验收**」（Doris 部分） | **PASS**（本地 Doris 2.0.15 全部通过；内网现场与 2.1+/3.x 仍保持待办） | 仅授视图 `Select_priv` 查视图成功（3 行）且直查底表被拒；无权对象 `EXPLAIN` 被拒（有权视图 `EXPLAIN` 通过）；`Select_priv` 账号 `INSERT` 被拒（0 行写入）；`information_schema.columns` 仅返回有权视图 4 列；托管登录 `odw_m_*` 自动创建与原生回读通过 | 真实生产内网 Doris 与 Doris 2.1+/3.x；发现 BUG-1（Doris 写入拒权文案误报） |
| 2. PG / Doris 服务 Token 回归 | 「**PG／Doris服务Token真实回归**」 | **PASS** | 门户 UI 创建服务账号 `odw_acc_env_svc` 并签发 `odw_sa_*` Bearer Token；在 PG 16 与 Doris 2.0.15 均完成 MCP `odw_query_readonly` 表查询（3 行）、视图查询（3 行）、无权表拒绝（脱敏提示）、写操作拒绝（`INSERT` / PG CTE `DELETE`）；UI 撤销 Token 后立即返回 HTTP 401 | 无（已移入「已完成」） |
| 3. Doris Data Studio 闭环 | 「**验证补齐**」（Doris 部分） | **PASS（含 1 项前端缓存缺陷 BUG-3）** | 门户完成 Doris 元数据采集与运行记录查看、表数据预览（3 行）、DDL 查看、分区列表（`p20261201`/`p20261202` 与范围详情）、数据新鲜度配置（`column=biz_date`）与立即检查、字段页物理加列 `remark VARCHAR(100)` 并经 Doris `DESCRIBE`/`SHOW CREATE TABLE` 确认落库 | 发现 BUG-3（物理改列后同标签页 DDL 缓存未失效）；DolphinScheduler 不可达集成用例仍保留在「验证补齐」 |
| 4. PG 权限矩阵浏览器闭环 | 「**PR 3 完整 HTTP／浏览器验证**」 | **PASS** | 在 PostgreSQL 16 上完整闭环：角色矩阵计数与「仅看已授权/变更」筛选、模板编辑（只读 → 读写 → 授权 WRITE → 降级只读被阻断 → 撤销 WRITE → 降级只读）、可读变更预览与 SQL 展开 → 执行 → 权限诊断原生回读及 `psql` 交叉核验 | 无（已移入「已完成」） |
| 5. DataAgent 完整链路 | 「**本轮后端收敛的外部完整链路覆盖**」（DataAgent 部分）、「**Python 与模型全链路**」 | **PASS** | 连接本机独立 DataAgent（`dataagent-backend-eval:8902` / `dataagent-frontend:8901`），登记带前缀 MCP 与智能体，MCP 23 个工具检测通过；门户「智能助手」校验非法 ID 被拒、保存真实 ID 成功；门户「智能问数」内嵌 Widget 使用 `deepseek-flash` 调用 `odw_query_readonly` 查询 PG 返回正确 3 行与总金额 `189.40`，刷新页面与库表确认消息持久化 | 生产快照升级、生产代理拓扑与生产子容器跳转仍保持待办；发现 BUG-2（前端硬编码站点 ID） |
| 6. Compose 挂载 OAuth（Keycloak） | 「**OAuth 登录：现场 SSO 与容器挂载未验证**」 | **PASS（Compose + Keycloak 部分；现场 IdP 仍未验证）** | 按 `deploy/README.md` 将 `application.yml` 只读挂载至后端 `/app/config/application.yml`，启动 Keycloak 26.0.7（realm `odw`、端口 `18180`），浏览器从 `/workflows` 跳转 Keycloak 登录 `odw_acc_env_kc_alice` 并回跳，`/api/auth/me` 返回 `authSource=keycloak`、`role=user`；用户菜单隐藏「修改密码」且接口返回第三方账号提示；本地 `admin` 密码登录不受影响 | 现场真实 SSO 及非标准包装结构 userinfo 响应仍未验证，条目保留在待办中 |

---

## 2. 环境偏差说明

1. **共享 Doris 2.0.15（`odw-doris-be-1`）内存退出**：验收初始时刻（16:07），与另一验收栈（`odw-acc-rel-*` 含两个 DolphinScheduler 实例）并发运行导致 Docker VM 内存承压，共享容器 `odw-doris-be-1` 触发 `MemoryGC free Memory 0` 并退出（`Exited (0)`）。遵循共享机规则**严禁重启非本任务创建的 `odw-doris-*` 容器**，我们在暂停 Keycloak 释放内存后（VM 空闲约 5.2 GiB），使用同版本已缓存镜像 `selectdb/doris.fe-ubuntu:2.0.15` + `selectdb/doris.be-ubuntu:2.0.15` 启动了完全隔离的前缀栈 `odw-acc-env-doris`（`127.0.0.1:18490` / `18430`，内存上限 FE 1280m / BE 2048m）完成第 1、2（Doris）、3 项实测，并在结束时连卷彻底销毁；共享 `odw-doris-fe-1` 上预先创建的空库 `odw_acc_env_db` 也已清理，未改动任何全局配置或他人对象。
2. **门户前端硬编码 Widget 站点 ID（BUG-2）**：`frontend/src/utils/dataagentWidgetLoader.js:59` 将 `PORTAL_WIDGET_SITE_ID` 硬编码为 `'opendataworks-portal'`，导致浏览器内嵌访问时无法使用带前缀的 `odw-acc-env-portal` 站点校验 `Origin`。第 5 项测试期间在登记 `odw-acc-env-portal` 的同时，临时向既有 `opendataworks-portal` 的 `allowed_origins` 追加 `http://127.0.0.1:18381`，验证结束后已通过 `PUT /api/v1/nl2sql-admin/settings` 100% 还原原始 JSON，并清理全部 `odw_acc_env_*` 前缀智能体、MCP、会话及临时管理员账号。

---

## 3. 分项验证详情与证据

### 3.1 第 1 项：Doris 原生权限

- **复现脚本**：[verify_item1_item2_doris.py](2026-12-09-env-gap-verification/scripts/verify_item1_item2_doris.py)
- **结构化证据**：[item1_item2_doris_evidence.json](2026-12-09-env-gap-verification/item1_item2_doris_evidence.json)
- **测试夹具**：Doris 2.0.15 数据库 `odw_acc_env_db` 下分区基表 `odw_acc_env_orders`（3 行：Alice `120.50`、Bob `250.00`、Carol `380.25`）、无权表 `odw_acc_env_secret`、视图 `odw_acc_env_orders_v`（仅投影 `order_id, biz_date, region, amount`，不含 `customer_name`）。
- **门户操作与结果**：
  1. 在「管理中心 → 数据源」新增 Doris 数据源 `odw_acc_env_doris` 并测试连接，配置授权管理连接 `odw_acc_env_dba`。
  2. 新建只读角色 `odw_acc_env_doris_view_only`（仅授视图 `odw_acc_env_orders_v` 的 `QUERY` / `Select_priv`，不授基表）与 `odw_acc_env_doris_ro`（授 `odw_acc_env_orders` + `odw_acc_env_orders_v` 的 `Select_priv`，无写权限、无 `odw_acc_env_secret`）。
  3. 分别创建并授权平台用户 `odw_acc_env_u_view`（自动生成托管登录 `'odw_m_3_8f04f7efb0af'@'%'`）与 `odw_acc_env_u_ro`；「权限诊断」回读明确显示 `tableprivs=internal.odw_acc_env_db.odw_acc_env_orders_v: Select_priv`。
  4. 以 `odw_acc_env_u_view` 登录门户打开 Data Studio：
     - **仅视图授权（无底表）**：`SELECT order_id, biz_date, region, amount FROM odw_acc_env_db.odw_acc_env_orders_v ORDER BY order_id` 成功返回 3 行；直查底表 `SELECT * FROM odw_acc_env_db.odw_acc_env_orders` 被拒（`没有读取权限：表 odw_acc_env_db.odw_acc_env_orders 未授权给当前身份，请联系数据源管理员授权`）。
     - **EXPLAIN 校验**：点击「解释」对无权对象 `odw_acc_env_secret` 执行 `EXPLAIN` 被拒（`没有读取权限：表 odw_acc_env_db.odw_acc_env_secret 未授权给当前身份`）；对有权视图 `odw_acc_env_orders_v` 执行 `EXPLAIN` 在 Doris 2.0.15 下通过（返回 33 行 Nereids 执行计划，与 MySQL 8 行为不同）。
     - **`information_schema.columns` 权限过滤**：查询 `WHERE TABLE_SCHEMA = 'odw_acc_env_db'` 仅返回 4 行（`odw_acc_env_orders_v` 的 `order_id`、`biz_date`、`region`、`amount`），完全不包含底表 `customer_name` 及 `odw_acc_env_secret` 的任何列。
  5. 以 `odw_acc_env_u_ro`（仅 `Select_priv`）登录门户打开 Data Studio，执行 `INSERT INTO odw_acc_env_db.odw_acc_env_orders VALUES (9999, '2026-12-02', 'Mallory', 1.00, 'south')` 并通过「高风险 SQL 强确认」：Doris 拒绝写入，表内仍为 3 行（同时暴露 BUG-1：前端错误文案误拼为「没有读取权限：表 internal」）。

![Doris 托管登录与原生回读诊断](2026-12-09-env-gap-verification/screenshots/item1_03_doris_managed_login_readback.png)
![仅视图授权查询成功](2026-12-09-env-gap-verification/screenshots/item1_05_doris_view_query_ok.png)
![无权对象 EXPLAIN 拒绝](2026-12-09-env-gap-verification/screenshots/item1_07_doris_explain_unauth_denied.png)
![information_schema.columns 仅返回有权列](2026-12-09-env-gap-verification/screenshots/item1_08_doris_info_schema_columns.png)
![Select_priv 账号写入被拒](2026-12-09-env-gap-verification/screenshots/item1_09_doris_select_only_insert_denied.png)

---

### 3.2 第 2 项：PG / Doris 服务 Token 真实回归（MCP）

- **复现脚本**：[verify_item2_pg.py](2026-12-09-env-gap-verification/scripts/verify_item2_pg.py)、[verify_item1_item2_doris.py](2026-12-09-env-gap-verification/scripts/verify_item1_item2_doris.py)
- **结构化证据**：[item2_pg_evidence.json](2026-12-09-env-gap-verification/item2_pg_evidence.json)、[item1_item2_doris_evidence.json](2026-12-09-env-gap-verification/item1_item2_doris_evidence.json)
- **验证矩阵**（端点 `POST http://127.0.0.1:18380/api/mcp/`，`Authorization: Bearer odw_sa_*`）：

| 场景 | PostgreSQL 16（`odw_acc_env_s1`） | Doris 2.0.15（`odw_acc_env_db`） |
|---|---|---|
| `initialize` | HTTP 200，返回 `opendataworks` MCP 能力 | HTTP 200，返回 `opendataworks` MCP 能力 |
| 授权表 `odw_query_readonly` | `isError=false`，返回 3 行（`odw_acc_env_items`） | `isError=false`，返回 3 行（`odw_acc_env_orders`） |
| 授权视图 `odw_query_readonly` | `isError=false`，返回 3 行（`odw_acc_env_items_v`） | `isError=false`，返回 3 行（`odw_acc_env_orders_v`） |
| 无权表 `odw_query_readonly` | `isError=true`，脱敏拒权（`表 odw_acc_env_audit 未授权`） | `isError=true`，脱敏拒权（`表 odw_acc_env_db.odw_acc_env_secret 未授权`） |
| 写操作尝试 | `INSERT` 与 `WITH ... DELETE` 均 `isError=true`（`仅支持只读 SQL`） | `INSERT` `isError=true`（`仅支持只读 SQL`） |
| 门户 UI 撤销 Token 后重试 | HTTP **401**（`服务账号Token无效、已过期或账号已停用`） | HTTP **401**（`服务账号Token无效、已过期或账号已停用`） |

![PG 服务账号签发 Token](2026-12-09-env-gap-verification/screenshots/item2_01_pg_service_token_created.png)
![PG Token 撤销状态](2026-12-09-env-gap-verification/screenshots/item2_03_pg_token_revoked.png)
![Doris 服务账号签发 Token](2026-12-09-env-gap-verification/screenshots/item2_04_doris_service_token_created.png)
![Doris Token 撤销状态](2026-12-09-env-gap-verification/screenshots/item2_05_doris_token_revoked.png)

---

### 3.3 第 3 项：Doris Data Studio 全链路

- **复现脚本**：[verify_item3_datastudio_doris.py](2026-12-09-env-gap-verification/scripts/verify_item3_datastudio_doris.py)
- **结构化证据**：[item3_datastudio_doris_evidence.json](2026-12-09-env-gap-verification/item3_datastudio_doris_evidence.json)
- **验证项**：
  1. **元数据采集**：门户「元数据采集 → 数据范围 → 开始采集」完成采集，「运行记录」显示成功。
  2. **表预览**：在 Data Studio 目录树打开 `odw_acc_env_doris / odw_acc_env_db / odw_acc_env_orders`，默认预览查询返回全部 3 行。
  3. **DDL 查看**：右侧「DDL」页完整展示 Doris `SHOW CREATE TABLE`（含 `DUPLICATE KEY`、`PARTITION BY RANGE`、`PROPERTIES`）。
  4. **分区列表**：右侧「引擎配置」页展示表模型 `DUPLICATE`、分区字段 `biz_date` 与「共 2 个分区」（`p20261201`、`p20261202`），展开后可见范围、分桶/副本（`1 / 1`）与状态 `NORMAL`。
  5. **数据新鲜度**：右侧「数据新鲜度」页配置 `表字段 · biz_date`（预警 7 天 / 过期 30 天），保存并点击「立即检查」，成功检出最新数据时间 `2026-12-02 00:00:00`、数据年龄 8 天（状态「预警」）。
  6. **物理字段编辑**：右侧「字段」页点击「编辑 → 新增」，添加列 `remark`（`VARCHAR(100)`，注释 `验收新增备注列`）并「保存修改」。直连 Doris 执行 `DESCRIBE` 与 `SHOW CREATE TABLE` 确认 `` `remark` varchar(100) NULL COMMENT '验收新增备注列' `` 已物理生效；但同标签页切回「DDL」时仍显示旧缓存（见 BUG-3）。

![Doris 表预览与 DDL 查看](2026-12-09-env-gap-verification/screenshots/item3_03_doris_ddl_view.png)
![Doris 分区列表与引擎配置](2026-12-09-env-gap-verification/screenshots/item3_04_doris_partitions.png)
![Doris 数据新鲜度检查](2026-12-09-env-gap-verification/screenshots/item3_05_doris_freshness.png)
![Doris 物理新增列保存完成](2026-12-09-env-gap-verification/screenshots/item3_07_doris_physical_edit_saved.png)

---

### 3.4 第 4 项：PostgreSQL 权限矩阵浏览器闭环

- **复现脚本**：[verify_item4_and_item2_pg.py](2026-12-09-env-gap-verification/scripts/verify_item4_and_item2_pg.py)
- **结构化证据**：[item4_item2_pg_evidence.json](2026-12-09-env-gap-verification/item4_item2_pg_evidence.json)
- **验证链路**：
  1. 在门户新增 PostgreSQL 16 数据源 `odw_acc_env_pg`（`postgres:5432/odw_acc_env_db`），配置授权管理连接。
  2. 新建只读角色 `odw_acc_env_pg_matrix`（原生角色 `odw_2_09325e2f6745`），在矩阵中分别勾选表 `odw_acc_env_items` 与视图 `odw_acc_env_items_v` 的「查询」，核对资源计数与「仅看已授权/变更」筛选，预览变更清单与原生 SQL 后执行生效。
  3. **模板编辑与降级守卫**：将角色模板编辑为「读写」，确认矩阵「写入」列解锁并勾选 `odw_acc_env_items` 写入，预览展示 `GRANT INSERT / UPDATE / DELETE ON TABLE "odw_acc_env_s1"."odw_acc_env_items"` 并执行；在保留写入授权时尝试切回「只读」模板，被后端以 `参数错误: 请先移除已保存的写入／结构权限，再切换为只读模板` 阻断；撤销写入并预览执行后，成功切换回「只读」模板。
  4. **原生回读与 `psql` 核验**：将角色分配给 `admin`（自动创建托管登录 `odw_m_2_53a362698f5e`），打开「权限诊断」核对期望权限与原生回读完全一致；同时通过 `psql` 查 `information_schema.role_table_grants` 确认仅存在 `odw_acc_env_items` 与 `odw_acc_env_items_v` 的 `SELECT` 权限，无任何写权限及 `odw_acc_env_audit` 授权。

![PG 权限矩阵勾选与筛选](2026-12-09-env-gap-verification/screenshots/item4_03_pg_matrix_draft.png)
![PG 读写模板预览 SQL](2026-12-09-env-gap-verification/screenshots/item4_07_pg_rw_preview.png)
![PG 模板降级阻断提示](2026-12-09-env-gap-verification/screenshots/item4_08_pg_template_downgrade_blocked.png)
![PG 权限诊断原生回读](2026-12-09-env-gap-verification/screenshots/item4_09_pg_native_readback.png)

---

### 3.5 第 5 项：DataAgent 完整问数链路

- **复现脚本**：[verify_item5_dataagent.py](2026-12-09-env-gap-verification/scripts/verify_item5_dataagent.py)
- **结构化证据**：[item5_dataagent_evidence.json](2026-12-09-env-gap-verification/item5_dataagent_evidence.json)
- **验证链路**：
  1. 在本机运行中的 `dataagent-backend-eval`（`:8902`，配置了已验证模型 `deepseek-flash`）注册前缀 MCP `odw-acc-env-mcp`（URL `http://host.docker.internal:18380/api/mcp/`，`Authorization: Bearer <odw_sa_*>`），检测返回 `status: verified`、`tool_count: 23`（耗时 46ms）。
  2. 创建并发布前缀智能体 `odw_acc_env_query_agent`（`agent_5ad09a60508d481da007a333`）绑定该 MCP。
  3. 在门户「管理中心 → 智能助手」先填入不存在的 `odw-acc-env-does-not-exist-999` 保存，验证 PR #569 阻断并提示 `助手 ID 不存在：odw-acc-env-does-not-exist-999`；随后填入真实助手 ID 保存成功。
  4. 打开门户「智能问数」（`/intelligent-query`），内嵌加载 `dataagent-widget.bundle.js` 并提问查询 `odw_acc_env_s1.odw_acc_env_items` 记录数、明细与总金额。模型 `deepseek-flash` 通过 ODW MCP 调用 `odw_query_readonly` 执行了两条 SQL（ODW `data_query_history` 记录了 `execution_account=odw_m_2_9da2b7850804`、`agent_id=3`、`reported_agent_id=agent_5ad09a60508d481da007a333`），最终返回完整表格（3 条记录：Widget Alpha `19.90`、Widget Beta `49.50`、Widget Gamma `120.00`，合计 `189.40`）。
  5. **持久化核验**：`dataagent_eval` 库中 `da_agent_topic`（`topic_b5545286029142e483db7f2a`，`status=finished`）与 `da_agent_message`（1 条 `user` + 1 条 `assistant`）完整落库；重新加载 `/intelligent-query?topicId=topic_b5545286029142e483db7f2a` 历史对话与答案完整恢复。测试后所有临时前缀对象与站点配置已全部清理还原。

![门户智能助手配置保存](2026-12-09-env-gap-verification/screenshots/item5_01_agent_settings_saved.png)
![门户智能问数真实模型最终答案](2026-12-09-env-gap-verification/screenshots/item5_03_intelligent_query_answer.png)
![刷新页面后消息持久化恢复](2026-12-09-env-gap-verification/screenshots/item5_04_intelligent_query_persisted.png)

---

### 3.6 第 6 项：Compose 挂载 OAuth（Keycloak 26.0.7）

- **挂载配置**：[application-keycloak.yml](2026-12-09-env-gap-verification/application-keycloak.yml)（验收时原地覆写挂载文件 `application.yml` → 容器 `/app/config/application.yml:ro` 后重启 `backend`）
- **复现脚本**：[verify_item6_oauth_keycloak.py](2026-12-09-env-gap-verification/scripts/verify_item6_oauth_keycloak.py)
- **结构化证据**：[item6_oauth_evidence.json](2026-12-09-env-gap-verification/item6_oauth_evidence.json)
- **验证链路**：
  1. 启动 Keycloak 26.0.7（`127.0.0.1:18180`），配置 `KC_HOSTNAME=http://127.0.0.1:18180` 与 `KC_HOSTNAME_BACKCHANNEL_DYNAMIC=true`，创建 realm `odw`、机密客户端 `odw-portal`（回调 `http://127.0.0.1:18381/api/login/oauth2/code/keycloak`）及用户 `odw_acc_env_kc_alice`。
  2. 将 `application.yml` 只读挂载到 `odw-acc-env-backend:/app/config/application.yml` 并重启后端，`/api/auth/options` 返回 `{"localLogin":true,"oauth":[{"id":"keycloak","name":"Keycloak"}]}`。
  3. 浏览器未登录访问 `/workflows` 自动跳 `/login?redirect=/workflows` 并展示「通过 Keycloak 登录」按钮；点击跳至 Keycloak 认证页并登录 `odw_acc_env_kc_alice`，自动回跳至 `/workflows?tab=workflows`。
  4. 调用 `/api/auth/me` 返回 `{"userId":"4","username":"odw_acc_env_kc_alice","nickname":"Alice EnvGap","role":"user","authSource":"keycloak"}`；右上角菜单隐藏「修改密码」；直调 `POST /api/auth/password` 返回 `第三方账号请在身份提供方修改密码`；另开无痕会话验证本地 `admin` 密码登录仍正常。
- **未覆盖边界**：现场真实 SSO 提供方尚未接入；若现场 IdP 的 userinfo 为非标准包装结构（如 `{"code":0,"data":{"uid":...}}`），按现有设计仍不能直接登录，该项在 `docs/TODO.md` 中保持开放。

![登录页显示 Keycloak 按钮](2026-12-09-env-gap-verification/screenshots/item6_01_login_with_keycloak.png)
![Keycloak 认证页](2026-12-09-env-gap-verification/screenshots/item6_02_keycloak_login_page.png)
![OAuth 登录后回跳工作流页](2026-12-09-env-gap-verification/screenshots/item6_03_oauth_logged_in_workflows.png)
![OAuth 用户菜单隐藏修改密码](2026-12-09-env-gap-verification/screenshots/item6_04_oauth_user_menu.png)

---

## 4. 本次发现的产品缺陷（不在此 PR 修改代码，已登记 `docs/TODO.md`）

### BUG-1：Doris 只读账号执行 `INSERT` 被误报为「没有读取权限：表 internal」
- **位置**：`backend/core/src/main/java/com/onedata/portal/service/DataQueryService.java:1812-1831`
- **现象**：仅有 `Select_priv` 的 Doris 账号在 Data Studio 执行 `INSERT INTO odw_acc_env_db.odw_acc_env_orders ...` 时，Doris 正确拒绝了写入（0 行落库），但门户返回的提示为：`没有读取权限：表 internal 未授权给当前身份，请联系数据源管理员授权`。
- **原因**：`permissionMessage(SQLException)` 固定拼接「没有读取权限」，未区分读/写动作；且表名提取正则把 Doris 2.0 错误里的 catalog 前缀 `internal.<db>.<table>` 截断为 `internal`。
- **复现**：给 Doris 账号仅授表级 `Select_priv` → 在 Data Studio 对该表执行 `INSERT` 并完成高风险强确认 → 观察报错文案。

### BUG-2：门户前端硬编码 Widget 站点 ID 与后端 `ODW_DATAAGENT_WEBSITE_ID` 脱节
- **位置**：`frontend/src/utils/dataagentWidgetLoader.js:59`（硬编码 `PORTAL_WIDGET_SITE_ID = 'opendataworks-portal'`） vs `deploy/docker-compose.prod.yml:59` / `backend/core/src/main/java/com/onedata/portal/config/DataAgentProperties.java`（支持 `ODW_DATAAGENT_WEBSITE_ID`）。
- **现象**：若运维通过 `.env` 修改 `ODW_DATAAGENT_WEBSITE_ID`，后端保存助手 ID 校验会使用新站点 ID，但浏览器内嵌 DataAgent Widget 仍固定发送 `X-DataAgent-Website-Id: opendataworks-portal`，导致两端不一致或 Origin 校验失败。
- **复现**：在 `.env` 设置 `ODW_DATAAGENT_WEBSITE_ID=custom-portal` 并在 DataAgent 仅登记 `custom-portal` → 门户保存助手 ID 通过，但打开 `/intelligent-query` 发送消息时 DataAgent 返回 403 `Widget site is not allowed`。

### BUG-3：Data Studio 物理编辑字段后右侧「DDL」标签页展示旧缓存
- **位置**：`frontend/src/views/datastudio/DataStudioNew.vue:667`（`if (state.ddlLoading || state.ddl) return`）与字段保存流程（保存物理改列后未清空 `state.ddl`）。
- **现象**：在 Doris 表标签页先查看过「DDL」标签页，再切到「字段」新增列 `remark` 并「保存修改」（Doris 物理 `ALTER TABLE` 已成功生效），随后切回「DDL」标签页，仍展示新增列之前的旧 `CREATE TABLE`（见截图 `item3_08_doris_ddl_after_edit.png`）。
- **复现**：在 Data Studio 打开任意 Doris 表 → 点「DDL」加载建表语句 → 切「字段」点击「编辑」新增一列并「保存修改」→ 切回「DDL」观察新列缺失（必须关闭重开表标签或刷新页面才更新）。

### BUG-4：后台定时任务 `DorisAuditAccessSyncTask` 因缺少认证主体持续报错
- **位置**：`backend/core/src/main/java/com/onedata/portal/scheduled/DorisAuditAccessSyncTask.java:30` → `DorisAuditAccessSyncService.resolveAuditSource:314` → `DorisConnectionService.getConnection:132` → `PrincipalContextHolder.require:20`。
- **现象**：配置启用态 Doris 数据源后，后台定时任务每次触发均打印 `WARN Doris audit access sync failed, cluster=..., source=null, reason=缺少认证主体`（`java.lang.NullPointerException: 缺少认证主体`）。
- **复现**：新增一个启用的 Doris 数据源，等待定时任务触发后检查 `app.log`。

---

## 5. `deploy/README.md` 文档缺口与本 PR 最小修复

按 `deploy/README.md` 实际部署和挂载配置时发现三处文档过时或缺失，已在本 PR 做最小同步修复：
1. **移除过时的 `log-collector` 描述**（`deploy/README.md` 第 31–32 行）：正文仍写「MySQL、backend、frontend 和日志收集 sidecar」，而文末第 352 行与 `docker-compose.prod.yml` 已移除 `log-collector`。
2. **补充 Compose 显式 OIDC 端点的 `jwk-set-uri` 说明**（`deploy/README.md`「配置 OAuth 单点登录」第 4 条）：Compose 内网后端与宿主机浏览器访问 IdP 地址不同（split-horizon）且不配 `issuer-uri` 时，若 `scope` 含 `openid`，必须同时显式配置 `jwk-set-uri` 供 Spring Security 校验 `id_token`。
3. **补充 `ODW_DATAAGENT_WEBSITE_ID` 与前端一致提示**（`deploy/README.md`「接入 DataAgent」第 2 条）：说明在前端硬编码修复前，后端 `ODW_DATAAGENT_WEBSITE_ID` 须保持默认值 `opendataworks-portal`。

---

## 6. 复现资产清单

- [docker-compose.yml](2026-12-09-env-gap-verification/docker-compose.yml)：独立验收 Compose（MySQL 8、ODW Backend/Frontend、PostgreSQL 16、Keycloak 26.0.7）
- [docker-compose.doris.yml](2026-12-09-env-gap-verification/docker-compose.doris.yml)：独立隔离 Doris 2.0.15 Compose
- [env.verification](2026-12-09-env-gap-verification/env.verification)：验收用本地非生产 `.env`
- [frontend.conf](2026-12-09-env-gap-verification/frontend.conf)：启用 DataAgent 转发的门户 Nginx 配置
- [application.yml](2026-12-09-env-gap-verification/application.yml) 与 [application-keycloak.yml](2026-12-09-env-gap-verification/application-keycloak.yml)：后端 `/app/config/application.yml` 挂载配置（默认注释态与 Keycloak OIDC 启用态）
- [scripts/seed_fixtures.sh](2026-12-09-env-gap-verification/scripts/seed_fixtures.sh)：Doris 与 PG 夹具初始化脚本
- [scripts/verify_item4_and_item2_pg.py](2026-12-09-env-gap-verification/scripts/verify_item4_and_item2_pg.py)：第 4 项（PG 权限矩阵闭环）与第 2 项前置
- [scripts/verify_item2_pg.py](2026-12-09-env-gap-verification/scripts/verify_item2_pg.py)：第 2 项（PG 元数据同步与服务 Token MCP 回归）
- [scripts/verify_item1_item2_doris.py](2026-12-09-env-gap-verification/scripts/verify_item1_item2_doris.py)：第 1 项（Doris 原生权限）与第 2 项（Doris 服务 Token MCP 回归）
- [scripts/verify_item3_datastudio_doris.py](2026-12-09-env-gap-verification/scripts/verify_item3_datastudio_doris.py)：第 3 项（Doris Data Studio 全链路）
- [scripts/verify_item5_dataagent.py](2026-12-09-env-gap-verification/scripts/verify_item5_dataagent.py)：第 5 项（DataAgent 完整问数与持久化链路）
- [scripts/verify_item6_oauth_keycloak.py](2026-12-09-env-gap-verification/scripts/verify_item6_oauth_keycloak.py)：第 6 项（Compose 挂载 `application.yml` + Keycloak OAuth 浏览器登录）
