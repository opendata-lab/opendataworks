# Data Studio 结果区：上线模拟验收报告

- **日期**：2026-12-08
- **执行**：Gemini 4 Neon
- **对应计划**：[2026-12-07-datastudio-result-grid-actions-plan.md](../plans/2026-12-07-datastudio-result-grid-actions-plan.md)（任务 6：上线模拟验收）
- **对应设计**：[2026-12-07-datastudio-result-grid-actions-design.md](../design/2026-12-07-datastudio-result-grid-actions-design.md)
- **基线版本**：`v1.7.0`（commit `64e1f7c2810651a53c806e0201fdcc52009fc1e8`，镜像 `mikefan2019/opendataworks-backend:1.7.0`、`mikefan2019/opendataworks-frontend:1.7.0`，Flyway `V61`）
- **候选版本**：`origin/main` `0853aac414a4657ee87b71c167a2085b2524930f`（本地由 `backend/Dockerfile`、`frontend/Dockerfile` 构建的 `odw-acc-backend:0853aac4`、`odw-acc-frontend:0853aac4`，Flyway 升级至 `V65`；结果区本身无数据库迁移）
- **结论**：**NOT PASSED**（**1 项环境缺口**：本机未安装 Microsoft Excel 或 LibreOffice，无法实测 Excel 原生客户端双击打开 CSV，已用 UTF-8 BOM 字节校验 + Python `csv` + `openpyxl 3.1.5` 替代核验，并将「Excel 原生客户端打开 CSV 不乱码」记为 `NOT PASSED` 且登记入 `docs/TODO.md`）。除该项外，全部部署升级、Doris / MySQL 8 / PostgreSQL 16 非管理员门户 UI 功能项、失败场景与回滚演练均 **PASS**，未发现新的产品代码缺陷。
- **验收决定（2026-12-08 用户）**：接受以 UTF-8 BOM 与解析校验替代 Excel 原生客户端实测，结果区验收按通过收尾。

---

## 1. 部署方式与测试环境

按生产部署约定使用 `deploy/docker-compose.prod.yml`、`deploy/.env` 与 `scripts/lib/site-config.sh:ensure_site_configs` 启动门户，并通过最小隔离覆盖文件限定 Compose 项目前缀 `odw-acc-dsg-*` 与 `127.0.0.1` 端口（`13306`/`18080`/`18081`），避免与宿主机已有服务冲突。

| 组件 | 版本 / 镜像 | 接入方式 |
| --- | --- | --- |
| 门户基线 | `mikefan2019/opendataworks-{backend,frontend}:1.7.0` | `deploy/docker-compose.prod.yml` + `v1.7.0` 版 `frontend.conf` |
| 门户候选 | `odw-acc-{backend,frontend}:0853aac4`（构建自 `0853aac4`） | 就地升级，按 `deploy/README.md` 合并 `/api/v1/data-query/export` nginx 段 |
| Doris | 本机运行中 `odw-doris-fe-1` / `odw-doris-be-1`（`2.0.15`） | 复用网络 `odw-doris_doris`（`172.30.80.2:9030/8030`），仅使用独立 `odw_acc_dsg` 库与 `odw_acc_dsg_*` 账号，验收后彻底删除 |
| MySQL | `mysql:8.0`（Compose `odw-acc-dsg-mysql`，`127.0.0.1:13307`） | 独立网络 `odw-acc-dsg-net` |
| PostgreSQL | `postgres:16`（Compose `odw-acc-dsg-pg16`，`127.0.0.1:15432`） | 独立网络 `odw-acc-dsg-net` |
| 浏览器驱动 | Playwright Chromium（`~/.agents/venvs/webapp-testing/bin/python`） | 仅通过 `http://127.0.0.1:18081` 门户界面操作 |
| Excel 校验 | `openpyxl 3.1.5`（`~/.agents/venvs/ppt-master/bin/python`） | 本机无 Excel / LibreOffice |

