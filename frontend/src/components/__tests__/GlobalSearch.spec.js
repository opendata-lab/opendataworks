import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import GlobalSearch from '../GlobalSearch.vue'
import { portalSearchApi } from '@/api/portalSearch'
import { personalObjectsApi } from '@/api/personalObjects'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'

vi.mock('@/api/portalSearch', () => ({
  portalSearchApi: { search: vi.fn() }
}))
vi.mock('@/api/personalObjects', () => ({
  personalObjectsApi: { list: vi.fn() }
}))

describe('GlobalSearch', () => {
  let router, pinia, wrapper

  beforeEach(async () => {
    vi.useFakeTimers()
    localStorage.clear()
    portalSearchApi.search.mockReset()
    personalObjectsApi.list.mockReset().mockResolvedValue([
      { ref: { type: 'TABLE', id: '42', spaceId: '1' }, name: 'dw.orders', spaceName: '空间A', time: '2026-12-17T10:00:00' }
    ])
    pinia = createPinia()
    setActivePinia(pinia)
    useAuthStore().currentUser = { userId: '5', username: 'alice' }
    const spaces = useSpaceStore()
    spaces.items = [{ id: 1, name: '空间A', role: 'DEVELOPER' }, { id: 2, name: '空间B', role: 'VIEWER' }]
    spaces.lastId = '1'
    router = createRouter({
      history: createMemoryHistory(),
      routes: ['/', '/search', '/tables/:id', '/workflows/:id', '/tasks', '/my-access']
        .map((p) => ({ path: p, component: { template: '<div />' } }))
    })
    await router.push('/')
    wrapper = mount(GlobalSearch, { global: { plugins: [pinia, router] } })
  })

  afterEach(() => {
    wrapper?.unmount()
    vi.useRealTimers()
  })

  it('shows recent terms and recent visits on empty focus without calling full search', async () => {
    localStorage.setItem('odw.recentSearches.5', JSON.stringify(['订单', '财务']))
    wrapper.unmount()
    wrapper = mount(GlobalSearch, { global: { plugins: [pinia, router] } })

    await wrapper.get('input').trigger('focus')
    await flushPromises()
    expect(portalSearchApi.search).not.toHaveBeenCalled()
    expect(personalObjectsApi.list).toHaveBeenCalledWith('recent', 5, expect.any(AbortSignal))
    expect(wrapper.findAll('.sdd-chip').map((c) => c.text())).toEqual(['订单', '财务'])
    expect(wrapper.text()).toContain('dw.orders')
  })

  it('preserves IME composing text across async recent-visits re-render and submits once after compositionend', async () => {
    let resolveRecent
    personalObjectsApi.list.mockImplementationOnce(() => new Promise((r) => { resolveRecent = r }))
    portalSearchApi.search.mockResolvedValue({
      items: [{ ref: { type: 'TABLE', id: '42', spaceId: '1' }, name: 'orders', db: 'dw', spaceName: '空间A', spaces: [] }],
      counts: { all: 1, table: 1, workflow: 0, task: 0 }
    })

    const input = wrapper.get('input')
    await input.trigger('focus')
    await input.trigger('compositionstart')
    input.element.value = 'dingdan'
    await input.trigger('input')

    // 组合输入期间异步最近访问返回并触发重渲染：输入框内组合文字不得被覆盖
    resolveRecent([{ ref: { type: 'TABLE', id: '9', spaceId: '1' }, name: 'dw.old', spaceName: '空间A' }])
    await flushPromises()
    expect(input.element.value).toBe('dingdan')

    await input.trigger('keydown', { key: 'Enter', keyCode: 229, isComposing: true })
    await vi.advanceTimersByTimeAsync(250)
    expect(portalSearchApi.search).not.toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/')

    // 组合结束紧接尾随 input：字符不重复且只触发一次检索
    input.element.value = '订单'
    await input.trigger('compositionend')
    await input.trigger('input')
    await vi.advanceTimersByTimeAsync(200)
    await flushPromises()
    expect(input.element.value).toBe('订单')
    expect(portalSearchApi.search).toHaveBeenCalledTimes(1)
    expect(portalSearchApi.search).toHaveBeenCalledWith(
      { mode: 'suggest', q: '订单', scope: 'all' },
      expect.any(AbortSignal)
    )
    expect(wrapper.text()).toContain('dw.orders')
  })

  it('clears stale suggestions immediately on keyword change and route backfill so keyboard cannot open old item', async () => {
    portalSearchApi.search.mockResolvedValueOnce({
      items: [{ ref: { type: 'TABLE', id: '42', spaceId: '1' }, name: 'orders', db: 'dw', spaceName: '空间A', spaces: [] }],
      counts: { all: 1, table: 1, workflow: 0, task: 0 }
    })
    const input = wrapper.get('input')
    await input.trigger('focus')
    await input.setValue('订单')
    await vi.advanceTimersByTimeAsync(200)
    await flushPromises()
    expect(wrapper.text()).toContain('dw.orders')

    // 改为「客户」，在 200ms 防抖内按 ↓ + Enter：旧对象已被清除，不得打开 /tables/42
    await input.setValue('客户')
    await input.trigger('keydown', { key: 'ArrowDown' })
    await input.trigger('keydown', { key: 'Enter' })
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/search')
    expect(router.currentRoute.value.query.q).toBe('客户')

    // 路由回填 modelValue 时取消进行中的旧建议请求，延迟返回不得填充下拉
    let resolveInFlight
    portalSearchApi.search.mockImplementationOnce(() => new Promise((r) => { resolveInFlight = r }))
    await input.trigger('focus')
    await input.setValue('进行中词')
    await vi.advanceTimersByTimeAsync(200)
    await wrapper.setProps({ modelValue: '回填词' })
    resolveInFlight({
      items: [{ ref: { type: 'WORKFLOW', id: '99', spaceId: '1' }, name: '过期流程', spaceName: '空间A' }],
      counts: { all: 1, table: 0, workflow: 1, task: 0 }
    })
    await flushPromises()
    expect(wrapper.text()).not.toContain('过期流程')
  })

  it('picks the same default space as TableResultRow for multi-space tables and ignores closed stale responses', async () => {
    useSpaceStore().lastId = '2'
    portalSearchApi.search.mockResolvedValueOnce({
      items: [{
        ref: { type: 'TABLE', id: '42', spaceId: '1' },
        name: 'orders', db: 'dw', spaceName: '空间A',
        spaces: [
          { ref: { type: 'TABLE', id: '42', spaceId: '1' }, spaceId: '1', spaceName: '空间A', hitTypes: ['TABLE_NAME'], matchedFields: [] },
          { ref: { type: 'TABLE', id: '42', spaceId: '2' }, spaceId: '2', spaceName: '空间B', hitTypes: ['TABLE_NAME', 'FIELD'], matchedFields: [{ fieldName: 'secret_margin', fieldComment: '毛利' }] }
        ]
      }],
      counts: { all: 1, table: 1, workflow: 0, task: 0 }
    })

    const input = wrapper.get('input')
    await input.trigger('focus')
    await input.setValue('订单')
    await vi.advanceTimersByTimeAsync(200)
    await flushPromises()
    expect(wrapper.text()).toContain('secret_margin')

    await input.trigger('keydown', { key: 'ArrowDown' })
    await input.trigger('keydown', { key: 'Enter' })
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/tables/42?spaceId=2')

    // Esc 关闭后，延迟返回的建议不得重开下拉
    let resolveSlow
    portalSearchApi.search.mockImplementationOnce(() => new Promise((r) => { resolveSlow = r }))
    await input.trigger('focus')
    await input.setValue('慢查询')
    await vi.advanceTimersByTimeAsync(200)
    await input.trigger('keydown', { key: 'Escape' })
    expect(wrapper.find('.sdd-panel').exists()).toBe(false)
    resolveSlow({ items: [], counts: { all: 0, table: 0, workflow: 0, task: 0 } })
    await flushPromises()
    expect(wrapper.find('.sdd-panel').exists()).toBe(false)
  })

  it('isolates recent search terms per user', async () => {
    localStorage.setItem('odw.recentSearches.5', JSON.stringify(['用户5词']))
    localStorage.setItem('odw.recentSearches.9', JSON.stringify(['用户9词']))
    useAuthStore().currentUser = { userId: '9', username: 'bob' }
    await flushPromises()
    await wrapper.get('input').trigger('focus')
    await flushPromises()
    expect(wrapper.findAll('.sdd-chip').map((c) => c.text())).toEqual(['用户9词'])
  })
})
