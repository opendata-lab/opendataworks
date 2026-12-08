# Data Studio 结果区：长字段查看、复制为与导出

- 日期：2026-12-07
- 状态：待评审
- 关联：[调研报告](../reports/2026-12-07-datastudio-table-actions-research.md)、[执行计划](../plans/2026-12-07-datastudio-result-grid-actions-plan.md)、[待办](../TODO.md)
- 交互原型：<https://claude.ai/artifact/VPtNRvfSLRFHLZwn85K4tz>（私有链接，需分享后他人才能打开）
- 涉及：前端（Data Studio 结果区）、后端（`DataQueryService` 结果元数据、新导出接口）、数据库（新增导出审计表）

## 1. 现状（2026-12-07 核对代码）

- **结果网格**：`DataStudioResultGrid.vue` 用 `el-table-v2`。单元格按 `String(value)` 单行截断，只有浏览器原生 `title`。没有选区，也没有右键菜单。`NULL` 和空字符串都显示为空。
- **导出**：工具栏只有一个「导出 CSV」图标按钮（`useQueryExecution.js` 的 `exportResult`）。它在前端用 `csvExport.js` 导出当前已返回的行，不经过后端，也不记审计。
- **查询结果结构**：后端 `DataQueryService.executeStatement` 用 `getColumnLabel` 取列名，再按列名放进 `LinkedHashMap`。返回的是 `columns`（列名列表）加 `rows`（以列名为键的对象数组）。
  - 缺陷：JOIN 结果里有同名列（比如两个 `id`）时，后一列会覆盖前一列，前一列的值会丢。这是现有缺陷，本次一并修复。
- **单元格大小**：后端不截断单元格值，完整值已经到了前端，只是没有查看和复制入口。行数上限为前端可选 1–5000，后端 `MAX_LIMIT = 10000`。
- **执行账号**：网页查询通过 `subjectAccounts.openPrincipalConnection` 用当前用户自己的托管数据库登录执行，不会回退到源账号。
- **来源表元数据**：Doris 2.0.15 在结果列定义里不返回来源库和来源表，单表查询和 JOIN 查询都是空的。这是用 mysql 客户端 `--column-type-info` 对本机 Doris 实测的结果。因此不能靠 JDBC 元数据判断来源表。
- **表标签**：单击目录树里的表会打开表标签（`useStudioTabs.js` 的 `openTableTab`），并自动填入后端生成的默认查询（`dialect.defaultQuery(库, 表, 200)`）。

## 2. 目标与范围

### 本次要做

1. **长字段查看**：结果区右侧加可折叠的值查看器，分「单元格 / 整行」两个标签。
2. **悬浮操作**：鼠标悬浮在单元格上时，右上角出现「复制」「展开」两个小按钮。
3. **选区与复制**：
   - 支持单元格、矩形、整行、整列选区。
   - Ctrl/Cmd+C 复制完整值（TSV 格式），加 Shift 复制时带表头。
4. **复制为**：SQL INSERT、IN 列表、CSV、JSON、Markdown 表格。
5. **显示规则**：
   - `NULL` 用灰色斜体显示。
   - 空字符串留空。
   - 多行文本中的换行显示为 ↵。
   - 对象和数组按紧凑 JSON 显示。
6. **导出对话框**：格式可选 CSV、Excel、SQL INSERT；范围可选已返回的行、选中的行、重新查询全量（最多 1 万行）。每次导出都记审计。
7. **修复同名列丢数据**。

### 不做（已与用户确认）

- **目录树右键菜单**：2026-12-07 用户确认优先级不高。对照代码，主流产品表右键里的功能，我们只缺「复制表名」和「生成 SELECT / INSERT 模板」，其余都已有入口：单击打开表、对象详情、DDL 复制、删除表、新建表。已记入 `docs/TODO.md`。
- **导出 / 复制开关**：不做全局开关，也不做按数据源的开关。
- **异步导出与下载中心**：放到二期。
- **MCP 只读查询路径（`BoundedJdbcRows`）的同名列问题**：不在本次范围。它属于「统一 SQL 执行路径」那条待办，已在 `docs/TODO.md` 中补充说明。

