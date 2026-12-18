import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus, { ElMessage } from 'element-plus'

vi.mock('@/api/notifications', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    notificationsApi: {
      list: vi.fn(),
      listPending: vi.fn(),
      markRead: vi.fn(),
      markAllRead: vi.fn()
    }
  }
})

import { notificationsApi, resetNotificationState } from '@/api/notifications'
import { notificationRoutes } from '@/router/notifications'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import NotificationBell from '@/components/NotificationBell.vue'
import PendingList from '../PendingList.vue'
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
  resetNotificationState()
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

  it('decrements NotificationBell immediately on read and read-all without success toasts while leaving pending unchanged', async () => {
    const items = [
      {
        eventId: '201',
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
        eventId: '202',
        category: 'QUALITY',
        occurredAt: '2026-12-17T07:30:00',
        ref: { type: 'ISSUE', id: '88', spaceId: '1' },
        spaceName: '销售空间',
        title: '规则「表注释」发现问题',
        summary: 'orders 缺少注释',
        readAt: null,
        recovered: false,
        status: 'active',
        hasPending: true
      }
    ]
    notificationsApi.list.mockResolvedValue({ items, total: 2, unreadCount: 2, page: 1, size: 20 })
    notificationsApi.listPending.mockResolvedValue({
      items: [
        {
          key: 'RUN_FAILED:50',
          category: 'RUN_FAILED',
          ref: { type: 'RUN', id: '50', spaceId: '1' },
          spaceName: '销售空间',
          title: '工作流「order_daily」运行失败',
          summary: '实例 #9001 尚未恢复',
          openedAt: '2026-12-17T08:00:00',
          actionLabel: '查看运行'
        }
      ],
      total: 1,
      bySpace: { '1': 1 },
      page: 1,
      size: 20
    })
    notificationsApi.markRead.mockResolvedValue({ eventId: '201', readAt: '2026-12-17T08:10:00', unreadCount: 1 })
    notificationsApi.markAllRead.mockResolvedValue({ updatedCount: 1, unreadCount: 0 })

    const successSpy = vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
    const pinia = createPinia()
    setActivePinia(pinia)
    const auth = useAuthStore()
    auth.initialized = true
    auth.currentUser = { userId: '5', username: 'alice', role: 'user' }
    useSpaceStore().items = [{ id: 1, name: '销售空间', role: 'DEVELOPER' }]
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/notifications', component: MessageCenter },
        { path: '/notifications/settings', component: { template: '<div />' } },
        { path: '/me/pending', component: PendingList },
        { path: '/runs', component: { template: '<div />' } }
      ]
    })
    await router.push('/notifications')

    const bell = mount(NotificationBell, { global: { plugins: [pinia, router, ElementPlus] } })
    const center = mount(MessageCenter, { global: { plugins: [pinia, router, ElementPlus] } })
    const pending = mount(PendingList, { global: { plugins: [pinia, router, ElementPlus] } })
    await flushPromises()

    expect(bell.find('[data-testid="notification-bell-badge"]').text()).toBe('2')
    expect(pending.findAll('[data-testid="pending-item"]')).toHaveLength(1)

    // Mark one item read on MessageCenter -> bell drops 2 -> 1 immediately, no success toast, pending unchanged
    await center.findAll('[data-testid="msg-item"]')[0].find('[data-testid="mark-one-read"]').trigger('click')
    await flushPromises()
    expect(bell.find('[data-testid="notification-bell-badge"]').text()).toBe('1')
    expect(center.findAll('[data-testid="msg-item"]')[0].text()).toContain('已读 · 待处理未解决')
    expect(pending.findAll('[data-testid="pending-item"]')).toHaveLength(1)
    expect(successSpy).not.toHaveBeenCalled()

    // Mark all read on MessageCenter -> bell badge clears immediately, no success toast, pending still unchanged
    await center.find('[data-testid="mark-all-read"]').trigger('click')
    await flushPromises()
    expect(bell.find('[data-testid="notification-bell-badge"]').exists()).toBe(false)
    expect(pending.findAll('[data-testid="pending-item"]')).toHaveLength(1)
    expect(successSpy).not.toHaveBeenCalled()

    successSpy.mockRestore()
    bell.unmount()
    center.unmount()
    pending.unmount()
  })
})
