// Data API prefixes that must carry spaceId=<current space> as a query param.
export const SPACE_SCOPED_API_PREFIXES = Object.freeze([
  '/v1/query',
  '/v1/data-query',
  '/v1/tables',
  '/v1/table-designer',
  '/v1/table-create',
  '/v1/lineage',
  '/v1/doris-clusters',
  '/v1/data-export',
  '/v1/inspections',
  '/v1/inspection',
  '/v1/quality'
])

let activeSpaceIdGetter = null

export function registerSpaceIdGetter(getter) {
  activeSpaceIdGetter = typeof getter === 'function' ? getter : null
}

export function getActiveSpaceId() {
  if (!activeSpaceIdGetter) return ''
  try {
    const id = activeSpaceIdGetter()
    return id === null || id === undefined ? '' : String(id).trim()
  } catch {
    return ''
  }
}

export function normalizeApiPath(url) {
  if (typeof url !== 'string') return ''
  const withoutQuery = url.split('?')[0].trim()
  if (!withoutQuery) return ''
  const withoutApiPrefix = withoutQuery.startsWith('/api/')
    ? withoutQuery.slice(4)
    : withoutQuery
  return withoutApiPrefix.startsWith('/') ? withoutApiPrefix : `/${withoutApiPrefix}`
}

export function isSpaceScopedApiPath(url) {
  const path = normalizeApiPath(url)
  if (!path) return false
  return SPACE_SCOPED_API_PREFIXES.some(prefix => path === prefix || path.startsWith(`${prefix}/`))
}

export function attachSpaceIdParam(config, spaceId = getActiveSpaceId()) {
  if (!config || !spaceId || !isSpaceScopedApiPath(config.url)) return config
  const hasInUrl = typeof config.url === 'string' && /[?&]spaceId=/.test(config.url)
  if (hasInUrl) return config
  if (config.params instanceof URLSearchParams) {
    if (!config.params.has('spaceId')) {
      const next = new URLSearchParams(config.params)
      next.set('spaceId', String(spaceId))
      config.params = next
    }
    return config
  }
  const existing = config.params?.spaceId
  if (existing === undefined || existing === null || existing === '') {
    config.params = { ...(config.params || {}), spaceId: String(spaceId) }
  }
  return config
}
