import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus from 'element-plus'


const dorisMocks = vi.hoisted(() => ({
  types: vi.fn(),
  spaceList: vi.fn(),
  spaceGetById: vi.fn(),
  spaceCollection: vi.fn(),
  computeOptions: vi.fn(),
  computeList: vi.fn(),
  computeSpaceDatasources: vi.fn()
}))


vi.mock('@/api/doris', () => ({
  dorisClusterApi: {
    list: vi.fn().mockResolvedValue([]),
    types: dorisMocks.types
  },
  computeSourceApi: {
    list: dorisMocks.computeList,
    options: dorisMocks.computeOptions,
    spaceDatasources: dorisMocks.computeSpaceDatasources
  },
  spaceDatasourceApi: (spaceId) => ({
    list: () => dorisMocks.spaceList(spaceId),
    getById: (id) => dorisMocks.spaceGetById(spaceId, id),
    collection: () => dorisMocks.spaceCollection(spaceId),
    collect: vi.fn()
  })
}))

vi.mock('@/api/table', () => ({
  tableApi: {
    listDatabases: vi.fn().mockResolvedValue([]),
    listByDatabase: vi.fn().mockResolvedValue([])
  }
}))

import { objectLocation } from '@/utils/objectLocation'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import MetadataSync from '@/views/settings/MetadataSync.vue'
import DataSourceManagement from '@/views/settings/DataSourceManagement.vue'

beforeEach(() => {
  vi.resetAllMocks()
  dorisMocks.types.mockResolvedValue([
    { schemaVersion: 1, type: 'MYSQL', label: 'MySQL', defaultPort: 3306, driverStatus: 'AVAILABLE', capabilities: {}, connectionFields: [{ key: 'feHost', label: 'Host', control: 'text', required: true }, { key: 'fePort', label: 'Port', control: 'number', required: true }] }
  ])
  dorisMocks.computeOptions.mockResolvedValue([])
  dorisMocks.computeList.mockResolvedValue([])
})

