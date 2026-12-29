import request from '@/utils/request'
import { formatDurationMs } from '@/utils/duration'

const clean = (p = {}) => Object.fromEntries(Object.entries(p).filter(([, v]) => v !== undefined && v !== null && v !== ''))
const prefix = spaceId => (spaceId == null ? '/v1/alerts' : `/v1/spaces/${spaceId}/alerts`)

export const CHANNEL_TYPES = [['FEISHU', '飞书群机器人'], ['WEBHOOK', '通用 Webhook']]
export const ALERT_CATEGORIES = [
  ['RUN_FAILED', '工作流运行失败'], ['QUALITY', '数据质量异常'], ['SCHEMA_CHANGED', '表结构变化'],
  ['METADATA', '元数据采集失败'], ['SOURCE_SYNC', '数据源调度同步失败'], ['BACKUP', '数据备份异常'], ['SUMMARY', '告警汇总']
]
export const INTERVAL_LABELS = {
  EVERY: '每次都发', MIN30: '同一对象 30 分钟内最多 1 次', HOUR2: '同一对象 2 小时内最多 1 次',
  DAILY: '同一对象每天最多 1 次', FIRST: '连续失败只发第一次'
}
export const DELIVERY_STATUS = {
  SUCCESS: { label: '成功', type: 'success' }, FAILED: { label: '失败', type: 'danger' },
  MERGED: { label: '已合并', type: 'info' }, SUPPRESSED: { label: '已抑制', type: 'info' }, PENDING: { label: '待发送', type: 'warning' }
}

export const channelTypeLabel = type => CHANNEL_TYPES.find(([k]) => k === type)?.[1] || type || '—'
export const categoryLabel = code => ALERT_CATEGORIES.find(([k]) => k === code)?.[1] || code || '—'
export const intervalLabel = code => INTERVAL_LABELS[code] || code || '—'
export const statusMeta = code => DELIVERY_STATUS[code] || { label: code || '—', type: 'info' }
export const formatAlertTime = val => (val ? String(val).replace('T', ' ').slice(0, 19) : '—')

export function formatReceipt(r) {
  if (!r) return ''
  const parts = []
  if (r.businessCode != null) parts.push(`code ${r.businessCode}`)
  else if (r.httpStatus != null) parts.push(`HTTP ${r.httpStatus}`)
  if (r.elapsedMs != null && r.elapsedMs > 0) parts.push(`用时 ${formatDurationMs(r.elapsedMs)}`)
  if (r.reason) parts.push(r.reason)
  return parts.join('，') || (r.success ? '发送成功' : '发送失败')
}

export function cardPreviewParts(card) {
  const title = card?.header?.title?.content || ''
  const lines = [], buttons = []
  for (const el of card?.elements || []) {
    if (el?.tag === 'div' && el?.text?.content) lines.push(...String(el.text.content).split('\n').filter(Boolean))
    else if (el?.tag === 'action') for (const a of el.actions || []) if (a?.text?.content) buttons.push(a.text.content)
  }
  return { title, lines, buttons }
}

export const alertsApi = {
  listChannels: (params = {}) => request.get('/v1/alerts/channels', { params: clean(params) }),
  createChannel: draft => request.post('/v1/alerts/channels', draft),
  updateChannel: (id, draft) => request.put(`/v1/alerts/channels/${id}`, draft),
  channelReferences: id => request.get(`/v1/alerts/channels/${id}/refs`),
  deleteChannel: id => request.delete(`/v1/alerts/channels/${id}`, { errorNotification: 'caller' }),
  testChannel: draft => request.post('/v1/alerts/channels/test', draft),
  previewMessage: category => request.get('/v1/alerts/preview', { params: { category } }),
  listPlatformRules: () => request.get('/v1/alerts/rules'),
  updatePlatformRule: (key, draft) => request.put(`/v1/alerts/rules/${encodeURIComponent(key)}`, draft),
  listSpaceChannels: spaceId => request.get(`/v1/spaces/${spaceId}/alerts/channels`),
  listSpaceRules: spaceId => request.get(`/v1/spaces/${spaceId}/alerts/rules`),
  createSpaceRule: (spaceId, draft) => request.post(`/v1/spaces/${spaceId}/alerts/rules`, draft),
  updateSpaceRule: (spaceId, key, draft) => request.put(`/v1/spaces/${spaceId}/alerts/rules/${encodeURIComponent(key)}`, draft),
  deleteSpaceRule: (spaceId, key) => request.delete(`/v1/spaces/${spaceId}/alerts/rules/${encodeURIComponent(key)}`),
  testSpaceRule: (spaceId, draft) => request.post(`/v1/spaces/${spaceId}/alerts/rules/test`, draft, { errorNotification: 'caller' }),
  listDeliveries: (spaceId, params = {}) => request.get(`${prefix(spaceId)}/deliveries`, { params: clean(params) }),
  detailDelivery: (spaceId, id) => request.get(`${prefix(spaceId)}/deliveries/${id}`),
  resendDelivery: (spaceId, id) => request.post(`${prefix(spaceId)}/deliveries/${id}/resend`),
  listSpaceWorkflows: spaceId => request.get('/v1/workflows', { params: { spaceId, pageNum: 1, pageSize: 200 }, errorNotification: 'silent' }),
  listSpaceTables: spaceId => request.get('/v1/tables', { params: { spaceId, pageNum: 1, pageSize: 200 }, errorNotification: 'silent' }),
  listSpaceDatasources: spaceId => request.get(`/v1/spaces/${spaceId}/datasources/options`, { errorNotification: 'silent' }),
  listSpaceOwners: spaceId => request.get('/v1/workflows/owner-options', { params: { spaceId }, errorNotification: 'silent' })
}
