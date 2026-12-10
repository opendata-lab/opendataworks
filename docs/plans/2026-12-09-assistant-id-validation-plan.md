# 智能助手 ID 保存时校验实施计划

关联设计：[智能助手 ID 保存时校验设计](../design/2026-12-09-assistant-id-validation-design.md)

## 1. 实施任务

1. **后端配置与 HTTP 客户端**
   - 新增 `backend/core/src/main/java/com/onedata/portal/config/DataAgentProperties.java`（前缀 `odw.dataagent`：`base-url`、`website-id`、`connect-timeout-seconds`、`read-timeout-seconds`）。
   - 在 `backend/app/src/main/java/com/onedata/portal/config/RestClientConfiguration.java` 新增 `@Bean("dataAgentRestClient")`，复用 `X-Request-ID` 透传拦截器并使用独立短超时，保持现有唯一 `RestClient.Builder` Bean 不变。
   - 新增 `backend/core/src/main/java/com/onedata/portal/service/dataagent/DataAgentClient.java`：调用 `GET {baseUrl}/api/v1/dataagent/agents/{agentId}`，附带 `X-DataAgent-Client: widget`、`X-DataAgent-Website-Id`、`X-DataAgent-User-Id`（无 `Origin` 头），区分 `FOUND`、`NOT_FOUND`、`UNREACHABLE` 并兜住所有 `RestClient` 异常。
   - 更新 `backend/app/src/main/resources/application.yml` 增加 `odw.dataagent` 默认配置；同步更新 `deploy/docker-compose.prod.yml`、`deploy/docker-compose.dev.yml`、`deploy/.env.example` 与 `deploy/README.md` 的 `ODW_DATAAGENT_BASE_URL` 接线说明。

2. **设置保存服务与控制器**
   - 新增 `backend/core/src/main/java/com/onedata/portal/service/AgentSettingsService.java`：读取配置、对请求中非空且去重后的助手 ID 逐一校验、任一不存在（`助手 ID 不存在：<id>`）或不可达均抛 `BusinessException`（不写库）、全部通过后再写入 `sys_config`；允许空串清空且不调 DataAgent。
   - 调整 `backend/api/src/main/java/com/onedata/portal/controller/AgentSettingsController.java`：委托 `AgentSettingsService` 并传入 `PrincipalContextHolder.getCurrentUsername()`，移除吞异常的 `try/catch`，让 `BusinessException` 由 `GlobalExceptionHandler` 返回 HTTP 400。

3. **前端核对与单测**
   - 核对 `frontend/src/views/settings/AgentSettings.vue` 与 `frontend/src/api/settings.js` 使用默认 `request` 通知链路且失败时不修改已保存状态。
   - 扩展 `frontend/src/views/settings/__tests__/AgentSettings.spec.js`，补充基于真实 `request` 拦截器的保存路径用例：保存成功、HTTP 400 助手不存在（只弹一次后端消息且保持未配置）、HTTP 400 DataAgent 不可达（只弹一次后端消息且保持原状态）。

4. **测试与验证**
   - 新增 `DataAgentClientTest`（`MockRestServiceServer` 覆盖 200 匹配/不匹配、404 `agent not found`、404 路由错配、401/403、5xx、网络异常、空 `baseUrl`、路径非法字符与请求头）。
   - 新增 `AgentSettingsServiceTest`（mock `DataAgentClient` 覆盖 found / 404 / unreachable、双字段相同 ID 去重校验、清空不调远程、部分失败原子不落库）。
   - 更新 `AgentSettingsControllerTest`（含 `MockMvc` + `GlobalExceptionHandler` 验证 HTTP 400 与业务文案）和 `RestClientConfigurationTest`（验证 `dataAgentRestClient` 透传 `X-Request-ID`）。
   - 运行后端触及模块全量单测（`backend/mvnw -f backend/pom.xml -o -pl core,api,app test` 或等价离线单元测试命令）与前端全量单测 + 构建（`nvm use && npm --prefix frontend test && npm --prefix frontend run build`）。

5. **待办与交付**
   - 在 `docs/TODO.md` 中将「助手 ID 手填后不做校验」移入「已完成」并附 PR 链接。

## 2. 涉及文件

- `docs/design/2026-12-09-assistant-id-validation-design.md`
- `docs/plans/2026-12-09-assistant-id-validation-plan.md`
- `docs/TODO.md`
- `backend/core/src/main/java/com/onedata/portal/config/DataAgentProperties.java`
- `backend/core/src/main/java/com/onedata/portal/service/dataagent/DataAgentClient.java`
- `backend/core/src/main/java/com/onedata/portal/service/AgentSettingsService.java`
- `backend/api/src/main/java/com/onedata/portal/controller/AgentSettingsController.java`
- `backend/app/src/main/java/com/onedata/portal/config/RestClientConfiguration.java`
- `backend/app/src/main/resources/application.yml`
- `deploy/docker-compose.prod.yml`
- `deploy/docker-compose.dev.yml`
- `deploy/.env.example`
- `deploy/README.md`
- `backend/core/src/test/java/com/onedata/portal/service/dataagent/DataAgentClientTest.java`
- `backend/core/src/test/java/com/onedata/portal/service/AgentSettingsServiceTest.java`
- `backend/api/src/test/java/com/onedata/portal/controller/AgentSettingsControllerTest.java`
- `backend/app/src/test/java/com/onedata/portal/config/RestClientConfigurationTest.java`
- `frontend/src/views/settings/__tests__/AgentSettings.spec.js`

## 3. 上线与回退

- **上线**：已部署 Compose 环境接入 DataAgent 时，需在 `deploy/.env` 中配置 `ODW_DATAAGENT_BASE_URL=http://<DataAgent 主机>:8900` 并确认门户后端到 DataAgent 8900 网络可达，且 DataAgent「Widget 接入」已登记 `opendataworks-portal` 站点。无数据库变更。
- **回退**：直接回滚该 PR 对应镜像/提交即可，无需数据回退。
