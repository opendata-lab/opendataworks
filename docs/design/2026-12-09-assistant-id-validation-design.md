# 智能助手 ID 保存时校验设计

## 1. 现状与问题

PR #512 将「管理中心 / 智能助手」页改为手动填写助手 ID（`queryAgentId`、`metadataAgentId`），移除了浏览器直连 DataAgent 拉取助手目录的调用。当前 `PUT /v1/settings/agent`（`AgentSettingsController`）收到请求后直接写入 `sys_config`（`query.agent_id`、`metadata.agent_id`），不做任何校验；且方法内 `try/catch (Exception e)` 将所有异常包装为 HTTP 200 的 `Result.fail`。

结果是：管理员填错助手 ID 后，页面仍显示「已保存」与「已配置」，直到用户在「智能问数」悬浮窗/菜单页或 Data Studio「智能元数据」建话题时，才由 DataAgent 返回 `agent not found`。来源：`docs/TODO.md`「门户内嵌问数的用户身份 → 助手 ID 手填后不做校验」（2026-11-10）。

## 2. 目标与范围

- **目标**：在保存 `PUT /v1/settings/agent` 时，由 OpenDataWorks **后端**（不从浏览器跨服务调用）向 DataAgent 校验每个非空助手 ID 是否存在；不存在或 DataAgent 不可达时均返回 HTTP 400 并阻断保存，前端沿用默认请求通知只提示一次后端消息。
- **范围**：
  - OpenDataWorks 后端：`DataAgentProperties`、`DataAgentClient`、`AgentSettingsService`、`AgentSettingsController`、`RestClientConfiguration`、`application.yml`。
  - OpenDataWorks 前端：保持 `AgentSettings.vue` 与 `settingsApi.updateAgentSettings` 走默认请求拦截器单次提示，补齐保存成功/失败回归测试。
  - 部署与运维配置：`deploy/docker-compose.prod.yml`、`deploy/docker-compose.dev.yml`、`deploy/.env.example`、`deploy/README.md` 补充 `ODW_DATAAGENT_BASE_URL` 接线说明。
- **非目标**：不修改 `opendataagent` 仓库；不恢复前端下拉助手目录；不新增数据库迁移；不在读取 `GET /v1/settings/agent` 时远程探活。

## 3. DataAgent 接口与认证契约（已核实）

核对 `/Users/miliguo/project/opendataagent` 源码与本机运行容器 `dataagent-backend-eval`（端口 `8902` 只读实测）：

1. **查询单个助手端点**：`GET /api/v1/dataagent/agents/{agent_id}`（`dataagent-backend/api/admin_routes.py`）。
2. **认证方式**：该路由依赖 `current_account_context`（`dataagent-backend/core/accounts/service.py`），沿用门户已有的 Widget 接入身份：
   - 请求头：
     - `X-DataAgent-Client: widget`
     - `X-DataAgent-Website-Id: <websiteId>`（默认 `opendataworks-portal`，与 `frontend/src/utils/dataagentWidgetLoader.js` 的 `PORTAL_WIDGET_SITE_ID` 及 `deploy/README.md` 一致）
     - `X-DataAgent-User-Id: <当前登录门户用户的 username>`（取自 `PrincipalContextHolder.getCurrentUsername()`，与门户内嵌 widget 上报的 `/auth/me` `username` 一致）
   - 后端服务间调用不带 `Origin` 头；DataAgent `_origin_allowed` 对空 `Origin` 显式放行（`No Origin means a server-side caller`），仅校验 `website_id` 在 `widget_allowed_sites` 中且用户可用。
   - 同时由 `RestClientConfiguration` 的请求拦截器透传 `X-Request-ID`，便于跨服务排查。