## 3. 交互（以原型为准）

### 3.1 结果网格

- **选区**：
  - 单击单元格选中一格，Shift+单击扩成矩形。
  - 单击行号选整行，Shift 可扩选。
  - 单击表头选整列。
- **双击或 Shift+Enter**：打开值查看器，并定位到当前单元格。
- **悬浮按钮**：「复制」复制该格完整原值，「展开」打开值查看器。
- **右键菜单**：
  - 查看完整值
  - 查看整行
  - 复制
  - 复制（含表头）
  - 复制为 ▸
    - SQL INSERT（右侧提示目标表名）
    - IN 列表（右侧提示用哪一列）
    - CSV
    - JSON
    - Markdown 表格
  - 导出…
- **复制反馈**：
  - 复制成功后只显示一行「已复制」，和现有「复制 DDL」一样，不预览内容，也不额外提醒。
  - 一次复制超过 2000 行时，提示改用导出，不执行复制。
- **快捷键范围**：快捷键只绑在网格容器上（容器 `tabindex`），不注册全局键盘监听。

### 3.2 值查看器

- **位置**：放在结果区内部的右侧，宽 340 px，可以关闭。不复用页面右侧的「对象详情」面板。
- **单元格标签**：
  - 显示列名、类型、长度。
  - JSON 可以格式化，可以切换自动换行，带「复制」按钮。
  - `NULL` 和空字符串分别显式标出。
- **整行标签**：
  - 纵向列出当前行的所有字段，每个值最多显示 3 行。
  - 点某个字段，切到这一格的单元格视图。
- **翻行**：两个标签都可以用 ↑↓ 上下翻行。
- **跟随选区**：查看器开着时，点别的单元格，内容跟着切换。
- **截断提示**：单元格被后端截断时（见 4.1），显示原始大小，并提示改用导出。

### 3.3 复制为 INSERT 的目标表名

