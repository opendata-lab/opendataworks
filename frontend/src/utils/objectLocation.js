const POSITIVE_DECIMAL = /^[1-9]\d*$/

export const normalizePositiveId = (v) => {
  if (v === null || v === undefined) return ''
  const s = String(v).trim()
  return POSITIVE_DECIMAL.test(s) ? s : ''
}

export const refKey = (ref) =>
  ref?.type ? `${String(ref.type).toUpperCase()}:${normalizePositiveId(ref.spaceId)}:${normalizePositiveId(ref.id)}` : ''

/** 统一把后端 ObjectRef 映射为受控站内路由目标；非法或缺失必填 ID 时返回 null。 */
export function objectLocation(ref, options = {}) {
  if (!ref || typeof ref !== 'object') return null
  const type = String(ref.type || '').trim().toUpperCase()
  const id = normalizePositiveId(ref.id)
  const spaceId = normalizePositiveId(ref.spaceId)
  switch (type) {
    case 'QUALITY_TABLE': return id && spaceId ? { path: '/datastudio', query: { spaceId, tableId: id, inspector: 'quality' } } : null
    case 'TABLE': return id && spaceId ? { path: `/tables/${id}`, query: { spaceId } } : null
    case 'WORKFLOW': return id && spaceId ? { path: `/workflows/${id}`, query: { spaceId } } : null
    case 'TASK': return id && spaceId ? { path: '/tasks', query: { spaceId, taskId: id } } : null
    case 'QUERY_HISTORY': return id && spaceId ? { path: '/datastudio', query: { spaceId, historyId: id } } : null
    case 'RUN': return id && spaceId ? { path: '/runs', query: { scope: 'current', spaceId, runId: id } } : null
    case 'ISSUE': return id && spaceId ? { path: '/inspection', query: { spaceId, issueId: id } } : null
    case 'SPACE_SOURCE':
      if (!id || !spaceId) return null
      return (options.intent === 'metadata' || options.category === 'METADATA')
        ? { path: '/metadata-sync', query: { spaceId, spaceDatasourceId: id } }
        : { path: '/settings', query: { tab: 'datasource', spaceId, sourceId: id } }
    case 'COMPUTE_SOURCE': {
      if (!id) return null
      const query = { sourceId: id, tab: 'history' }
      if (options.intent === 'metadata' || options.category === 'METADATA') {
        query.status = 'ABNORMAL'
        const historyId = normalizePositiveId(options.historyId)
        if (historyId) query.historyId = historyId
      }
      return { path: '/metadata-sync', query }
    }
    case 'SPACE': return (id || spaceId) ? { path: '/workflows', query: { spaceId: id || spaceId } } : null
    // 空间消息去空间的备份记录（只看失败）；平台级消息去平台设置的数据备份（顶部有失败重试和用量）
    case 'BACKUP_RUN':
      if (!id) return null
      return spaceId ? { path: '/backup', query: { spaceId, status: 'FAILED' } } : { path: '/settings', query: { tab: 'backup' } }
    case 'BACKUP_CAPACITY': return { path: '/settings', query: { tab: 'backup' } }
    default: return null
  }
}

/** 跨空间表默认打开上下文：优先明确指定空间，其次有命中的当前空间，否则首个命中空间。 */
export function pickDefaultTableSpace(item, { currentSpaceId = '', preferredSpaceId = '' } = {}) {
  const list = item?.spaces?.length
    ? item.spaces
    : item?.ref
      ? [{ ref: item.ref, spaceId: String(item.ref.spaceId || ''), spaceName: item.spaceName || '', sourceName: '', favorite: Boolean(item.favorite), hitTypes: [], matchedFields: [] }]
      : []
  if (!list.length) return null
  const pref = String(preferredSpaceId || '')
  if (pref) {
    const found = list.find((s) => String(s.spaceId) === pref)
    if (found) return found
  }
  const anyHit = list.some((s) => s.hitTypes?.length > 0)
  const cur = String(currentSpaceId || '')
  if (cur) {
    const curItem = list.find((s) => String(s.spaceId) === cur)
    if (curItem && (!anyHit || curItem.hitTypes?.length > 0)) return curItem
  }
  return (anyHit ? list.find((s) => s.hitTypes?.length > 0) : null) || list[0]
}

export function tableStudioLocation(item, spaceItem) {
  const id = normalizePositiveId(spaceItem?.ref?.id ?? item?.ref?.id)
  const spaceId = normalizePositiveId(spaceItem?.spaceId ?? item?.ref?.spaceId)
  if (!id || !spaceId) return null
  const query = { spaceId, tableId: id }
  if (spaceItem?.clusterId) query.clusterId = String(spaceItem.clusterId)
  if (item?.db) query.database = item.db
  if (item?.name) query.tableName = item.name
  return { path: '/datastudio', query }
}

export function tableLineageLocation(item, spaceItem) {
  const id = normalizePositiveId(spaceItem?.ref?.id ?? item?.ref?.id)
  const spaceId = normalizePositiveId(spaceItem?.spaceId ?? item?.ref?.spaceId)
  return id && spaceId ? { path: '/lineage', query: { spaceId, tableId: id } } : null
}

export function highlightSegments(text, keyword) {
  const raw = text == null ? '' : String(text)
  const term = String(keyword || '').trim()
  if (!raw || !term) return [{ text: raw, match: false }]
  const lower = raw.toLowerCase(), needle = term.toLowerCase(), parts = []
  let idx = 0
  while (idx < raw.length) {
    const found = lower.indexOf(needle, idx)
    if (found < 0) { parts.push({ text: raw.slice(idx), match: false }); break }
    if (found > idx) parts.push({ text: raw.slice(idx, found), match: false })
    parts.push({ text: raw.slice(found, found + term.length), match: true })
    idx = found + term.length
  }
  return parts
}