3. **响应形态（本机 8902 实测确认）**：
   - 未认证：`401` `{"detail":"Not authenticated"}`
   - 存在且当前用户可见：`200` `{"agent_id":"agent_default","name":"默认助手",...}`
   - 不存在或当前用户不可见：`404` `{"detail":"agent not found"}`
   - 路径错误/含斜杠路由未命中：`404` `{"detail":"Not Found"}`
   - 保留路径（如 `/agents/capabilities`）：`403` `{"detail":"Widget credentials cannot access platform routes"}`

## 4. 方案设计

### 4.1 后端配置与服务地址

OpenDataWorks 后端此前没有 DataAgent 服务地址配置（仅前端 Nginx 与 Vite 代理配置了上游地址）。本次新增 `odw.dataagent` 配置项（`DataAgentProperties`）：

- `odw.dataagent.base-url`：环境变量 `ODW_DATAAGENT_BASE_URL`。`application.yml` 默认 `http://localhost:8900`（与 `frontend/vite.config.js` 本地开发代理一致）；`deploy/docker-compose.{prod,dev}.yml` 透传 `ODW_DATAAGENT_BASE_URL: ${ODW_DATAAGENT_BASE_URL:-}`（未在 `.env` 填写时在容器内为空串，后端立即返回明确的配置缺失提示，避免误连容器自身 `localhost:8900`）。
- `odw.dataagent.website-id`：环境变量 `ODW_DATAAGENT_WEBSITE_ID`，默认 `opendataworks-portal`。
- `odw.dataagent.connect-timeout-seconds`：默认 `5`。
- `odw.dataagent.read-timeout-seconds`：默认 `10`。

在 `RestClientConfiguration` 中为 DataAgent 提供独立短超时 `RestClient` Bean（`@Bean("dataAgentRestClient")`），保留现有唯一 `RestClient.Builder` Bean 不受影响，并复用 `X-Request-ID` 透传拦截器。

### 4.2 校验流程与保存语义

抽取 `AgentSettingsService` 承接 `GET/PUT /v1/settings/agent` 业务，`AgentSettingsController` 移除吞异常的 `try/catch`，使 `BusinessException` 经 `GlobalExceptionHandler` 返回 HTTP 400：

1. **去空白与字段更新范围**：仅处理请求体中出现的字段（`queryAgentId`、`metadataAgentId`），值先做 `trim`。
2. **允许清空**：空串表示回退到「未配置」，**不**调用 DataAgent；即使 DataAgent 不可达也允许清空既有配置。
3. **去重校验，全部通过后再落库**：
   - 收集本次请求中所有非空且去重后的助手 ID（若两个字段填了同一个 ID，只向 DataAgent 校验一次）。
   - 逐个调用 `DataAgentClient.lookupAssistant(agentId, operatorUsername)`。
   - **全部校验通过后**再调用 `SysConfigService.set` 持久化；任意一个失败则**不写入任何字段**（避免部分保存，也不在外部 HTTP 调用期间占用数据库事务）。
4. **响应判定与错误映射（均抛出 `BusinessException` → HTTP 400）**：
   - **不存在**：
     - 含路径分隔符或特殊段（`/`、`\`、`.`、`..`）直接判为不存在，避免路径穿越或误命中其他路由。
     - DataAgent 返回 `404` 且响应为空或 `detail` 为 `agent not found`（不区分大小写）→ 抛出 `BusinessException("助手 ID 不存在：" + agentId)`。
     - DataAgent 返回 `200` 但 JSON 中的 `agent_id` 非空且与请求 `agentId` 不一致 → 视为不存在，抛出 `BusinessException("助手 ID 不存在：" + agentId)`。
   - **不可达 / 配置异常 / 拒绝访问（阻断保存，返回 HTTP 400）**：
     - `base-url` 未配置或格式非法 → `BusinessException("未配置 DataAgent 服务地址，无法校验助手 ID（请配置 ODW_DATAAGENT_BASE_URL）")` / 地址无效提示。
     - 缺少操作人用户名 → `BusinessException("缺少当前登录用户身份，无法向 DataAgent 校验助手 ID")`。
     - 网络连接失败 / 超时（`ResourceAccessException` / `RestClientException`）→ `BusinessException("无法连接 DataAgent 服务，请确认服务已启动并检查 ODW_DATAAGENT_BASE_URL 配置")`。
     - DataAgent 返回 `401` / `403`（例如站点未在 DataAgent「Widget 接入」登记）→ `BusinessException("无法连接 DataAgent 校验助手 ID（HTTP <status>：<detail>），请检查 DataAgent 的 Widget 接入站点配置")`。
     - DataAgent 返回非 `agent not found` 的 `404`（例如 `base-url` 路径前缀配错返回 `Not Found` 或 HTML）→ `BusinessException("无法访问 DataAgent 助手校验接口（HTTP 404），请检查 ODW_DATAAGENT_BASE_URL 配置")`。
     - DataAgent 返回 `5xx` 或非 JSON / 缺少 `agent_id` 的异常响应 → `BusinessException` 给出清晰提示。
   - 所有 `RestClientResponseException` 在 `DataAgentClient` 内部消化，绝不冒泡到 `GlobalExceptionHandler#handleRestClientResponseException`（后者固定按 DolphinScheduler 报错）。