三套数据源写入一致的验收夹具（`odw_acc_dsg` / `public`）：
- `grid_items`（12,050 行）：第 1 行含 `BIGINT > 2^53`（`9007199254740993`）、`-123.45`、`测试单引号'与反斜杠\中文`、超过 64 KiB 的文本（`74,026` UTF-8 字节、`42,026` 字符，结尾标记 `|END_OVER_64KB_MARKER_2026`）与 ~3 KB 嵌套长 JSON（含中文、单引号、反斜杠、结尾标记 `END_LONG_JSON_VERIFIED`）；第 2 行含 `Long.MAX_VALUE`（`9223372036854775807`）、公式前缀 `=SUM(A1:A2)`、3 行多行文本（含单引号、反斜杠与中文）；第 3 行可空列全 `NULL`；第 4 行含空字符串 `""` 与 `It's a \path\to\file and 'quoted' 中文`；第 5 行含 `-9007199254740995`、`-99.50`、`+cmd|' /C calc'!A0`、`@SUM(1,2)`；第 6–12,050 行为批量生成数据。
- `grid_items_copy`：同结构空表，用于自定义查询复制为 INSERT（替换 `target_table`）及 SQL 导出落库核对。
- `grid_dim`（3 行）：`(id, title, region)`，与 `grid_items` 同名列 `id`、`title` 取不同值（`维度标题_1/2/3`），用于同名列 JOIN 验证。
- `grid_revoke_test`（2 行）：初始授权给普通用户，用于失败场景中管理员通过 UI 撤销权限后触发无权限导出。
- `secret_orders`（2 行）：始终未授权给普通用户。

---

## 2. 逐项验收结论

### 2.1 部署、升级与回滚

| 阶段 | 检查项 | 结果 | 关键证据 |
| --- | --- | --- | --- |
| 步骤 1：v1.7.0 基线 | Compose 启动 `v1.7.0`（Flyway `V61`，61/61 成功）；管理员通过 UI 创建普通用户 `acc_analyst`、新增并测试 `acc_doris`/`acc_mysql`/`acc_pg` 三数据源、配置管理账号与表级读写角色 `acc_grid_rw`（授权 4 表、排除 `secret_orders`）并分配给 `acc_analyst`（自动建托管账号 `odw_m_2_f4683a75c2bd`、`odw_m_3_a9cf0b670435`、`odw_m_4_f96b00f72304`）；普通用户 `acc_analyst` 在 v1.7.0 Data Studio 查询三源均成功 | **PASS** | 截图 [01-v170-permissions-configured.png](2026-12-08-datastudio-result-grid-verification/01-v170-permissions-configured.png)、[02-v170-nonadmin-datastudio-query.png](2026-12-08-datastudio-result-grid-verification/02-v170-nonadmin-datastudio-query.png) |
| 步骤 2：备份与就地升级 | `mysqldump` 备份 `v1.7.0` 平台库（`112K`）并保留 `v1.7.0` `frontend.conf`；切换 `deploy/.env` 至候选镜像 `odw-acc-{backend,frontend}:0853aac4`，按 `deploy/README.md` 将 `location = /api/v1/data-query/export`（`client_max_body_size 33m`）合并到 `deploy/docker/nginx/frontend.conf`；`nginx -t` 通过；就地重建启动成功，Flyway 执行 `V62`–`V65`（批同步既有迁移，65/65 成功；结果区本身 0 迁移）；原用户（2）、数据源（3）、角色（3）、托管账号（3）、查询历史（6）完整保留 | **PASS** | 后端 `/api/v1/health` 返回 `UP`；`flyway_schema_history` `max_flyway=65, ok=65` |
| 步骤 5：回滚演练 | 停候选 `backend`/`frontend`，用步骤 2 的 `V61` 备份恢复平台库并切回 `v1.7.0` 镜像与 `v1.7.0` `frontend.conf`；确认 Flyway 回到 `61/61`；非管理员 `acc_analyst` 登录回滚后的 `v1.7.0` 门户，在 Doris、MySQL 8、PostgreSQL 16 上执行查询均正常返回 | **PASS** | 截图 [10-rollback-v170-queries-work.png](2026-12-08-datastudio-result-grid-verification/10-rollback-v170-queries-work.png) |

