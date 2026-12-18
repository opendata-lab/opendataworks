import dayjs from 'dayjs'
import request from '@/utils/request'

export const NOTIFICATION_CATEGORY_LABELS = Object.freeze({
  RUN_FAILED: '工作流运行失败',
  QUALITY: '数据质量异常',
  SOURCE_SYNC: '数据源调度同步失败',
  METADATA: '元数据采集失败',
  RO_ISOLATION: '只读账号未隔离',
  MEMBERSHIP: '空间成员与角色变更',
  BACKUP: '平台备份失败'
})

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

/**
 * Resolve in-app route target for PR2 notification/pending refs ({type, id, spaceId}).
 * Returns null for revoked/non-navigable items (e.g. stripped MEMBERSHIP notices).
 */
export function notificationLocation(ref, category) {
  if (!ref || !ref.type || !ref.id) return null
  const id = String(ref.id)
  const spaceId = ref.spaceId != null && ref.spaceId !== '' ? String(ref.spaceId) : null
  switch (ref.type) {
    case 'RUN':
      return spaceId ? { path: '/runs', query: { scope: 'current', spaceId, runId: id } } : null
    case 'ISSUE':
      return spaceId ? { path: '/inspection', query: { spaceId, issueId: id } } : null
    case 'SPACE_SOURCE':
      if (!spaceId) return null
      if (category === 'METADATA') {
        return { path: '/metadata-sync', query: { spaceId, spaceDatasourceId: id } }
      }
      return { path: '/settings', query: { tab: 'datasource', spaceId, sourceId: id } }
    case 'COMPUTE_SOURCE':
      return { path: '/metadata-sync', query: { sourceId: id, tab: 'history' } }
    case 'SPACE':
      return spaceId ? { path: '/workflows', query: { spaceId } } : null
    default:
      return null
  }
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
