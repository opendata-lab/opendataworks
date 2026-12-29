# 告警通道与测试发送

[平台管理员](users-and-data-permissions.md)使用门户登录会话调用下列接口。部署时先配置 [门户根地址和凭据密钥](../../../deploy/README.md)。以下路径相对后端上下文 `/api`。当前版本提供通道管理和单次试发，尚未接入业务事件和规则。

## 先试发，再保存

1. 向 `POST /v1/alerts/channels/test` 提交通道草稿。下面是通用 Webhook 示例，请替换为获准接收测试消息的实际地址。飞书将 `type` 改为 `FEISHU`，填写群机器人提供的 `https://open.feishu.cn/open-apis/bot/v2/hook/…` 地址。机器人直接发卡片到群里，开启签名校验时填写 `secret`。

   ```json
   {
     "name": "工单系统",
     "type": "WEBHOOK",
     "url": "https://ops.example.org/odw-alert",
     "enabled": true,
     "allSpaces": false,
     "spaceIds": [2]
   }
   ```

2. 查看返回的 `data.success`、`httpStatus`、`businessCode`、`elapsedMs` 和 `reason`。通用 Webhook 以 HTTP 2xx 为成功，飞书还须返回数字业务码 0。测试只发一次，超时后先向接收方核实。飞书须用官方 HTTPS 地址，通用 Webhook 可用 http 或 https（http 明文传输，建议只用于内网），不跟随重定向，拒绝回环、链路本地和元数据地址。
3. 确认收到测试消息后，将草稿提交到 `POST /v1/alerts/channels`。同一地址只登记一次。默认启用，默认全部空间。指定空间时传 `allSpaces=false` 和非空、有效的 `spaceIds`。暂不启用可传 `enabled=false`。

通用 Webhook 收到 UTF-8 JSON，测试事件为 `TEST`，附带 `space`、`object`、`occurredAt` 和门户 `url`。可选的 `headers` 为请求头名称到值的对象，不能覆盖 Host、传输控制头或签名头。填写 `secret` 后，`X-ODW-Signature` 为 `sha256=` 加以密钥对原始请求体计算的 HMAC-SHA256 小写十六进制值。

## 查看和修改

- `GET /v1/alerts/channels` 可按 `name`、`type`、`enabled` 筛选。地址、密钥、请求头只返回 `urlConfigured`、`secretConfigured`、`headersConfigured` 标记。
- 向测试接口提交 `{"id":7}` 可用已保存通道试发。编辑试发可同时带上改动。用 `PUT /v1/alerts/channels/7` 保存修改，例如仅传 `{"enabled":false}` 停用。同一目标留空保留原凭据。切换类型须重填地址，更换目标须重填原先配置的签名密钥和适用的请求头。
- `GET /v1/alerts/channels/7/refs` 返回引用列表，当前无规则，列表为空。`DELETE /v1/alerts/channels/7` 删除通道。规则接入后，删除冲突将以 HTTP 409 返回同格式的空间和规则清单。
