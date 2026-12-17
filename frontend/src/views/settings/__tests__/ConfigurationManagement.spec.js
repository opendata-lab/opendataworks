import { flushPromises, shallowMount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const routerReplace = vi.hoisted(() => vi.fn())
const routeState = vi.hoisted(() => ({
  path: '/settings',
  query: {}
}))

vi.mock('vue-router', async (importOriginal) => ({
  ...(await importOriginal()),
  useRoute: () => routeState,
  useRouter: () => ({
    replace: routerReplace
  })
}))

import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import ConfigurationManagement from '../ConfigurationManagement.vue'

const stubs = {
  DataSourceManagement: { template: '<div>数据源管理内容</div>' },
  UserManagement: { template: '<div>用户管理内容</div>' },
  DolphinConfig: { template: '<div>Dolphin 配置内容</div>' },
  MinioConfigManagement: { template: '<div>MinIO 环境内容</div>' },
  AgentSettings: { template: '<div>智能助手设置内容</div>' }
}

const mountView = (query = {}, pinia = null) => {
  routeState.query = query
  return shallowMount(ConfigurationManagement, {
    global: {
      plugins: pinia ? [pinia] : [],
      stubs
    }
  })
}

describe('ConfigurationManagement', () => {
  beforeEach(() => {
    routerReplace.mockReset()
    routeState.query = {}
    setActivePinia(undefined)
  })

  it('renders datasource, dolphin, minio, and agent tabs under settings', () => {
    expect(mountView().text()).toContain('数据源管理内容')
    expect(mountView({ tab: 'dolphin' }).text()).toContain('Dolphin 配置内容')
    expect(mountView({ tab: 'minio' }).text()).toContain('MinIO 环境内容')
    expect(mountView({ tab: 'agent' }).text()).toContain('智能助手设置内容')
  })

  it('renders users tab for admin and falls back to datasource for non-admin', () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const authStore = useAuthStore()
    authStore.initialized = true
    authStore.currentUser = { id: 1, username: 'admin', role: 'admin' }

    expect(mountView({ tab: 'users' }, pinia).text()).toContain('用户管理内容')

    authStore.currentUser = { id: 2, username: 'viewer', role: 'user' }
    expect(mountView({ tab: 'users' }, pinia).text()).toContain('数据源管理内容')
  })

  it('binds the editor only to an authorized management space, including for a non-platform admin', async () => {
    const pinia = createPinia()
    useAuthStore(pinia).currentUser = { userId: '7', role: 'user' }
    vi.spyOn(useSpaceStore(pinia), 'manageable').mockResolvedValue([{ id: 2, name: '研发' }])
    const own = mountView({ tab: 'datasource', spaceId: '2' }, pinia)
    await flushPromises()
    expect(own.get('[space-id]').attributes('space-id')).toBe('2')
    own.unmount()
    const other = mountView({ tab: 'datasource', spaceId: '3' }, pinia)
    await flushPromises()
    expect(other.text()).not.toContain('数据源管理内容')
    other.unmount()
  })

  it('redirects legacy Skill and model query tabs to intelligent query', () => {
    mountView({ tab: 'skills' })
    expect(routerReplace).toHaveBeenCalledWith('/intelligent-query')

    routerReplace.mockReset()
    mountView({ tab: 'dataagent' })
    expect(routerReplace).toHaveBeenCalledWith('/intelligent-query')
  })
})
