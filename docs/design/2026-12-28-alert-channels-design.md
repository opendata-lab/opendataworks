# 统一告警设计

2026-12-28 · [实施计划](../plans/2026-12-28-alert-channels-plan.md)

表负责人在站内看新鲜度失败，群里收到一次带原因和入口的提醒。开发能从工作流失败定位运行，从结构变化定位受影响的下游表。平台管理员管地址、凭据和可用空间，空间管理员只决定本空间哪些事件发到哪些已授权通道。

## 从已有事件出发

[V80__portal_notifications.sql](../../backend/app/src/main/resources/db/migration/V80__portal_notifications.sql) 以 `occurrence_key` 唯一标识事件，收件关系和个人偏好独立。[NotificationModels.java](../../backend/core/src/main/java/com/onedata/portal/dto/portal/NotificationModels.java) 有七类。[NotificationService.java](../../backend/core/src/main/java/com/onedata/portal/service/NotificationService.java#L73) 在业务提交后处理失败，`deliverEvent` 用新事务写事件和收件关系。质量失败无人可收时在写事件前返回，采集连续失败复用第一个异常历史 ID。直接轮询收件箱会漏报，也会按人数重复发送。

保留 V80 的业务键和站内接收逻辑。移除质量无人时的提前返回，允许零收件人。对新写入的可外发事件在通知事务提交后传递一次安全事件摘要，单独匹配规则、记发送记录。组装和外发失败不回滚业务或站内消息。个人偏好只控制站内收件，原型“始终发送”表示规则不能取消默认站内对象。停用规则只停止该规则的外发。未选通道时仍有站内通知。不开第二套事件中心，不通过 Dolphin 发送。

| 层级与原型默认行 | 事件来源及范围 | 站内对象与默认外发间隔 |
| --- | --- | --- |
| 空间 · 工作流运行失败 | `RUN_FAILED`，运行 ID 与本轮首次失败时间，按工作流匹配 | 有效流程负责人，每次失败 |
| 空间 · 数据质量异常 | [QualityChecks.java](../../backend/core/src/main/java/com/onedata/portal/service/quality/QualityChecks.java) 正式检查 FAIL，`QUALITY`，含新鲜度，默认强规则，支持选强/弱 | 延续 `qualityOwners` 和可见管理员逻辑，同一质量规则 30 分钟一次 |
| 空间 · 上游表结构变化 | 新增 `SCHEMA_CHANGED`，有直接下游的上游表仅删列、改类型 | 下游表负责人，同一上游表每天一次 |
| 空间 · 采集与数据源 | 空间源 `METADATA` 和 `SOURCE_SYNC` 共用默认行，可按类别建规则 | 空间管理员，连续失败首报 |
| 平台 · 计算源元数据采集失败 | `METADATA` 且对象为计算源 | 平台管理员，连续失败首报 |
| 平台 · 备份失败、备份容量预警 | `BACKUP` 中仅平台备份运行失败及容量越过 80% 两行 | 平台管理员，分别每次、每日最多一次 |

只读账号未隔离、成员变更、恢复消息和备份失败的空间副本仍仅走原站内逻辑。[WorkflowScheduleService.java](../../backend/core/src/main/java/com/onedata/portal/service/WorkflowScheduleService.java#L92) 默认 `NONE`，但允许已有任务配置失败通知。门户规则只在调度未启用失败告警时外发，遇到 `FAILURE/ALL/SUCCESS_FAILURE` 记抑制原因并提示先将调度通知改为 NONE。保留原调度，不代用户改写或调用告警组。按门户保存的配置判定，门户外直接改动须先同步核对。

## 结构变化如何找到人

1. [DorisMetadataSyncService.java](../../backend/core/src/main/java/com/onedata/portal/service/DorisMetadataSyncService.java#L1345) 已有增量字段同步，只有平台采集才按缺失删列。[TableMetadataVersionService.java](../../backend/core/src/main/java/com/onedata/portal/service/TableMetadataVersionService.java#L65) 对 [V45__create_data_table_version.sql](../../backend/app/src/main/resources/db/migration/V45__create_data_table_version.sql) 的白名单快照去重。仅采集产生新版本且有前版时，复用 `diffColumns` 取 `columnsRemoved` 和 `fieldType` 变化（含前后类型），不解析截断的变更文案。只认实际删除的列，局部采集未读到的列不当成删除。首次采集、新增列、只改注释、未变更、回滚均静默。
2. 采集提交后从 [TaskLineageWriteService.java](../../backend/core/src/main/java/com/onedata/portal/service/lineage/TaskLineageWriteService.java#L53) 写入的 `table_task_relation` 找读 A 的任务，再按同一任务的 write 找 B、C。过滤无效任务、已删表、自环，按任务空间和下游表去重，不递归。按该空间可见范围组装，不把其他空间的对象带进群。
3. 复用质量通知的表 owner 解析（用户名优先、昵称唯一）、有效开发或管理员及表可见校验。站内每张受影响表一条，键为 `schema:版本ID:空间ID:下游表ID`，`object_type=TABLE` 指向下游，新增可空的事件上下文存上游 ID、版本 ID 和安全差异。只投有效下游负责人，不补上游负责人或管理员。读取再验权限，不能看上游时不展示其标识或列详情。消息中心、铃铛、偏好和表详情跳转识别新类，不增加待处理。
4. 外发按版本和空间合成一次，列出受影响表及链接，独立于站内人数。只包含本空间可披露的上游及下游，无法确认可见时不外发该对象。无下游不发。规则“同时通知下游负责人”在结构类固定开启，工作流等不适用项禁用。

## 数据与发送流程

基线 V94，[操作审计](2026-12-28-operation-audit-design.md) 用 V95。新增 `V96__alert_channels.sql`。保留 V80 原类别和收件关系，`notification_event` 增加可空 `context_json` 给结构消息。新表主键均为 BIGINT。

| 表 | 字段与约束 |
| --- | --- |
| `alert_channel` | 名称、类型 FEISHU/WEBHOOK、启用、全部或指定空间 ID 集合、提醒方式、加密的地址/签名密钥/请求头、目标指纹。相同接收地址只登记一次，群限流按此通道计算 |
| `alert_rule` | `scope_id`（0 平台，其余为空间 ID）、默认行键、名称、类别集合、范围种类和对象/负责人 ID、强弱、通道 ID 集合、间隔、启用。唯一 `(scope_id,default_key)`，自定义键为空。默认行由服务按固定定义生成，首次编辑写入覆盖值，新空间无需初始化 |
| `alert_delivery` | `scope_id,occurrence_key,channel_id`、命中规则 ID 集合、类别、对象 ID 和名称、间隔对象键、安全消息快照、状态、时间、尝试数、下次尝试时间、HTTP/业务码、原因、汇总或重发关联 ID。自动投递按 `(occurrence_key,channel_id)` 唯一。间隔抑制用该事件原键，连续采集后续观察用本次历史 ID 构造独立抑制键，重发用新键关联原记录。按范围/时间、通道/时间、状态/到期时间建索引。保留通道名，不依赖采集历史外键 |

规则和通道的短列表用 JSON 数组保存。保存规则校验对象和通道归属。修改通道授权或删除时在同一事务检查引用，列明占用的空间和规则，含停用规则。可停用通道，保留引用，发送前重查启用及授权。凭据用 [PermissionCredentialCipher.java](../../backend/core/src/main/java/com/onedata/portal/service/permission/PermissionCredentialCipher.java) 加密并纳入 `CredentialKeyRotationRunner`。编辑留空保留，改地址须重新提供所需凭据，禁止把旧头或签名拿去测试新地址。只返回是否已配置。通道与规则增改删、启停走 A1，审计中无地址、密钥、头或消息正文。

- 匹配启用且同范围的默认和自定义规则，按通道取并集。空间规则按事件所属空间和类别限定对象，工作流按流程 ID、质量按表 ID、结构按上游表 ID、采集按源 ID。指定负责人只用于有负责人映射的类别。同一事件同一通道只写一次，任一命中规则允许即发送。间隔按规则、通道、业务对象计算，支持每次、30 分钟、2 小时、自然日。连续异常沿用 `MetadataSyncKey + 首次异常历史 ID` 或 `sync_failed_since`，恢复后新键可立即首报。重复观察不重发，重放同一次观察不重复计数。采集后续异常按本次历史 ID 记抑制，勿因 V80 已有事件而丢失这项统计。
- 定时扫描待发记录，串行处理每个通道。自然分钟内前 10 个正常发，第 11 个起标为已合并，窗口结束发送一条带数量的汇总。跨空间共用通道的汇总只含总数，空间记录只展示本空间明细，汇总不再递归合并。最近 7 天按规则去重计触发及抑制，按通道计实际发送及最终失败，重试不重复计事件。
- 发送记录与配置查询都不得返回解密凭据。发送用 Spring `RestClient`，连接 3 秒、读取 5 秒，禁重定向，测试与真实发送共用 URL、请求头校验。只允许 HTTPS，飞书限定官方机器人路径，通用地址由平台管理员配置，拒绝回环、链路本地和元数据端点，禁止覆盖 Host 和传输控制头。超时、429、5xx 最多重试两次（10 秒、60 秒），其他错误直接失败。发送记录保留状态码、错误类型和耗时，不直接输出异常和响应体。手动重发只取失败记录，复核当前权限与通道，另记关联尝试。超时后对端可能已接收，重试不保证对端只处理一次。
- 飞书按[自定义机器人指南](https://open.feishu.cn/document/client-docs/bot-v3/add-custom-bot?lang=zh-CN) 发卡片，可签名，HTTP 成功且业务码 0 才成功。提醒方式只有“不 @ 人”和“@ 所有人”（后者需群主允许）。机器人只接受 Open ID 或 User ID，门户没有飞书账号映射，所以不做“@ 负责人”，卡片里显示负责人姓名。
- 通用 Webhook POST UTF-8 JSON，2xx 成功。公共字段 `event,space,object{type,name},occurredAt,url`，质量 `QUALITY_FAILED` 加 `severity,rule,reason`，`RUN_FAILED` 加失败节点（已知时），`SCHEMA_CHANGED` 加 `changes,downstream`。签名密钥配置后约定 `X-ODW-Signature` 为 `sha256=` 加 HMAC-SHA256（密钥，原始请求体）的十六进制。卡片和 JSON 使用同一投影，只发安全原因，不含数据、SQL、凭据、日志。新增 `ODW_PORTAL_BASE_URL` 生成绝对链接，启用外发前校验，沿用 `/tables/{id}` 和 `/runs` 的空间与对象参数，打开仍须登录鉴权。

## 原型与 API

[navigation.js](../../frontend/src/router/navigation.js) 和 [ConfigurationManagement.vue](../../frontend/src/views/settings/ConfigurationManagement.vue) 增加平台 `tab=alert-channels`、空间 `tab=alert-rules`。平台前缀 `P=/v1/alerts` 仅平台管理员，空间前缀 `S=/v1/spaces/{spaceId}/alerts` 仅该空间有效 ADMIN。服务端按认证身份限定范围，详情、试发、引用与重发同样检查。

| 页面 | API 与行为 |
| --- | --- |
| channels · 通道 | `GET/POST P/channels`、`PUT/DELETE P/channels/{id}`，按名称、类型、启用或最近失败筛选。列出可用空间、引用数、最近结果、七天发送/失败、开关。`GET P/channels/{id}/refs` 展开引用，删除冲突复用该清单。新增/编辑抽屉按类型切换名称、地址、签名、提醒或请求头、可用空间和启用 |
| 测试与消息预览 | `POST P/channels/test` 接收草稿或已有 ID，发一条明确标记的测试消息，显示业务码、耗时或安全原因，无需先保存。`GET P/preview?category=…` 切换质量、运行、结构示例，同屏显示卡片和 JSON |
| channels · 平台级告警 | `GET P/rules`、`PUT P/rules/{key}` 仅编辑三条固定行的外发通道和开关，显示触发条件、站内对象与防刷屏说明 |
| rules · 告警规则 | `GET S/channels` 只返可用 ID、名称、类型。无可用通道时提示联系平台管理员授权。`GET/POST S/rules`、`PUT/DELETE S/rules/{key}`。列表显示默认标记、范围、接收方、间隔、七天触发/抑制及开关，默认行不可删。抽屉依次编辑名称、类别与本空间全部/指定对象/指定负责人、质量强弱、固定站内对象、群多选与间隔。`POST S/rules/test` 用最近一条符合草稿且有权查看的事件试发，标测试，不消耗正式去重键，无事件时明确提示 |
| 两级发送记录 | 两前缀下 `GET /deliveries`、`GET /deliveries/{id}`、`POST /deliveries/{id}/resend`。平台全量可筛通道，空间强制本空间。按 24 小时、7 天、30 天、类别、状态和对象搜索，按时间倒序分页。展示时间、通道、类别、对象链接、成功/失败/已合并/已抑制和说明。可看脱敏消息，失败可重发 |

范围限上述两种通道与已有业务事件。无排班、额外消息渠道、审批或新调度系统，DataAgent 无改动。
