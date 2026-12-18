import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import GlobalSearch from '../GlobalSearch.vue'
import { portalSearchApi } from '@/api/portalSearch'
import { personalObjectsApi } from '@/api/personalObjects'
import { useAuthStore } from '@/stores/auth'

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

  it('handles IME compositionend + trailing input and ignores Enter/229 while composing', async () => {
    portalSearchApi.search.mockResolvedValue({
      items: [{ ref: { type: 'TABLE', id: '42', spaceId: '1' }, name: 'orders', db: 'dw', spaceName: '空间A', spaces: [] }],
      counts: { all: 1, table: 1, workflow: 0, task: 0 }
    })
    const input = wrapper.get('input')
    await input.trigger('focus')
    await input.trigger('compositionstart')
    input.element.value = 'dingdan'
    await input.trigger('input')
    await input.trigger('keydown', { key: 'Enter', keyCode: 229, isComposing: true })
    await vi.advanceTimersByTimeAsync(250)
    expect(portalSearchApi.search).not.toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/')

    // 组合结束紧接尾随 input：只提交一次检索
    input.element.value = '订单'
    await input.trigger('compositionend')
    await input.trigger('input')
    await vi.advanceTimersByTimeAsync(200)
    await flushPromises()
    expect(portalSearchApi.search).toHaveBeenCalledTimes(1)
    expect(portalSearchApi.search).toHaveBeenCalledWith(
      { mode: 'suggest', q: '订单', scope: 'all' },
      expect.any(AbortSignal)
    )
    expect(wrapper.text()).toContain('dw.orders')
  })

  it('navigates with keyboard and never lets stale responses reopen a closed dropdown', async () => {
    let resolveSlow
    portalSearchApi.search.mockImplementationOnce(() => new Promise((r) => { resolveSlow = r }))
    const input = wrapper.get('input')
    await input.trigger('focus')
    input.element.value = '订单'
    await input.trigger('input')
    await vi.advanceTimersByTimeAsync(200)

    // Esc 关闭下拉后，延迟返回的响应不得重开下拉
    await input.trigger('keydown', { key: 'Escape' })
    expect(wrapper.find('.sdd-panel').exists()).toBe(false)
    resolveSlow({
      items: [{ ref: { type: 'WORKFLOW', id: '11', spaceId: '1' }, name: '订单日批', spaceName: '空间A' }],
      counts: { all: 1, table: 0, workflow: 1, task: 0 }
    })
    await flushPromises()
    expect(wrapper.find('.sdd-panel').exists()).toBe(false)

    // 再次聚焦后用方向键选择并回车跳转
    portalSearchApi.search.mockResolvedValueOnce({
      items: [{ ref: { type: 'WORKFLOW', id: '11', spaceId: '1' }, name: '订单日批', spaceName: '空间A' }],
      counts: { all: 1, table: 0, workflow: 1, task: 0 }
    })
    await input.trigger('focus')
    await vi.advanceTimersByTimeAsync(200)
    await flushPromises()
    await input.trigger('keydown', { key: 'ArrowDown' })
    await input.trigger('keydown', { key: 'Enter' })
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/workflows/11?spaceId=1')
  })

  it('isolates recent search terms per user', async () => {
    localStorage.setItem('odw.recentSearches.5', JSON.stringify(['用户5词']))
    localStorage.setItem('odw.recentSearches.9', JSON.stringify(['用户9词']))
    const auth = useAuthStore()
    auth.currentUser = { userId: '9', username: 'bob' }
    await flushPromises()
    await wrapper.get('input').trigger('focus')
    await flushPromises()
    expect(wrapper.findAll('.sdd-chip').map((c) => c.text())).toEqual(['用户9词'])
  })
})
