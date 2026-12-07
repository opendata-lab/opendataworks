# Data Studio 表右键、结果集操作与长字段查看调研

日期：2026-12-07。调研由 Gemini 4 Neon 完成，Claude 核对代码现状并逐张查看截图。需求登记见 [TODO](../TODO.md)「Data Studio 右键操作与长字段查看」。未查证的竞品细节在正文中已标注。

## 现状

基于 `opendataworks` 当前代码与文档核查，Data Studio 现有能力如下：

1. **目录树交互**（`DataStudioNew.vue`、`DataStudioCatalogNode.vue`、`useCatalogTree.js`）：仅支持左键单击（表节点打开表详情 Tab；查询 Tab 激活时点击数据源/库节点切换查询上下文）、顶部刷新/新建表/排序/视图切换及源/库节点右侧刷新图标，**无任何右键菜单**。
2. **表对象操作**（`DataStudioRightPanel.vue`、`useTableActions.js`）：集中在右侧「对象详情」面板（概览/引擎配置/字段/DDL 复制/血缘/访问/新鲜度/变更），顶部含智能元数据、编辑和「更多 → 删除表」；按 `DatasourceCapabilities` 区分引擎能力（Doris/MySQL 支持 `ddlExport` 与 `structureEdit`，PostgreSQL 两者均禁用）。
3. **结果网格与长字段现状**（`DataStudioResultPanel.vue`、`DataStudioResultGrid.vue`、`resultGridModel.js`、`csvExport.js`）：基于 `el-table-v2` 虚拟滚动渲染，支持列宽拖拽和表格/图表切换，但**无单元格/行/列选区、无右键菜单、无复制为 SQL/JSON/Markdown**；每个单元格强制单行 `text-overflow: ellipsis` 截断，仅靠浏览器原生 `title` 悬浮，无法查看或复制完整长值；`cellData == null ? '' : String(cellData)` 导致 **`NULL` 与空串无法区分**，对象/数组被 `String()` 拍扁；工具栏仅有 1 个「导出 CSV」按钮，纯前端 `Blob` 下载当前已返回行（UTF-8 BOM、CRLF、含公式前缀引号包裹，命名 `export_<timestamp>.csv`）。
4. **后端查询与契约**（`DataQueryController.java`、`DataQueryService.java`、`SqlQueryResultSet.java`、`JdbcValues.java`）：提供 `/v1/data-query/{analyze,execute,stop,history}`，前端 `limit` 1~5000（默认 200），后端硬上限 `MAX_LIMIT=10000`、`MAX_STATEMENTS=50`、超时 300s；**`executeStatement` 对单个单元格值不做服务端截断**（`JdbcValues.read` 读取完整值返回；仅 `saveHistory` 截取前 100 行存历史，另 AI 问数只读路径 `BoundedJdbcRows` 有 128 KiB 整行预算）；`SqlQueryResultSet` 仅返回 `columns: List<String>` 与 `rows`，**不返回列 SQL 类型和源表名**；无独立 Data Studio 导出接口。
5. **权限、守卫与审计**（`docs/handbook/features/users-and-data-permissions.md`、`DataQueryService.java`）：用户以自身映射的原生数据库账号连接 Doris/MySQL/PostgreSQL，权限由底层数据库裁决；Data Studio 写/DDL 走 `analyze` 风险识别 + 对象名强确认令牌（HMAC-SHA256，5 分钟有效），只读/AI 路径走 `validateReadOnlySql`；`DataQueryHistory` 记执行审计，但**无导出审计、导出开关、审批、脱敏或水印**。

---

## 竞品调研

以下调研 6 款代表性数据 IDE（桌面开发标杆 + 开源 Web + 企业级云上治理平台），均对照官方文档核验，未在官方文档中明确记载的细节已标注「未查证」。

### 1. JetBrains DataGrip
- **表/对象树右键**：在 Database Explorer 中按功能清晰分组：数据浏览（Edit Data / Jump to Data）、**SQL Scripts**（`SQL Generator` 生成 DDL、`Generate DDL to Clipboard/Query Console`、Source Editor 查看源码）、**Import/Export**（`Dump Data to File...` 导出表数据；MySQL/PG 原生集成 `mysqldump`/`pg_dump` 导出结构+数据）、对象管理（Modify/Drop/Truncate、Refresh 等）。结构（DDL）与数据导出明确分离。
- **结果网格右键与选区**：核心抽象是**数据提取器（Data Extractors）**，在结果栏切换提取器后，`Cmd/Ctrl+C` 复制选区或「Export to Clipboard」即按所选格式输出。内置 `SQL-Insert-Statements`、`SQL-Insert-Multirow`、`SQL Updates`、`Where Clause`、CSV、TSV、JSON、Markdown、HTML、XML、Excel 等，并支持自定义 Groovy/JS 脚本。支持单元格/矩形/行/列选区；目标表名优先取查询上下文 `TABLE`（可带限定名），多表 JOIN 或无单一表上下文时，`SQL-Insert-Statements.sql.groovy` 回退占位表名（常见 `MY_TABLE`）；支持跳过生成列检查（`SqlInsertIntoGeneratedColumn`）、按方言转义与 `NULL` 关键字处理。
- **导出流程**：支持从对象树直接「Dump Data to File」整表导出，也支持结果网格「Export Data → To File / To Clipboard」；导出弹窗提供预览、格式、路径与编码配置；本地桌面端直接流式写盘，无下载中心概念。
- **治理与合规**：桌面 IDE 定位，依赖数据库原生账号权限与本地只读模式，无平台侧导出审批、脱敏策略、水印或集中审计。

