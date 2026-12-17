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
  DataSourceManagement: { props: ['spaceId'], template: '<div class="ds-stub" :data-space-id="spaceId">{{ spaceId === 0 ? "计算源管理内容" : "数据源管理内容" }}</div>' },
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
    expect(mountView().find('.ds-stub').exists()).toBe(true)
    expect(mountView({ tab: 'compute' }).text()).toContain('计算源管理内容')
    expect(mountView({ tab: 'dolphin' }).text()).toContain('Dolphin 配置内容')
    expect(mountView({ tab: 'minio' }).text()).toContain('MinIO 环境内容')
    expect(mountView({ tab: 'agent' }).text()).toContain('智能助手设置内容')
  })

  it('renders compute and users tabs for admin only and falls back to datasource for non-admin', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const authStore = useAuthStore()
    authStore.initialized = true
    authStore.currentUser = { userId: '1', id: 1, username: 'admin', role: 'admin' }
    vi.spyOn(useSpaceStore(pinia), 'manageable').mockResolvedValue([{ id: 2, name: '研发' }])

    expect(mountView({ tab: 'compute' }, pinia).text()).toContain('计算源管理内容')
    expect(mountView({ tab: 'users' }, pinia).text()).toContain('用户管理内容')

    authStore.currentUser = { userId: '2', id: 2, username: 'viewer', role: 'user' }
    const nonAdminCompute = mountView({ tab: 'compute' }, pinia)
    await flushPromises()
    expect(nonAdminCompute.text()).not.toContain('计算源管理内容')
    expect(nonAdminCompute.text()).toContain('数据源管理内容')
    expect(nonAdminCompute.html()).not.toContain('平台数据源')

    const nonAdminUsers = mountView({ tab: 'users' }, pinia)
    await flushPromises()
    expect(nonAdminUsers.text()).toContain('数据源管理内容')
  })

  it('binds the editor only to an authorized management space, including for a non-platform admin', async () => {
    const pinia = createPinia()
    useAuthStore(pinia).currentUser = { userId: '7', role: 'user' }
    vi.spyOn(useSpaceStore(pinia), 'manageable').mockResolvedValue([{ id: 2, name: '研发' }])
    const own = mountView({ tab: 'datasource', spaceId: '2' }, pinia)
    await flushPromises()
    expect(own.get('.ds-stub').attributes('data-space-id')).toBe('2')
    expect(own.html()).not.toContain('平台数据源')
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
