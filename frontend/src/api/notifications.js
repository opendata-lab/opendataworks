import { ref } from 'vue'
import dayjs from 'dayjs'
import request from '@/utils/request'

export const NOTIFICATION_CATEGORY_LABELS = Object.freeze({
  RUN_FAILED: '工作流运行失败',
  QUALITY: '数据质量异常',
  QUALITY_STRONG: '强规则',
  QUALITY_WEAK: '弱规则',
  SOURCE_SYNC: '数据源调度同步失败',
  METADATA: '元数据采集失败',
  SCHEMA_CHANGED: '上游表结构变化',
  RO_ISOLATION: '只读账号未隔离',
  MEMBERSHIP: '空间成员与角色变更',
  BACKUP: '数据备份异常'
})

export const notificationState = {
  unreadCount: ref(0),
  syncVersion: ref(0),
  lastChange: ref(null)
}

export function syncNotificationUnread(unreadCount, change = null) {
  if (typeof unreadCount === 'number' && Number.isFinite(unreadCount)) {
    notificationState.unreadCount.value = Math.max(0, unreadCount)
  }
  notificationState.lastChange.value = change
  notificationState.syncVersion.value += 1
}

export function resetNotificationState() {
  notificationState.unreadCount.value = 0
  notificationState.lastChange.value = null
  notificationState.syncVersion.value += 1
}

export function categoryLabel(category) {
  return NOTIFICATION_CATEGORY_LABELS[category] || category || ''
}

export function formatNotificationTime(value) {
  if (!value) return ''
  const parsed = dayjs(value)
  return parsed.isValid() ? parsed.format('YYYY-MM-DD HH:mm') : String(value)
}

export function formatNotificationMeta(item) {
  const parts = []
  if (item?.spaceName) parts.push(item.spaceName)
  else if (item?.ref && item.ref.spaceId == null) parts.push('平台级')
  const t = formatNotificationTime(item?.occurredAt)
  if (t) parts.push(t)
  return parts.join(' · ')
}

export const notificationsApi = {
  list(params = {}, config = {}) {
    return request.get('/v1/portal/notifications', { params, ...config })
  },
  markRead(eventId, config = {}) {
    return request.put(`/v1/portal/notifications/${encodeURIComponent(eventId)}/read`, null, config)
  },
  markAllRead(config = {}) {
    return request.put('/v1/portal/notifications/read-all', null, config)
  },
  getSettings(config = {}) {
    return request.get('/v1/portal/notifications/settings', config)
  },
  updateSetting(category, enabled, config = {}) {
    return request.put(`/v1/portal/notifications/settings/${encodeURIComponent(category)}`, { enabled }, config)
  },
  listPending(params = {}, config = {}) {
    return request.get('/v1/portal/me/pending', { params, ...config })
  }
}
