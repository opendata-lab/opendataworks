import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import DataCatalog from '../DataCatalog.vue'
import discoveryRoutes from '@/router/discovery'
import { portalSearchApi } from '@/api/portalSearch'
import { personalObjectsApi } from '@/api/personalObjects'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'

vi.mock('@/api/portalSearch', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    portalSearchApi: { catalogTree: vi.fn(), catalogTables: vi.fn() }
  }
})
vi.mock('@/api/personalObjects', () => ({
  personalObjectsApi: { setFavorite: vi.fn() }
}))

const TREE_FIXTURE = {
  totalTables: 3,
  sources: [{ key: 'source:101', label: '主库', count: 3, spaceId: '1', sourceId: '101', children: [] }],
  layers: [{ key: 'layer:DWD', label: 'DWD', count: 2, children: [] }],
  domains: [
    {
      key: 'bdom:交易域', label: '交易域', count: 2,
      children: [{ key: 'ddom:交易域:订单', label: '订单', count: 2, children: [] }]
    },
    { key: 'bdom:用户域', label: '用户域', count: 1, children: [{ key: 'ddom:用户域:会员', label: '会员', count: 1, children: [] }] }
  ]
}

const TABLES_FIXTURE = {
  items: [
    {
      ref: { type: 'TABLE', id: '42', spaceId: '1' }, name: 'orders', comment: '订单明细', db: 'dw', layer: 'DWD',
      businessDomain: '交易域', dataDomain: '订单', owner: '王', spaceName: '空间A', favorite: true,
      spaces: [{ ref: { type: 'TABLE', id: '42', spaceId: '1' }, spaceId: '1', spaceName: '空间A', sourceId: '101', sourceName: '主库', favorite: true, hitTypes: [], matchedFields: [] }]
    },
    {
      ref: { type: 'TABLE', id: '43', spaceId: '1' }, name: 'zero_tbl', comment: '', db: 'dw', layer: 'DWD',
      businessDomain: '交易域', dataDomain: '订单', owner: '李', spaceName: '空间A', favorite: false,
      spaces: [{ ref: { type: 'TABLE', id: '43', spaceId: '1' }, spaceId: '1', spaceName: '空间A', sourceId: '101', sourceName: '主库', favorite: false, hitTypes: [], matchedFields: [] }]
    },
    {
      ref: { type: 'TABLE', id: '44', spaceId: '1' }, name: 'pg_member', comment: '会员', db: 'app', layer: 'ODS',
      businessDomain: '用户域', dataDomain: '会员', owner: '赵', spaceName: '空间A', favorite: false,
      spaces: [{ ref: { type: 'TABLE', id: '44', spaceId: '1' }, spaceId: '1', spaceName: '空间A', sourceId: '101', sourceName: '主库', favorite: false, hitTypes: [], matchedFields: [] }]
    }
  ],
  total: 3, page: 1, size: 20,
  facets: { sources: [{ id: '101', name: '主库', spaceId: '1', spaceName: '空间A' }], layers: ['DWD', 'ODS'], owners: ['王', '李', '赵'] },
  metrics: {
    42: { accessCount30d: 1200, coverageStart: '2026-12-15T00:00:00', partialAccessStats: true, status: 'READY', updatedAt: '2026-12-20T03:12:00' },
    43: { accessCount30d: 0, coverageStart: '2026-11-01T00:00:00', partialAccessStats: false, status: 'READY', updatedAt: null },
    44: { accessCount30d: null, coverageStart: null, partialAccessStats: false, status: 'UNSUPPORTED', updatedAt: '2026-12-19T01:00:00' }
  },
  maxAccessCount30d: 2400
}

describe('DataCatalog', () => {
  let router, pinia

  beforeEach(async () => {
    portalSearchApi.catalogTree.mockReset()
    portalSearchApi.catalogTables.mockReset()
    personalObjectsApi.setFavorite.mockReset()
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

  it('renders heat bar, zero, unknown, partial coverage, links, and syncs tree with domain dropdowns', async () => {
    portalSearchApi.catalogTree.mockResolvedValue(TREE_FIXTURE)
    portalSearchApi.catalogTables.mockResolvedValue(TABLES_FIXTURE)

    await router.push('/catalog')
    const wrapper = mount(DataCatalog, { global: { plugins: [pinia, router] } })
    await flushPromises()

    const rows = wrapper.findAll('.catalog-row')
    expect(rows).toHaveLength(3)
    expect(rows[0].find('.table-link').attributes('href')).toBe('/tables/42?spaceId=1')
    expect(rows[0].text()).toContain('1,200')
    expect(rows[0].text()).toContain('仅已同步')
    expect(rows[0].find('.heat-bar').attributes('style')).toContain('width: 25px')
    expect(rows[0].find('.heat-cell').attributes('title')).toContain('2026-12-15')
    expect(rows[1].find('.heat-cell').text()).toBe('0')
    expect(rows[2].find('.pill.dim').text()).toBe('未知')
    expect(rows[2].find('.pill.dim').attributes('title')).toContain('非 Doris')

    // 树选子域 -> URL 和业务域/数据域下拉同步
    await wrapper.findAll('.dim-btn').find((b) => b.text().includes('业务/数据域')).trigger('click')
    await flushPromises()
    await wrapper.findAll('.tree-node.child').find((b) => b.text().includes('订单')).trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.query).toEqual({ dim: 'domain', businessDomain: '交易域', dataDomain: '订单' })
    expect(wrapper.find('select[aria-label="业务域"]').element.value).toBe('交易域')
    expect(wrapper.find('select[aria-label="数据域"]').element.value).toBe('订单')

    // 下拉切换业务域 -> 清空数据域并同步树激活态
    await wrapper.find('select[aria-label="业务域"]').setValue('用户域')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ dim: 'domain', businessDomain: '用户域' })
    expect(wrapper.findAll('.tree-node.active').some((n) => n.text().includes('用户域'))).toBe(true)
  })

  it('supports all five sort modes, favoriteOnly, browser back, and clear reset', async () => {
    portalSearchApi.catalogTree.mockResolvedValue(TREE_FIXTURE)
    portalSearchApi.catalogTables.mockResolvedValue(TABLES_FIXTURE)

    await router.push('/catalog')
    const wrapper = mount(DataCatalog, { global: { plugins: [pinia, router] } })
    await flushPromises()

    const sortSelect = wrapper.find('select[aria-label="排序"]')
    for (const mode of ['hot_desc', 'hot_asc', 'updated_desc', 'name', 'default']) {
      await sortSelect.setValue(mode)
      await flushPromises()
      expect(portalSearchApi.catalogTables).toHaveBeenLastCalledWith(
        expect.objectContaining({ sort: mode, page: 1 }),
        expect.any(AbortSignal)
      )
      expect(router.currentRoute.value.query.sort).toBe(mode === 'default' ? undefined : mode)
    }

    await sortSelect.setValue('hot_desc')
    await flushPromises()
    await wrapper.find('input[aria-label="只看收藏"]').setValue(true)
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ favoriteOnly: '1', sort: 'hot_desc' })
    expect(portalSearchApi.catalogTables).toHaveBeenLastCalledWith(
      expect.objectContaining({ favoriteOnly: true, sort: 'hot_desc' }),
      expect.any(AbortSignal)
    )

    // 浏览器后退恢复上一条筛选
    router.back()
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ sort: 'hot_desc' })
    expect(wrapper.find('input[aria-label="只看收藏"]').element.checked).toBe(false)

    // 清空恢复默认排序和全部筛选
    await wrapper.find('.clear-btn').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({})
    expect(sortSelect.element.value).toBe('default')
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
