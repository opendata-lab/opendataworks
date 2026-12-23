import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus from 'element-plus'

vi.mock('@/api/notifications', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    notificationsApi: {
      listPending: vi.fn()
    }
  }
})

import { notificationsApi } from '@/api/notifications'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import PendingList from '../PendingList.vue'

beforeEach(() => {
  vi.resetAllMocks()
})

describe('PendingList', () => {
  it('lists pending items with space counts and navigates to target route', async () => {
    notificationsApi.listPending.mockResolvedValue({
      items: [
        {
          key: 'RO_ISOLATION:301',
          category: 'RO_ISOLATION',
          ref: { type: 'SPACE_SOURCE', id: '301', spaceId: '1' },
          spaceName: '财务空间',
          title: '数据源「fin_mysql」只读账号未隔离',
          summary: '请配置独立只读账号',
          openedAt: '2026-12-17T01:00:00',
          actionLabel: '去配置'
        }
      ],
      total: 1,
      bySpace: { '1': 1 },
      page: 1,
      size: 20
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const auth = useAuthStore()
    auth.initialized = true
    auth.currentUser = { userId: '6', username: 'admin', role: 'user' }
    useSpaceStore().items = [{ id: 1, name: '财务空间', role: 'ADMIN' }]
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/me/pending', component: PendingList },
        { path: '/settings', component: { template: '<div />' } }
      ]
    })
    await router.push('/me/pending')
    const wrapper = mount(PendingList, { global: { plugins: [pinia, router, ElementPlus] } })
    await flushPromises()

    expect(wrapper.findAll('[data-testid="pending-item"]')).toHaveLength(1)
    expect(notificationsApi.listPending).toHaveBeenLastCalledWith({ page: 1, size: 20 }, expect.any(Object))
    // 空间由顶栏选择器写入 ?spaceId=，页面跟着重新加载
    expect(wrapper.find('[data-testid="pending-space-filter"]').exists()).toBe(false)
    await router.push('/me/pending?spaceId=1')
    await flushPromises()
    expect(notificationsApi.listPending).toHaveBeenLastCalledWith({ page: 1, size: 20, spaceId: '1' }, expect.any(Object))
    await wrapper.find('[data-testid="pending-action"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/settings?tab=datasource&spaceId=1&sourceId=301')
    wrapper.unmount()
  })

  it('shows empty message when there are no pending items', async () => {
    notificationsApi.listPending.mockResolvedValue({ items: [], total: 0, bySpace: {}, page: 1, size: 20 })
    const pinia = createPinia()
    setActivePinia(pinia)
    useAuthStore().currentUser = { userId: '8', username: 'viewer', role: 'user' }
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/me/pending', component: PendingList }]
    })
    await router.push('/me/pending')
    const wrapper = mount(PendingList, { global: { plugins: [pinia, router, ElementPlus] } })
    await flushPromises()

    expect(wrapper.find('[data-testid="pending-empty"]').text()).toContain('当前无待处理事项')
    wrapper.unmount()
  })
})
