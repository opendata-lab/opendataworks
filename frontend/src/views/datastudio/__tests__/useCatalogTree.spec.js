import { beforeEach, describe, it, expect, vi } from 'vitest'
import { createApp, ref, nextTick } from 'vue'

vi.mock('element-plus', () => ({ ElMessage: { warning: vi.fn(), error: vi.fn(), success: vi.fn() } }))
vi.mock('@/api/table', () => ({ tableApi: { listByDatabase: vi.fn() } }))
vi.mock('@/api/doris', () => ({ dorisClusterApi: {
  list: vi.fn(),
  testConnection: vi.fn(),
  getDatabases: vi.fn(),
  getSchemaObjectCounts: vi.fn(),
  getTables: vi.fn(),
} }))

import { useCatalogTree } from '../composables/useCatalogTree'
import { dorisClusterApi } from '@/api/doris'
import { tableApi } from '@/api/table'
import { notifyError } from '@/utils/errorNotification'
import { ElMessage } from 'element-plus'

beforeEach(() => {
  vi.clearAllMocks()
  dorisClusterApi.list.mockResolvedValue([])
  dorisClusterApi.getDatabases.mockResolvedValue(['public'])
  dorisClusterApi.getSchemaObjectCounts.mockResolvedValue([])
  dorisClusterApi.getTables.mockResolvedValue([])
  tableApi.listByDatabase.mockResolvedValue([])
})

function withSetup(composable) {
  let result
  const app = createApp({
    setup() {
      result = composable()
      return () => null
    },
  })
  app.mount(document.createElement('div'))
  return { result, unmount: () => app.unmount() }
}

function setup() {
  const { result, unmount } = withSetup(() =>
    useCatalogTree({
      clusterId: ref(null),
      tabStates: {},
      openTabs: ref([]),
      activeTab: ref(''),
      tableObserver: ref(null),
      handleQuerySourceSelect: vi.fn(),
      handleQueryDatabaseSelect: vi.fn(),
      openTableTab: vi.fn(),
    })
  )
  return { api: result, unmount }
}

describe('useCatalogTree (getters / filter)', () => {
  it('activates through the current-user catalog, coalesces requests and never calls the admin collector test', async () => {
    const { api, unmount } = setup()
    api.dataSources.value = [{ id: 1, status: 'active' }]
    expect(await Promise.all([api.activateDatasource('1'), api.activateDatasource('1')])).toEqual([true, true])
    expect(api.schemaStore['1']).toEqual(['public'])
    await api.loadSchemas('1')
    expect(dorisClusterApi.getDatabases).toHaveBeenCalledTimes(1)
    await api.loadSchemas('1', true)
    expect(dorisClusterApi.getDatabases).toHaveBeenCalledTimes(2)
    expect(dorisClusterApi.testConnection).not.toHaveBeenCalled()
    unmount()
  })

  it('missing current-user binding fails activation with no collector-account fallback and permits retry', async () => {
    const { api, unmount } = setup()
    const source = { type: 'datasource', sourceId: '1', status: 'active' }
    dorisClusterApi.getDatabases.mockRejectedValueOnce(new Error('尚未绑定数据库账号'))
    expect(await api.activateDatasource('1')).toBe(false)
    expect(api.isCatalogNodeActive(source)).toBe(false)
    expect(ElMessage.error).toHaveBeenCalledWith('尚未绑定数据库账号')
    expect(dorisClusterApi.testConnection).not.toHaveBeenCalled()
    expect(await api.activateDatasource('1')).toBe(true)
    unmount()
  })
  it('getDatasourceById finds by stringified id from the owned dataSources ref', () => {
    const { api, unmount } = setup()
    api.dataSources.value = [{ id: 1, name: 'demo' }, { id: 2, name: 'prod' }]
    expect(api.getDatasourceById(1)).toMatchObject({ name: 'demo' })
    expect(api.getDatasourceById('2')).toMatchObject({ name: 'prod' })
    expect(api.getDatasourceById(99)).toBeNull()
    unmount()
  })

  it('filterCatalogNode matches table nodes by name/comment, empty value passes', () => {
    const { api, unmount } = setup()
    expect(api.filterCatalogNode('', { type: 'table', name: 'orders' })).toBe(true)
    expect(
      api.filterCatalogNode('ord', { type: 'table', table: { tableName: 'orders' } })
    ).toBe(true)
    expect(
      api.filterCatalogNode('订单', { type: 'table', table: { tableName: 'orders', tableComment: '订单表' } })
    ).toBe(true)
    expect(
      api.filterCatalogNode('xyz', { type: 'table', table: { tableName: 'orders', tableComment: '订单' } })
    ).toBe(false)
    unmount()
  })

  it('exposes the shared catalog caches as a single source of truth', () => {
    const { api, unmount } = setup()
    // schemaStore/tableStore/columnStore 由本 composable 拥有并返回（供补全/路由/查询共享同一引用）
    expect(api.schemaStore).toBeTypeOf('object')
    expect(api.tableStore).toBeTypeOf('object')
    expect(api.columnStore).toBeTypeOf('object')
    unmount()
  })
})


