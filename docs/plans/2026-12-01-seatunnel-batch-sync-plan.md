# SeaTunnel 批同步实施计划

日期：2026-12-01。对应[批同步设计](../design/2026-11-30-seatunnel-batch-sync-design.md)，编码前实测见[报告](../reports/2026-12-01-seatunnel-batch-sync-precode-checks.md)。草稿由 Codex 起草（代码行号按合并 PR #527 后的 `main` 核对），Claude 抽查后定稿。当前基线 Flyway 版本为 **V61**，任务 2 携带增量迁移 **V62**（`dolphin_config`），任务 3 携带增量迁移 **V63**（`data_task.sync_config_json`），任务 9a 已落地 **V64**（删除四个旧 DataX 列并将 `data_task.task_sql` 放宽为可空）及隔离 MySQL 8 迁移验证。涉及门户后端、Vue 前端、Java MCP 与 `odw-skills`，以及 Dolphin Worker。DataAgent 独立仓库无需修改。

## 设计与现有代码的差异

以下差异已写入设计（2026-12-01 第四次修订）。第 1、2 条是部署链路的现有问题，由任务 0 先行修复。

1. **发布记录与实际下发的版本可能在免审批路径上就不一致。** §4.8 将差异归因于审批。`resolvePublishVersionId` 接受调用者传入的 `versionId`，而 `performDeploy` 始终读取当前任务表。批同步的比对基线必须来自实际下发的载荷。`backend/core/src/main/java/com/onedata/portal/service/WorkflowPublishService.java:585`、`:1659`。
2. **部署选定的 Dolphin 配置还没有贯穿任务载荷构造。** `deploy` 先解析绑定配置，随后调用会再次解析默认配置的 `buildTaskDefinition`，而最终构造器从传入配置取 `workerGroup`。批同步任务的 Worker Group 和 Environment 必须来自同一目标配置。`backend/core/src/main/java/com/onedata/portal/service/WorkflowDeployService.java:60`、`:176`，`backend/core/src/main/java/com/onedata/portal/service/DolphinSchedulerService.java:1630`、`:1854`。
3. **Environment 列表可直接服务已保存配置。** 现有 GET 只接受可选的 `dolphinConfigId`，省略时查默认配置。新建表单只有尚未保存的 URL 和令牌。先创建配置，再从该配置加载并选择 Environment。`backend/api/src/main/java/com/onedata/portal/controller/DolphinMetaController.java:45`，`frontend/src/views/settings/DolphinConfig.vue:204`。
4. **非 SQL 节点仍参与定义和关系漂移检查。** §4.7 所说的跳过只适用于 SQL 推断。`checkWorkflow` 仍会对所有任务检查定义漂移，因此批同步保存后必须通过现有路径刷新定义和 DAG。`backend/core/src/main/java/com/onedata/portal/service/lineage/TaskLineageConsistencyChecker.java:157`、`:171`。
5. **运行态同步目前是内部服务。** `WorkflowRuntimeSyncService` 没有 REST 或 MCP 入口，其本地工作流查找也只按项目编码和工作流编码。批同步在该服务内验证，匹配时增加目标 Dolphin 配置约束。门户端到端测试走发布、执行、补数和现有导入入口。`backend/core/src/main/java/com/onedata/portal/service/RuntimeBindingLock.java:21`，`backend/core/src/main/java/com/onedata/portal/service/WorkflowRuntimeSyncService.java:409`、`:1145`。
6. **REST 和 MCP 使用不同的请求包装。** REST 写入直接绑定 `DataTask`，MCP 经 `TaskDefinitionRequest.task` 映射实体。现有 MCP 创建 schema 强制传入两侧血缘，批同步由定义推导血缘时需要同步调整这条约束。`backend/api/src/main/java/com/onedata/portal/controller/DataTaskController.java:78`、`:128`，`backend/core/src/main/java/com/onedata/portal/service/DataTaskService.java:1585`，`backend/mcp-server/src/main/resources/mcp/tools.json:806`。
7. **§5 的 DataX 清单漏了三处活跃引用。** 表单模型仍会序列化四个旧字段，业务知识技能还有机器可读本体，元数据采集手册仍把数据集成描述为 DataX。`frontend/src/components/taskEditForm.js:32`、`:64`，`odw-skills/opendataworks-business-knowledge/assets/ontology.json:471`、`:1510`，`docs/handbook/features/metadata-collection.md:3`。

## 实施顺序

每项由 Neon 在独立分支或依赖分支上实现，Codex 评审，Claude 核对并合并。任务 0 先行。任务 1、2 可并行。任务 3 依赖任务 1。任务 4、5、6、7 可在任务 3 的模型和请求契约确定后并行开发，其中任务 4 的部署部分依赖任务 2，任务 5 的发布快照部分依赖任务 4 的实际下发载荷，任务 7 的 MCP 回归依赖任务 3 的保存入口。任务 8 开放 Doris 覆盖写（实测已通过）。任务 9 收口迁移并完成全链路验证。

这些是同一发行版本内的审阅单元。各任务按依赖顺序逐个通过 PR 合并到 `main`（不设集成分支），每次合并保持 `main` 可启动且 CI 对应当前 PR head；V62–V64 与 DataX 移除均已就位，待任务 9b 统一做真实环境部署验收。下文新文件均标为「新增」，命令从仓库根目录执行。每个前端验证 shell 先执行：

