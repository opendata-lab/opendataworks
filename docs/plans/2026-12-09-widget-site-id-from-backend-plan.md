# 门户 Widget 站点标识实施计划

见[设计](../design/2026-12-09-widget-site-id-from-backend-design.md)。

1. 在 `AgentSettingsService` 下发来自部署配置的 `widgetSiteId`。使用 `AgentSettingsServiceTest` 检查配置归一化与只读行为，使用 `AgentSettingsControllerTest` 检查自定义站点标识出现在 GET 响应中。
2. 更新 Widget 加载工具、悬浮助手、内联问数页及演示设置响应。用受影响的 Vitest 用例检查自定义站点标识透传和内联页缺失提示。
3. 更新部署指引并将 BUG-2 移到待办的「已完成」段。同步发布前后端镜像，确认 DataAgent 站点登记与后端配置一致。回退时还原前后端镜像。
4. 本次交接运行定向 Vitest 和 Maven 测试。实际部署 smoke 由协调人验收，使用自定义站点标识打开悬浮助手和内联问数页，确认两处均加载成功。
