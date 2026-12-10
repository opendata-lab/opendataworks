# 门户 Widget 站点标识的配置来源

门户后端用 `ODW_DATAAGENT_WEBSITE_ID` 校验助手 ID。浏览器之前固定发送 `opendataworks-portal`，所以启用自定义站点的门户可能通过后端校验，却在打开悬浮助手或内联问数页时收到 HTTP 403。见[环境缺口验收报告 BUG-2](../reports/2026-12-09-env-gap-verification.md#bug-2门户前端硬编码-widget-站点-id-与后端-odw_dataagent_website_id-脱节)。

## 接口与页面行为

- `GET /v1/settings/agent` 的 `data` 新增只读字符串 `widgetSiteId`，取自 `DataAgentProperties.getWebsiteId()`，与助手校验一样去掉首尾空白。空配置返回空字符串。保存设置继续只接受两个助手 ID，并复用设置读接口的数据结构。
- 悬浮助手和 `/intelligent-query` 从一次设置请求获取 `queryAgentId` 和 `widgetSiteId`，以返回的站点标识安装 Widget。任一配置缺失时不安装 Widget：内联页显示配置提示，悬浮助手与缺少助手 ID 时一样不安装并在控制台告警。
- 部署沿用后端默认值 `opendataworks-portal`。DataAgent 登记的站点标识须与部署配置一致。此次变更只涉及门户 API、前端和部署文档。

见[实施计划](../plans/2026-12-09-widget-site-id-from-backend-plan.md)。