```sh
export NVM_DIR="$HOME/.nvm" && [ -s "$NVM_DIR/nvm.sh" ] && . "$NVM_DIR/nvm.sh" && nvm use
```

### 任务 0 · 部署链路修复（前置，独立 PR）

**目标与依赖**  
修掉上面第 1、2 条，批同步的任务 4、5 基于修好的链路实现。不依赖其他任务，已交给 Neon（`~/.agents/handoffs/2026-12-01-neon-deploy-target-config-fix/`，仓库外）。

**改动**

- 部署一律下发当前定义，版本就是自动保存的那个；请求带了不同的 `versionId` 直接拒绝，提示先回滚（用户 2026-12-01 确认没有直接调 REST 部署接口并传 `versionId` 的调用方）。上线、下线不变。`WorkflowPublishService.java:163`、`:585`。
- 整次部署用同一个已确定的 Dolphin 配置构造任务定义（`buildTaskDefinitionAtTarget`），并排查部署链路里其他取默认配置的调用。`WorkflowDeployService.java:60`、`:176`，`DolphinSchedulerService.java:1628`。

**验证**  
绑定非默认 Dolphin 配置的工作流部署时，任务定义用的是该配置；带不同 `versionId` 的部署被拒绝且不调用 Dolphin。跑完整个 core 模块测试。

### 任务 1 · 数据源字段与能力

**目标与依赖**  
让三个内置适配器通过现有数据源描述符声明批同步能力。可与任务 2 并行。

**改动**

- 在 `backend/core/src/main/java/com/onedata/portal/service/datasource/core/DatasourceCapabilities.java:11` 登记 `batchSync`，默认不支持。在 `service/datasource/adapters/doris/DorisAdapter.java:20`、`service/datasource/adapters/mysql/MysqlAdapter.java:17`、`service/datasource/adapters/postgresql/PostgresqlAdapter.java:37` 声明支持，并用 `service/datasource/adapters/Descriptors.java:53` 的扩展字段入口声明可选 `syncUsername`。本条其余 Java 路径均相对于 `backend/core/src/main/java/com/onedata/portal/`。
- Doris 额外声明 `feHttpPort`，缺省值 8030，校验显式值为 1–65535 的整数。`fePort` 保持原来的查询连接用途。复用 `backend/core/src/main/java/com/onedata/portal/service/datasource/core/DatasourceAdapterRegistry.java:89` 的选项校验和 `backend/core/src/main/java/com/onedata/portal/entity/DorisCluster.java:48` 的 `connectionOptions` 持久化及可见字段过滤。现有数据源允许账号留空，选择和保存同步任务时要求两端都有 `syncUsername`。

**验证**  
扩充现有 `DorisClusterServiceTest`，覆盖三个内置描述符、未知适配器默认能力、可选账号、端口边界及读写回传。扩充 `DatasourceConnectionOptionsIntegrationTest`，用隔离 MySQL 验证存储与响应脱敏，随任务 9 执行。

```sh
backend/mvnw -f backend/pom.xml -o -pl core -am test -Dtest=DorisClusterServiceTest -Dsurefire.failIfNoSpecifiedTests=false
```

### 任务 2 · Dolphin 配置与 Environment

**目标与依赖**  
持久化每个 Dolphin 配置的 SeaTunnel Environment，向发布代码提供明确的目标配置。可与任务 1 并行，本任务自带增量迁移 V62，真实库迁移验证在任务 9 执行。

**改动**

- 新增 `backend/app/src/main/resources/db/migration/V62__dolphin_config_seatunnel_environment.sql`，在 `dolphin_config` 增加可空列 `seatunnel_environment_code BIGINT NULL`。
- 在 `backend/core/src/main/java/com/onedata/portal/entity/DolphinConfig.java:31` 增加可空 `Long seatunnelEnvironmentCode`。在 `backend/core/src/main/java/com/onedata/portal/service/DolphinConfigService.java:87`、`:101`、`:162` 处理新增、读取和更新。已有客户端省略字段时保留旧值，显式 `null` 时清除。区分字段是否提交，并显式写入清空值，避免 `updateById` 跳过 `null`。
- 复用 `backend/api/src/main/java/com/onedata/portal/controller/DolphinConfigController.java:34` 的配置读写接口与 `backend/api/src/main/java/com/onedata/portal/controller/DolphinMetaController.java:45` 的选项接口。按配置 ID 加载列表。为长整型编码做无损往返测试，若编码超出 JavaScript 安全整数范围，在该字段的 API 边界使用十进制字符串，并回归既有调度 Environment 选择器。

**验证**  
扩充 `DolphinConfigServiceTest`，新增 `backend/api/src/test/java/com/onedata/portal/controller/DolphinConfigControllerTest.java`，覆盖双环境、字段省略与清空、正数编码无损往返、令牌省略时沿用原值。

```sh
backend/mvnw -f backend/pom.xml -o -pl api -am test -Dtest=DolphinConfigServiceTest,DolphinConfigControllerTest -Dsurefire.failIfNoSpecifiedTests=false
```

### 任务 3 · 同步定义、名称解析、保存与血缘

**目标与依赖**  
表单和代码视图使用同一模型。通过 REST 或 MCP 保存后，任务定义、表级血缘和工作流定义在同一事务中一致。依赖任务 1。

**改动**

