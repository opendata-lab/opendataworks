import { definition } from '@/utils/__tests__/datasourceFixtures'
// 运行时挂载冒烟（P2-2 F4+ 的安全网）。
// shallowMount 会真正执行 DataStudioNew 的 script setup / composables / computed /
// onMounted 与模板渲染（子组件被 stub）。若 composable 抽取破坏了引用或响应式，
// 挂载/渲染会抛错，本测试即失败 —— 这是 build/lint 之外能在本环境拿到的运行时验证。
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { reactive } from 'vue'
import { mount, shallowMount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus from 'element-plus'

// 所有被访问的方法都返回一个稳定的空响应，避免 onMounted 内的接口调用抛错。
// 用 vi.hoisted 让工厂可在被提升的 vi.mock 中安全引用。
const { apiStub, routeState, replaceRoute, listClusters, getTable, getTableDdl, createField, getFields, queryHistory, queryAnalyze, queryExecute, msgBoxClose, logoutApi } = vi.hoisted(() => {
  const routeState = { query: {}, params: {}, path: '/datastudio', fullPath: '/datastudio' }
  const replaceRoute = vi.fn()
  const listClusters = vi.fn(() => Promise.resolve([]))
  const getTable = vi.fn(() => Promise.resolve({}))
  const getTableDdl = vi.fn(() => Promise.resolve(''))
  const createField = vi.fn(() => Promise.resolve({}))
  const getFields = vi.fn(() => Promise.resolve([]))
  const queryHistory = vi.fn(() => Promise.resolve({ records: [], total: 0 }))
  const queryAnalyze = vi.fn(() => Promise.resolve({ riskItems: [], confirmChallenges: [] }))
  const queryExecute = vi.fn(() => Promise.resolve({ columns: [], rows: [], resultSets: [] }))
  const msgBoxClose = vi.fn()
  const logoutApi = vi.fn(() => Promise.resolve())
  const apiStub = (overrides = {}) =>
    new Proxy(
      {},
      {
        get: (_, prop) => overrides[prop] || (() =>
          Promise.resolve({ data: [], records: [], total: 0, code: 0, success: true })),
      }
    )
  return { apiStub, routeState, replaceRoute, listClusters, getTable, getTableDdl, createField, getFields, queryHistory, queryAnalyze, queryExecute, msgBoxClose, logoutApi }
})

vi.mock('@/api/auth', () => ({ authApi: apiStub({ logout: logoutApi }) }))
vi.mock('@/api/table', () => ({ tableApi: apiStub({ getById: getTable, getTableDdl, createField, getFields }) }))
vi.mock('@/api/lineage', () => ({ lineageApi: apiStub() }))
vi.mock('@/api/doris', () => ({ dorisClusterApi: apiStub({ list: listClusters, getDatabases: () => Promise.resolve([]) }) }))
vi.mock('@/api/query', () => ({ dataQueryApi: apiStub({ history: queryHistory, analyze: queryAnalyze, execute: queryExecute }) }))
vi.mock('@/api/domain', () => ({ businessDomainApi: apiStub(), dataDomainApi: apiStub() }))

vi.mock('@/utils/loadEcharts', () => ({ loadEcharts: vi.fn(() => Promise.resolve({})) }))
vi.mock('@/demo/runtime', () => ({ isDemoMode: false, showDemoReadonlyMessage: vi.fn() }))

const reactiveRouteState = reactive(routeState)
vi.mock('vue-router', () => ({
  useRoute: () => reactiveRouteState,
  useRouter: () => ({ push: vi.fn(), replace: replaceRoute, currentRoute: { value: { query: {} } } }),
}))

vi.mock('element-plus', async (importOriginal) => {
  const actual = await importOriginal()
  const msg = Object.assign(vi.fn(), {
    success: vi.fn(),
    warning: vi.fn(),
    error: vi.fn(),
    info: vi.fn(),
    closeAll: vi.fn(),
  })
  return {
    ...actual,
    ElMessage: msg,
    ElMessageBox: {
      ...actual.ElMessageBox,
      confirm: vi.fn(() => Promise.resolve()),
      alert: vi.fn(() => Promise.resolve()),
      prompt: vi.fn(() => Promise.resolve({ value: '' })),
      close: msgBoxClose,
    },
  }
})

import DataStudioNew from '../DataStudioNew.vue'
import DataStudioResultPanel from '../components/DataStudioResultPanel.vue'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import {
  LEGACY_WORKSPACE_TABS_STORAGE_KEY,
  buildWorkspaceTabsStorageKey,
} from '../composables/useTabPersistence'

const mountStudio = () =>
  shallowMount(DataStudioNew, {
    global: {
      stubs: {
        // 重组件统一 stub，专注验证本组件自身的 setup/模板不抛错
        PersistentTabs: true,
        TaskEditDrawer: true,
        DataStudioResultGrid: true,
        DataStudioRightPanel: true,
        SqlEditor: true,
        CreateTableDrawer: true,
      },
      // 让未注册的 Element Plus 元素/指令不致命
      config: { warnHandler: () => {} },
      directives: {
        loading: {},
      },
    },
  })

// jsdom 不带 IntersectionObserver/ResizeObserver；组件 onMounted 会用到，stub 掉以免
// 异步路径产生无关的未处理错误污染冒烟信号
class NoopObserver {
  observe() {}
  unobserve() {}
  disconnect() {}
  takeRecords() {
    return []
  }
}

describe('DataStudioNew runtime mount smoke', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    localStorage.clear()
    reactiveRouteState.query = {}
    replaceRoute.mockClear()
    listClusters.mockReset().mockResolvedValue([])
    getTable.mockReset().mockResolvedValue({})
    getTableDdl.mockReset().mockResolvedValue('')
    createField.mockReset().mockResolvedValue({})
    getFields.mockReset().mockResolvedValue([])
    queryHistory.mockReset().mockResolvedValue({ records: [], total: 0 })
    queryAnalyze.mockReset().mockResolvedValue({ riskItems: [], confirmChallenges: [] })
    queryExecute.mockReset().mockResolvedValue({ columns: [], rows: [], resultSets: [] })
    msgBoxClose.mockClear()
    logoutApi.mockReset().mockResolvedValue(undefined)
    vi.stubGlobal('IntersectionObserver', NoopObserver)
    vi.stubGlobal('ResizeObserver', NoopObserver)
  })

  it('mounts and renders without throwing (setup + composables + onMounted)', () => {
    const wrapper = shallowMount(DataStudioNew, {
      global: {
        stubs: {
          // 重组件统一 stub，专注验证本组件自身的 setup/模板不抛错
          PersistentTabs: true,
          TaskEditDrawer: true,
          DataStudioResultGrid: true,
          DataStudioRightPanel: true,
          SqlEditor: true,
          CreateTableDrawer: true,
        },
        // 让未注册的 Element Plus 元素/指令不致命
        config: { warnHandler: () => {} },
        directives: {
          loading: {},
        },
      },
    })

    expect(wrapper.exists()).toBe(true)
    // 根容器渲染成功
    expect(wrapper.find('.data-studio, .datastudio, [class]').exists()).toBe(true)
    wrapper.unmount()
  })

  it('keeps synced PostgreSQL objects out of Doris-only panels and operations', () => {
    const wrapper = shallowMount(DataStudioNew, { global: {
      stubs: { PersistentTabs: true, TaskEditDrawer: true, DataStudioResultGrid: true, DataStudioRightPanel: true, SqlEditor: true, CreateTableDrawer: true },
      config: { warnHandler: () => {} }, directives: { loading: {} },
    } })
    const state = wrapper.vm.$.setupState
    expect(state.hasEngineProperties({ sourceType: 'POSTGRESQL', typeDefinition: definition('POSTGRESQL'), isSynced: 1 })).toBe(false)
    expect(state.hasEngineProperties({ sourceType: 'MYSQL', typeDefinition: definition('MYSQL'), isSynced: 1 })).toBe(false)
    expect(state.hasEngineProperties({ sourceType: 'DORIS', typeDefinition: definition('DORIS'), isSynced: 1 })).toBe(true)
    // 只有 Doris/MySQL 能改物理结构；类型未知的已同步表不放行，未同步的平台表不涉及物理结构
    expect(state.structureEditBlockedReason({ sourceType: 'POSTGRESQL', typeDefinition: definition('POSTGRESQL'), isSynced: 1 })).toContain('PostgreSQL')
    expect(state.structureEditBlockedReason({ sourceType: 'MYSQL', typeDefinition: definition('MYSQL'), isSynced: 1 })).toBe('')
    expect(state.structureEditBlockedReason({ sourceType: 'DORIS', typeDefinition: definition('DORIS'), isSynced: 1 })).toBe('')
    expect(state.structureEditBlockedReason({ isSynced: 1 })).toContain('数据源类型描述未加载')
    expect(state.structureEditBlockedReason({ isSynced: 0 })).toBe('')
    wrapper.unmount()
  })
  it('incoming table link wins over restored tabs during delayed connection loading, preserving cached SQL', async () => {
    const authStore = useAuthStore()
    authStore.currentUser = { userId: '1', username: 'admin', role: 'admin' }
    const target = { id: 20, tableName: 'target_table', dbName: 'db', clusterId: 3, sourceType: 'MYSQL', isSynced: 1 }
    reactiveRouteState.query = { clusterId: '3', database: 'db', tableId: '20', tableName: 'target_table', tab: '3::db.target_table' }
    let resolveClusters
    listClusters.mockReturnValueOnce(new Promise(resolve => { resolveClusters = resolve }))
    getTable.mockImplementation(id => Promise.resolve(Number(id) === 20 ? target : { id: 10, tableName: 'cached_table', dbName: 'old_db', clusterId: 1 }))
    localStorage.setItem(buildWorkspaceTabsStorageKey({ user: authStore.currentUser }), JSON.stringify({
      version: 1, activeTab: '1::old_db.cached_table', tabs: [{
        id: '1::old_db.cached_table', kind: 'table', tableId: 10,
        tableName: 'cached_table', dbName: 'old_db', sourceId: '1', sql: 'SELECT 123 AS cached_sql', limit: 50,
      }],
    }))
    const wrapper = mountStudio()
    await flushPromises()
    expect(replaceRoute).not.toHaveBeenCalled()
    resolveClusters([{ id: 1, sourceType: 'MYSQL' }, { id: 3, sourceType: 'MYSQL' }])
    await flushPromises()
    const state = wrapper.vm.$.setupState
    expect(state.activeTab).toBe('3::db.target_table')
    expect(state.tabStates['1::old_db.cached_table'].query.sql).toBe('SELECT 123 AS cached_sql')
    expect(state.suppressRouteSync).toBe(false)
    expect(replaceRoute.mock.calls.every(([arg]) => arg.query.tableName !== 'cached_table')).toBe(true)
    // 初始化后普通切换继续写入 URL。
    state.activeTab = '1::old_db.cached_table'
    await flushPromises()
    expect(replaceRoute).toHaveBeenLastCalledWith(expect.objectContaining({ query: expect.objectContaining({ tableName: 'cached_table' }) }))
    wrapper.unmount()
  })

  it('drops legacy un-keyed drafts on first load without migrating them to the logged-in user', async () => {
    const authStore = useAuthStore()
    authStore.currentUser = { userId: '2', username: 'bob', role: 'user' }
    localStorage.setItem(
      LEGACY_WORKSPACE_TABS_STORAGE_KEY,
      JSON.stringify({
        version: 1,
        activeTab: '1::admin_db.orders',
        tabs: [
          {
            id: '1::admin_db.orders',
            kind: 'table',
            tableId: 10,
            tableName: 'orders',
            dbName: 'admin_db',
            sourceId: '1',
            sql: 'SELECT * FROM admin_db.orders',
            limit: 50,
          },
        ],
      })
    )

    const wrapper = mountStudio()
    await flushPromises()

    const state = wrapper.vm.$.setupState
    expect(state.openTabs).toEqual([])
    expect(state.activeTab).toBe('')
    expect(Object.keys(state.tabStates)).toEqual([])
    expect(localStorage.getItem(LEGACY_WORKSPACE_TABS_STORAGE_KEY)).toBeNull()
    expect(localStorage.getItem(buildWorkspaceTabsStorageKey({ user: authStore.currentUser }))).toBeNull()
    wrapper.unmount()
  })

  it('isolates drafts between user A and user B and clears in-memory state on logout without wiping user A storage', async () => {
    const authStore = useAuthStore()
    const userA = { userId: '1', username: 'admin', role: 'admin' }
    const userB = { userId: '2', username: 'bob', role: 'user' }
    const keyA = buildWorkspaceTabsStorageKey({ user: userA })
    const keyB = buildWorkspaceTabsStorageKey({ user: userB })

    authStore.currentUser = userA
    listClusters.mockResolvedValue([{ id: 1, clusterName: 'prod', sourceType: 'MYSQL', isDefault: 1 }])
    queryHistory.mockResolvedValue({ records: [{ id: 1, sqlText: 'SELECT 1' }], total: 1 })

    const wrapperA = mountStudio()
    await flushPromises()

    const stateA = wrapperA.vm.$.setupState
    stateA.openTabs = [
      { id: '1::admin_db.orders', kind: 'table', tableName: 'orders', dbName: 'admin_db', sourceId: '1' },
      { id: 'query:1', kind: 'query', tableName: '无标题 - 查询', dbName: 'admin_db', sourceId: '1' },
    ]
    stateA.tabStates['1::admin_db.orders'] = stateA.createTabState({ id: 10, tableName: 'orders', dbName: 'admin_db', sourceId: '1' })
    stateA.tabStates['1::admin_db.orders'].query.sql = 'SELECT * FROM admin_db.orders LIMIT 10'
    stateA.tabStates['query:1'] = stateA.createTabState({ tableName: '', dbName: 'admin_db', sourceId: '1' })
    stateA.tabStates['query:1'].query.sql = 'SELECT secret FROM admin_audit'
    stateA.activeTab = 'query:1'
    stateA.clusterId = '1'
    stateA.lineageCache[10] = { upstreamTables: [{ id: 9 }], downstreamTables: [] }
    stateA.schemaStore['1'] = ['admin_db']
    stateA.tableStore['1'] = { admin_db: [{ id: 10, tableName: 'orders' }] }
    stateA.columnStore['1::admin_db::orders'] = [{ fieldName: 'id' }]
    stateA.searchKeyword = 'orders'
    stateA.businessDomainOptions = [{ code: 'trade' }]
    stateA.historyPager.pageNum = 2
    await flushPromises()
    replaceRoute.mockClear()
    queryHistory.mockClear()

    // User A logs out: drafts stay persisted in user A's bucket, in-memory state is cleared immediately.
    await authStore.logout()
    expect(stateA.openTabs).toEqual([])
    expect(stateA.activeTab).toBe('')
    expect(Object.keys(stateA.tabStates)).toEqual([])
    expect(stateA.clusterId).toBeNull()
    expect(Object.keys(stateA.lineageCache)).toEqual([])
    expect(stateA.dataSources).toEqual([])
    expect(Object.keys(stateA.schemaStore)).toEqual([])
    expect(Object.keys(stateA.tableStore)).toEqual([])
    expect(Object.keys(stateA.columnStore)).toEqual([])
    expect(stateA.searchKeyword).toBe('')
    expect(stateA.historyData).toEqual([])
    expect(stateA.historyPager.pageNum).toBe(1)
    expect(stateA.businessDomainOptions).toEqual([])
    await flushPromises()
    expect(replaceRoute).not.toHaveBeenCalled()
    expect(queryHistory).not.toHaveBeenCalled()

    const savedA = JSON.parse(localStorage.getItem(keyA))
    expect(savedA.activeTab).toBe('query:1')
    expect(savedA.tabs.map((tab) => tab.sql)).toEqual([
      'SELECT * FROM admin_db.orders LIMIT 10',
      'SELECT secret FROM admin_audit',
    ])

    // Unmounting after logout must NOT remove user A's saved bucket.
    wrapperA.unmount()
    expect(localStorage.getItem(keyA)).not.toBeNull()

    // User B logs in on the same browser: gets a clean workspace with none of user A's drafts.
    authStore.currentUser = userB
    listClusters.mockResolvedValue([{ id: 2, clusterName: 'sandbox', sourceType: 'MYSQL', isDefault: 1 }])
    queryHistory.mockResolvedValue({ records: [], total: 0 })

    const wrapperB = mountStudio()
    await flushPromises()

    const stateB = wrapperB.vm.$.setupState
    expect(stateB.openTabs).toEqual([])
    expect(stateB.activeTab).toBe('')
    expect(Object.keys(stateB.tabStates)).toEqual([])
    expect(stateB.clusterId).toBe(2)

    stateB.openTabs = [{ id: 'query:2', kind: 'query', tableName: '无标题 - 查询', dbName: 'bob_db', sourceId: '2' }]
    stateB.tabStates['query:2'] = stateB.createTabState({ tableName: '', dbName: 'bob_db', sourceId: '2' })
    stateB.tabStates['query:2'].query.sql = 'SELECT * FROM bob_db.events'
    stateB.activeTab = 'query:2'
    wrapperB.unmount()

    expect(JSON.parse(localStorage.getItem(keyB)).tabs[0].sql).toBe('SELECT * FROM bob_db.events')
    expect(JSON.parse(localStorage.getItem(keyA)).tabs[1].sql).toBe('SELECT secret FROM admin_audit')

    // User A logs back in and sees only user A's drafts.
    authStore.currentUser = userA
    listClusters.mockResolvedValue([{ id: 1, clusterName: 'prod', sourceType: 'MYSQL', isDefault: 1 }])
    const wrapperA2 = mountStudio()
    await flushPromises()

    const stateA2 = wrapperA2.vm.$.setupState
    expect(stateA2.openTabs.map((tab) => tab.id)).toEqual(['1::admin_db.orders', 'query:1'])
    expect(stateA2.activeTab).toBe('query:1')
    expect(stateA2.tabStates['query:1'].query.sql).toBe('SELECT secret FROM admin_audit')
    expect(stateA2.tabStates['query:2']).toBeUndefined()
    wrapperA2.unmount()
  })

  it('aborts running queries and ignores late in-flight responses when session expires', async () => {
    const authStore = useAuthStore()
    authStore.currentUser = { userId: '1', username: 'admin', role: 'admin' }

    let resolveClusters
    let resolveHistory
    listClusters.mockReturnValueOnce(new Promise((resolve) => { resolveClusters = resolve }))
    queryHistory.mockReturnValueOnce(new Promise((resolve) => { resolveHistory = resolve }))

    const wrapper = mountStudio()
    await flushPromises()

    const state = wrapper.vm.$.setupState
    const controller = new AbortController()
    state.openTabs = [{ id: 'query:9', kind: 'query', tableName: '无标题 - 查询', dbName: 'db', sourceId: '1' }]
    state.tabStates['query:9'] = state.createTabState({ tableName: '', dbName: 'db', sourceId: '1' })
    state.tabStates['query:9'].queryAbortController = controller
    state.activeTab = 'query:9'

    authStore.markSessionExpired()
    expect(controller.signal.aborted).toBe(true)
    expect(state.openTabs).toEqual([])
    expect(state.clusterId).toBeNull()

    resolveClusters([{ id: 1, clusterName: 'prod', sourceType: 'MYSQL', isDefault: 1 }])
    resolveHistory({ records: [{ id: 99, sqlText: 'SELECT stale' }], total: 1 })
    await flushPromises()

    expect(state.dataSources).toEqual([])
    expect(state.clusterId).toBeNull()
    expect(state.historyData).toEqual([])
    expect(state.openTabs).toEqual([])
    wrapper.unmount()
  })

  it('preserves in-memory state when logout fails', async () => {
    const authStore = useAuthStore()
    authStore.currentUser = { userId: '1', username: 'admin', role: 'admin' }
    logoutApi.mockRejectedValueOnce(new Error('network down'))

    const wrapper = mountStudio()
    await flushPromises()

    const state = wrapper.vm.$.setupState
    state.openTabs = [{ id: 'query:7', kind: 'query', tableName: '无标题 - 查询', dbName: 'db', sourceId: '1' }]
    state.tabStates['query:7'] = state.createTabState({ tableName: '', dbName: 'db', sourceId: '1' })
    state.tabStates['query:7'].query.sql = 'SELECT keep_me'
    state.activeTab = 'query:7'

    await expect(authStore.logout()).rejects.toThrow('network down')
    expect(state.openTabs).toHaveLength(1)
    expect(state.tabStates['query:7'].query.sql).toBe('SELECT keep_me')
    wrapper.unmount()
  })

  it('switches workspace cleanly when currentUser changes while mounted', async () => {
    const authStore = useAuthStore()
    const userA = { userId: '1', username: 'admin', role: 'admin' }
    const userB = { userId: '2', username: 'bob', role: 'user' }
    const keyA = buildWorkspaceTabsStorageKey({ user: userA })
    const keyB = buildWorkspaceTabsStorageKey({ user: userB })

    localStorage.setItem(
      keyB,
      JSON.stringify({
        version: 1,
        activeTab: 'query:b1',
        tabs: [
          {
            id: 'query:b1',
            kind: 'query',
            tableName: '无标题 - 查询',
            dbName: 'bob_db',
            sourceId: '2',
            sql: 'SELECT * FROM bob_saved',
            limit: 100,
          },
        ],
      })
    )

    authStore.currentUser = userA
    const wrapper = mountStudio()
    await flushPromises()

    const state = wrapper.vm.$.setupState
    state.openTabs = [{ id: 'query:a1', kind: 'query', tableName: '无标题 - 查询', dbName: 'admin_db', sourceId: '1' }]
    state.tabStates['query:a1'] = state.createTabState({ tableName: '', dbName: 'admin_db', sourceId: '1' })
    state.tabStates['query:a1'].query.sql = 'SELECT * FROM admin_unsaved'
    state.activeTab = 'query:a1'

    authStore.currentUser = userB
    await flushPromises()

    expect(JSON.parse(localStorage.getItem(keyA)).tabs[0].sql).toBe('SELECT * FROM admin_unsaved')
    expect(state.openTabs.map((tab) => tab.id)).toEqual(['query:b1'])
    expect(state.activeTab).toBe('query:b1')
    expect(state.tabStates['query:b1'].query.sql).toBe('SELECT * FROM bob_saved')
    expect(state.tabStates['query:a1']).toBeUndefined()
    wrapper.unmount()
  })

  it('reloads DDL when switching back to the DDL tab after saving physical field edits', async () => {
    const authStore = useAuthStore()
    authStore.currentUser = { userId: '1', username: 'admin', role: 'admin' }
    getTableDdl
      .mockResolvedValueOnce('CREATE TABLE orders (id BIGINT)')
      .mockResolvedValueOnce('CREATE TABLE orders (id BIGINT, note VARCHAR(64))')
    getFields.mockResolvedValue([
      { id: 1, fieldName: 'id', fieldType: 'BIGINT' },
      { id: 2, fieldName: 'note', fieldType: 'VARCHAR(64)' },
    ])

    const wrapper = mountStudio()
    await flushPromises()

    const state = wrapper.vm.$.setupState
    const tabId = '3::db.orders'
    const table = {
      id: 20,
      tableName: 'orders',
      dbName: 'db',
      sourceId: '3',
      sourceType: 'DORIS',
      typeDefinition: definition('DORIS'),
      isSynced: 1,
    }
    state.openTabs = [{ id: tabId, kind: 'table', tableName: 'orders', dbName: 'db', sourceId: '3' }]
    state.tabStates[tabId] = state.createTabState(table)
    state.tabStates[tabId].fields = [{ id: 1, fieldName: 'id', fieldType: 'BIGINT' }]
    state.tabStates[tabId].dataLoaded = true
    state.activeTab = tabId
    await flushPromises()

    state.tabStates[tabId].metaTab = 'ddl'
    await flushPromises()
    expect(getTableDdl).toHaveBeenCalledTimes(1)
    expect(state.tabStates[tabId].ddl).toBe('CREATE TABLE orders (id BIGINT)')

    state.tabStates[tabId].metaTab = 'columns'
    await flushPromises()
    state.startFieldsEdit(tabId)
    state.addField(tabId)
    state.tabStates[tabId].fieldsDraft[0].fieldName = 'note'
    state.tabStates[tabId].fieldsDraft[0].fieldType = 'VARCHAR(64)'
    await state.saveFieldsEdit(tabId)
    expect(createField).toHaveBeenCalledTimes(1)
    expect(state.tabStates[tabId].ddl).toBe('')

    state.tabStates[tabId].metaTab = 'ddl'
    await flushPromises()
    expect(getTableDdl).toHaveBeenCalledTimes(2)
    expect(state.tabStates[tabId].ddl).toBe('CREATE TABLE orders (id BIGINT, note VARCHAR(64))')
    wrapper.unmount()
  })

  it('switching space clears results, selected datasource, confirmations and catalog caches, drops stale responses, and keeps user drafts intact', async () => {
    const authStore = useAuthStore()
    authStore.currentUser = { userId: '1', username: 'alice', role: 'user' }
    const spaces = useSpaceStore()
    spaces.items = [
      { id: 1, name: '销售分析', role: 'DEVELOPER' },
      { id: 2, name: '财务报表', role: 'VIEWER' }
    ]
    spaces.remember(1)
    reactiveRouteState.query = { spaceId: '1' }

    listClusters
      .mockResolvedValueOnce([{ id: 10, clusterName: 'sales_doris', sourceType: 'DORIS', isDefault: 1 }])
      .mockResolvedValueOnce([{ id: 20, clusterName: 'fin_doris', sourceType: 'DORIS', isDefault: 1 }])

    const wrapper = mountStudio()
    await flushPromises()
    const state = wrapper.vm.$.setupState

    state.openTabs = [{ id: 'query:draft1', kind: 'query', tableName: '无标题 - 查询', dbName: 'sales', sourceId: '10' }]
    state.tabStates['query:draft1'] = state.createTabState({ tableName: '', dbName: 'sales', sourceId: '10' })
    state.tabStates['query:draft1'].query.sql = 'SELECT * FROM sales.orders'
    state.tabStates['query:draft1'].query.sourceId = '10'
    state.tabStates['query:draft1'].query.dbName = 'sales'
    state.tabStates['query:draft1'].queryResult.rows = [{ id: 1 }]
    state.tabStates['query:draft1'].queryResult.columns = ['id']
    state.activeTab = 'query:draft1'
    state.schemaStore['10'] = ['sales']
    state.tableStore['10'] = { sales: [{ id: 100, tableName: 'orders' }] }
    state.columnStore['10::sales::orders'] = [{ fieldName: 'id' }]
    state.lineageCache[100] = { upstreamTables: [{ id: 99 }], downstreamTables: [] }

    // Start a query in space 1 whose execute response arrives AFTER switching to space 2.
    let resolveStaleExec
    queryExecute.mockReturnValueOnce(new Promise(resolve => { resolveStaleExec = resolve }))
    const runPromise = state.executeQuery('query:draft1')
    await flushPromises()
    expect(state.tabStates['query:draft1'].queryLoading).toBe(true)

    // Switch to space 2.
    spaces.remember(2)
    reactiveRouteState.query = { spaceId: '2' }
    await flushPromises()

    expect(msgBoxClose).toHaveBeenCalled()
    expect(state.tabStates['query:draft1'].queryResult.rows).toEqual([])
    expect(state.tabStates['query:draft1'].query.sourceId).toBe('')
    expect(state.tabStates['query:draft1'].query.dbName).toBe('')
    expect(state.schemaStore['10']).toBeUndefined()
    expect(state.tableStore['10']).toBeUndefined()
    expect(state.columnStore['10::sales::orders']).toBeUndefined()
    expect(state.lineageCache[100]).toBeUndefined()
    expect(state.dataSources.map(s => s.id)).toEqual([20])

    // Late response from space 1 must be dropped.
    resolveStaleExec({ columns: ['secret'], rows: [{ secret: 'leaked' }], resultSets: [{ columns: ['secret'], rows: [{ secret: 'leaked' }] }] })
    await runPromise
    await flushPromises()
    expect(state.tabStates['query:draft1'].queryResult.rows).toEqual([])

    // User draft SQL and user-only storage key remain unaffected by space switch.
    expect(state.openTabs.map(t => t.id)).toEqual(['query:draft1'])
    expect(state.tabStates['query:draft1'].query.sql).toBe('SELECT * FROM sales.orders')
    const key = buildWorkspaceTabsStorageKey({ user: authStore.currentUser })
    expect(key).toBe('odw:datastudio:workspace-tabs:v1:user:1')
    wrapper.unmount()
    const persisted = JSON.parse(localStorage.getItem(key))
    expect(persisted.tabs[0].sql).toBe('SELECT * FROM sales.orders')

    // Remounting Studio in space 2 restores the same user draft without space-keyed isolation.
    listClusters.mockResolvedValueOnce([{ id: 20, clusterName: 'fin_doris', sourceType: 'DORIS', isDefault: 1 }])
    const wrapper2 = mountStudio()
    await flushPromises()
    expect(wrapper2.vm.$.setupState.openTabs.map(t => t.id)).toEqual(['query:draft1'])
    expect(wrapper2.vm.$.setupState.tabStates['query:draft1'].query.sql).toBe('SELECT * FROM sales.orders')
    wrapper2.unmount()
  })

  it('shows empty datasource hint in Studio when current space has no datasources', async () => {
    const authStore = useAuthStore()
    authStore.currentUser = { userId: '1', username: 'alice', role: 'user' }
    listClusters.mockResolvedValueOnce([])
    const wrapper = mountStudio()
    await flushPromises()
    expect(wrapper.vm.$.setupState.catalogEmptyText).toBe('请空间管理员添加数据源')
    expect(wrapper.text()).toContain('请空间管理员添加数据源')
    wrapper.unmount()
  })

  it('renders the 空间 column in query history with spaceName and — fallback', async () => {
    const tab = { id: 'query:h1', kind: 'query', tableName: '查询' }
    const tabStates = reactive({
      'query:h1': {
        table: {},
        query: { sql: '', sourceId: '', dbName: '' },
        queryLoading: false,
        queryCancelable: false,
        queryResult: { resultSets: [], statementInfos: [], message: '', errorMessage: '' },
        resultTab: 'history',
        resultViewTabs: ['table'],
        charts: [{ type: 'bar', xAxis: '', yAxis: [] }]
      }
    })
    const panel = mount(DataStudioResultPanel, {
      props: { tab },
      global: {
        plugins: [ElementPlus],
        provide: {
          dataStudioQueryCtx: {
            tabStates,
            dataSources: { value: [] },
            getLiveDurationMs: () => 0,
            getStatementStatusTagType: () => 'info',
            getDisplayResultSets: () => [],
            isResultSetType: () => true,
            getResultSetCountText: () => '0 行',
            getResultSetAlertType: () => 'success',
            getResultRowKeyPrefix: () => 'query:h1::0',
            applyHistory: vi.fn(),
            historyData: [
              { id: 1, sqlText: 'SELECT 1', spaceId: 1, spaceName: '销售分析', databaseName: 'sales', clusterId: 10, durationMs: 12 },
              { id: 2, sqlText: 'SELECT 2', spaceId: null, spaceName: null, databaseName: 'legacy', clusterId: 10, durationMs: 8 }
            ],
            historyPager: reactive({ pageNum: 1, pageSize: 15, total: 2 }),
            historyLoading: false,
            getNumericColumns: () => [],
            setChartRef: vi.fn(),
            canRenderChart: () => false
          }
        },
        stubs: {
          DataStudioResultGrid: true,
          DataStudioValueViewer: true,
          DataStudioExportDialog: true
        }
      }
    })
    await flushPromises()
    expect(panel.text()).toContain('空间')
    expect(panel.text()).toContain('销售分析')
    expect(panel.text()).toContain('—')
    panel.unmount()
  })

})
