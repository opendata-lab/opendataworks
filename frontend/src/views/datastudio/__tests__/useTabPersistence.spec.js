import { describe, it, expect, beforeEach, vi } from 'vitest'
import { ref, reactive, nextTick } from 'vue'
import {
  DEMO_WORKSPACE_TABS_STORAGE_KEY,
  LEGACY_WORKSPACE_TABS_STORAGE_KEY,
  WORKSPACE_TABS_STORAGE_KEY_PREFIX,
  buildWorkspaceTabsStorageKey,
  resolvePlatformUserId,
  useTabPersistence,
} from '../composables/useTabPersistence'

const KEY = 'odw:test:tabs'

function setup(initialTabs = [], options = {}) {
  const openTabs = ref(initialTabs)
  const activeTab = ref('')
  const tabStates = reactive({})
  const queryTabCounter = ref(1)
  const createTabState = (table) => ({ table: { ...table }, query: { sql: '', limit: 200 } })
  const api = useTabPersistence({
    openTabs,
    activeTab,
    tabStates,
    queryTabCounter,
    createTabState,
    storageKey: options.storageKey !== undefined ? options.storageKey : KEY,
    legacyStorageKeys: options.legacyStorageKeys || [],
  })
  return { openTabs, activeTab, tabStates, queryTabCounter, api }
}

describe('useTabPersistence', () => {
  beforeEach(() => {
    localStorage.clear()
    vi.useRealTimers()
  })

  it('flush persists a non-empty snapshot to localStorage', () => {
    const { activeTab, tabStates, api } = setup([{ id: 't1', kind: 'table', tableName: 'orders', dbName: 'db', sourceId: '1' }])
    tabStates['t1'] = { table: { dbName: 'db', sourceId: '1', id: 9 }, query: { sql: 'select 1', limit: 50 } }
    activeTab.value = 't1'
    api.flushPersistTabs()
    const raw = JSON.parse(localStorage.getItem(KEY))
    expect(raw.version).toBe(1)
    expect(raw.activeTab).toBe('t1')
    expect(raw.tabs[0]).toMatchObject({ id: 't1', kind: 'table', sql: 'select 1', limit: 50 })
  })

  it('flush removes the key when there are no tabs', () => {
    localStorage.setItem(KEY, 'stale')
    const { api } = setup([])
    api.flushPersistTabs()
    expect(localStorage.getItem(KEY)).toBeNull()
  })

  it('restore rebuilds tabStates/openTabs/activeTab and query counter', () => {
    localStorage.setItem(
      KEY,
      JSON.stringify({
        version: 1,
        activeTab: 'q3',
        tabs: [
          { id: 'q3', kind: 'query', tableName: 'query3', dbName: 'db', sourceId: '1', sql: 'select 2', limit: 10 },
        ],
      })
    )
    const { openTabs, activeTab, tabStates, queryTabCounter, api } = setup([])
    expect(api.restoreTabsFromStorage()).toBe(true)
    expect(openTabs.value).toHaveLength(1)
    expect(activeTab.value).toBe('q3')
    expect(tabStates['q3'].query.sql).toBe('select 2')
    expect(tabStates['q3'].query.limit).toBe(10)
    expect(queryTabCounter.value).toBe(4) // max index 3 + 1
  })

  it('restore returns false on missing or version-mismatched payload', () => {
    const { api } = setup([])
    expect(api.restoreTabsFromStorage()).toBe(false)
    localStorage.setItem(KEY, JSON.stringify({ version: 99, tabs: [] }))
    expect(api.restoreTabsFromStorage()).toBe(false)
    localStorage.setItem(KEY, 'not-json')
    expect(api.restoreTabsFromStorage()).toBe(false)
  })

  it('schedules a debounced persist when the snapshot changes (not during restore)', async () => {
    vi.useFakeTimers()
    const { openTabs, tabStates } = (() => {
      const s = setup([])
      return s
    })()
    openTabs.value = [{ id: 't9', kind: 'table', tableName: 'x', dbName: 'db', sourceId: '1' }]
    tabStates['t9'] = { table: { dbName: 'db', sourceId: '1' }, query: { sql: '', limit: 200 } }
    await nextTick()
    vi.advanceTimersByTime(300)
    expect(localStorage.getItem(KEY)).not.toBeNull()
  })

  it('builds per-user storage keys from userId or id, returns null when logged out, and keeps demo key in demo mode', () => {
    expect(resolvePlatformUserId({ userId: '101', username: 'alice' })).toBe('101')
    expect(resolvePlatformUserId({ id: 42, username: 'bob' })).toBe('42')
    expect(resolvePlatformUserId(null)).toBe('')

    expect(buildWorkspaceTabsStorageKey({ user: { userId: '101' } })).toBe(
      `${LEGACY_WORKSPACE_TABS_STORAGE_KEY}:user:101`
    )
    expect(buildWorkspaceTabsStorageKey({ user: { userId: 'sso:u/1' } })).toBe(
      `${LEGACY_WORKSPACE_TABS_STORAGE_KEY}:user:sso%3Au%2F1`
    )
    expect(buildWorkspaceTabsStorageKey({ user: null })).toBeNull()
    expect(buildWorkspaceTabsStorageKey({ user: null, isDemoMode: true })).toBe(
      DEMO_WORKSPACE_TABS_STORAGE_KEY
    )
  })

  it('isolates drafts between user A and user B and ignores storage when storageKey is null', () => {
    const keyA = buildWorkspaceTabsStorageKey({ user: { userId: '1' } })
    const keyB = buildWorkspaceTabsStorageKey({ user: { userId: '2' } })

    const userA = setup([{ id: 'q1', kind: 'query', tableName: 'query1', dbName: 'db_a', sourceId: '1' }], {
      storageKey: ref(keyA),
    })
    userA.tabStates.q1 = { table: { dbName: 'db_a', sourceId: '1' }, query: { sql: 'SELECT * FROM admin_only', limit: 100 } }
    userA.activeTab.value = 'q1'
    userA.api.flushPersistTabs()

    const userB = setup([], { storageKey: ref(keyB) })
    expect(userB.api.restoreTabsFromStorage()).toBe(false)
    expect(userB.openTabs.value).toEqual([])

    userB.openTabs.value = [{ id: 'q2', kind: 'query', tableName: 'query2', dbName: 'db_b', sourceId: '2' }]
    userB.tabStates.q2 = { table: { dbName: 'db_b', sourceId: '2' }, query: { sql: 'SELECT * FROM user_b', limit: 50 } }
    userB.activeTab.value = 'q2'
    userB.api.flushPersistTabs()

    expect(JSON.parse(localStorage.getItem(keyA)).tabs[0].sql).toBe('SELECT * FROM admin_only')
    expect(JSON.parse(localStorage.getItem(keyB)).tabs[0].sql).toBe('SELECT * FROM user_b')

    const loggedOut = setup([{ id: 'q3', kind: 'query', tableName: 'query3', dbName: '', sourceId: '' }], {
      storageKey: ref(null),
    })
    loggedOut.api.flushPersistTabs()
    expect(loggedOut.api.restoreTabsFromStorage()).toBe(false)
    expect(Object.keys(localStorage).sort()).toEqual([keyA, keyB].sort())
  })

  it('drops legacy un-keyed storage key on first load without migrating its data', () => {
    const keyB = buildWorkspaceTabsStorageKey({ user: { userId: '2' } })
    localStorage.setItem(
      LEGACY_WORKSPACE_TABS_STORAGE_KEY,
  WORKSPACE_TABS_STORAGE_KEY_PREFIX,
      JSON.stringify({
        version: 1,
        activeTab: '1::admin_db.secret',
        tabs: [
          {
            id: '1::admin_db.secret',
            kind: 'table',
            tableName: 'secret',
            dbName: 'admin_db',
            sourceId: '1',
            sql: 'SELECT * FROM secret',
            limit: 200,
          },
        ],
      })
    )

    const userB = setup([], {
      storageKey: ref(keyB),
      legacyStorageKeys: [LEGACY_WORKSPACE_TABS_STORAGE_KEY],
    })
    expect(userB.api.restoreTabsFromStorage()).toBe(false)
    expect(userB.openTabs.value).toEqual([])
    expect(localStorage.getItem(LEGACY_WORKSPACE_TABS_STORAGE_KEY)).toBeNull()
    expect(localStorage.getItem(keyB)).toBeNull()
  })

  it('does not flush a stale debounced write after the active storageKey changes to null or another user', async () => {
    vi.useFakeTimers()
    const keyA = buildWorkspaceTabsStorageKey({ user: { userId: '1' } })
    const keyB = buildWorkspaceTabsStorageKey({ user: { userId: '2' } })
    const storageKey = ref(keyA)
    const session = setup([], { storageKey })

    session.openTabs.value = [{ id: 'q1', kind: 'query', tableName: 'query1', dbName: 'db_a', sourceId: '1' }]
    session.tabStates.q1 = { table: { dbName: 'db_a', sourceId: '1' }, query: { sql: 'SELECT 1', limit: 200 } }

    storageKey.value = keyB
    vi.advanceTimersByTime(300)
    expect(localStorage.getItem(keyA)).toBeNull()
    expect(localStorage.getItem(keyB)).toBeNull()
  })
})