### 2. DBeaver & CloudBeaver
- **表/对象树右键**：DBeaver Database Navigator 表右键包含：View Data/Diagram、**Generate SQL**（`SELECT`/`INSERT`/`UPDATE`/`DELETE`/`MERGE`/`DDL` 等子菜单直接写入编辑器）、**Export Data**（打开 Data Transfer 向导，支持整表/多表导出）、**Import Data**、Tools（`pg_dump`/`mysqldump` 备份还原）以及删除/清空/刷新。
- **结果网格右键与选区**：支持单元格、多行、多列矩形选区；右键提供 **Copy**、**Advanced Copy**（可配置是否含表头、列分隔符、引号、`Value Format` 决定 `NULL` 显示为 `[NULL]` 或留空）、**Generate SQL**（选中行生成 `INSERT` 等，`NULL` 输出字面量 `NULL`）以及 **Export Data**（针对当前结果集/筛选条件）。多表 JOIN 生成 SQL 的目标表名回退规则在官方文档未查证，但 Data Transfer 的 SQL 导出向导支持手动指定目标表名与批量提交大小。
- **导出流程**：统一走 **Data Transfer 向导**，支持 CSV、XLSX、SQL（INSERT/UPDATE/DELETE）、JSON、XML、HTML 等；输出页支持显式选择编码（UTF-8/UTF-16 等）、勾选 **Insert BOM（`outputEncodingBOM`）** 解决 Excel 打开中文 CSV 乱码、配置 `NULL` 占位字符串和文件名模板。
- **治理与合规**：桌面版依赖原生权限；Web 版 **CloudBeaver（Enterprise/Cloud）** 提供分层治理模型：管理员可在 Global Permissions 与 Team Permissions 中细粒度开关 **Data export**、**Data copy**、**Data edit**、**SQL script execution**，团队权限覆盖全局默认策略；未查证内置导出水印与工单审批。

### 3. Navicat
- **表/对象树右键**：贴合 DBA/开发直觉，表对象右键核心项包含：Open Table、Design Table、New Table、Delete Table、**Empty Table / Truncate Table**（清空数据保留结构）、Duplicate Table、**Import Wizard / Export Wizard**、**Dump SQL File**（`Structure and Data` 或 `Structure Only` 导出 `.sql`）、Refresh 等。
- **结果网格右键与选区**：支持 `Ctrl`/`Shift` 多选行、列或单元格；右键 **Copy As** 子菜单直接提供 **Insert Statement**、**Update Statement**（及制表符分隔等格式；官方在线手册未查证 SQL IN 列表是否全版本内置）。右键选择即可直接复制到剪贴板贴入编辑器，学习成本极低。
- **导出流程**：两条路径——快捷路径用 **Dump SQL File** 一键导出结构/数据 SQL；精细路径用 **Export Wizard** 分步配置格式（CSV、TXT、Excel、XML、SQL Script 等）、字段映射、编码、扩展 INSERT（多行合并）与追加/覆盖模式。
- **治理与合规**：本地桌面工具，无集中式审批、动态脱敏、导出水印或服务端导出审计。

### 4. 阿里云 DMS（数据管理服务）
- **表/对象树右键**：SQL 窗口左侧资源树支持**左键双击表名**在编辑区生成 `SELECT * FROM ... LIMIT ...`；表右键提供打开表/查询数据、**对象信息**（集中查看 DDL、字段、索引并可导出 Word/Excel/PDF 数据字典；原独立「导出表结构」已合并至此）、**导出**（发起整表/库导出工单）等。
- **结果网格右键与选区**：结果区支持复制单元格/行与导出当前结果集；官方文档重点描述底部 **导出文件 → 导出更多数据**（转入 SQL 结果集导出工单，支持 SQL/CSV/Excel/JSON），网格右键是否内置全套 Copy as INSERT/Markdown/IN 列表在官方文档未查证完整清单。
- **导出流程**：区分轻量下载与**异步导出工单**。大结果提交「数据导出工单」：填写原因类别、业务背景与 SQL → 预检查估算行数 → 按管控模式审批 → 异步执行并选择 **CSV / EXCEL / SQL** 及字符集下载。免费额度：自由操作 100 万行/日、稳定变更 2000 万行/日、安全协同按安全规则控制；单文件最大 50 GB；文档提醒 Excel 单单元格上限 32,767 字符、CSV 日期可能被 Excel 误格式化。
- **治理与合规（企业级标杆）**：① **安全规则引擎（DSL）**：按管控模式拦截高危/大扫描、强制走「研发 → 数据负责人 → DBA」审批；② **敏感数据动态脱敏**：查询窗口与导出工单统一生效；③ **数字水印**：支持明水印（控制台平铺用户名+随机码）与暗水印（嵌入导出文件，文件水印通常需 Excel 格式），可溯源提取；④ 完整工单与查询审计，并限制单次/单日查询行数。

### 5. 阿里云 DataWorks DataStudio
- **表/对象树右键**：数据目录/表树右键支持 **生成查询 SQL（生成 Select 语句）**、查看表详情（Schema、字段、分区、血缘）、数据预览（样本行）等。
- **结果网格右键与选区**：查询结果面板以表格预览为主（查询模式默认 `LIMIT 10000` / 10 MB 预览上限），下载支持选「仅当前页展示数据」或「全部数据（上限内）」；未查证内置 Copy as INSERT/Markdown 快捷菜单。
- **导出流程**：结果面板右下角提供 **下载** 按钮，支持 **CSV / XLSX**；界面直下受 **10,000 行**上限约束，超限需走 MaxCompute Tunnel（`odpscmd`）、导出到 OSS 或离线同步任务。下载文件自动归档至「数据上传与下载 → 数据下载」中心，**保留 7 天**供重新下载。
- **治理与合规**：① 工作空间级开关（安全设置 →「能下载 select 结果」，关闭则隐藏入口）；② 配合数据保护伞（Data Security Guard）支持**实时拦截或审批超 1,000 行下载**；③ 执行身份支持「执行者身份 / 默认访问身份」与库表列级 `SELECT`/`Download` 权限申请；④ 支持数据水印、水印文件留存配置（1~3 年）及全量操作审计。

### 6. Azure Data Studio / SSMS
- **表/对象树右键**：Object Explorer 表右键提供 **Select Top 1000**（自动生成并执行 `SELECT TOP 1000 * FROM [schema].[table]`）、**Script Table as**（SSMS：`CREATE`/`SELECT`/`INSERT`/`UPDATE`/`DELETE` 到新窗口/剪贴板/文件）、Generate Scripts 向导、Edit Top 200 Rows、Design、Delete、Refresh。
- **结果网格右键与选区**：支持单元格、行、列与全表选区；右键提供 **Copy**、**Copy with Headers**（Azure Data Studio 默认带表头复制方便贴入 Excel）、以及对选区直接执行 **Save as CSV / Excel (.xlsx) / JSON**；SSMS 原生侧重 TSV/CSV 复制与「Save Results As...」，不内置 `Copy as INSERT`。
- **导出流程**：结果网格右侧常驻 **Save as CSV / Excel / JSON** 图标一键保存全量，右键选区可只保存子集；均为桌面端同步写本地文件。
- **治理与合规**：依赖 SQL Server / Azure SQL 自身 RBAC、动态数据屏蔽（DDM）与服务端审计，IDE 本身不附加审批或水印。