### 2.2 功能验收（非管理员 `acc_analyst`，三数据源全覆盖）

| 检查项 | Doris (`acc_doris`) | MySQL 8 (`acc_mysql`) | PostgreSQL 16 (`acc_pg`) | 结论与证据 |
| --- | --- | --- | --- | --- |
| 结果网格显示规则（`NULL` 斜体、空串留空、多行 `↵`、>64 KiB `截断` 标记、`BIGINT > 2^53` 不丢精度） | PASS | PASS | PASS | **PASS** — `9007199254740993`、`9223372036854775807`、`-9007199254740995` 原样显示；截图 [03](2026-12-08-datastudio-result-grid-verification/03-doris-grid-and-viewer-truncated.png)、[04](2026-12-08-datastudio-result-grid-verification/04-mysql-viewer-long-json.png) |
| 值查看器：长 JSON（~3 KB）看全 + 格式化 + 完整复制 | PASS（2,312 字符有效 JSON） | PASS（2,525 字符有效 JSON） | PASS（2,525 字符有效 JSON） | **PASS** — 剪贴板包含 `END_LONG_JSON_VERIFIED` 与 `ITEM_020`；截图 [04](2026-12-08-datastudio-result-grid-verification/04-mysql-viewer-long-json.png) |
| 值查看器：多行文本看全 + 完整复制；`NULL`/`（空字符串）` 区分与「整行」标签 | PASS | PASS | PASS | **PASS** — 剪贴板与原始 3 行含 `'`, `\`, 中文文本逐字一致 |
| >64 KiB 值显示截断标记与提示；「重新查询全量」导出含完整值 | PASS（显示 `原始 72.3 KB，已截断`；RERUN CSV/SQL 均含完整 `74,026` 字节与结尾标记） | PASS（同左） | PASS（同左） | **PASS** — 截图 [03](2026-12-08-datastudio-result-grid-verification/03-doris-grid-and-viewer-truncated.png) |
| JOIN 同名列（`a.id, b.id, a.title, b.title`）两列值均正确，且复制 INSERT 按重复列名拦住 | PASS | PASS | PASS | **PASS** — `title` 两列分别显示 `测试单引号'与反斜杠\中文` 与 `维度标题_1`（无互相覆盖）；复制 INSERT 弹出 `列名重复` 提示；截图 [07](2026-12-08-datastudio-result-grid-verification/07-pg-duplicate-join-columns.png) |
| 复制为 INSERT（表标签）：使用真实方言引号表名、无占位注释，原样粘贴执行成功 | PASS（`` `odw_acc_dsg`.`grid_items` ``，12,050→12,055 行） | PASS（`` `odw_acc_dsg`.`grid_items` ``，12,050→12,055 行） | PASS（`"public"."grid_items"`，12,050→12,055 行） | **PASS** — 在 Data Studio UI 新建标签原样粘贴并通过高风险确认直接执行成功；截图 [06](2026-12-08-datastudio-result-grid-verification/06-pg-context-menu-copy-as-insert.png) |
| 复制为 INSERT（自定义查询）：首行带 `-- 请把 target_table 换成实际表名` 注释，替换表名后执行成功且特殊字符一致 | PASS（`grid_items_copy` 5 行，`CHAR_LENGTH(title)=13`） | PASS（`grid_items_copy` 5 行，`CHAR_LENGTH(title)=13`） | PASS（`grid_items_copy` 5 行，`char_length(title)=13`） | **PASS** — 库内原始回读核验 `'`, `\`, `NULL`, 空串、中文、多行、长 JSON、`BIGINT > 2^53` 全部一致；自定义查询 SQL 导出空表名也被前端 `请填写目标表名` 拦住 |
| 导出 3 格式 × 3 范围（CSV / Excel / SQL × 已返回 200 行 / 选中 5 行 / 重查全量 10,000 行，共 27 个文件） | PASS（9/9） | PASS（9/9） | PASS（9/9） | **PASS** — CSV 均含 UTF-8 BOM、公式前缀转义（`'=SUM`/`'+cmd`/`'@SUM`，负数不加前缀）且 Python `csv` 正常解析；XLSX 全部经 `openpyxl 3.1.5` 打开核验行数及 32,767 字符截断；SQL 语句数与方言引号正确 |
| **Excel 原生客户端直接打开 CSV 不乱码** | **NOT PASSED**（本机无 Excel / LibreOffice） | **NOT PASSED** | **NOT PASSED** | **NOT PASSED** — 仅核验了导出文件头含 UTF-8 BOM（`0xEF 0xBB 0xBF`）与编码解码，未在真实 Microsoft Excel 客户端打开；已记入 `docs/TODO.md` |

