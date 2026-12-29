# 统一告警实施计划

2026-12-28 · [设计](../design/2026-12-28-alert-channels-design.md)

## PR 与依赖

| PR | 可独立验收的范围 | 生产 / 测试 | 依赖 |
| --- | --- | ---: | --- |
| L1 通道与测试发送 | V96、凭据、两种发送器、平台通道 API | 385 / 90 | [A1](2026-12-28-operation-audit-plan.md) |
| L2 规则与发送记录 | 两级规则、引用保护、投递、查询与重发 API | 425 / 95 | L1 |
| L3 业务事件接入 | 现有通知分类、间隔与恢复、消息预览与试发 | 310 / 80 | L2 |
| L4 结构变化 | 采集差异、下游、站内与外发、消息入口 | 330 / 90 | L3 |
| L5 管理中心 | 通道、平台级告警、空间规则、发送记录 | 445 / 85 | L4 |

约 2,335 行，含测试，文档另计。每个 PR 编译并验证自己开放的完整契约。默认无外发绑定，组件与其菜单一起提交，不引入过渡开关。每项同步更新 [权限手册](../handbook/features/users-and-data-permissions.md) 和新增告警使用说明。

## 逐项实施

1. **L1** 在 app 的 `db/migration` 一次创建 V96 全部表和可空列。core 新增 `AlertChannelService`、`AlertSender`、通道 mapper 和 DTO，扩展 `CredentialKeyRotationRunner`，api 新增 `AlertChannelController`。接 A1，配置 `ODW_PORTAL_BASE_URL` 并同步 `application.yml`、`deploy/.env.example`、两个 Compose 文件与 [部署说明](../../deploy/README.md)。`AlertSenderTest` 用本地模拟 HTTP 验证两种载荷、签名、飞书 200 但业务码非零、坏地址、超时与头校验。`AlertChannelServiceTest` 验证越权、地址替换、旧密钥轮换、日志和审计无秘密。
2. **L2** 新增 `AlertRuleService`、`AlertDeliveryService`、对应 mapper、`AlertDispatchTask` 和两级控制器。固定默认行、对象及负责人校验、引用删除冲突、停用和授权收窄检查与规则写操作一起交付。以合成事件验证 `AlertRuleServiceTest/AlertDeliveryServiceTest`，固定时钟覆盖规则重叠、同群分钟合并、重试两次、失败重发、停用后不投、共享通道记录隔离。覆盖平台规则、空间规则和统计查询。生产 mapper SQL 用 DuckDB 验证过滤及去重，MySQL 复核 JSON 和唯一键。
3. **L3** 调整 [NotificationService.java](../../backend/core/src/main/java/com/onedata/portal/service/NotificationService.java) 的质量早退、`deliverEvent` 及采集重复分支，新增 `AlertEventRouter` 和消息格式化器。站内写入提交后再交给 L2。复用 `WorkflowRunService`、`QualityChecks`、`MetadataSyncHistoryService` 现有事件，不新增业务轮询。在 `NotificationServiceTest` 和 `AlertEventRouterTest` 覆盖下表告1–3、零收件人、个人关闭类别、无通道、强弱筛选、计算源归平台、备份两类及非外发类别。预览和试发使用同一投影。
4. **L4** 在 `DorisMetadataSyncService` 获取新版本，`TableMetadataVersionService` 提供结构化差异，`TableTaskRelationMapper` 增直接下游查询，新增 `SchemaChangeNotifier`。更新 `NotificationModels/NotificationEvent/NotificationMapper/NotificationService` 的写入和读取、[notifications.js](../../frontend/src/api/notifications.js)、[objectLocation.js](../../frontend/src/utils/objectLocation.js) 及消息偏好展示。验证 `TableMetadataVersionServiceTest`、`SchemaChangeNotifierTest`、`NotificationTargets.spec.js`，覆盖首次、重复、无血缘、负责人失权、两个任务指向同一表及回滚。
5. **L5** 在 `frontend/src` 改 `router/navigation.js`、`views/settings/ConfigurationManagement.vue`。新增 `api/alerts.js`、`AlertChannels.vue`、`AlertRules.vue`、共用 `AlertDeliveryList.vue` 和编辑/预览抽屉。`AlertChannels.spec.js`、`AlertRules.spec.js` 覆盖引用阻删、测试回执、无凭据回填、默认不可删、联动、切空间清空记录和禁止越权重发。在手册写明操作步骤和限流口径。

## 验收锚点

| 场景 | 入口、输入与预期 | PR |
| --- | --- | --- |
| 告1 每日新鲜度 | 配空间强规则到测试群，正式检查一张迟到表。负责人站内一条，群一条含表、规则、安全原因及需登录链接。预览检查不发。关闭个人偏好后新事件群仍发 | L2、L3、L5 |
| 告2 每次运行失败 | 调度为 NONE，令一个工作流失败并重复刷新，同群两条规则命中只发一次。对已有失败通知的调度核对门户记录抑制，站内仍有消息 | L3、L5 |
| 告3 每周排查 | 同一空间源依次失败三次、成功、失败，首报和恢复后的失败各发一次。再在同一分钟向同一群投 14 个不同事件，收到 10 条及一条合并 4 条的汇总。核对七天统计和失败重发 | L2、L3、L5 |
| 告4 每月变更 | 建 A→B、A→C，分配两个可见负责人。首采不发，删列再采，两人各可打开自己的受影响表，群只有一份汇总。隔日改类型显示前后类型。只改注释、加列和重复采集均不发 | L4、L5 |
| 告5 配置 | 新增抽屉填地址测试后保存，再打开看不到地址、密钥或请求头值。错误地址显示原因。用最近事件试发，核对卡片和 Webhook JSON。删除被引用通道列出引用 | L1、L3、L5 |

实施时按 PR 从根运行 `backend/mvnw -o -f backend/pom.xml -pl core,api,app -am -Dtest=AlertSenderTest,AlertChannelServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`，逐项换测试类。前端加载 nvm，在根执行 `nvm use` 成功后运行 `npm --prefix frontend test -- AlertChannels AlertRules NotificationTargets --cache=false`。本地 MySQL 从 V95 升级，连前端、应用、测试接收器跑上述场景。模拟接收与经授权的真实测试群回执分别报告，缺少实群或引擎时注明未跑。PR 对每个锚点列明通过、失败或未跑。

## 发布和撤回

核对迁移号、备份库、配置门户链接根地址及现有凭据密钥。随应用执行迁移并发布前端，平台测试通道后由对应管理员绑定。回退前停用通道并核对在途记录，按依赖逆序撤销菜单、事件接入和发送任务。保留 V96、密文、历史状态与 V80 原收件关系，旧版读取须验证能忽略新增类别。撤回不会收回已发送消息。
