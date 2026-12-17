# 空间数据源账号 · 上线验收（2026-12-17）

**结论：可以发布。** 十个用例的验收锚点和升级、回滚都在 Compose 部署环境中实际走通；发现的问题已修复或记入[待办](../TODO.md)。

- 设计：[空间数据源账号设计](../design/2026-12-16-space-db-accounts-design.md)；计划：[实施计划与验收](../plans/2026-12-16-space-db-accounts-plan.md)
- 被测版本：PR #652、#653、#654 合并后的 `feat/space-accounts-pr3`（候选镜像构建自 `9b07c27a`，之后两处小修复见「发现与处理」）
- 基线：正式版 v1.8.1 镜像（Flyway V67），升级执行 V68–V74
- 环境：`deploy/docker-compose.prod.yml` + 端口与网络覆盖（`odw-acc-sp-*`），本机 Doris 2.0.15，DolphinScheduler 3.2.2 standalone，MySQL 8 作为空间接入的 MySQL 源
- 操作方式：页面操作用 Playwright（[脚本](2026-12-17-space-db-accounts-acceptance/scripts/)，[截图](2026-12-17-space-db-accounts-acceptance/screenshots/)）；权限越界、MCP 与调度的部分用接口调用，已在表中注明。脚本中的数据库账号与密码只用于本机一次性验收环境，验收结束已删除。

## 升级

| 检查 | 结果 |
|---|---|
| v1.8.1 基线：admin、alice、bob、carol、服务账号；Doris 源（全局账号）；alice 的平台托管登录（managed=1）与 bob 的 DBA 映射（managed=0）；元数据采集 170 张表 | 已准备 |
| 备份门户库后切换候选镜像，Flyway V68–V74 一次成功 | 通过 |
| 默认空间：原成员（含 admin、服务账号）全部只读，并加入「所有用户 · 只读」 | 通过 |
| 原 Doris 源成为计算源，原账号为平台账号并加密（`v1:`）；导入默认空间，三个访问账号为原账号、加密、标「只读未隔离」；`space_datasource_import_pending` 为空 | 通过 |
| 旧按人授权表全部删除，仅保留 `datasource_permission_operation` | 通过 |
| 启动日志打印一次「旧个人账号清单」，只含 managed=1 的 alice 登录，不含 bob；再次启动不重复 | 通过 |

## 十个用例

| # | 锚点 | 方式 | 结果 |
|---|---|---|---|
| 0 | 计算源页可见原 Doris 源，测试连接成功；手动采集成功；被空间引用时删除被拒（「已有空间引用该计算源，不能删除」）；巡检（开启表注释、副本数规则）用平台账号扫描全部 174 张表 | 页面 + 接口 | 通过 |
| 1 | alice 在「销售分析」添加 Doris 源：从计算源下拉选择，三个访问账号；只读密码错误 → 拒绝且不写入；正确 → 保存成功；只读账号多授 LOAD → 弹窗警告、可保存、列表标「只读未隔离」；三个账号同一登录 → 同样警告 | 页面 | 通过 |
| 2 | carol（只读）在「销售分析」：目录只显示 sales、dim；SELECT 成功；INSERT 被 Doris 拒绝（报错账号为 `sales_ro`） | 页面 | 通过 |
| 3 | bob（开发）INSERT 成功、ALTER 被拒（`sales_rw`）；bob 经 MCP 建任务和工作流、deploy 和 online 成功，工作流在 Dolphin 运行 SUCCESS | 页面 + MCP | 通过 |
| 4 | 同一连接 JOIN sales 与 dim 成功（3 行）；查询未授权的 fin 库被 Doris 拒绝 | 页面 | 通过 |
| 5 | alice（管理员）ALTER 成功；改表说明成功，Doris 表注释同步；bob 改说明 403；改不可见表 403 | 页面 + 接口 | 通过 |
| 6 | carol 在多个空间按各自角色取账号；MCP：`odw_list_my_spaces` 只返回本人空间；按 carol 身份查询用 `sales_ro`；非成员空间 HTTP 403「你还不是空间 3 的成员，请联系空间管理员」；未知用户 dave 自动建号（来源 mcp、无成员，经「所有用户」进入默认空间）；非法用户名 400；用户头为 admin 时不具平台管理员权限；查询记录写执行人、调用的服务账号和实际登录 | MCP | 通过 |
| 7 | alice 列出或删除「财务」的源 403；平台管理员可删，返回 `DROP USER 'odw_acc_sp_fin_ro'@'%';` 参考 SQL | 接口 | 通过 |
| 8 | 「所有用户」只能只读（设为开发被拒）；加入「财务」后 carol 无需分配即可看到并查询；移除后立即看不到 | 页面 + 接口 | 通过 |
| 9 | 平台管理员建空间即成为空间管理员；把自己移出「财务」后仍能管理其数据源，但查询返回 403；carol 被移出后下一次查询被拒；发布人 bob 被移出后自己不能再运行，已发布流程由他人运行仍 SUCCESS | 页面 + 接口 + Dolphin | 通过 |

页面与入口：管理中心分「空间设置 / 平台设置」，alice（空间管理员）只看到空间设置；顶栏空间下拉在 Studio 等页显示；账号页显示「所在空间」「来源」（本地 / 智能体自动创建）与空间抽屉；元数据采集页对平台管理员显示计算源和全部空间数据源，对 alice 只显示其空间的 MySQL 源（最近采集「采集成功」、立即采集）。MySQL 源保存后自动采集一次并设为每日采集。

## 回滚演练

停 backend、frontend，恢复升级前门户库备份，换回 v1.8.1 镜像：门户启动正常，alice 登录与数据源列表正常，旧个人账号映射恢复（托管登录在 Doris 中未被删除）。**通过。**

## 发现与处理

| 发现 | 处理 |
|---|---|
| 保存失败提示写英文角色名（「VIEWER 账号连接或身份核验失败」） | 已修复：改为「只读账号…」 |
| MCP 工具 spaceId 说明仍写「服务账号必须是该空间成员」 | 已修复：改为「先调用 odw_list_my_spaces 获取可用空间」 |
| 改名「访问账号」时提示文字改动未同步一条单测 | 已修复并重跑全量后端测试 |
| 确认气泡与弹窗按钮显示 Yes/No/OK（Element Plus 未配中文语言包，main 上同样存在） | 记入待办 |
| `X-Agent-User-Name` 为中文时无法直接作为 HTTP 头发送 | 记入待办（与 DataAgent 约定编码） |
| MCP 缺 spaceId 时返回英文 schema 校验信息 | 记入待办 |
| 验收中 Dolphin standalone 3 GB 内存被 OOM 终止（环境问题），重启后在新空间重做调度用例 | 环境，非产品问题 |

## 未覆盖

- 慢查询巡检的空间隔离只做了单元测试（`InspectionVisibilityTest`），未在 Doris 审计日志上实测。
- 未做 SSO 实际登录绑定 MCP 自动建号用户（单元测试覆盖）。