### 2.3 失败场景

| 场景 | Doris (`acc_doris`) | MySQL 8 (`acc_mysql`) | PostgreSQL 16 (`acc_pg`) | 结论与证据 |
| --- | --- | --- | --- | --- |
| 导出无权限表返回脱敏错误（不泄露托管账号 `odw_m_*`、集群前缀或内网地址） | PASS（HTTP 403：`没有读取权限：表 odw_acc_dsg.grid_revoke_test 未授权给当前身份，请联系数据源管理员授权`） | PASS（HTTP 403：`没有读取权限：表 grid_revoke_test 未授权给当前身份，请联系数据源管理员授权`） | PASS（HTTP 403：`没有读取权限：表 grid_revoke_test 未授权给当前身份，请联系数据源管理员授权`） | **PASS** — 管理员通过权限中心 UI 撤销 `grid_revoke_test` 后，普通用户在已打开的标签点击「导出 → 重新查询全量」触发；另验证直接查询从未授权的 `secret_orders` 同样返回脱敏权限错误；截图 [08](2026-12-08-datastudio-result-grid-verification/08-failure-noperm-export-sanitized.png) |
| `RERUN` 模式提交写语句被拒绝 | PASS（HTTP 400：`参数错误: 仅支持只读 SQL`） | PASS（HTTP 400：`参数错误: 仅支持只读 SQL`） | PASS（UI 执行 `INSERT ... RETURNING` 后点「导出 → 重新查询全量」，HTTP 400：`参数错误: 仅支持只读 SQL`） | **PASS** — 截图 [09](2026-12-08-datastudio-result-grid-verification/09-failure-rerun-write-rejected.png)（见第 3 节偏差说明） |
| 超过 10,000 行只导出前 10,000 行并提示 | PASS（12,050 行表导出精确 10,000 行，`X-ODW-Export-Truncated: true`，UI 弹合并提示） | PASS（同左） | PASS（同左） | **PASS** — CSV/SQL 弹 `已达 10,000 行上限，只导出了前 10,000 行`；XLSX 同时命中单元格上限时弹单条合并提示 `已达 10,000 行上限，只导出了前 10,000 行；另有 1 个单元格超过 Excel 单格上限，已截断`；截图 [05](2026-12-08-datastudio-result-grid-verification/05-doris-rerun-10k-and-excel-cap-toast.png) |

---

## 3. 偏差与限制说明