describe('Notification deep-link targets', () => {
  it('builds exact routes for every PR2 ref type and returns null for revoked membership', () => {
    expect(objectLocation({ type: 'RUN', id: '50', spaceId: '1' }, { category: 'RUN_FAILED' }))
      .toEqual({ path: '/runs', query: { scope: 'current', spaceId: '1', runId: '50' } })
    // 巡检已下线：旧的 ISSUE 消息不再有跳转目标
    expect(objectLocation({ type: 'ISSUE', id: '88', spaceId: '1' }, { category: 'QUALITY' })).toBeNull()
    expect(objectLocation({ type: 'SPACE_SOURCE', id: '301', spaceId: '1' }, { category: 'RO_ISOLATION' }))
      .toEqual({ path: '/settings', query: { tab: 'datasource', spaceId: '1', sourceId: '301' } })
    expect(objectLocation({ type: 'SPACE_SOURCE', id: '301', spaceId: '1' }, { category: 'METADATA' }))
      .toEqual({ path: '/metadata-sync', query: { spaceId: '1', spaceDatasourceId: '301' } })
    expect(objectLocation({ type: 'COMPUTE_SOURCE', id: '7', spaceId: null }, { category: 'METADATA' }))
      .toEqual({ path: '/metadata-sync', query: { sourceId: '7', tab: 'history', status: 'ABNORMAL' } })
    expect(objectLocation({ type: 'COMPUTE_SOURCE', id: '7', spaceId: null }, { category: 'METADATA', historyId: '601' }))
      .toEqual({ path: '/metadata-sync', query: { sourceId: '7', tab: 'history', status: 'ABNORMAL', historyId: '601' } })
    expect(objectLocation({ type: 'SPACE', id: '1', spaceId: '1' }, { category: 'MEMBERSHIP' }))
      .toEqual({ path: '/workflows', query: { spaceId: '1' } })
    expect(objectLocation(null, { category: 'MEMBERSHIP' })).toBeNull()
  })

  it('scopes MetadataSync spaceDatasourceId by spaceId before highlighting row', async () => {
    dorisMocks.spaceCollection.mockImplementation(async sid => sid === 1
      ? [{ id: 11, spaceId: 1, spaceName: '销售', name: 'crm_mysql', sourceType: 'MYSQL', feHost: '10.0.0.1', fePort: 3306, autoSync: 1, syncCron: '0 0 2 * * ?' }]
      : [{ id: 22, spaceId: 2, spaceName: '财务', name: 'fin_mysql', sourceType: 'MYSQL', feHost: '10.0.0.1', fePort: 3306, autoSync: 1, syncCron: '0 0 2 * * ?' }])
    const pinia = createPinia()
    setActivePinia(pinia)
    const auth = useAuthStore()
    auth.initialized = true
    auth.currentUser = { userId: '6', username: 'sadmin', role: 'user' }
    useSpaceStore().items = [{ id: 1, name: '销售', role: 'ADMIN' }, { id: 2, name: '财务', role: 'ADMIN' }]
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/metadata-sync', component: MetadataSync }]
    })
    const scrollSpy = vi.fn()
    const origScrollIntoView = Element.prototype.scrollIntoView
    Element.prototype.scrollIntoView = scrollSpy
    try {
      await router.push('/metadata-sync?spaceId=2&spaceDatasourceId=22')
      const wrapper = mount({ template: '<router-view />' }, { global: { plugins: [pinia, router, ElementPlus] } })
      await flushPromises()

      const rows = wrapper.findAll('[data-testid="space-source-table"] tbody tr')
      expect(rows).toHaveLength(1)
      expect(rows[0].classes()).toContain('is-target-row')
      expect(rows[0].text()).toContain('fin_mysql')
      expect(scrollSpy).toHaveBeenCalledWith({ behavior: 'smooth', block: 'center' })
      wrapper.unmount()
    } finally {
      Element.prototype.scrollIntoView = origScrollIntoView
    }
  })

  it('scopes DataSourceManagement sourceId to current spaceId before selecting row and opening edit', async () => {
    dorisMocks.spaceList.mockResolvedValue([
      { id: 301, clusterName: 'sales_mysql', sourceType: 'MYSQL', feHost: '10.0.0.1', fePort: 3306, status: 'active', isDefault: 1, roIsolated: false, accounts: { VIEWER: { user: 'ro' } } }
    ])
    dorisMocks.spaceGetById.mockResolvedValue({
      id: 301, clusterName: 'sales_mysql', sourceType: 'MYSQL', feHost: '10.0.0.1', fePort: 3306, status: 'active', isDefault: 1, roIsolated: false, accounts: { ADMIN: { user: 'a' }, DEVELOPER: { user: 'd' }, VIEWER: { user: 'ro' }, SCHEDULER: { user: 's' } }
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    const auth = useAuthStore()
    auth.initialized = true
    auth.currentUser = { userId: '6', username: 'sadmin', role: 'user' }
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/settings', component: DataSourceManagement, props: { spaceId: 1, spaceName: '销售' } }]
    })
    // Wrong spaceId must NOT open edit or highlight
    await router.push('/settings?tab=datasource&spaceId=2&sourceId=301')
    const wrapperWrong = mount({ template: '<router-view />' }, { global: { plugins: [pinia, router, ElementPlus] } })
    await flushPromises()
    expect(dorisMocks.spaceGetById).not.toHaveBeenCalled()
    expect(wrapperWrong.find('.is-target-row').exists()).toBe(false)
    wrapperWrong.unmount()

    // Matching spaceId + sourceId highlights row and opens edit
    await router.push('/settings?tab=datasource&spaceId=1&sourceId=301')
    const wrapperOk = mount({ template: '<router-view />' }, { global: { plugins: [pinia, router, ElementPlus] } })
    await flushPromises()
    expect(dorisMocks.spaceGetById).toHaveBeenCalledWith(1, 301)
    expect(wrapperOk.find('.is-target-row').exists()).toBe(true)
    wrapperOk.unmount()
  })
})