### 4.3 不可达时阻断保存的取舍

- **决定**：DataAgent 不可达或未配置 `ODW_DATAAGENT_BASE_URL` 时，返回 HTTP 400 明确提示，**不保存**非空助手 ID；清空配置（设为空串）仍放行。
- **可行性核对**：现有 `AgentSettings` 保存流程仅读写 `sys_config` 两行，无离线预填强依赖，且页面只在 `updateAgentSettings` 成功返回后才更新 `saved` 与「已配置」标签，失败时保留输入框内容供用户修正或重试，阻断保存完全可行。
- **取舍**：如果运维尚未启动 DataAgent 或尚未配置 `ODW_DATAAGENT_BASE_URL`，将无法提前在门户录入非空助手 ID（必须先打通后端到 DataAgent 的可达性与 Widget 站点登记）。换来的是页面上的「已配置」真正代表已核验过的可用助手 ID，避免静默落库错误 ID。
- **可见范围边界**：DataAgent 的 `GET /api/v1/dataagent/agents/{agent_id}` 按 `X-DataAgent-User-Id` 判定可见范围；当保存操作的管理员账号在 DataAgent 中不是管理员且目标助手配置为 `selected` 仅指定成员可见时，DataAgent 会返回 `404 agent not found`，门户将其提示为「助手 ID 不存在：<id>」。这与 DataAgent 侧不暴露未授权助手存在性的安全设计一致。

### 4.4 前端行为

- `frontend/src/api/settings.js` 中 `updateAgentSettings` 继续走默认 `request` 配置（不设 `errorNotification` 覆盖）。
- `frontend/src/views/settings/AgentSettings.vue` 的 `save()` 已在 PR #563 移除 `catch` 中的重复 `ElMessage.error`：请求返回 HTTP 400 时，`request.js` 响应拦截器读取 `response.data.message` 并调用 `notifyError` 仅弹出一次错误提示；页面 `catch` 不调用 `applySaved`，已保存状态与标签保持原值，输入框保留用户刚输入的内容以便修改后重试。

## 5. 接口契约

- `GET /v1/settings/agent`：不变，返回 `{"code":200,"data":{"metadataAgentId":"...","queryAgentId":"..."}}`。
- `PUT /v1/settings/agent`：
  - 请求体不变：`{"queryAgentId":"...","metadataAgentId":"..."}`（均可选，空串表示清空）。
  - 成功：HTTP `200`，返回更新后的配置。
  - 助手不存在：HTTP `400`，`{"code":500,"message":"助手 ID 不存在：<id>","data":null}`，不写库。
  - DataAgent 不可达 / 未配置 / 鉴权失败：HTTP `400`，`{"code":500,"message":"<明确中文错误提示>","data":null}`，不写库。

见[实施计划](../plans/2026-12-09-assistant-id-validation-plan.md)。