- 新增 `backend/app/src/main/resources/db/migration/V63__data_task_sync_config.sql`，在 `data_task` 增加可空列 `sync_config_json TEXT NULL`（仅增量加列，四个旧 DataX 列已由任务 9a 的 V64 删除）。
- 新增 `backend/core/src/main/java/com/onedata/portal/dto/task/BatchSyncConfig.java` 和 `backend/core/src/main/java/com/onedata/portal/service/BatchSyncConfigService.java`。对外模型为 `source`、`target`、`columns`、`settings`，使用数据源名称和两段表名。对内规范 JSON 使用源、目标的 `data_table.id`，并保存过滤、模式、映射与设置。接在 `backend/core/src/main/java/com/onedata/portal/entity/DataTask.java:26`、`:34`，将 `sync_config_json` 设为内部存储字段，对外提供 `task.syncConfig` 对象。REST 和 MCP 以 JSON 对象接收。YAML 解析在任务 6 完成。
- 在 `backend/core/src/main/java/com/onedata/portal/service/DorisClusterService.java:57` 所在的名称查找路径增加能检测歧义的解析，现有 `LIMIT 1` 方法不能用于同步定义。使用 `backend/core/src/main/java/com/onedata/portal/entity/DataTable.java:18`、`:41`、`:47` 和 `backend/core/src/main/java/com/onedata/portal/service/DataTableService.java:231`、`:461` 的数据源归属、表模型和物理位置。按 `clusterId` 匹配物理表，排除未采集、已废弃或删除的记录。PostgreSQL 的数据源连接数据库与表的 schema 分开处理。详情按存储 ID 反查当前名称，验证改名后仍指向同一张表。
- 保存时校验四个允许的引擎方向、同步账号、表和列归属、显式映射或同名列交集，及并行度和批大小为正整数。覆盖写要求切片列在源和目标同名映射中。Upsert 要求非空且无重复的目标主键列表，键必须在映射中。Doris `append` 只接受采集模型为 `UNIQUE` 的表，Doris `overwrite` 接受 `UNIQUE` 与 `DUPLICATE` 模型表（`DUPLICATE` 表仅允许 `overwrite`，`AGGREGATE` 及未知模型拒绝），Doris `upsert` 拒绝（Doris 覆盖写已在任务 8 开放）。按 2026-12-07 的用户决定，`source.where` 去除首尾空白后透传，由同步账号在源端执行。后端拒绝 Doris 源过滤条件中的双引号及 `${ODW_...}` 保留参数引用。
- 接到 `backend/api/src/main/java/com/onedata/portal/controller/DataTaskController.java:72`、`:78`、`:91`，以及 `backend/core/src/main/java/com/onedata/portal/dto/TaskDefinitionRequest.java:18` 和 `backend/core/src/main/java/com/onedata/portal/service/DataTaskService.java:1523`。创建、详情和更新返回名称对象，持久化 JSON 及内部表 ID 不出现在 `syncConfig` 响应中。部分更新省略 `syncConfig` 时读既有定义，有效节点类型按请求和旧值合并。MCP 写入口要经过 Spring 事务代理，避免内部自调用令任务和血缘分开提交。
- 在 `backend/core/src/main/java/com/onedata/portal/service/DataTaskService.java:201`、`:281`、`:1318` 先得到校验后的定义，再用现有 `replaceTaskLineage` 写源表 `read`、目标表 `write`。若调用者提供与定义冲突的血缘 ID，写入前返回错误。修改定义即使省略血缘数组也更新关系，随后刷新工作流。使用 `backend/core/src/main/java/com/onedata/portal/service/lineage/TaskLineageWriteService.java:53` 和 `backend/core/src/main/java/com/onedata/portal/service/WorkflowDefinitionAssembler.java:894` 的现有入口。保存或更新含批同步节点的工作流时，在 `backend/core/src/main/java/com/onedata/portal/service/WorkflowCommandService.java:75`、`:118` 接入 `ODW_` 参数名校验，任务保存检查可用的工作流全局参数。§4.3 示例作为测试输入时，`overwrite` 的映射须包含 `biz_date`，`primaryKeys` 只用于 `upsert`。
- 移除实体里的四个 DataX 字段和 `DataTaskService.java:419`、`:433`、`:442`、`:536`、`:732` 的 DataX 专用解析、载荷和发布校验。保留 SQL 仍使用的 `datasourceName`、`datasourceType` 及目录查找。更新 `DataTaskServiceValidationTest.java:139`、`DataTaskServiceWorkflowMetadataTest.java:367` 的旧用例。

**验证**  
新增 `backend/core/src/test/java/com/onedata/portal/service/BatchSyncConfigServiceTest.java`，逐条覆盖 §4.4 的拒绝用例及名称与 ID 往返。扩充 `DataTaskServiceWorkflowMetadataTest`，校验批同步血缘替换、部分更新、冲突请求零写入、工作流刷新和既有 SQL 行为。部署成环案例由任务 4 验证。

```sh
backend/mvnw -f backend/pom.xml -o -pl core -am test -Dtest=BatchSyncConfigServiceTest,DataTaskServiceValidationTest,DataTaskServiceWorkflowMetadataTest,TaskLineageWriteServiceTest,TaskLineageConsistencyCheckerTest -Dsurefire.failIfNoSpecifiedTests=false
```

### 任务 4 · HOCON 渲染、发布预检与部署

**目标与依赖**  
把校验后的定义翻译成 Dolphin 原生 `SEATUNNEL` 任务。渲染依赖任务 3，Environment 接入依赖任务 2。

