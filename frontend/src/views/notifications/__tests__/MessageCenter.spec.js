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
      list: vi.fn(),
      markRead: vi.fn(),
      markAllRead: vi.fn()
    }
  }
})

import { notificationsApi } from '@/api/notifications'
import { notificationRoutes } from '@/router/notifications'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import MessageCenter from '../MessageCenter.vue'

async function mountCenter({ admin = false } = {}) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  auth.initialized = true
  auth.currentUser = { userId: '5', username: 'alice', role: admin ? 'admin' : 'user' }
  useSpaceStore().items = [{ id: 1, name: '销售空间', role: 'DEVELOPER' }]
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/notifications', component: MessageCenter },
      { path: '/notifications/settings', component: { template: '<div />' } },
      { path: '/runs', component: { template: '<div />' } }
    ]
  })
  expect(notificationRoutes.map(r => r.path)).toEqual(['/notifications', '/notifications/settings', '/me/pending'])
  await router.push('/notifications')
  const wrapper = mount(MessageCenter, { global: { plugins: [pinia, router, ElementPlus] } })
  await flushPromises()
  return { wrapper, router }
}

beforeEach(() => {
  vi.resetAllMocks()
})

describe('MessageCenter', () => {
  it('renders statuses, hides detail link on revoked membership, and marks read / read-all', async () => {
    notificationsApi.list.mockResolvedValue({
      items: [
        {
          eventId: '101',
          category: 'RUN_FAILED',
          occurredAt: '2026-12-17T08:00:00',
          ref: { type: 'RUN', id: '50', spaceId: '1' },
          spaceName: '销售空间',
          title: '工作流「order_daily」运行失败',
          summary: '实例 #9001 尚未恢复',
          readAt: null,
          recovered: false,
          status: 'active',
          hasPending: true
        },
        {
          eventId: '102',
          category: 'MEMBERSHIP',
          occurredAt: '2026-12-17T07:00:00',
          ref: null,
          spaceName: null,
          title: '你的空间成员资格已变更',
          summary: '你已不再具有该空间的访问权限',
          readAt: '2026-12-17T07:05:00',
          recovered: false,
          status: 'info',
          hasPending: false
        }
      ],
      total: 2,
      unreadCount: 1,
      page: 1,
      size: 20
    })
    notificationsApi.markRead.mockResolvedValue({ eventId: '101', readAt: '2026-12-17T08:10:00', unreadCount: 0 })

    const { wrapper, router } = await mountCenter()
    const rows = wrapper.findAll('[data-testid="msg-item"]')
    expect(rows).toHaveLength(2)
    expect(rows[0].find('[data-testid="open-msg-detail"]').exists()).toBe(true)
    expect(rows[1].find('[data-testid="open-msg-detail"]').exists()).toBe(false)

    await rows[0].find('[data-testid="mark-one-read"]').trigger('click')
    await flushPromises()
    expect(notificationsApi.markRead).toHaveBeenCalledWith('101')
    expect(rows[0].text()).toContain('已读 · 待处理未解决')

    await wrapper.find('[data-testid="tab-unread"]').trigger('click')
    await flushPromises()
    expect(notificationsApi.list).toHaveBeenLastCalledWith(
      expect.objectContaining({ unreadOnly: true }),
      expect.any(Object)
    )

    await wrapper.find('[data-testid="go-settings"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/notifications/settings')
    wrapper.unmount()
  })
})
