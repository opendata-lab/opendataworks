// Summary pages that list data across spaces. The top-bar space selector drives them through the
// URL: each entry reads the selected value ('all' or a space id) from the page's query and writes
// a new query for a chosen value, keeping the page's own query conventions.
// `defaultAll` is the page's choice when the query names nothing.

const pick = (query, keys) => Object.fromEntries(
  keys.filter(key => query[key] != null && query[key] !== '').map(key => [key, query[key]])
)

const scopeRead = query => (String(query.scope || '').toLowerCase() === 'all' ? 'all' : String(query.spaceId || ''))
const spaceIdRead = query => String(query.spaceId || '') || 'all'

export const summaryScopes = {
  '/ops-overview': {
    defaultAll: false,
    read: scopeRead,
    write: (query, value) => (value === 'all' ? { scope: 'all' } : { scope: 'current', spaceId: value })
  },
  '/runs': {
    defaultAll: false,
    read: scopeRead,
    // Workflow, owner, run and page belong to one space, so they reset.
    write: (query, value) => ({
      ...pick(query, ['status', 'timeRange', 'from', 'to', 'size']),
      ...(value === 'all' ? { scope: 'all' } : { scope: 'current', spaceId: value })
    })
  },
  '/catalog': {
    defaultAll: true,
    read: spaceIdRead,
    write: (query, value) => ({ ...pick(query, ['q']), ...(value === 'all' ? {} : { spaceId: value }) })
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

export const summaryScopeFor = path => summaryScopes[path] || null

// The selected value for the top bar: 'all', a space id, or the current space when the page
// defaults to one space and the query names none.
export function selectedSummaryValue(scope, query, currentSpaceId) {
  const value = scope.read(query || {})
  if (value) return value
  return scope.defaultAll ? 'all' : String(currentSpaceId || '')
}

// Space administration tabs in the admin center use the top-bar selector, limited to the spaces
// the user can manage.
export const isSpaceAdminRoute = route =>
  route?.path === '/settings' && ['members', 'datasource', undefined, ''].includes(route.query?.tab)