依据 [Codex 调研](#7-依据)，主流产品都是一键复制、不弹窗：能确定来源表就用真实表名，确定不了就用占位名。我们用最简单的判断方式，只在前端完成：

- **结果来自表标签，且执行的 SQL 与打开时的默认查询完全相同**：用这张表的 `库.表`，按数据源方言给标识符加引号。
- **其他所有情况**（手写查询、改过的表标签查询、JOIN、聚合等）：表名写成 `target_table`，语句第一行加注释 `-- 请把 target_table 换成实际表名`，粘贴后在编辑器里直接能看到。
- **列名重复**：不生成语句，提示在 SQL 里给重复的列加别名。

表名在复制之前就能看到：右键菜单「SQL INSERT」右侧，表标签显示「→ demo_order_event_raw」这样的真实表名，其他情况显示「→ 表名需替换」。界面上不出现「占位」这类术语，复制之后也不再弹出额外提醒。

结果栏不加来源标记。

已知代价：手写的单表查询（比如 `SELECT * FROM orders WHERE …`）也得手动替换表名。2026-12-07 用户确认接受，不为此在后端解析 SQL。

### 3.4 导出对话框

- **入口**：原来的「导出 CSV」图标改成带文字的「导出」按钮。右键菜单「导出…」打开同一个对话框。
- **格式**：CSV（可选含表头、UTF-8 BOM）、Excel（.xlsx）、SQL INSERT。
- **范围**：
  - 已返回的行。
  - 选中的行：没有选区时置灰。
  - 重新查询全量：最多 10,000 行，超出时只导出前 1 万行，并在完成提示里注明。
- **目标表名**：只在格式为 SQL INSERT 时出现。结果来自未改动的表标签默认查询时自动填好、可以修改；其他情况必须填写。
- **导出范围包含被截断的值时**：选「已返回的行」或「选中的行」，导出的也是截断后的值。对话框会提示：要完整值请选「重新查询全量」。
- **底部说明**：使用你自己的数据库账号执行，每次导出都会记录审计。

## 4. 后端设计

### 4.1 查询结果元数据（`SqlQueryResultSet` 新增字段，向后兼容）

| 字段 | 说明 |
|---|---|
| `columns` | 保持为字符串列表，但内容改为**唯一键**。列名不重复时与现在相同；有重复时，从第二个起依次命名为 `id_2`、`id_3`。`rows` 用同样的键。 |
| `columnMeta` | 新增，`[{key, label, typeName}]`。`label` 是原始列名，表头显示它；`typeName` 取 `ResultSetMetaData.getColumnTypeName`，前端用它判断数字类型是否加引号。 |
| `truncatedCells` | 新增，可空：`[{row, key, bytes}]`。字符串值的 UTF-8 长度超过 64 KiB 时，值截到 64 KiB，并在这里记录原始字节数。 |

后端不判断来源表（见 3.3 和第 6 节）。

**64 KiB 截断**：只用于网页查询路径。MCP 路径的 `BoundedJdbcRows` 行预算保持不变。

### 4.2 导出接口 `POST /v1/data-query/export`

请求体：

```json
{
  "clusterId": 1, "database": "opendataworks",
  "format": "CSV | XLSX | SQL",
  "mode": "RERUN | ROWS",
  "sql": "原始 SQL（两种模式都要传，用于审计；RERUN 模式还用于执行）",
  "limit": 10000,
  "columns": ["..."], "columnMeta": [], "rows": [],
  "targetTable": "db.table",
  "includeHeader": true, "bom": true,
  "fileName": "orders_20261207"
}
```

两种模式：

- **`ROWS` 模式**：对应「已返回的行」和「选中的行」。前端把手里已有的行传给后端，最多 5000 行，请求体上限 32 MiB。后端不执行 SQL，只负责生成文件和记审计。
- **`RERUN` 模式**：对应「重新查询全量」。
  - 要求恰好是一条只读语句，复用 `isReadOnlyStatement`。
  - 用当前用户自己的登录打开连接（`openPrincipalConnection`）。
  - `setMaxRows(limit + 1)`，`limit` 不超过 10000。
  - 边读边写入响应；超出上限时，响应头带 `X-ODW-Export-Truncated: true`。

文件生成规则：

- **CSV**：沿用现有 `csvExport.js` 的转义规则，包括防止表格公式注入的前缀处理，搬到后端实现。
- **XLSX**：用 Apache POI 的 `SXSSFWorkbook` 流式写入。单格超过 32,767 字符时截断，并在完成提示里注明。
- **SQL**：标识符用数据源方言的 `quoteIdentifier` 加引号，值的转义规则与 4.3 相同。目标表名必须填写。

权限与错误：

- 导出完全以调用者自己的数据库登录执行，能读到什么由数据库授权决定，与网页查询一致。
- 权限拒绝等错误沿用网页查询现有的错误返回方式。

### 4.3 字面量转义（前后端同一规则，各自实现，各自测试）

- `NULL` 输出关键字 `NULL`。
- 数字类型不加引号。数字类型由 `typeName` 判断：INT、BIGINT、TINYINT、SMALLINT、DECIMAL、NUMERIC、FLOAT、DOUBLE、REAL 等。
- 其他类型一律用单引号包起来，内部的单引号写成两个。
  - MySQL / Doris 另外把反斜杠转义成两个反斜杠。
  - PostgreSQL 按 `standard_conforming_strings=on` 处理，不转义反斜杠。
- 日期时间按显示文本输出。对象和数组按 JSON 文本输出。
- 二进制列输出 `NULL`。这是已知限制，在导出对话框的说明里写明，复制时不单独提醒。

### 4.4 导出审计表（V66 `data_export_log`）

| 列 | 类型 |
|---|---|
| `id` | BIGINT PK AUTO_INCREMENT |
| `cluster_id`、`database_name` | BIGINT、VARCHAR(255) |
| `sql_text` | MEDIUMTEXT |
| `mode`、`format` | VARCHAR(16) |
| `row_count`、`truncated` | INT、TINYINT |
| `file_name` | VARCHAR(255) |
| `exported_by`、`execution_account` | VARCHAR(128) |
| `exported_at` | DATETIME，带索引 |

本次只写不读，不做查看界面。以后需要时再在审计页面加查询。

## 5. 前端设计

| 文件 | 改动 |
|---|---|
| `components/DataStudioResultGrid.vue` | 新的单元格渲染（`NULL`、↵、截断标记、悬浮按钮）；选区状态；表头和行号点击；右键菜单；容器级快捷键 |
| `components/resultCopy.js`（新） | 纯函数：TSV、CSV、JSON、Markdown、INSERT、IN 列表；判断列名是否重复；数字类型判断。带单元测试 |
| `components/DataStudioValueViewer.vue`（新） | 值查看器，包含单元格和整行两个标签 |
| `components/DataStudioExportDialog.vue`（新） | 导出对话框，调用 `/v1/data-query/export`，用 blob 下载 |
| `components/DataStudioResultPanel.vue` | 工具栏加选区计数、「值查看器」开关和「导出」按钮；挂载查看器和导出对话框 |
| `composables/useQueryExecution.js` | 删除前端 CSV 导出；结果状态保存 `columnMeta`、`truncatedCells`；执行时记录本次 SQL 是否等于表标签的默认查询，据此给出来源表或 null |
| `csvExport.js` | 删除，规则移到后端 |

- 表头显示 `columnMeta.label`。旧接口没有 `columnMeta` 时，退回显示 `columns`。
- 剪贴板沿用 `@/utils/clipboard` 的 `copyText`。

## 6. 取舍

- **来源表只认「未改动的表标签默认查询」**：Doris 实测不返回来源表，PostgreSQL 驱动要多查一次才能拿到。用 SQL 解析虽然能识别手写的单表查询，但多一套规则要维护。2026-12-07 用户选择从简：前端比对一次字符串即可，宁可用占位名，也不给错表名。
- **文件都由后端生成**：Excel 本来就需要 POI，审计也需要一个统一入口。代价是「已返回的行」和「选中的行」要把数据回传给后端，数据量受 5000 行和 32 MiB 限制。剪贴板复制仍在前端完成，和主流产品一样不记审计。
- **INSERT 转义前后端各实现一份**：剪贴板在前端，文件在后端。两边用同一份测试样例（单引号、反斜杠、NULL、数字、JSON）分别覆盖，保证结果一致。
- **同名列用 `_2` 后缀**：做法与 Beekeeper Studio 一致。表头仍显示原名，只有内部键不同。旧前端会直接显示 `id_2`，可以接受。

## 7. 依据

- 主流产品对比与截图：[调研报告](../reports/2026-12-07-datastudio-table-actions-research.md)。
- 复制为 INSERT 的表名处理：Codex 调研 `~/.agents/handoffs/2026-12-07-codex-copy-as-insert-research/`（仓库外）。以下三条已按当前源码核对：
  - Beekeeper Studio：解析 SQL 取第一张表，取不到时用 `mytable`。
  - HeidiSQL：取不到时用 `UnknownTable`。
  - DBeaver：导出 SQL 时默认表名为 `export`，可以在「Target table name」里修改。
- 用户决定（2026-12-07）：
  - 不做导出开关。
  - 不做目录树右键。
  - 复制为 INSERT：只有未改动的表标签默认查询用真实表名，其余用占位名；不在后端解析 SQL。
  - 复制后只提示「已复制」，不预览内容。
  - 其余按调研报告的建议。
