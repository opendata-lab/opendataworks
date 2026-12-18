import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import SearchResults from '../SearchResults.vue'
import discoveryRoutes from '@/router/discovery'
import { portalSearchApi } from '@/api/portalSearch'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'

vi.mock('@/api/portalSearch', () => ({
  portalSearchApi: { search: vi.fn() }
}))
vi.mock('@/api/personalObjects', () => ({
  personalObjectsApi: { list: vi.fn().mockResolvedValue([]), setFavorite: vi.fn() }
}))

describe('SearchResults', () => {
  let router, pinia

  beforeEach(async () => {
    portalSearchApi.search.mockReset()
    pinia = createPinia()
    setActivePinia(pinia)
    useAuthStore().currentUser = { userId: '5', username: 'alice' }
    const spaces = useSpaceStore()
    spaces.items = [{ id: 1, name: '空间A', role: 'DEVELOPER' }, { id: 2, name: '空间B', role: 'VIEWER' }]
    spaces.loaded = true
    spaces.lastId = '1'
    router = createRouter({
      history: createMemoryHistory(),
      routes: [...discoveryRoutes, ...['/tables/:id', '/workflows/:id', '/tasks', '/datastudio', '/lineage', '/my-access']
        .map((p) => ({ path: p, component: { template: '<div />' } }))]
    })
  })

  it('loads results from URL query, switches tabs, and clears filters when changing scope', async () => {
    portalSearchApi.search.mockResolvedValue({
      items: [
        {
          ref: { type: 'TABLE', id: '42', spaceId: '1' }, name: 'orders', db: 'dw', layer: 'DWD', spaceName: '空间A',
          spaces: [{ ref: { type: 'TABLE', id: '42', spaceId: '1' }, spaceId: '1', spaceName: '空间A', sourceId: '101', sourceName: '主库', hitTypes: ['TABLE_NAME'], matchedFields: [] }]
        },
        { ref: { type: 'WORKFLOW', id: '11', spaceId: '1' }, name: '订单日批', spaceName: '空间A', owner: 'u1' }
      ],
      counts: { all: 2, table: 1, workflow: 1, task: 0 },
      total: 2, page: 1, size: 20,
      facets: { sources: [{ id: '101', name: '主库', spaceId: '1', spaceName: '空间A' }], layers: ['DWD'], owners: ['王'] }
    })

    await router.push('/search?q=订单&type=all&scope=all&layer=DWD')
    const wrapper = mount(SearchResults, { global: { plugins: [pinia, router] } })
    await flushPromises()

    expect(portalSearchApi.search).toHaveBeenCalledWith(
      expect.objectContaining({ mode: 'results', q: '订单', type: 'all', scope: 'all', layer: 'DWD' }),
      expect.any(AbortSignal)
    )
    expect(wrapper.findAll('.result-card')).toHaveLength(2)
    expect(wrapper.findAll('select[aria-label="空间范围"] option').map((o) => o.text())).toEqual([
      '我的全部空间',
      '空间A',
      '空间B'
    ])

    // 切到 space:2 前清除 layer 筛选
    await wrapper.get('select[aria-label="空间范围"]').setValue('space:2')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ q: '订单', type: 'all', scope: 'space', spaceId: '2' })

    // 切回 all 时不带 spaceId
    await wrapper.get('select[aria-label="空间范围"]').setValue('all')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ q: '订单', type: 'all', scope: 'all' })
  })

  it('triggers only one navigation on submit while preserving active tab and table filters', async () => {
    portalSearchApi.search.mockResolvedValue({
      items: [], counts: { all: 0, table: 0, workflow: 0, task: 0 },
      total: 0, page: 1, size: 20, facets: { sources: [], layers: [], owners: [] }
    })
    await router.push('/search?q=订单&type=table&scope=all&sourceId=101&layer=DWD')
    const wrapper = mount(SearchResults, { global: { plugins: [pinia, router] } })
    await flushPromises()

    const pushSpy = vi.spyOn(router, 'push')
    const input = wrapper.get('input[aria-label="全局搜索"]')
    await input.setValue('客户')
    await input.trigger('keydown', { key: 'Enter' })
    await flushPromises()

    expect(pushSpy).toHaveBeenCalledTimes(1)
    expect(router.currentRoute.value.query).toEqual({
      q: '客户', type: 'table', scope: 'all', sourceId: '101', layer: 'DWD'
    })
  })

  it('shows contact-admin state when user has no spaces and separates 403 from load errors', async () => {
    const spaces = useSpaceStore()
    spaces.items = []
    await router.push('/search?q=订单')
    const emptyWrapper = mount(SearchResults, { global: { plugins: [pinia, router] } })
    await flushPromises()
    expect(emptyWrapper.text()).toContain('联系空间管理员')
    expect(portalSearchApi.search).not.toHaveBeenCalled()

    spaces.items = [{ id: 1, name: '空间A', role: 'VIEWER' }]
    portalSearchApi.search.mockRejectedValueOnce({ response: { status: 403 } })
    const errWrapper = mount(SearchResults, { global: { plugins: [pinia, router] } })
    await flushPromises()
    expect(errWrapper.text()).toContain('无权访问')
    expect(errWrapper.find('.retry-btn').exists()).toBe(false)
  })
})
