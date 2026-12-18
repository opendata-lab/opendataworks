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
      getSettings: vi.fn(),
      updateSetting: vi.fn()
    }
  }
})

import { notificationsApi } from '@/api/notifications'
import { useAuthStore } from '@/stores/auth'
import NotificationSettings from '../NotificationSettings.vue'

beforeEach(() => {
  vi.resetAllMocks()
})

describe('NotificationSettings', () => {
  it('renders categories with BACKUP marked 待接入, updates toggle, and reverts on failure', async () => {
    notificationsApi.getSettings.mockResolvedValue([
      { category: 'RUN_FAILED', label: '工作流运行失败', description: '失败通知', enabled: true, comingSoon: false, adminOnly: false },
      { category: 'BACKUP', label: '平台备份失败', description: '备份通知', enabled: true, comingSoon: true, adminOnly: true }
    ])
    notificationsApi.updateSetting.mockResolvedValueOnce({ category: 'RUN_FAILED', enabled: false })
    notificationsApi.updateSetting.mockRejectedValueOnce(new Error('network error'))

    const pinia = createPinia()
    setActivePinia(pinia)
    const auth = useAuthStore()
    auth.initialized = true
    auth.currentUser = { userId: '5', username: 'alice', role: 'user' }
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/notifications', component: { template: '<div />' } },
        { path: '/notifications/settings', component: NotificationSettings }
      ]
    })
    await router.push('/notifications/settings')
    const wrapper = mount(NotificationSettings, { global: { plugins: [pinia, router, ElementPlus] } })
    await flushPromises()

    expect(wrapper.find('[data-testid="setting-row-BACKUP"]').text()).toContain('待接入')

    const successSpy = vi.spyOn(ElMessage, 'success').mockImplementation(() => {})

    const sw = wrapper.find('[data-testid="setting-switch-RUN_FAILED"]')
    expect(sw.classes()).toContain('is-checked')
    await sw.trigger('click')
    await flushPromises()
    expect(notificationsApi.updateSetting).toHaveBeenCalledWith('RUN_FAILED', false)
    expect(sw.classes()).not.toContain('is-checked')
    expect(successSpy).not.toHaveBeenCalled()

    // Second toggle fails -> reverts to previous unchecked state without success toast
    await sw.trigger('click')
    await flushPromises()
    expect(notificationsApi.updateSetting).toHaveBeenCalledWith('RUN_FAILED', true)
    expect(sw.classes()).not.toContain('is-checked')
    expect(successSpy).not.toHaveBeenCalled()
    successSpy.mockRestore()
    wrapper.unmount()
  })
})
