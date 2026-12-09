# Data Studio 结果区：长字段查看、复制为与导出 — 执行计划

- 日期：2026-12-07
- 设计：[2026-12-07-datastudio-result-grid-actions-design.md](../design/2026-12-07-datastudio-result-grid-actions-design.md)
- 原型：<https://claude.ai/artifact/VPtNRvfSLRFHLZwn85K4tz>
- 交付方式：每个任务一个 PR，CI 通过后单独合入 `main`。任务 1、2 是后端，任务 3–5 是前端，可以在 1、2 合入后并行。

## 任务 1：查询结果元数据与同名列修复（后端）

- **改动**：
  - `DataQueryService.executeStatement`：
    - 列键唯一化，重复的列依次加 `_2`、`_3` 后缀。
    - 新增 `columnMeta`（`key`、`label`、`typeName`）。
    - 字符串值超过 64 KiB 时截断，并写入 `truncatedCells`。
  - `SqlQueryResultSet`：新增上述字段。
- **不改**：MCP 路径的 `BoundedJdbcRows`。
- **测试**：在 `DataQueryServiceTest` 或新的单元测试里覆盖：
  - 同名列不再互相覆盖。
  - `columnMeta` 的顺序和 `label` 正确。
  - 64 KiB 边界：恰好 64 KiB 时不截断，多 1 字节时截断。
  - 多字节中文不会被截在半个字符上。
- **验证**：`backend/mvnw -f backend/pom.xml -o -pl core -am test -Dtest=DataQueryServiceTest*`，然后跑完整的 core 测试。

## 任务 2：导出接口（后端）

- **改动**：
  - `POST /v1/data-query/export`：
    - `ROWS` 模式：最多 5000 行，请求体最大 32 MiB。
    - `RERUN` 模式：只允许单条只读语句，用调用者自己的登录执行，最多 10000 行，超出时返回 `X-ODW-Export-Truncated`。
  - 文件格式：
    - CSV：搬过来现有的公式注入防护规则。
    - XLSX：用 `SXSSFWorkbook` 写入，单格最多 32,767 字符，截断时返回 `X-ODW-Export-Cell-Truncated`。
    - SQL：标识符用方言的 `quoteIdentifier`，字面量规则见设计 4.3。
  - 注（2026-12-08 用户决定）：不为导出单独建审计表（不新增迁移），平台级操作审计另行统一设计并记入 `docs/TODO.md`。
- **测试**：
  - 渲染器单元测试，三种格式都测。转义样例与任务 3 的前端测试共用一份：单引号、反斜杠、NULL、数字、JSON、中文、公式前缀。
  - `RERUN` 模式下拒绝写语句和多条语句。
  - 超过 1 万行时返回截断标记；`ROWS` 模式超过 5000 行或请求体超过 32 MiB 时拒绝。
- **验证**：定向测试，加上 core、api 两个模块的完整测试。

## 任务 3：网格选区、显示规则、右键与复制为（前端）

- **改动**：
  - `DataStudioResultGrid.vue`：
    - 单元格显示：`NULL`、↵、截断标记、悬浮的复制和展开按钮。
    - 选区：单元格、矩形、整行、整列。
    - 右键菜单。
    - 快捷键只绑在网格容器上。
  - 新增 `resultCopy.js`。
  - `useQueryExecution.js`：执行时记录本次 SQL 是否等于表标签的默认查询，用来决定 INSERT 的目标表名。
  - 结果栏加选区计数。
- **测试**（Vitest）：
  - `resultCopy.spec.js`：
    - 各种格式的输出。
    - MySQL/Doris 与 PostgreSQL 的引号和转义差异。
    - 列名重复时拒绝。
    - 超过 2000 行时拒绝。
  - 网格组件测试：选区计算、右键菜单项、表标签和自定义查询的目标表名。
- **验证**：先 `nvm use`，再跑定向测试，最后跑 `npm --prefix frontend run test` 和 `run build`。

## 任务 4：值查看器（前端）

- **改动**：
  - 新增 `DataStudioValueViewer.vue`：单元格和整行两个标签，可以翻行、格式化 JSON、切换自动换行、复制，`NULL` 和空字符串分别标出，有截断提示。
  - 在 `DataStudioResultPanel.vue` 里挂载，并加上开关按钮。
- **测试**：
  - 组件测试：双击打开查看器；跟随选区切换；整行视图里点字段跳到单元格；JSON 格式化失败时显示原文。
- **验证**：同任务 3。

## 任务 5：导出对话框（前端）

- **改动**：
  - 新增 `DataStudioExportDialog.vue`。
  - 工具栏的「导出 CSV」图标换成「导出」按钮。
  - 删除 `csvExport.js` 和前端的 `exportResult`。
- **测试**：
  - 组件测试：三种范围对应正确的请求体；SQL 格式下目标表名为空时拦住；没有选区时「选中区域」置灰；截断提示。
- **验证**：同任务 3。

## 任务 6：上线模拟验收

- **状态**：已完成（2026-12-08，[验收报告](../reports/2026-12-08-datastudio-result-grid-verification.md)；Excel 原生客户端打开 CSV 以 BOM 核验替代，用户接受）。

按验收约定：用 Docker Compose 部署，从当前发布版本升级，只在门户里操作。

- **数据源**：Doris、MySQL、PostgreSQL 各一个，用非管理员的普通用户操作。
- **检查项**：
  - 长 JSON 和多行文本能在查看器里看全，也能完整复制。
  - 超过 64 KiB 的值显示截断标记；选「重新查询全量」导出时，文件里是完整值。
  - JOIN 结果里的同名列，两列的值都正确。
  - 复制为 INSERT 的语句粘贴回去能直接执行：
    - 表标签用真实表名。
    - 自定义查询的语句带「请把 target_table 换成实际表名」注释，替换后能执行。
    - 值里带单引号、反斜杠、NULL、中文时都正确。
  - 三种格式、三种范围的导出文件都能打开。Excel 打开 CSV 不乱码。
- **失败场景**：
  - 导出没有权限的表时，返回脱敏后的错误。
  - `RERUN` 模式提交写语句时被拒绝。
  - 超过 1 万行时只导出 1 万行，并有提示。
- **回滚演练**：回到旧版本镜像，确认查询功能正常（本次无数据库结构变更）。
- **报告**：写到 `docs/reports/`，截图放在报告目录下。

## 上线与回滚

- **上线**：随常规版本发布，没有开关，无数据库迁移。
- **回滚**：回退前端和后端镜像即可。旧前端会把重复的列显示成 `id_2`，可以接受。