### 竞品对比总表

| 维度 | DataGrip | DBeaver / CloudBeaver | Navicat | 阿里云 DMS | 阿里云 DataWorks | Azure Data Studio / SSMS |
| --- | --- | --- | --- | --- | --- | --- |
| **定位** | 桌面开发 IDE | 桌面 + 开源/企业 Web | 桌面 DBA/开发工具 | 云上 Web 运维与治理 | 云上数仓开发 IDE | 桌面/经典 SQL IDE |
| **树右键分组** | 浏览 / SQL Scripts / Import-Export / 管理 | 浏览 / Generate SQL / Export / Tools | Open / Design / Empty / Dump SQL / Wizard | 双击生成 SELECT / 对象信息 / 导出工单 | 生成 SELECT / 表详情 / 预览 / 血缘 | Select Top 1000 / Script As / Design |
| **网格 Copy as SQL** | 极强（Extractor：INSERT/Multirow/UPDATE/WHERE） | 强（Generate SQL + Advanced Copy） | 强（Copy As INSERT/UPDATE） | 偏工单导出 SQL（网格快捷未查证） | 弱（未查证内置 Copy as SQL） | 弱（需 Generate Scripts） |
| **网格其他复制** | TSV/CSV/JSON/Markdown/HTML 等 | TSV/CSV/JSON/HTML + 自定义 NULL | TSV/CSV 等 | 单元格/行复制 | 基础复制 | Copy / Copy with Headers |
| **导出格式** | CSV/TSV/XLSX/SQL/JSON/MD 等 | CSV/XLSX/SQL/JSON/XML/HTML | CSV/XLSX/SQL/TXT/XML | CSV/EXCEL/SQL/JSON | CSV/XLSX（大导出走 Tunnel/OSS） | CSV/XLSX/JSON |
| **大导出机制** | 本地流式写盘 | 本地向导；CloudBeaver 服务端流 | 本地向导/Dump | 异步工单 + 50GB 上限 + 审批 | 直下 ≤1 万行 + 7 天下载中心 + 离线通道 | 本地同步写盘 |
| **治理能力** | 仅 DB 权限 | CloudBeaver 全局/团队开关 export/copy | 仅 DB 权限 | 安全规则 DSL + 审批 + 脱敏 + 明暗水印 + 审计 | 空间开关 + 超阈值审批 + 水印留存 + 审计 | 仅 DB 权限/DDM |

---

## 长字段查看与复制

### 一、我方当前后端与前端现状核查
- **后端无单元格级截断**：经核查 `DataQueryService.executeStatement()` 与 `JdbcValues.read()`，Data Studio 实时查询链路（`POST /v1/data-query/execute`）**不会截断单个单元格的值**，直接把完整文本/JSON/数组随响应返回；仅有行数限制（前端 1~5000，后端 `MAX_LIMIT=10000`）。存在截断的仅是 `DataQueryHistory.resultPreview`（只存前 100 行）和 AI 问数只读路径 `BoundedJdbcRows`（128 KiB 整行预算）。这意味着**前端现在其实已经拿到了完整值**，只是被 CSS 截断且没有查看/复制入口；但反过来也存在隐患：若表里有数 MB 的 `LONGTEXT`/`JSONB`/`BYTEA`，全量塞进一次 JSON 响应容易拖慢浏览器。
- **前端展示缺陷**（`DataStudioResultGrid.vue` L98-101、L205-212）：① 单行 `text-overflow: ellipsis` + 浏览器原生 `title` 悬浮（长文本会被浏览器截断、无法选中复制、鼠标扫过易挡视线）；② `cellData == null ? '' : String(cellData)` 把 `NULL` 与空串混为一谈；③ 多行文本的换行在单行里被吃掉，PG `Array`/对象直接 `String()` 渲染可读性差。

### 二、竞品长字段查看与复制调研

