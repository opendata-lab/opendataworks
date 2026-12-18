import dayjs from 'dayjs'

export const VALID_TIME_RANGES = ['today', '7d', '30d', 'all']
export const VALID_STATUSES = ['all', 'success', 'failed', 'running', 'killed', 'paused', 'pending']

export const buildWorkflowExecutionParams = ({
  workflowId,
  pageNum,
  pageSize,
  status,
  refresh = false
}) => {
  const params = { pageNum, pageSize, refresh }
  if (workflowId) params.workflowId = Number(workflowId)
  if (status) params.status = status
  return params
}

export const resolveTimeRangeBounds = (timeRange, now = dayjs()) => {
  if (!timeRange || timeRange === 'all') return { from: undefined, to: undefined }
  const todayStart = now.startOf('day')
  const tomorrowStart = todayStart.add(1, 'day')
  const fmt = (d) => d.format('YYYY-MM-DDTHH:mm:ss')
  if (timeRange === 'today') return { from: fmt(todayStart), to: fmt(tomorrowStart) }
  if (timeRange === '7d') return { from: fmt(todayStart.subtract(6, 'day')), to: fmt(tomorrowStart) }
  if (timeRange === '30d') return { from: fmt(todayStart.subtract(29, 'day')), to: fmt(tomorrowStart) }
  return { from: undefined, to: undefined }
}

export const parseRunsQuery = (query = {}, defaultSpaceId = '') => {
  const rawScope = String(query.scope || '').toLowerCase()
  const scope = rawScope === 'all' ? 'all' : 'current'
  const spaceId = scope === 'all' ? '' : String(query.spaceId || defaultSpaceId || '')
  const runId = query.runId ? String(query.runId) : ''
  const rawRange = String(query.timeRange || '')
  const from = runId ? '' : (query.from ? String(query.from) : '')
  const to = runId ? '' : (query.to ? String(query.to) : '')
  const timeRange = runId
    ? 'all'
    : (VALID_TIME_RANGES.includes(rawRange) ? rawRange : (from || to ? 'custom' : '7d'))
  const rawStatus = String(query.status || 'all').toLowerCase()
  const status = VALID_STATUSES.includes(rawStatus) ? rawStatus : 'all'
  const workflowId = query.workflowId ? String(query.workflowId) : ''
  const ownerId = query.ownerId ? String(query.ownerId) : ''
  const page = Math.max(1, Number(query.page) || 1)
  const size = Math.min(100, Math.max(1, Number(query.size) || 20))
  return { scope, spaceId, workflowId, ownerId, status, timeRange, from, to, runId, page, size }
}

export const serializeRunsQuery = (state) => {
  const q = { scope: state.scope || 'current' }
  if (q.scope === 'current' && state.spaceId) q.spaceId = String(state.spaceId)
  if (state.workflowId) q.workflowId = String(state.workflowId)
  if (state.ownerId) q.ownerId = String(state.ownerId)
  if (state.status && state.status !== 'all') q.status = state.status
  if (state.runId) {
    q.runId = String(state.runId)
  } else if (state.from && state.to) {
    q.from = state.from
    q.to = state.to
    if (state.timeRange && state.timeRange !== 'custom') q.timeRange = state.timeRange
  } else if (state.timeRange && state.timeRange !== '7d') {
    q.timeRange = state.timeRange
  }
  if (state.page && state.page > 1) q.page = String(state.page)
  if (state.size && state.size !== 20) q.size = String(state.size)
  return q
}

export const buildPortalRunParams = (state, now = dayjs()) => {
  const params = {
    scope: state.scope || 'current',
    page: Math.max(1, Number(state.page) || 1),
    size: Math.min(100, Math.max(1, Number(state.size) || 20))
  }
  if (params.scope === 'current' && state.spaceId) {
    params.spaceId = Number(state.spaceId)
  }
  if (state.workflowId) params.workflowId = Number(state.workflowId)
  if (state.ownerId) params.ownerId = Number(state.ownerId)
  if (state.status && state.status !== 'all') params.status = state.status
  if (state.runId) {
    params.runId = Number(state.runId)
  } else if (state.from || state.to) {
    if (state.from) params.from = state.from
    if (state.to) params.to = state.to
  } else {
    const bounds = resolveTimeRangeBounds(state.timeRange || '7d', now)
    if (bounds.from) params.from = bounds.from
    if (bounds.to) params.to = bounds.to
  }
  return params
}