1. **复用本机 Doris**：受宿主机内存限制，复用已在运行的 `odw-doris-fe-1`/`odw-doris-be-1`（`2.0.15`），仅创建隔离前缀库 `odw_acc_dsg` 与账号 `odw_acc_dsg_mgr`/`odw_acc_dsg_meta`（及平台托管账号 `odw_m_2_f4683a75c2bd`、角色 `odw_2_a993dd39e2f6`），验收结束后已全部删除并核对回初始状态。
2. **Compose 隔离覆盖层**：在不修改 `deploy/docker-compose.prod.yml` 的前提下叠加最小覆盖文件，将容器命名为 `odw-acc-dsg-portal-*`、端口绑定到 `127.0.0.1:13306/18080/18081` 并加入 `odw-doris_doris` 与 `odw-acc-dsg-net`。
3. **Doris / MySQL 写语句 `RERUN` 拒绝路径**：PostgreSQL 通过 UI 执行 `INSERT ... RETURNING` 返回结果网格后，纯界面点击「导出 → 重新查询全量」实测被后端 HTTP 400 拒绝；Doris 与 MySQL 写语句不产生结果集，界面不显示导出按钮，因此以同一非管理员 `acc_analyst` 浏览器登录会话向 `/api/v1/data-query/export` 提交 `mode=RERUN` + `DELETE` 负向请求核验同样返回 HTTP 400 `参数错误: 仅支持只读 SQL`。
4. **未实测原生 Microsoft Excel 客户端打开 CSV**：本机未安装 Microsoft Excel 或 LibreOffice，该项标记为 `NOT PASSED` 并记入 `docs/TODO.md`。

---

## 4. 清理核验

- **Doris**：已删除 `odw_acc_dsg`、`odw_acc_dsg_mgr`、`odw_acc_dsg_meta`、`odw_m_2_f4683a75c2bd` 与角色 `odw_2_a993dd39e2f6`；`SHOW DATABASES` 与 `SHOW ROLES` 与验收前基线完全一致。
- **Compose 栈与镜像**：`odw-acc-dsg-portal` 与 `odw-acc-dsg-ds` 均已 `down -v --remove-orphans`，临时候选镜像 `odw-acc-{backend,frontend}:0853aac4` 与 `deploy/` 下运行时文件已删除；宿主机原有 12 个容器未受影响；端口 `13306`/`13307`/`15432`/`18080`/`18081` 均已释放。

---

## 5. 截图清单

截图目录：`docs/reports/2026-12-08-datastudio-result-grid-verification/`

1. `01-v170-permissions-configured.png` — v1.7.0 管理中心通过 UI 完成三数据源与普通用户 `acc_analyst` 权限配置
2. `02-v170-nonadmin-datastudio-query.png` — v1.7.0 门户下普通用户 `acc_analyst` Data Studio 查询基线
3. `03-doris-grid-and-viewer-truncated.png` — 候选版 Doris 网格标记、`BIGINT > 2^53` 精度与值查看器 >64 KiB 截断提示
4. `04-mysql-viewer-long-json.png` — 候选版 MySQL 8 值查看器格式化长 JSON 与完整复制反馈
5. `05-doris-rerun-10k-and-excel-cap-toast.png` — 候选版 12,050 行表 `RERUN` Excel 导出触发 10,000 行上限与单格上限合并提示
6. `06-pg-context-menu-copy-as-insert.png` — 候选版 PostgreSQL 16 表标签右键「复制为 ▸ SQL INSERT」菜单
7. `07-pg-duplicate-join-columns.png` — 候选版 PostgreSQL 16 同名列 JOIN（两列 `id`、两列 `title` 均正确展示）
8. `08-failure-noperm-export-sanitized.png` — 失败场景：撤销表权限后「重新查询全量」导出返回脱敏 403 错误（无托管账号泄露）
9. `09-failure-rerun-write-rejected.png` — 失败场景：PostgreSQL `INSERT ... RETURNING` 后 `RERUN` 导出返回 `参数错误: 仅支持只读 SQL`
10. `10-rollback-v170-queries-work.png` — 回滚演练：恢复 `V61` 备份并切回 `v1.7.0` 镜像后普通用户查询正常