| 产品 | 单元格查看器 / 侧栏 | 单行竖排（Record View） | 格式化 / 大对象 / 服务端截断 | 键盘与复制 / NULL 展示 |
| --- | --- | --- | --- | --- |
| **DataGrip** ([cells](https://www.jetbrains.com/help/datagrip/cells.html), [explore-data](https://www.jetbrains.com/help/datagrip/explore-data-in-data-editor.html), [data-editor](https://www.jetbrains.com/help/datagrip/data-editor-and-viewer.html)) | **Value Editor** 独立面板（右键 `Open in Value Editor` 或 `Shift+Enter`），随单元格切换联动 | **Single Record View**（`Ctrl+Shift+Enter` 侧栏竖排看单条记录）+ **Transpose** 行列转置 | 支持 JSON/XML 高亮格式化与自动换行；`Maximum number of bytes loaded per value`（默认 1024 字节）限制 LOB 初次加载，大二进制支持右键 `Save LOB` | `Cmd/Ctrl+C` 始终复制完整值（不受省略号截断）；SQL 表达式模式显式区分 `NULL` |
| **DBeaver & CloudBeaver** ([Value Panel](https://dbeaver.com/docs/dbeaver/Value-Panel/), [Data Editor](https://dbeaver.com/docs/dbeaver/Data-Editor/), [CloudBeaver Value Panel](https://dbeaver.com/docs/cloudbeaver/Value-Panel/)) | **Value Panel（值面板）**，DBeaver 按 `F7` 开关，CloudBeaver 同样在结果网格侧栏/底部常驻，点击单元格自动加载完整值 | **Record Mode**（`Tab` 键在横排网格与单行竖排间切换，支持上一条/下一条翻页） | 内置 **Text / JSON / XML / Hex** 视图与语法高亮，支持 LOB 查看与保存至文件 | `Shift+Enter` 在独立弹窗/编辑器打开；`Ctrl+C` 复制完整值；`NULL` 显示为 `[NULL]`（与空串区分） |
| **Navicat** ([Online Manual](https://www.navicat.com/manual/online_manual/en/win_manual/)) | 专用 **Memo / Hex / Image** 查看器查看大文本、二进制与图片 | **Form View（表单视图）** 与 Grid View 一键切换，纵向展示单条记录并支持记录翻页 | 文档型数据库另提供 Grid / Tree / JSON 三视图 | 右键显式区分 `Set to NULL` 与 `Set to Empty String`；网格内 `NULL` 显示为 `(Null)` |
| **阿里云 DMS** ([SQL Console](https://www.alibabacloud.com/help/en/dms/user-guide/sql-console)) | SQL 执行结果区支持**双击单元格**或**查看单行详情**弹窗查看长文本/JSON | 部分版本/表格模式支持横排与转置竖排切换（类 MySQL `\G`） | JSON 查看多依赖详情弹窗复制或 SQL 内置美化函数（如 PG `jsonb_pretty`）；是否支持客户端按需懒加载完整 LOB 未查证 | 结果区支持单元格/行复制；完整快捷键列表官方文档未查证 |
| **阿里云 DataWorks** ([DataStudio](https://www.alibabacloud.com/help/en/dataworks/user-guide/data-studio-new-version)) | 结果表格中**双击单元格**弹出「当前字段值窗口」展示完整内容 | 未查证内置单行竖排视图 | 按数据类型（长文本/编码/图片等）在详情窗选择对应视图渲染；整体受 10 MB / 10,000 行预览上限保护 | 详情窗内可直接选中复制；键盘快捷键未查证 |
| **Azure Data Studio / SSMS** ([SSMS Query Results](https://learn.microsoft.com/en-us/sql/ssms/ssms-query-results)) | XML 与纯单列 `FOR JSON` 单元格显示为**可点击链接**，在新标签页完整格式化打开；普通长文本无专用 Value Panel | 无内置 Record View | **SSMS 客户端主动截断**：`Maximum Characters Retrieved` 非 XML 默认 **65,535 字符**（新版可调至 2,097,152），XML 可设 1/2/5 MB 或 Unlimited；超限需转 XML 或导出文件 | `Ctrl+C` 复制已取回字符（SSMS 若超 65,535 则截断，需改配置或导出）；`NULL` 显示为淡黄色 `NULL` 标记 |
| **Apache Superset (SQL Lab)** | 点击长文本/JSON 单元格呼出 **Modal / 抽屉**，自动识别并高亮美化 JSON，提供一键复制完整值 | 无内置单行竖排 | 面向 Web 分析师轻量设计，无复杂本地编辑器负担（官方文档细节未查证，基于社区/源码共识） | 弹窗内一键复制完整原文，避免网格截断 |

### 三、OpenDataWorks 推荐交互方案（主路径优先 + 唯一辅助路径）

核心原则：**不堆砌悬停大弹窗**（长文本 tooltip 既不能复制又遮挡网格），而是「**零跳转一键复制 + 轻量可折叠值查看器**」，兼顾 90% 的快速复制和 10% 的深度阅读场景：

1. **主路径（P0）：单元格微操作 + 结果区内可折叠「值查看器」抽屉（仿 CloudBeaver Value Panel / DataGrip Value Editor）**
   - **定位与布局**：停靠在**结果面板右侧**（而非挤占全局三栏的「对象详情」栏；窄屏自动改为覆盖结果区的浮层抽屉），默认关闭，展开时不打断 SQL 编辑器与结果滚动。
   - **触发入口**：
     - **双击任意单元格** 或 选中单元格按 **`Shift+Enter` / `Enter`**（结果网格只读，无行内编辑冲突）；
     - 单元格 **hover 时右侧仅出现 2 个极简微图标**：`复制值`（一键复制完整原文并轻提示「已复制」）+ `展开`（打开值查看器）；移除当前放全量文本的原生 `title`（或仅在超长时显示前 120 字符提示「双击查看完整值」）；
     - 网格右键菜单第 1 组提供「**查看完整值**」。
   - **查看器内部能力**：
     - 头部展示 `列名 · SQL 类型（后端补齐后显示）· 字符数/字节数 · 第 N 行`，右侧常驻「**复制原文**」「**自动换行 (Wrap)**」开关；
     - **格式模式切换**：`自动 / 纯文本 / JSON / XML` —— 当内容为合法 JSON 对象/数组（或 PG `json`/`jsonb`）时自动美化缩进 + 语法高亮，支持「复制格式化后」与「复制原文」；多行文本保留真实换行与等宽字体；
     - **联动浏览**：查看器保持打开时，单击或用方向键移动网格选区，查看器内容**实时切换**到新单元格（无需反复关窗重开）。
2. **唯一辅助路径（P0/P1）：查看器内「单行竖排」标签页（合并 Single Record View / Form View）**
   - 不另起一套弹窗，直接在值查看器顶部提供 **`单元格` / `整行`** 双标签（右键菜单提供「**查看单行详情**」直达 `整行` 标签）。
   - `整行` 视图按「字段名 | 完整值」纵向展示当前记录全部列（解决宽表横向滚动痛点），支持顶部 `↑ 上一行 / ↓ 下一行` 翻页及按列名过滤，每行自带一键复制与展开 JSON 按钮。
3. **键盘行为与选区无缝衔接**：
   - `Cmd/Ctrl+C`：**始终复制选中单元格/区域的完整原始值**（绝不被 `ellipsis` 截断，且不复制 UI 的 `NULL` 徽标文字）；
   - `Cmd/Ctrl+Shift+C`：复制选区（含表头）；
   - `Shift+Enter` / `Enter`：打开/聚焦值查看器；`Esc`：关闭值查看器并将焦点归还原单元格；
   - `↑ ↓ ← →`：网格内移动选区（查看器打开时同步刷新内容）。
4. **特殊值展示规范（同步修复现状缺陷）**：
   - **`NULL` vs 空串 `''`**：`null`/`undefined` 渲染为低对比度斜体灰色标签 `NULL`（不可选中文本，避免误复制）；空字符串渲染为空白单元格（值查看器内标注 `空字符串 (0 字符)`）。
   - **多行文本**：网格单行渲染时将 `\r\n` / `\n` 可视化替换为淡色 `↵` 符号保持行高整齐；复制和值查看器还原真实换行。
   - **JSON / 数组 / 对象**：网格内统一使用紧凑 `JSON.stringify` 展示（修复 `[object Object]` 与数组拍扁问题），右侧附微小 `JSON` 提示或双击自动美化。
   - **超大字段防护（P1 后端协同）**：当前后端不截断任何单单元格值，建议后续在 `DataQueryService.executeStatement` 增加可配置的单单元格预览上限（如默认 **64 KB**，同时在响应中标记被截断的 `(rowIndex, colName)`）；前端在值查看器顶部提示「内容超过 64 KB 已截断，请通过导出文件获取完整数据」，避免单行 MB 级 `LONGTEXT`/`BYTEA` 卡死浏览器，同时杜绝静默丢数据。

---

## 建议首版范围

结合 OpenDataWorks「三栏 Web Data Studio + 用户原生 DB 账号 + 多引擎（Doris/MySQL/PostgreSQL）」现状，首版定位为 **「补齐开发高频右键 + 长字段查看/复制 + 规范化同步导出与审计」**，暂不引入重型工单审批与脱敏，但为后续治理预留后端边界。

### 一、操作清单（目录树 vs 结果网格）

| 区域 | 优先级 | 中文菜单文案 | 放置位置 / 分组 | 快捷键 | 行为细节 | 适用引擎 |
| --- | --- | --- | --- | --- | --- | --- |
| 目录树-表 | **P0** | 查询前 200 行 | 树表节点右键第 1 组 | — | 打开或复用查询 Tab，填入引擎方言 `SELECT * FROM <db>.<table> LIMIT 200` 并直接执行 | Doris / MySQL / PG |
| 目录树-表 | **P0** | 查看表详情 | 树表节点右键第 1 组 | — | 复用 `openTableTab`，打开表 Tab 并展开右侧对象详情 | Doris / MySQL / PG |
| 目录树-表 | **P0** | 复制表名 / 复制完整表名 | 树表节点右键第 2 组 | — | 分别复制 `table_name` 与 `db.table_name`（默认纯标识符） | Doris / MySQL / PG |
| 目录树-表 | **P0** | 生成 SQL ▸ SELECT / INSERT 模板 / DDL | 树表节点右键第 2 组（子菜单） | — | `SELECT` 展开全部列名（读 `columnStore`）；`INSERT` 生成列清单与占位符写入查询 Tab；`DDL` 调现有 `getTableDdl`（PG 按 `ddlExport=false` 置灰并 tooltip 提示原因） | SELECT/INSERT：全引擎；DDL：Doris / MySQL |
| 目录树-表 | **P0** | 导出表数据... | 树表节点右键第 3 组 | — | 打开统一导出弹窗（默认 `SELECT * FROM <db>.<table>`），免手写查询直接导出（受行数上限与原生 SELECT 权限限制） | Doris / MySQL / PG |
| 目录树-表 | **P1** | 生成 SQL ▸ UPDATE 模板 | 树表节点右键第 2 组 | — | 生成 `UPDATE <db>.<table> SET col1 = ... WHERE <pk_or_cond>;` 写入编辑器 | Doris / MySQL / PG |
| 目录树-表 | **P1** | 查看血缘 / 刷新表 | 树表节点右键第 3 组 | — | 「查看血缘」复用 `goLineage`（元数据缺失时置灰提示）；「刷新表」强制重载列缓存与表信息 | Doris / MySQL / PG |
| 目录树-表 | **P1** | 删除表 | 树表节点右键末组（分隔线隔离、红字） | — | 复用 `handleDeleteTable`（输入表名强确认；PG 按 `structureEdit=false` 置灰） | Doris / MySQL |
| 目录树-源/库 | **P1** | 新建 SQL 查询 / 复制库名 / 刷新 | 树数据源/Schema 节点右键 | — | 以该源/库为上下文新建查询 Tab、复制库名、复用现有刷新方法 | Doris / MySQL / PG |
| 目录树-表 | **P2** | 清空表 (TRUNCATE) / 数据字典导出 | 树表节点右键 | — | `TRUNCATE` 必须走 `analyze` + 表名强确认；数据字典导出复用字段元数据 | Doris / MySQL |
| 结果网格 | **P0** | 查看完整值 / 查看单行详情 | 网格右键第 1 组 + 双击 / Hover 图标 | `Shift+Enter` / `Enter` | 打开结果区内右侧可折叠值查看器（支持 `单元格` / `整行` 双标签、JSON 美化、自动换行、一键复制，详见上节） | Doris / MySQL / PG |
| 结果网格 | **P0** | 复制（TSV） | 网格右键第 1 组 + Hover 复制图标 | `Cmd/Ctrl+C` | 复制选中单元格/矩形/行/列的**完整原始值**为 TSV（无表头），`NULL` 默认转空串，可直接贴入 Excel/飞书表格 | Doris / MySQL / PG |
| 结果网格 | **P0** | 复制（含表头） | 网格右键第 1 组 | `Cmd/Ctrl+Shift+C` | 同上，首行附带选中列名 | Doris / MySQL / PG |
| 结果网格 | **P0** | 复制为 ▸ INSERT 语句（单行 / 多行） | 网格右键第 2 组（子菜单） | — | 按所选行（无选区则当前行）与方言生成 `INSERT INTO <target> (cols) VALUES (...)`；支持单行多条与多行合并；见下方规则 | Doris / MySQL / PG |
| 结果网格 | **P0** | 复制为 ▸ SQL IN 列表 | 网格右键第 2 组（子菜单） | — | 取选中列/单元格生成 `('a', 'b')` 或 `(1, 2)`，自动忽略 `NULL` 并去重（可选），提效日常排障 | Doris / MySQL / PG |
| 结果网格 | **P0** | 复制为 ▸ CSV / JSON / Markdown | 网格右键第 2 组（子菜单） | — | CSV 复用 `csvExport.js`；JSON 输出对象数组；Markdown 输出管道表（转义 `\|` 与换行） | Doris / MySQL / PG |
| 结果网格 | **P0** | 导出选中行... / 导出结果... | 网格右键第 3 组 + 结果工具栏 | — | 替换现有一键「导出 CSV」按钮为「导出」弹窗入口（默认选中 CSV，保持高频一键感） | Doris / MySQL / PG |
| 结果网格-表头 | **P1** | 复制列名 / 复制全部列名 / 选中整列 | 表头右键 | — | 单列或全表列名逗号分隔复制，方便回填 SQL | Doris / MySQL / PG |
| 结果网格 | **P1** | 复制为 ▸ UPDATE 语句 | 网格右键第 2 组 | — | 生成 `UPDATE <target> SET ... WHERE /* 请补充条件 */ ...;`，单表有已知主键时自动带出主键条件 | Doris / MySQL / PG |

#### 复制为 `INSERT` 的核心技术细节（结合现有代码）
1. **网格选区模型**：`DataStudioResultGrid.vue`（`el-table-v2`）需增加轻量矩形选区（单击单元格、`Shift+点击` / 拖拽扩选、点行号 `#` 选整行、点表头选整列、`Cmd/Ctrl+A` 全选）；右键未命中现有选区时自动选中当前单元格。
2. **目标表名推断**：后端在 `DataQueryService` 执行单表 `SELECT` 时复用已有 `JSqlParser` 提取规范化 `schema.table` 返回至 `SqlQueryResultSet`；若为多表 `JOIN` / CTE / 聚合无单一基表，前端回退占位表名 `target_table` 并轻提示「多表/派生查询已使用占位表名 target_table，请在编辑器中替换」（导出 `.sql` 文件时弹窗允许编辑目标表名）。
3. **列类型与方言转义**：建议后端 `SqlQueryResultSet` 补充 `columnMetas`（取自已有 `ResultSetMetaData`：`name`、`jdbcType`、`typeName`，零额外 DB 查询），避免纯前端把 `'00123'`、大整型、日期或 PG `jsonb`/`array` 误判。标识符引号：Doris/MySQL 用 `` ` ``，PG 用 `"`；字符串用单引号并转义 `'` → `''`（MySQL/Doris 同时转义 `\` → `\\`）；`null`/`undefined` 输出 `NULL`；数值与布尔不加引号。
4. **剪贴板行数上限**：单次复制超过 **2,000 行**时阻断并提示改用「导出文件」，防浏览器卡顿。

### 二、导出方案（格式、范围、上限、权限与审计）

- **支持格式**：
  - **P0**：`CSV`（默认 UTF-8 with BOM，可勾选「去除 BOM」兼容脚本，保留现有公式前缀防护与 CRLF）、`Excel (.xlsx)`（后端流式如 EasyExcel/SXSSF 生成，避免 CSV 长数字失真与日期乱码；超 32,767 字符的单元格按规范截断并提示）、`SQL (INSERT 脚本)`（支持配置目标表名、单行/多行批量 `VALUES`）。
  - **P1**：`JSON`（数组或 JSON Lines）。
- **导出范围**：结果网格支持「当前已返回结果」「仅选中行」「全量查询结果（按导出上限重跑只读 SQL）」；目录树表右键支持「整表导出（按导出上限执行只读 SELECT）」。
- **行数上限与同步/异步分档**：
  - **首版（P0 同步流式导出）**：新增后端 `POST /v1/data-query/export`，强制经过 `validateReadOnlySql` 只读守卫，流式写出文件；单次默认上限 **10,000 行**（与现有 `MAX_LIMIT` 一致，管理员可配，硬顶建议 ≤ 50,000 行，超时 300s）。文件命名默认 `<db>_<table>_<yyyyMMdd_HHmmss>.<ext>`（无单表时 `query_result_<yyyyMMdd_HHmmss>.<ext>`）。
  - **二期（P1/P2 异步导出 + 下载中心）**：> 50,000 行（如 5 万 ~ 50 万行）转后台异步任务落盘/对象存储，进入「下载中心」展示进度并保留 7 天；超 50 万行引导走平台离线同步任务。
- **权限、安全与审计**：
  - **原生权限不降级**：后端导出接口复用当前登录用户映射的原生数据库账号连接，无 `SELECT` 权限直接报原生错误，绝不回退管理账号；只读守卫确保无法经导出入口执行写/DDL。
  - **全局/源级开关（建议纳入 P0/P1）**：参考 CloudBeaver 与 DataWorks，提供「允许 Data Studio 导出」开关与单次行数上限配置，关闭时前端隐藏/禁用入口、后端返回 403。
  - **导出审计（P0 必做）**：每次后端导出及前端「导出选中行」均落库记录审计事件（操作人、数据源、库/表、SQL 摘要、范围、格式、实际行数、是否截断、耗时、状态），与 `DataQueryHistory` 同口径；为后续审批、敏感列脱敏与 Excel 水印预留钩子。

---

## 待决问题

1. **首版导出格式范围**：首版是否同步上后端 `CSV + XLSX + SQL` 流式导出，还是先做「前端多格式复制 + 后端流式 CSV/XLSX」？（需确认后端现有 POI/EasyExcel 依赖。）
2. **同步导出行数上限与异步规划**：「全量查询 / 整表导出」同步上限设为默认 10,000、最高 50,000 行是否合适？是否需要在首版即预留异步下载中心？
3. **导出管控开关粒度**：首版是否需要数据源级/全局级「禁止导出」开关？是否需要「禁止网格复制」开关（参考 CloudBeaver，可能影响研发体验）？
4. **目录树高危操作边界**：表右键是否开放 `删除表`（复用已有带表名强确认）？`清空表 (TRUNCATE)` 是否推迟到二期？
5. **长字段值查看器形态与超大字段上限**：值查看器停靠在**结果面板右侧可折叠面板**（双标签支持「单元格 / 整行」），是否符合团队对当前三栏布局的预期？后端是否需要同步加上单单元格 64 KB 预览截断保护（并明确标注截断、引导导出完整值）？
6. **多表 JOIN「复制为 INSERT」的表名策略 & PG「生成 DDL」展示**：多表结果默认用 `target_table` 直接复制并 toast 提示，还是弹窗先填表名？PostgreSQL 的「生成 DDL」在右键菜单中应置灰显示原因，还是直接隐藏？

---

## 截图清单

以下 18 张截图均来自各产品官方文档页面（图片未入库，见「图片直链 URL」列）。

| 文件 | 产品 | 截图内容 | 来源文档页 URL | 图片直链 URL |
| --- | --- | --- | --- | --- |
| `images/tree-menu-dbeaver-1.png` | DBeaver | Database Navigator 表右键菜单（View Table/Diagram/Data、Export/Import Data、Generate SQL、Copy、Delete、Refresh） | https://dbeaver.com/docs/dbeaver/Data-export/ | https://dbeaver.com/docs/dbeaver/images/dt/dt-export_menu.png |
| `images/tree-menu-cloudbeaver-1.png` | CloudBeaver | Tables 对象列表表项右键菜单（Open、Export、Generate SQL ▸、Rename、Delete、Refresh） | https://dbeaver.com/docs/cloudbeaver/Data-export/ | https://dbeaver.com/docs/cloudbeaver/images/export/choose-the-table-you-want-to-export.png |
| `images/tree-menu-ssms-1.png` | SSMS | Object Explorer 表右键菜单（Select Top 1000、Edit Top 200、Script Table as ▸ CREATE/SELECT/INSERT/UPDATE/DELETE To） | https://learn.microsoft.com/en-us/ssms/scripting/generate-scripts-sql-server-management-studio | https://learn.microsoft.com/en-us/ssms/scripting/media/generate-scripts-sql-server-management-studio/script-table.png |
| `images/grid-menu-datagrip-1.png` | DataGrip | 结果集单元格右键菜单（Show Record View、Open in Value Editor、Copy、Change Data Extractor、Export Table to Clipboard） | https://www.jetbrains.com/help/datagrip/cells.html | https://resources.jetbrains.com/help/img/idea/2026.3/db_cell_context_menu_result_set.png |
| `images/grid-extractors-datagrip-2.png` | DataGrip | 结果工具栏 Data Extractors 下拉（SQL Inserts、SQL Updates、Where Clause、Skip Computed Columns） | https://www.jetbrains.com/help/datagrip/data-extractors.html | https://resources.jetbrains.com/help/img/idea/2026.3/db_toolbar_data_extractors_list.png |
| `images/grid-menu-dbeaver-1.png` | DBeaver | 结果网格多行选中右键菜单（Copy、Advanced Copy ▸、Filter/Order、Panels、Export data、Generate SQL ▸、Toggle result panels F7） | https://dbeaver.com/docs/dbeaver/Data-export/ | https://dbeaver.com/docs/dbeaver/images/dt/data-export-from-grid.png |
| `images/grid-editor-cloudbeaver-1.png` | CloudBeaver | Web 数据网格全貌（`[NULL]` 展示、单元格内联菜单图标 `≡`、底部 SCRIPT/EXPORT 工具栏、右侧 VALUE 侧栏入口） | https://dbeaver.com/docs/cloudbeaver/Data-editor/ | https://dbeaver.com/docs/cloudbeaver/images/data_editor/data-editor.png |
| `images/export-dialog-datagrip-1.png` | DataGrip | Export Data 弹窗（Source、Extractor、Transpose、表头选项、右侧实时导出预览、Copy to Clipboard / Export to File 双按钮） | https://www.jetbrains.com/help/datagrip/export-data.html | https://resources.jetbrains.com/help/img/idea/2026.3/db_export_data_dialog.png |
| `images/export-dialog-dbeaver-1.png` | DBeaver | Data Transfer 导出格式选择弹窗（CSV、HTML、JSON、Markdown、SQL、TXT、XML、Parquet、XLSX） | https://dbeaver.com/docs/dbeaver/Data-export/ | https://dbeaver.com/docs/dbeaver/images/dt/dt-export-format.png |
| `images/export-dialog-dbeaver-2.png` | DBeaver | Data Transfer 提取选项弹窗（Query the database vs Use fetched rows、Selected rows/columns only、Fetch size） | https://dbeaver.com/docs/dbeaver/Data-export/ | https://dbeaver.com/docs/dbeaver/images/dt/dt-options-extract.png |
| `images/export-dialog-cloudbeaver-1.png` | CloudBeaver | Web 导出格式选择弹窗（CSV、JSON、Markdown、SQL INSERT statements、TXT、XML、XLSX） | https://dbeaver.com/docs/cloudbeaver/Data-export/ | https://dbeaver.com/docs/cloudbeaver/images/export/select-your-desired-format.png |
| `images/export-dialog-cloudbeaver-2.png` | CloudBeaver | Web CSV 导出配置弹窗（FORMAT/OUTPUT 双页签、Delimiter、Header、Characters escape） | https://dbeaver.com/docs/cloudbeaver/Data-export/ | https://dbeaver.com/docs/cloudbeaver/images/export/set-the-necessary-configuration-options.png |
| `images/long-value-datagrip-1.png` | DataGrip | 右侧 Value Editor 面板（`Record \| Value` 双标签、JSON 高亮美化）与右键 `Open in Value Editor (⇧↵)` / `Save LOB...` | https://www.jetbrains.com/help/datagrip/explore-data-in-data-editor.html | https://resources.jetbrains.com/help/img/idea/2026.3/db_show_value_editor.png |
| `images/long-value-datagrip-2.png` | DataGrip | 右侧 Single Record View 面板（`Record` 标签纵向展示单行全部字段，每字段带展开按钮）与右键 `Show Record View (⇧⌘↵)` | https://www.jetbrains.com/help/datagrip/explore-data-in-data-editor.html | https://resources.jetbrains.com/help/img/idea/2026.3/db_single_record_view.png |
| `images/long-value-datagrip-3.png` | DataGrip | 单元格选中时的悬浮快捷工具栏（Quick Actions popup toolbar） | https://www.jetbrains.com/help/datagrip/cells.html | https://resources.jetbrains.com/help/img/idea/2026.3/db_quick_actions_popup_toolbar.png |
| `images/long-value-dbeaver-1.png` | DBeaver | 结果网格右侧 Value Viewer 面板（`Value \| Calc \| Metadata \| References \| Grouping` 页签） | https://dbeaver.com/docs/dbeaver/Value-Panel/ | https://dbeaver.com/docs/dbeaver/images/ug/Value-Viewer-Panel.png |
| `images/long-value-dbeaver-2.png` | DBeaver | 单行竖排 Record View（`Row #1` 纵向字段与嵌套结构展开） | https://dbeaver.com/docs/dbeaver/Data-View-and-Format/ | https://dbeaver.com/docs/dbeaver/images/ug/Record-view.png |
| `images/long-value-cloudbeaver-1.png` | CloudBeaver | Web 右侧 VALUE 面板（`TEXT \| HTML \| XML \| JSON` 视图切换）及网格内 `[BLOB]` / `[NULL]` 标识 | https://dbeaver.com/docs/cloudbeaver/Value-Panel/ | https://github.com/dbeaver/cloudbeaver/assets/26230285/299c2002-c62b-4b33-ac33-35b15c8f3a5b |

> **官方页面无直链截图说明**：DataGrip 官方 `database-explorer.html` 未提供完整的表节点右键菜单截图（仅有过滤/选项弹窗截图）；Navicat 在线手册（`navicat.com/manual/online_manual/en/navicat/win_manual/`）为纯文本文档页面无功能截图；阿里云 DMS 与 DataWorks 帮助页采用前端异步渲染正文，静态抓取无直链图片。遵循「仅使用官方文档图片」约束，以上均未采用博客或第三方站点图片。

---

## 来源

### 官方文档（竞品）
- **DataGrip**：
  - Data extractors: https://www.jetbrains.com/help/datagrip/data-extractors.html
  - Export data: https://www.jetbrains.com/help/datagrip/export-data.html
  - Database Explorer: https://www.jetbrains.com/help/datagrip/database-explorer.html
  - Data Editor / Explore data / Cells (Value Editor & Single Record View): https://www.jetbrains.com/help/datagrip/data-editor-and-viewer.html , https://www.jetbrains.com/help/datagrip/explore-data-in-data-editor.html , https://www.jetbrains.com/help/datagrip/cells.html
- **DBeaver & CloudBeaver**：
  - Data Transfer / Data Export: https://dbeaver.com/docs/dbeaver/Data-transfer/ , https://dbeaver.com/docs/dbeaver/Data-export/
  - Data Editor / Value Panel / Data View and Format: https://dbeaver.com/docs/dbeaver/Data-Editor/ , https://dbeaver.com/docs/dbeaver/Value-Panel/ , https://dbeaver.com/docs/dbeaver/Data-View-and-Format/
  - Database Navigator: https://dbeaver.com/docs/dbeaver/Database-Navigator/
  - CloudBeaver Data Editor / Value Panel / Data Export / Global Permissions: https://dbeaver.com/docs/cloudbeaver/Data-editor/ , https://dbeaver.com/docs/cloudbeaver/Value-Panel/ , https://dbeaver.com/docs/cloudbeaver/Data-export/ , https://dbeaver.com/docs/cloudbeaver/global-permissions/
- **Navicat**：
  - Export Wizard (Win / macOS): https://www.navicat.com/manual/online_manual/en/navicat/win_manual/export_wizard.html , https://www.navicat.com/manual/online_manual/en/navicat/mac_manual/export_wizard.html
  - Online Manual (Grid / Form View / Copy As): https://www.navicat.com/manual/online_manual/en/win_manual/
- **阿里云 DMS**：
  - SQL Console: https://www.alibabacloud.com/help/en/dms/user-guide/sql-console , https://www.alibabacloud.com/help/en/dms/user-guide/sql-console-for-relational-databases
  - Export SQL result sets / Database export: https://www.alibabacloud.com/help/en/dms/user-guide/export-sql-result-sets , https://www.alibabacloud.com/help/en/dms/user-guide/database-export
  - Security rules & Watermark: https://www.alibabacloud.com/help/en/dms/user-guide/create-and-manage-security-rules , https://www.alibabacloud.com/help/en/dms/user-guide/digital-watermark-for-data-leak-prevention
- **阿里云 DataWorks DataStudio**：
  - Data Studio (new version) / Upload & Download: https://www.alibabacloud.com/help/en/dataworks/user-guide/data-studio-new-version , https://www.alibabacloud.com/help/en/dataworks/user-guide/data-upload-and-download
  - Block or approve downloads > 1,000 rows: https://www.alibabacloud.com/help/en/dataworks/use-cases/block-or-approve-data-downloads-that-exceed-1-000-rows-in-real-time
  - Watermark & Data tracing: https://www.alibabacloud.com/help/en/dataworks/user-guide/how-to-configure-watermark-retention-period-and-risk-alert-receiving-address-in-data-security-guard , https://www.alibabacloud.com/help/en/dataworks/user-guide/create-a-data-tracing-task
- **Azure Data Studio / SSMS**：
  - Azure Data Studio Quickstart: https://learn.microsoft.com/en-us/previous-versions/azure-data-studio/quickstart-sql-server
  - SSMS Query Results / Generate Scripts: https://learn.microsoft.com/en-us/sql/ssms/ssms-query-results , https://learn.microsoft.com/en-us/ssms/scripting/generate-scripts-sql-server-management-studio

### 内部代码与文档（现状核查）
- 前端：`frontend/src/views/datastudio/`（`DataStudioNew.vue`、`csvExport.js`、`components/DataStudioCatalogNode.vue`、`components/DataStudioQueryPanel.vue`、`components/DataStudioResultPanel.vue`、`components/DataStudioResultGrid.vue`、`components/resultGridModel.js`、`components/DataStudioRightPanel.vue`、`composables/useCatalogTree.js`、`composables/useQueryExecution.js`、`composables/useTableActions.js`）
- 后端：`backend/`（`DataQueryController.java`、`DataQueryService.java`、`SqlQueryResultSet.java`、`JdbcValues.java`、`DatasourceCapabilities.java`、`DorisAdapter.java`、`MysqlAdapter.java`、`PostgresqlAdapter.java`）
- 文档：`docs/handbook/features/users-and-data-permissions.md`、`docs/design/2026-06-03-nl2sql-result-export-design.md`
