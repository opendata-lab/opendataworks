import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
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
      markRead: vi.fn(),
      markAllRead: vi.fn()
    }
  }
})

import { notificationsApi, resetNotificationState } from '@/api/notifications'
import { useAuthStore } from '@/stores/auth'
import NotificationBell from '../NotificationBell.vue'

function createTestRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: { template: '<div />' } },
      { path: '/runs', component: { template: '<div />' } },
      { path: '/notifications', component: { template: '<div />' } },
      { path: '/notifications/settings', component: { template: '<div />' } }
    ]
  })
}

async function mountBell(user = { userId: '5', username: 'alice', role: 'user' }) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  auth.initialized = true
  auth.currentUser = user
  const router = createTestRouter()
  await router.push('/')
  const wrapper = mount(NotificationBell, {
    global: { plugins: [pinia, router, ElementPlus] }
  })
  await flushPromises()
  return { wrapper, router, auth }
}

beforeEach(() => {
  vi.useFakeTimers()
  vi.resetAllMocks()
  resetNotificationState()
  Object.defineProperty(document, 'visibilityState', { value: 'visible', configurable: true })
})

afterEach(() => {
  vi.useRealTimers()
})

describe('NotificationBell', () => {
  it('polls every 60s while visible, pauses when hidden, resumes on visible, and stops on unmount', async () => {
    notificationsApi.list.mockResolvedValue({ items: [], total: 0, unreadCount: 0, page: 1, size: 5 })
    const { wrapper } = await mountBell()
    expect(notificationsApi.list).toHaveBeenCalledTimes(1)

    await vi.advanceTimersByTimeAsync(60_000)
    await flushPromises()
    expect(notificationsApi.list).toHaveBeenCalledTimes(2)

    // Hide tab -> stops polling
    Object.defineProperty(document, 'visibilityState', { value: 'hidden', configurable: true })
    document.dispatchEvent(new Event('visibilitychange'))
    await vi.advanceTimersByTimeAsync(120_000)
    await flushPromises()
    expect(notificationsApi.list).toHaveBeenCalledTimes(2)

    // Return to foreground -> immediately fetches and restarts polling
    Object.defineProperty(document, 'visibilityState', { value: 'visible', configurable: true })
    document.dispatchEvent(new Event('visibilitychange'))
    await flushPromises()
    expect(notificationsApi.list).toHaveBeenCalledTimes(3)

    wrapper.unmount()
    await vi.advanceTimersByTimeAsync(120_000)
    expect(notificationsApi.list).toHaveBeenCalledTimes(3)
  })

  it('opens popover, marks item read before navigating, supports mark-all-read without success toast, and clears on user switch', async () => {
    notificationsApi.list.mockResolvedValue({
      items: [
        {
          eventId: '100',
          category: 'RUN_FAILED',
          occurredAt: '2026-12-17T08:00:00',
          ref: { type: 'RUN', id: '50', spaceId: '1' },
          spaceName: '销售空间',
          title: '工作流「order_daily」运行失败',
          readAt: null,
          recovered: false,
          status: 'active',
          hasPending: true
        },
        {
          eventId: '101',
          category: 'QUALITY',
          occurredAt: '2026-12-17T07:50:00',
          ref: { type: 'ISSUE', id: '88', spaceId: '1' },
          spaceName: '销售空间',
          title: '规则「表注释」发现问题',
          readAt: null,
          recovered: false,
          status: 'active',
          hasPending: true
        }
      ],
      total: 2,
      unreadCount: 2,
      page: 1,
      size: 5
    })
    notificationsApi.markRead.mockResolvedValue({ eventId: '100', readAt: '2026-12-17T08:05:00', unreadCount: 1 })
    notificationsApi.markAllRead.mockResolvedValue({ updatedCount: 1, unreadCount: 0 })

    const successSpy = vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
    const { wrapper, router, auth } = await mountBell()
    expect(wrapper.find('[data-testid="notification-bell-badge"]').text()).toBe('2')

    await wrapper.find('[data-testid="notification-bell-trigger"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="notification-bell-popover"]').exists()).toBe(true)

    await wrapper.findAll('[data-testid="bell-item"]')[0].trigger('click')
    await flushPromises()
    expect(notificationsApi.markRead).toHaveBeenCalledWith('100', expect.any(Object))
    expect(router.currentRoute.value.fullPath).toBe('/runs?scope=current&spaceId=1&runId=50')
    expect(wrapper.find('[data-testid="notification-bell-badge"]').text()).toBe('1')
    expect(successSpy).not.toHaveBeenCalled()

    await wrapper.find('[data-testid="notification-bell-trigger"]').trigger('click')
    await flushPromises()
    await wrapper.find('[data-testid="bell-mark-all-read"]').trigger('click')
    await flushPromises()
    expect(notificationsApi.markAllRead).toHaveBeenCalledTimes(1)
    expect(wrapper.find('[data-testid="notification-bell-badge"]').exists()).toBe(false)
    expect(successSpy).not.toHaveBeenCalled()

    // Switch user clears old state
    notificationsApi.list.mockResolvedValue({ items: [], total: 0, unreadCount: 0, page: 1, size: 5 })
    auth.currentUser = { userId: '9', username: 'new_user', role: 'user' }
    await flushPromises()
    expect(wrapper.find('[data-testid="notification-bell-badge"]').exists()).toBe(false)
    successSpy.mockRestore()
    wrapper.unmount()
  })
})