**改动**

- 新增 `backend/core/src/main/java/com/onedata/portal/service/SeaTunnelConfigRenderer.java`，按源、目标引擎分派，预检和部署共用。MySQL 与 PostgreSQL 源用 Jdbc `query` 选择映射列与过滤条件，按方言引用标识符。Doris 源用 `doris.read.field` 和 `doris.filter.query`。列名有变更时插入 `FieldMapper`，保留映射顺序。两端账号只取 `syncUsername`，密码固定生成不带引号的 `${ODW_DS_<clusterId>_SYNC_PWD}`。SQL 标识符和 HOCON 字符串分别处理转义。渲染时，`source.where` 中的调度参数引用仅允许 `${biz_date}`。 [Jdbc Source 2.3.13](https://seatunnel.apache.org/docs/2.3.13/connectors/source/Jdbc/) · [Doris Source 2.3.13](https://seatunnel.apache.org/docs/2.3.13/connectors/source/Doris/) · [FieldMapper 2.3.13](https://seatunnel.apache.org/docs/2.3.13/transforms/field-mapper/)
- Doris Sink 输出 `fenodes`、`query-port`、`sink.label-prefix`、禁用 2PC 和 JSON Stream Load 配置。Jdbc Sink 输出 `generate_sink_sql = true`，显式设置 `enable_upsert`，并按模式发送 `primary_keys`。MySQL URL 加 `rewriteBatchedStatements=true`、不加 `serverTimezone`（实测不一致时静默偏移），PG URL 用连接数据库，`table` 使用 `schema.table`。两类 Sink 显式设置 `ERROR_WHEN_SCHEMA_NOT_EXIST`。非覆盖写使用 `APPEND_DATA`。Jdbc 与 Doris Sink `overwrite` 均使用 `CUSTOM_PROCESSING`，由同一切片列和 `${biz_date}` 同时生成源过滤与目标删除，与 `where` 合并时保留括号。并行度写入 `env.parallelism`，批大小分别写入 Jdbc 的 `batch_size` 和 Doris Sink 的 `doris.batch.size`。 [Jdbc Sink 2.3.13](https://seatunnel.apache.org/docs/2.3.13/connectors/sink/Jdbc/) · [Doris Sink 2.3.13](https://seatunnel.apache.org/docs/2.3.13/connectors/sink/Doris/)
- 在 `backend/core/src/main/java/com/onedata/portal/service/WorkflowPublishService.java:216`、`:315` 接预检，在 `backend/core/src/main/java/com/onedata/portal/service/WorkflowDeployService.java:53`、`:149`、`:176` 接部署。按本次选定的 Dolphin 配置读取 Environment，调用接收目标配置的任务构造器。发布前复核表、账号、模式、任务本地参数及全局参数。覆盖写缺 `biz_date` 时给出任务和工作流参数位置，缺 Environment 时指出应配置的 Dolphin 环境。批同步检查失败在已有 DAG 下线或远端定义写入前返回。
- 在 `backend/core/src/main/java/com/onedata/portal/service/DolphinSchedulerService.java:1822`、`:1856`、`:1870` 生成 `{localParams: [], resourceList: [], startupScript: "seatunnel.sh", useCustom: true, rawScript, deployMode: "local", others: ""}`。仅 `SEATUNNEL` 使用 `seatunnelEnvironmentCode`，其他节点仍用 `-1`，定时调度继续用其自己的 `scheduleEnvironmentCode`。删除 DataX 专用 overload、`buildDataxParams`、映射辅助函数和 `DolphinSchedulerDataxParamsTest.java`。
- 继续使用 `WorkflowDeployService.java:417`、`:520` 的边推导和环检测。向任务 5 返回按 taskCode 索引的实际下发批同步载荷。发布后直接使用这份载荷建立基线。

**验证**  
新增 `backend/core/src/test/java/com/onedata/portal/service/SeaTunnelConfigRendererTest.java`，覆盖四个方向与允许的模式、同名与改名映射、PG 非 `public` schema、转义、同一切片列、无明文密码及两个 Sink 的默认值。扩充 `WorkflowDeployServiceTest`、`WorkflowPublishServiceTest`、`DolphinSchedulerServiceTest`，断言目标配置、载荷和阻断点，并用同一业务表回写构成环，确认远端没有收到变更。

```sh
backend/mvnw -f backend/pom.xml -o -pl core -am test -Dtest=SeaTunnelConfigRendererTest,WorkflowDeployServiceTest,WorkflowPublishServiceTest,DolphinSchedulerServiceTest -Dsurefire.failIfNoSpecifiedTests=false
```

### 任务 5 · 版本快照、差异、运行态同步与导入

**目标与依赖**  
用实际发布版本对账，支持定义回滚和未发布编辑。依赖任务 3 的规范 JSON 及任务 4 的实际载荷。解析器和单元测试可先行。

**改动**

- 在 `backend/core/src/main/java/com/onedata/portal/service/WorkflowDefinitionAssembler.java:565`、`:648`、`:658`、`:808` 将规范 `syncConfig` 写入平台任务快照，并将实际 `taskParams` 和任务级 `environmentCode` 写入发布快照。接 `backend/core/src/main/java/com/onedata/portal/service/WorkflowPublishService.java:1659` 和 `backend/core/src/main/java/com/onedata/portal/service/WorkflowVersionService.java:34` 的快照持久化。成功后发布记录与 `lastPublishedVersionId` 指向实际载荷对应版本。若已有发布版本的载荷因配置变化而不同，生成新版本，保留历史快照。失败时保留上次成功基线。免审批发布仍部署当前定义，显式历史 `versionId` 不能把新载荷写入历史版本。审批机制的其余缺口沿用 `docs/TODO.md:39`。
- 在 `backend/core/src/main/java/com/onedata/portal/service/WorkflowVersionOperationService.java:230`、`:267`、`:634` 恢复和比较 `syncConfig`，回滚时由任务保存链路恢复读写血缘。历史 `rawScript` 用于比较和审计，重新发布时按当前连接配置从恢复后的定义渲染。旧 SQL 快照仍可比较和回滚。
- 在 `backend/core/src/main/java/com/onedata/portal/dto/workflow/runtime/RuntimeTaskDefinition.java:23` 和 `backend/core/src/main/java/com/onedata/portal/service/DolphinRuntimeDefinitionService.java:768` 保留任务级 Environment 和完整 `taskParams`，接受 Dolphin 返回 JSON 对象或 JSON 字符串。`backend/core/src/main/java/com/onedata/portal/service/WorkflowRuntimeDiffService.java:91`、`:310` 对 `rawScript`、`useCustom`、`startupScript`、`deployMode`、`environmentCode` 作稳定比较。比较真实内容，响应和日志只给出安全的字段差异摘要，防止手工编辑写入的明文经门户扩散。
- 在 `backend/core/src/main/java/com/onedata/portal/service/WorkflowRuntimeSyncService.java:266`、`:409`、`:437`、`:473`、`:560`、`:893`、`:1145`，按目标配置、项目、工作流和 taskCode 找到平台任务及已发布版本。对批同步识别参数变化、节点被删除或换型、未知 taskCode 和基线缺失。已匹配且一致时沿用任务绑定和已发布血缘参与运行态边比对，执行同步时跳过该批同步任务的创建、更新和血缘写入。平台有未发布定义时保留其任务、血缘和待发布差异。`frontend/src/views/workflows/WorkflowList.vue:878` 和现有发布预检视图需验证状态可见，避免只按 `publishStatus=published` 掩盖新草稿。
- 在 `backend/core/src/main/java/com/onedata/portal/service/WorkflowDefinitionLifecycleService.java:566` 保持新建式导入的 SQL 限制。JSON 文件和 Dolphin 选择导入遇到批同步时均报告具体节点，预检及直接提交都拒绝，无 HOCON 反解析。

**验证**  
扩充现有的导出解析、差异、预览同步、快照回滚、导入测试，覆盖参数逐项变更、跨环境重号、未知节点、仅平台有修改、同步前后任务与血缘一致、两次发布基线隔离及旧 SQL 快照。另在现有 `backend/app/src/test/java/com/onedata/portal/service/WorkflowRuntimeSyncRealIntegrationTest.java:104` 新增 `shouldComparePublishedSeaTunnelWithoutOverwritingDraft`，在任务 9 的真实环境执行。

```sh
backend/mvnw -f backend/pom.xml -o -pl core -am test -Dtest=DolphinExportDefinitionParserTest,WorkflowRuntimeDiffServiceTest,WorkflowRuntimeSyncServicePreviewTest,WorkflowVersionOperationServiceTest,WorkflowDefinitionLifecycleServiceTest,WorkflowPublishServiceTest -Dsurefire.failIfNoSpecifiedTests=false
```

### 任务 6 · 前端配置、任务编辑与数据集成

**目标与依赖**  
工作流任务抽屉和数据集成页都能创建、编辑和回显批同步。按任务 1–3 的接口契约开发，可与任务 4、5 并行。

**改动**

- 在 `frontend/src/components/TaskEditDrawer.vue:78`、`:220`、`:501`、`:869`、`:1037`、`:1103`、`:1159`，以及 `frontend/src/components/taskEditForm.js:14`、`:64` 替换 DataX 的选项、表单、校验、提交和重置逻辑。表单按门户数据源的 `batchSync` 与 `syncUsername` 过滤，两端按 `clusterId` 搜索已采集表，加载表详情、列和 Doris 表模型。复用 `frontend/src/api/doris.js:13`、`frontend/src/api/table.js:41`、`:72`。SQL 分支继续使用现在的 Dolphin 数据源目录。批同步的血缘从定义展示，保存时提交 `task.syncConfig`。
- 复用 `frontend/src/components/TextCodeEditor.vue:12` 的 CodeMirror 组件。新增 `frontend/src/components/batchSyncDefinition.js` 实现 YAML 输出和 YAML/JSON 解析，按需在 `frontend/package.json:22` 和 `frontend/package-lock.json` 声明解析依赖。表单和代码视图共用对象，编辑文本只在解析通过时更新对象。语法错误显示行列，保留编辑文本并阻止切换或提交。保存后从服务端读回名称模型，覆盖 YAML 注释不保留、非法结构、重复键与两个视图的往返。
- 在 `frontend/src/views/settings/DataSourceManagement.vue:109`、`:294`、`:312` 复用描述符驱动控件，补 Doris HTTP 端口限制、同步用户名和可复制的 `export ODW_DS_<clusterId>_SYNC_PWD=...` 模板。已有数据源使用保存后的 ID，模板只含占位符。在 `frontend/src/views/settings/DolphinConfig.vue:94`、`:145`、`:211`、`:229` 加 SeaTunnel Environment 下拉框，使用 `frontend/src/api/task.js:85` 并传当前配置 ID。创建配置后可选择，编辑时回显并允许清空。
- `frontend/src/views/integration/DataIntegration.vue:1` 按 `SEATUNNEL` 过滤。`frontend/src/views/tasks/TaskTable.vue:356`、`:436` 复用任务表，在数据集成点击新建时把 `SEATUNNEL` 带入抽屉。通用任务列表保留原有默认行为。

**验证**  
新增 `frontend/src/components/__tests__/batchSyncDefinition.spec.js`、`frontend/src/components/__tests__/taskEditDrawerBatchSync.spec.js`、`frontend/src/views/settings/__tests__/DolphinConfig.spec.js`、`frontend/src/views/integration/__tests__/DataIntegration.spec.js`。扩充 `DataSourceManagement.spec.js` 和 `taskEditForm.spec.js`。覆盖 YAML 与 JSON 对象相等、两种视图切换和提交、错误位置、源切换时防止旧请求回填、Environment 绑定及数据集成默认节点类型。

```sh
npm --prefix frontend run test -- src/components/__tests__/batchSyncDefinition.spec.js src/components/__tests__/taskEditDrawerBatchSync.spec.js src/components/__tests__/taskEditForm.spec.js src/components/__tests__/taskEditDrawerQueryTarget.spec.js src/views/settings/__tests__/DolphinConfig.spec.js src/views/settings/__tests__/DataSourceManagement.spec.js src/views/integration/__tests__/DataIntegration.spec.js
```

### 任务 7 · MCP、技能、演示 SQL 与部署文档

**目标与依赖**  
公开工具、技能和运维文档与新契约一致。依赖任务 3 的契约。文档可与任务 4–6 并行，Doris 覆盖写的文案和用例已在任务 8 同步更新。

**改动**

- 在 `backend/mcp-server/src/main/resources/mcp/tools.json:700`、`:815` 的 `odw_create_task`、`odw_update_task` 内删除四个 DataX 字段，增加内联 `task.syncConfig` 对象及嵌套约束。SQL 创建继续要求显式输入和输出数组。`SEATUNNEL` 创建要求 `syncConfig`，允许省略由服务推导的血缘。验证 `backend/mcp-server/src/main/java/com/onedata/portal/mcp/McpToolSchemaRegistry.java:42` 确实执行条件约束。核对 `backend/mcp-server/src/main/java/com/onedata/portal/mcp/McpToolHandlers.java:118` 的写入、详情和列表映射。
- 更新 `odw-skills/opendataworks-data-dev/SKILL.md:39`、`reference/10-task-fields.md:3`、`reference/30-tool-recipes.md:43`，增加批同步的定义示例和血缘语义。更新 `odw-skills/opendataworks-business-knowledge/reference/30-ontology.md:35` 和 `assets/ontology.json:471`、`:1510`，将 DataX 旧列说明换成 `sync_config_json` 和表级血缘入口。
- 在 `scripts/setup-readme-demo.sql:427`、`:445`、`:469` 删除废弃的列名及每行对应值，保留 `:523` 起由 `table_task_relation` 建立的演示血缘。更新 `docs/handbook/features/metadata-collection.md:3`。历史 V7、DataX 设计及旧验证报告保留其历史记录，新计划链接现行设计。
- 用 SeaTunnel Worker 准备说明替换 `deploy/README.md:128`。记录已实测版本、Zeta local、连接器和 JDBC driver 位置、Worker `JAVA_HOME`、`SEATUNNEL_HOME` 与 `TZ`（与 Doris `time_zone` 一致；PG `TIMESTAMPTZ` 按它转成本地时间）、FE HTTP/查询及 BE 网络、运行用户拥有且权限为 `0600` 的 `/etc/odw-sync-secrets.env`。说明 Worker 文件轮换、目标表预建及权限、Dolphin 手工启动禁止传入 `ODW_` 参数、业务日期来源、覆盖失败后的分区恢复和同表同日避免并发。部署与回退步骤沿用下文。

**验证**  
扩充 `backend/mcp-server/src/test/java/com/onedata/portal/mcp/McpContractTest.java` 和 `odw-skills/tests/test_mcp_contract.py`。校验两个 schema、SQL 原有必填规则、批同步自动血缘、旧字段拒绝、文档示例及本体。核对文档相对链接、计划目录和命名。演示 SQL 在任务 9 的迁移后隔离库执行。

```sh
backend/mvnw -f backend/pom.xml -o -pl mcp-server -am test -Dtest=McpContractTest -Dsurefire.failIfNoSpecifiedTests=false
```

```sh
python -c 'import pytest, yaml'
python -m pytest -q odw-skills/tests/test_mcp_contract.py
```

Python 命令使用已激活的 Python ≥3.10 专用虚拟环境，依赖取自 `odw-skills/requirements.txt`。

### 任务 8 · Doris 目标覆盖写

**结论**  
编码前实测通过（[报告](../reports/2026-12-01-seatunnel-batch-sync-precode-checks.md) 检查 3）：Doris Sink `CUSTOM_PROCESSING` + `custom_sql` 先删后写，Duplicate Key 和 Unique Key 表都可以；删除后写入失败时当天为空、其他日期完好。因此 Doris 目标开放 `overwrite`，不再是待定开关。依赖任务 3、4。

**改动**

- 在任务 3 的 `BatchSyncConfigService.java` 开放 Doris `overwrite`，仍要求单切片列；Duplicate Key 表只允许 `overwrite`。
- 在任务 4 的 `SeaTunnelConfigRenderer.java` 把切片删除接到 Doris Sink 的 `CUSTOM_PROCESSING`。
- `frontend/src/components/TaskEditDrawer.vue:220` 对应的模式选择和切片控件对 Doris 目标开放覆盖写。
- `deploy/README.md` 写清删除和写入分开提交、写失败时当天可能为空，靠重试或重跑恢复，同表同日不要并发。

**验证**  
扩充 `BatchSyncConfigServiceTest`、`SeaTunnelConfigRendererTest`、`taskEditDrawerBatchSync.spec.js`。端到端在任务 9 复现同日两次无重复、其他日期不变。

```sh
backend/mvnw -f backend/pom.xml -o -pl core -am test -Dtest=BatchSyncConfigServiceTest,SeaTunnelConfigRendererTest -Dsurefire.failIfNoSpecifiedTests=false
npm --prefix frontend run test -- src/components/__tests__/taskEditDrawerBatchSync.spec.js
```

### 任务 9 · Flyway 迁移与全链路验收

**目标与依赖**  
让新版本能在空库和现有 V61 库启动，并在真实 Dolphin Worker 上跑通入仓、加工、出仓和补数。依赖任务 1–8 的集成结果。

**迁移与验证**

- `dolphin_config.seatunnel_environment_code` 已由任务 2 的 `V62__dolphin_config_seatunnel_environment.sql` 增量落地，`data_task.sync_config_json` 已由任务 3 的 `V63__data_task_sync_config.sql` 增量落地。任务 9a 已落地 `backend/app/src/main/resources/db/migration/V64__drop_data_task_datax_columns.sql`，在 `data_task` 删除 `target_datasource_name`、`source_table`、`target_table`、`column_mapping` 四个旧列，同时将 `task_sql` 放宽为 `TEXT NULL`（兼容无 SQL 的 `SEATUNNEL` 任务在 MySQL 8 严格模式下持久化）。基线见 `backend/app/src/main/resources/db/migration/V61__sys_user_identity.sql:1`、`V5__create_dolphin_config.sql:1`、`V7__add_datax_fields_to_data_task.sql:6` 和 `V1__init.sql:105`。Flyway 由应用启动配置加载。`backend/app/src/main/resources/application.yml:20`。
- 任务 9a 已落地 `backend/app/src/test/java/com/onedata/portal/service/SeaTunnelBatchSyncMigrationTest.java`，在隔离 MySQL 8 分别执行空库全量迁移及 V61 → V62 → V63 → V64 升级（未设置 `SPRING_DATASOURCE_*` 时通过 `Assumptions` 干净跳过，不影响 CI）。V61 测试库预置带旧列数据的 SQL 任务并验证任务、血缘和 Dolphin 配置保留，新列为 `NULL`，四个旧列消失。执行更新后的 `scripts/setup-readme-demo.sql`，再用 ORM 读写 SQL 和批同步任务。记录 `flyway_schema_history` 的 V62–V64 成功状态。测试使用隔离的 `SPRING_DATASOURCE_*`，为两个迁移场景准备独立 schema。

```sh
backend/mvnw -f backend/pom.xml -o -pl app -am test -Dtest=SeaTunnelBatchSyncMigrationTest,DatasourceConnectionOptionsIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false
```

**验收标准：模拟上线后的真实操作**（用户 2026-12-07 要求）

验收不以单测或直接调 API 代替，必须按上线后运维和使用者的实际步骤走一遍：

- **环境全部用 Docker Compose 部署。** 门户用 `deploy/docker-compose.prod.yml` 和 `scripts/start.sh`，按 `deploy/README.md` 的 `.env` 方式启动，镜像换成本次候选镜像。DolphinScheduler 3.2.2 与 SeaTunnel 2.3.13 也用 Compose 部署，Worker 内的 SeaTunnel、JDBC 驱动、同步账号密码变量文件和 `TZ` 严格按本次更新后的上线文档安装，不手工补步骤。源和目标的 MySQL、PostgreSQL、Doris 同样用 Compose。
- **走升级路径，不从空库开始。** 先用当前发行版（`v1.7.0`）镜像起门户，经门户建好数据源、Dolphin 配置和 SQL 工作流并运行一次。再按「上线与回退」第 1、2 步备份、切换候选镜像启动，确认 Flyway V62–V64 自动执行成功，旧 SQL 工作流照常编辑、发布、运行。
- **操作全部经门户完成。** 管理员配置同步账号和 Environment，开发者用表单和 YAML 两种方式建入仓、出仓任务，发布、上线、等定时触发、补两天数据、重跑一天、修改后重新发布、回滚版本。不直接改平台库，Dolphin API 只用于读取定义、实例和日志。
- **覆盖失败场景。** 目标表缺失、Worker 缺少密码变量、源表改名、覆盖写中途失败，确认门户或任务日志给出可读错误，其他日期数据不受影响，日志不含密码。
- **演练回退。** 按「上线与回退」第 3 步，用发版前备份和 `v1.7.0` 镜像恢复，确认旧版本门户和 SQL 工作流可用。
- **判定。** 各步结果与预期数据一致，报告附候选提交、镜像版本、操作步骤、实例 ID、行数和汇总值。任何一步做不了都写进报告和 `docs/TODO.md`，不算通过。

**本地端到端**

- 复用 `docs/reports/2026-11-30-seatunnel-batch-sync-demo/docker-compose.yml:7`、`docker-compose.pg.yml:7`、`init-mysql.sql`、`init-pg.sql` 的版本与样本。以其中 `run_demo.py:81`、`run_pg_demo.py:80` 为日志 API 参考，补齐翻页。新增同目录 `run_portal_smoke.py` 及 `docs/reports/2026-12-01-seatunnel-batch-sync-verification.md`。在验证报告写清隔离环境启动、门户地址、测试账号、数据源连接坐标和重跑方法。移除对固定本机容器名和地址的依赖，脚本用一次性账号并为 Worker 创建真实的环境文件。门户使用本次候选镜像，Compose 服务定义参考 `deploy/docker-compose.dev.yml:13`、`:41`、`:77`。
- 用门户表单创建 MySQL 工作流，用任务抽屉的 YAML 视图创建 PostgreSQL 非 `public` schema 工作流。两套都经门户完成数据源配置、元数据采集、任务创建、发布、上线、运行。走 `WorkflowController.java:161`、`:168`、`:193` 的正常路径，Dolphin API 仅用于读取定义、实例和日志，以及在运行态差异验证中制造受控编辑。
- 重现报告 V1–V6。检查 MySQL → Doris → MySQL 及 PG → Doris → PG 的 `SEATUNNEL → SQL → SEATUNNEL` DAG、当天行数、汇总值和修改源行后重跑的 Upsert 结果。单独补做 V3 的 Doris 列裁剪、过滤、改名和 Jdbc 先删后写。Doris 覆盖写已开放，覆盖写和重跑隔离在 Doris（Duplicate Key / Unique Key）与 JDBC 目标均验证。V6 收集所有成功、失败和重跑实例的全部 Task Log 页，只记录扫描结果和脱敏证据。
- 用 `biz_date = $[yyyy-MM-dd-1]` 跑两日补数，再重跑其中一日。校验每个实例按自身业务日期处理，其他日期行数和值保持稳定。补查 Doris 账号变量、MySQL/PG 时间列直读和时区、两类目标表缺失时失败且不建表。验证门户的血缘、版本对比、回滚和导入拒绝。运行态对账通过任务 5 的服务测试，分别核对门户未发布编辑和 Dolphin 手改。
- 复现脚本由门户实例和测试数据的实际结果决定退出码。报告附候选提交、镜像版本、任务实例 ID、源与目标行数、两天切片值和日志扫描范围。缺失的全流覆盖明确记录，并按仓库规则更新 `docs/TODO.md:112`。 [执行层实测报告](../reports/2026-11-30-seatunnel-batch-sync-demo.md)

执行时先按上文加载 Node。浏览器用仓库规定的 Playwright 虚拟环境。真实运行态服务测试使用隔离的 `SPRING_DATASOURCE_*`、`DS_BASE_URL`、`DS_TOKEN` 和 `DS_PROJECT_NAME`。

```sh
npm --prefix frontend run build
"$HOME/.agents/venvs/webapp-testing/bin/python" docs/reports/2026-11-30-seatunnel-batch-sync-demo/run_portal_smoke.py
backend/mvnw -f backend/pom.xml -o -pl app -am test '-Dtest=WorkflowRuntimeSyncRealIntegrationTest#shouldComparePublishedSeaTunnelWithoutOverwritingDraft' -Dsurefire.failIfNoSpecifiedTests=false
```

## 上线与回退

1. **上线前**。确认所有候选镜像来自同一通过 CI 的提交。在生产主库执行 `SELECT COUNT(*) FROM data_task WHERE dolphin_node_type = 'DATAX';`，结果必须为 `0`，包括软删记录。这项确认在启动新后端前完成。非零时先盘点并保全旧任务信息。冻结门户等写入者，保存可恢复的 V61 平台库备份及 Flyway 历史，保留旧镜像、站点配置和受影响的 Dolphin 工作流定义。在隔离库试恢复。使用覆盖写的目标表另备份受影响的业务日期切片。
2. **部署**。先在所有会接单的 Dolphin Worker 安装和配置 SeaTunnel、驱动、同步专用账号与变量文件，检查网络连通。以匹配版本启动门户后端和前端，核对 Flyway V62–V64 成功、普通 SQL 工作流读写正常，再配置同步用户名和实际 Environment，运行已验收的工作流。外部 Dinky 作业迁移留在现有运维待办。
3. **回退**。V64 的 `DROP COLUMN` 会丢失旧列数据，**Flyway 迁移不可逆**。执行前可以用旧镜像和原库恢复服务。执行后，先冻结写入并停用新批同步调度，确认在途 Worker 任务结束或已停止，再导出上线后的必要变更用于核对。用发版前的完整 V61 备份恢复独立数据库，连同原 Flyway 历史切回旧后端和前端。恢复受影响的 Dolphin 定义及上线状态，验证 SQL 工作流后恢复流量。迁移部分失败时同样按数据库恢复处理，不能靠改 Flyway 记录恢复已删除的数据。业务库独立恢复，已被覆盖写影响的日期按备份恢复或用已验证的作业重跑，核对后再开调度。