it('sorts loaded leaf groups while keeping parent nodes and selected object', async () => {
  const { api, unmount } = setup()
  api.tableStore['1'] = { db: [{ id: 1, tableName: 'a' }, { id: 2, tableName: 'z' }] }
  const tree = {
    getNode: vi.fn(key => ({ loaded: key.startsWith('group:') })),
    updateKeyChildren: vi.fn(), filter: vi.fn(), setCurrentKey: vi.fn(),
  }
  api.catalogTreeRef.value = tree
  api.selectedTableKey.value = '1::db.a'
  await nextTick()
  tree.updateKeyChildren.mockClear()
  api.sortOrder.value = 'desc'
  await nextTick()
  await nextTick()
  const calls = tree.updateKeyChildren.mock.calls
  expect(calls.map(([key]) => key)).toEqual(['group:1::db::table', 'group:1::db::view'])
  expect(calls[0][1].map(node => node.table.tableName)).toEqual(['z', 'a'])
  expect(tree.setCurrentKey).toHaveBeenLastCalledWith('1::db.a', false)
  unmount()
})


it('shows activation only after successful connection and Schema object loading', async () => {
  const { api, unmount } = setup()
  api.dataSources.value = [{ id: 1, status: 'active' }]
  const source = { type: 'datasource', sourceId: '1', status: 'active' }
  const schema = { type: 'schema', sourceId: '1', schemaName: 'db' }
  expect(api.isCatalogNodeActive(source)).toBe(false)
  expect(api.isCatalogNodeActive(schema)).toBe(false)
  await api.activateDatasource('1')
  expect(api.isCatalogNodeActive(source)).toBe(true)
  expect(api.isCatalogNodeActive(schema)).toBe(false)
  api.tableStore['1'] = { db: [] }
  expect(api.isCatalogNodeActive(schema)).toBe(true)
  api.dataSources.value[0].status = 'disabled'
  expect(api.isCatalogNodeActive({ ...source, status: 'disabled' })).toBe(false)
  expect(api.isCatalogNodeActive(schema)).toBe(false)
  unmount()
})

describe('useCatalogTree error notifications', () => {
  it('toasts once when loadTables hits a local processing exception after requests succeed', async () => {
    const { api, unmount } = setup()
    api.dataSources.value = [{ id: 1, status: 'active' }]
    dorisClusterApi.getTables.mockResolvedValueOnce([null])
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {})
    try {
      expect(await api.loadTables('1', 'public')).toBe(false)
      expect(ElMessage.error).toHaveBeenCalledTimes(1)
      expect(consoleError).toHaveBeenCalledWith('加载表列表失败', expect.any(TypeError))
      expect(api.tableLoading['1::public']).toBe(false)
    } finally {
      consoleError.mockRestore()
      unmount()
    }
  })

  it('does not re-toast in loadTables when the request error was already notified by the interceptor', async () => {
    const { api, unmount } = setup()
    api.dataSources.value = [{ id: 1, status: 'active' }]
    const requestError = new Error('后端查询表失败')
    notifyError(requestError)
    expect(ElMessage.error).toHaveBeenCalledTimes(1)
    dorisClusterApi.getTables.mockRejectedValueOnce(requestError)
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {})
    try {
      expect(await api.loadTables('1', 'public')).toBe(false)
      expect(ElMessage.error).toHaveBeenCalledTimes(1)
    } finally {
      consoleError.mockRestore()
      unmount()
    }
  })

  it('toasts once with fallback when loadClusters or refreshCatalog fails locally', async () => {
    const { api, unmount } = setup()
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {})
    try {
      dorisClusterApi.list.mockRejectedValueOnce(new Error(''))
      await api.loadClusters()
      expect(ElMessage.error).toHaveBeenCalledTimes(1)
      expect(ElMessage.error).toHaveBeenCalledWith('加载数据源失败')

      ElMessage.error.mockClear()
      dorisClusterApi.list.mockResolvedValueOnce([{ id: 1, status: 'active' }])
      api.catalogTreeRef.value = {
        getNode: () => {
          throw new Error('')
        }
      }
      await api.refreshCatalog()
      expect(ElMessage.error).toHaveBeenCalledTimes(1)
      expect(ElMessage.error).toHaveBeenCalledWith('刷新目录失败')
    } finally {
      consoleError.mockRestore()
      unmount()
    }
  })
})