it('persists independent query target and explicitly empty schema without changing object identity', () => {
  localStorage.clear()
  const original = setup([{ id: 't1', kind: 'table', tableName: 'orders', dbName: 'db', sourceId: '1' }])
  original.tabStates.t1 = { table: { id: 9, dbName: 'db', sourceId: '1' }, query: { sql: 'SELECT 1', sourceId: '2', dbName: '', limit: 200 } }
  original.api.flushPersistTabs()
  const restored = setup()
  expect(restored.api.restoreTabsFromStorage()).toBe(true)
  expect(restored.tabStates.t1.table).toMatchObject({ id: 9, dbName: 'db', sourceId: '1' })
  expect(restored.tabStates.t1.query).toMatchObject({ sql: 'SELECT 1', sourceId: '2', dbName: '' })
})

describe('workspace key per space', () => {
  it('keys the workspace by user and space so spaces keep separate tabs', () => {
    expect(buildWorkspaceTabsStorageKey({ user: { userId: '7' }, spaceId: '3' })).toBe(`${WORKSPACE_TABS_STORAGE_KEY_PREFIX}7:space:3`)
    expect(buildWorkspaceTabsStorageKey({ user: { userId: '7' }, spaceId: '4' })).not.toBe(buildWorkspaceTabsStorageKey({ user: { userId: '7' }, spaceId: '3' }))
    expect(buildWorkspaceTabsStorageKey({ user: { userId: '7' } })).toBe(`${WORKSPACE_TABS_STORAGE_KEY_PREFIX}7`)
  })
})
