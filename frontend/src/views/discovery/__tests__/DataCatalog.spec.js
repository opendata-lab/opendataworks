import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import DataCatalog from '../DataCatalog.vue'
import discoveryRoutes from '@/router/discovery'
import { portalSearchApi } from '@/api/portalSearch'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'

vi.mock('@/api/portalSearch', () => ({
  portalSearchApi: { catalogTree: vi.fn(), catalogTables: vi.fn() }
}))
vi.mock('@/api/personalObjects', () => ({
  personalObjectsApi: { setFavorite: vi.fn() }
}))

describe('DataCatalog', () => {
  let router, pinia

  beforeEach(async () => {
    portalSearchApi.catalogTree.mockReset()
    portalSearchApi.catalogTables.mockReset()
    pinia = createPinia()
    setActivePinia(pinia)
    useAuthStore().currentUser = { userId: '5', username: 'alice' }
    const spaces = useSpaceStore()
    spaces.items = [{ id: 1, name: '空间A', role: 'DEVELOPER' }]
    spaces.loaded = true
    spaces.lastId = '1'
    router = createRouter({
      history: createMemoryHistory(),
      routes: [...discoveryRoutes, ...['/tables/:id', '/datastudio', '/lineage', '/my-access']
        .map((p) => ({ path: p, component: { template: '<div />' } }))]
    })
  })

  it('loads tree and card rows on empty query and syncs domain selection to URL', async () => {
    portalSearchApi.catalogTree.mockResolvedValue({
      totalTables: 2,
      sources: [{ key: 'source:101', label: '主库', count: 2, spaceId: '1', sourceId: '101', children: [] }],
      layers: [{ key: 'layer:DWD', label: 'DWD', count: 1, children: [] }],
      domains: [{
        key: 'bdom:交易域', label: '交易域', count: 1,
        children: [{ key: 'ddom:交易域:订单', label: '订单', count: 1, children: [] }]
      }]
    })
    portalSearchApi.catalogTables.mockResolvedValue({
      items: [{
        ref: { type: 'TABLE', id: '42', spaceId: '1' }, name: 'orders', db: 'dw', layer: 'DWD',
        businessDomain: '交易域', dataDomain: '订单', spaceName: '空间A',
        spaces: [{ ref: { type: 'TABLE', id: '42', spaceId: '1' }, spaceId: '1', spaceName: '空间A', sourceId: '101', sourceName: '主库', hitTypes: [], matchedFields: [] }]
      }],
      total: 1, page: 1, size: 20,
      facets: { sources: [{ id: '101', name: '主库', spaceId: '1', spaceName: '空间A' }], layers: ['DWD'], owners: ['王'] }
    })

    await router.push('/catalog')
    const wrapper = mount(DataCatalog, { global: { plugins: [pinia, router] } })
    await flushPromises()

    expect(wrapper.findAll('.result-card')).toHaveLength(1)
    // 切到业务/数据域并选择子域节点
    const domainBtn = wrapper.findAll('.dim-btn').find((b) => b.text().includes('业务/数据域'))
    await domainBtn.trigger('click')
    await flushPromises()
    const childNode = wrapper.findAll('.tree-node.child').find((b) => b.text().includes('订单'))
    await childNode.trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.query).toEqual({
      dim: 'domain',
      businessDomain: '交易域',
      dataDomain: '订单'
    })
    expect(portalSearchApi.catalogTables).toHaveBeenLastCalledWith(
      expect.objectContaining({ businessDomain: '交易域', dataDomain: '订单' }),
      expect.any(AbortSignal)
    )
  })

  it('shows empty state without API calls when user has no accessible spaces', async () => {
    useSpaceStore().items = []
    await router.push('/catalog')
    const wrapper = mount(DataCatalog, { global: { plugins: [pinia, router] } })
    await flushPromises()
    expect(wrapper.text()).toContain('联系空间管理员')
    expect(portalSearchApi.catalogTree).not.toHaveBeenCalled()
    expect(portalSearchApi.catalogTables).not.toHaveBeenCalled()
  })
})
