// Summary pages that list data across spaces. The top-bar space selector drives them through the
// URL: each entry reads the selected value ('all' or a space id) from the page's query and writes
// a new query for a chosen value, keeping the page's own query conventions.
// `defaultAll` is the page's choice when the query names nothing: every summary page opens on
// 「全部空间」 (user-confirmed prototype, 2026-12-23).

const pick = (query, keys) => Object.fromEntries(
  keys.filter(key => query[key] != null && query[key] !== '').map(key => [key, query[key]])
)

const scopeRead = query => (String(query.scope || '').toLowerCase() === 'all' ? 'all' : String(query.spaceId || ''))
// scope=current without a spaceId still means the current space (older links).
const scopeReadWithCurrent = (query, currentSpaceId) =>
  scopeRead(query) || (String(query.scope || '').toLowerCase() === 'current' ? String(currentSpaceId || '') : '')
const spaceIdRead = query => String(query.spaceId || '') || 'all'

export const summaryScopes = {
  '/ops-overview': {
    defaultAll: true,
    read: scopeReadWithCurrent,
    write: (query, value) => (value === 'all' ? { scope: 'all' } : { scope: 'current', spaceId: value })
  },
  '/runs': {
    defaultAll: true,
    read: scopeReadWithCurrent,
    // Workflow, owner, run and page belong to one space, so they reset.
    write: (query, value) => ({
      ...pick(query, ['status', 'timeRange', 'from', 'to', 'size']),
      ...(value === 'all' ? { scope: 'all' } : { scope: 'current', spaceId: value })
    })
  },
  '/catalog': {
    defaultAll: true,
    read: spaceIdRead,
    // Keep browsing dimension, keyword, sort and favorite filter; space-bound node, source and page reset.
    write: (query, value) => ({
      ...pick(query, ['q', 'dim', 'sort', 'favoriteOnly']),
      ...(value === 'all' ? {} : { spaceId: value })
    })
  },
  '/search': {
    defaultAll: true,
    read: query => (['current', 'space'].includes(query.scope) && query.spaceId ? String(query.spaceId) : 'all'),
    write: (query, value) => ({
      ...pick(query, ['q', 'type']),
      ...(value === 'all' ? { scope: 'all' } : { scope: 'space', spaceId: value })
    })
  },
  '/notifications': {
    defaultAll: true,
    read: spaceIdRead,
    write: (query, value) => (value === 'all' ? {} : { spaceId: value }),
    // Messages without a space; only platform admins receive them.
    extra: auth => (auth?.isAdmin ? [{ value: 'platform', label: '平台级消息' }] : [])
  },
  '/me/pending': {
    defaultAll: true,
    read: spaceIdRead,
    write: (query, value) => (value === 'all' ? {} : { spaceId: value })
  }
}

// Vue Router also matches a trailing slash (/runs/), so compare without it.
const canonical = path => String(path || '').replace(/\/+$/, '') || '/'

export const summaryScopeFor = path => summaryScopes[canonical(path)] || null

// The selected value for the top bar: 'all', a space id, or the current space when the page
// defaults to one space and the query names none.
export function selectedSummaryValue(scope, query, currentSpaceId) {
  const value = scope.read(query || {}, currentSpaceId)
  if (value) return value
  return scope.defaultAll ? 'all' : String(currentSpaceId || '')
}

// Space administration in the admin center uses the top-bar selector, limited to the spaces the user
// can manage. The settings page publishes that list only while a space tab is shown (including its
// fallback to 成员 for a tab the user cannot open), so the path alone decides here.
export const isSpaceAdminRoute = route => canonical(route?.path) === '/settings'
