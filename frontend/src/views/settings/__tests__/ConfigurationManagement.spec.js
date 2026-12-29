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

vi.mock('element-plus', async (importOriginal) => ({ ...(await importOriginal()), ElMessage: { info: vi.fn(), success: vi.fn(), error: vi.fn(), warning: vi.fn() } }))
import { ElMessage } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import ConfigurationManagement from '../ConfigurationManagement.vue'

const stubs = {
  DataSourceManagement: { props: ['spaceId', 'spaceName'], template: '<div data-testid="ds-view" :data-space-id="spaceId" :data-space-name="spaceName">数据源管理内容</div>' },
  DataBackupSettings: { template: '<div data-testid="backup-view">数据备份设置内容</div>' },
  SpaceAdmin: { props: { space: Object, inline: Boolean }, template: '<div data-testid="members-view" :data-space-id="space?.id" :data-inline="inline">成员管理内容</div>' },
  SpaceList: { template: '<div data-testid="spaces-view">空间列表内容</div>' },
  UserManagement: { template: '<div>用户管理内容</div>' },
  DolphinConfig: { template: '<div>Dolphin 配置内容</div>' },
  MinioConfigManagement: { template: '<div>MinIO 环境内容</div>' },
  AgentSettings: { template: '<div>智能助手设置内容</div>' },
  AlertChannels: { template: '<div data-testid="alert-channels-view">告警通道内容</div>' },
  AlertRules: { props: ['spaceId', 'spaceName'], template: '<div data-testid="alert-rules-view" :data-space-id="spaceId">告警规则内容</div>' },
  OperationAudit: { props: ['mode', 'spaceId', 'spaceName'], template: '<div data-testid="audit-view" :data-mode="mode" :data-space-id="spaceId">操作审计内容</div>' },
  'el-alert': { props: ['title'], template: '<div data-testid="spaces-load-error">{{ title }}<slot /></div>' },
  'el-button': { template: '<button><slot /></button>' },
  'el-empty': { props: ['description'], template: '<div data-testid="empty">{{ description }}</div>' },
  'el-select': { props: ['modelValue'], template: '<div data-testid="space-select" :data-value="modelValue"><slot /></div>' },
  'el-option': { props: ['label', 'value'], template: '<span class="opt" :data-value="value">{{ label }}</span>' }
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

  it('平台管理员可访问空间列表、计算源、账号管理、调度引擎、MinIO 与智能助手', () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const authStore = useAuthStore()
    authStore.initialized = true
    authStore.currentUser = { userId: '1', username: 'admin', role: 'admin' }

    expect(mountView({ tab: 'spaces' }, pinia).text()).toContain('空间列表内容')
    expect(mountView({ tab: 'compute' }, pinia).find('[data-testid="ds-view"]').attributes('data-space-id')).toBe('0')
    expect(mountView({ tab: 'backup' }, pinia).text()).toContain('数据备份设置内容')
    expect(mountView({ tab: 'users' }, pinia).text()).toContain('用户管理内容')
    expect(mountView({ tab: 'dolphin' }, pinia).text()).toContain('Dolphin 配置内容')
    expect(mountView({ tab: 'minio' }, pinia).text()).toContain('MinIO 环境内容')
    expect(mountView({ tab: 'agent' }, pinia).text()).toContain('智能助手设置内容')
    expect(mountView({ tab: 'alert-channels' }, pinia).find('[data-testid="alert-channels-view"]').exists()).toBe(true)
    const auditView = mountView({ tab: 'audit' }, pinia).find('[data-testid="audit-view"]')
    expect(auditView.exists()).toBe(true)
    expect(auditView.attributes('data-mode')).toBe('platform')
  })

  it('非平台管理员访问平台设置页签时回退到空间设置（成员）', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const authStore = useAuthStore()
    authStore.initialized = true
    authStore.currentUser = { userId: '2', username: 'spaceadmin', role: 'user' }
    const spaces = useSpaceStore()
    spaces.items = [{ id: 2, name: '研发', role: 'ADMIN' }]
    spaces.loaded = true

    for (const tab of ['spaces', 'compute', 'backup', 'users', 'dolphin', 'minio', 'retention', 'agent', 'alert-channels', 'audit']) {
      const wrapper = mountView({ tab }, pinia)
      await flushPromises()
      expect(wrapper.find('[data-testid="members-view"]').exists(), tab).toBe(true)
      wrapper.unmount()
    }

    const alertRules = mountView({ tab: 'alert-rules' }, pinia)
    await flushPromises()
    expect(alertRules.get('[data-testid="alert-rules-view"]').attributes('data-space-id')).toBe('2')
    alertRules.unmount()

    const spaceAudit = mountView({ tab: 'space-audit' }, pinia)
    await flushPromises()
    expect(spaceAudit.get('[data-testid="audit-view"]').attributes('data-mode')).toBe('space')
    expect(spaceAudit.get('[data-testid="audit-view"]').attributes('data-space-id')).toBe('2')
    spaceAudit.unmount()
  })

  it('空间设置下拉只列可管理空间（不含平台数据源），默认选中当前可管理空间', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const authStore = useAuthStore()
    authStore.initialized = true
    authStore.currentUser = { userId: '7', role: 'user' }
    const spaces = useSpaceStore()
    spaces.items = [
      { id: 1, name: '财务', role: 'VIEWER' },
      { id: 2, name: '研发', role: 'ADMIN' },
      { id: 3, name: '数仓', role: 'ADMIN' }
    ]
    spaces.loaded = true
    spaces.remember('3')

    const membersWrapper = mountView({ tab: 'members' }, pinia)
    await flushPromises()
    // 页面里不再有「当前管理空间」下拉；可管理空间交给顶栏选择器
    expect(membersWrapper.find('[data-testid="settings-space-select"]').exists()).toBe(false)
    expect(spaces.adminSpaces.map(o => o.name)).toEqual(['研发', '数仓'])
    expect(spaces.adminSelected).toBe(3)
    expect(membersWrapper.get('[data-testid="members-view"]').attributes('data-space-id')).toBe('3')
    expect(membersWrapper.get('[data-testid="members-view"]').attributes('data-inline')).toBe('true')
    membersWrapper.unmount()

    // 当前空间为只读不可管理时，默认回退到第一个可管理空间
    spaces.remember('1')
    const dsWrapper = mountView({ tab: 'datasource' }, pinia)
    await flushPromises()
    expect(dsWrapper.get('[data-testid="ds-view"]').attributes('data-space-id')).toBe('2')
    expect(ElMessage.info).toHaveBeenCalledWith('你不能管理「财务」，已切换到「研发」')
    dsWrapper.unmount()
    // 离开空间设置后顶栏不再显示可管理空间
    expect(spaces.adminSpaces).toBe(null)
  })

  it('自己不再是所选空间的管理员时，切换到另一个可管理空间并提示', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const authStore = useAuthStore()
    authStore.initialized = true
    authStore.currentUser = { userId: '7', role: 'user' }
    const spaces = useSpaceStore()
    spaces.items = [{ id: 2, name: '研发', role: 'ADMIN' }, { id: 3, name: '数仓', role: 'ADMIN' }]
    spaces.loaded = true
    spaces.remember('3')
    const wrapper = mountView({ tab: 'members' }, pinia)
    await flushPromises()
    expect(spaces.adminSelected).toBe(3)
    spaces.items = [{ id: 2, name: '研发', role: 'ADMIN' }, { id: 3, name: '数仓', role: 'VIEWER' }]
    wrapper.findComponent(stubs.SpaceAdmin).vm.$emit('revoked')
    await flushPromises()
    expect(spaces.adminSelected).toBe(2)
    expect(ElMessage.info).toHaveBeenCalledWith('你已不能管理「数仓」，已切换到「研发」')
    wrapper.unmount()

    // 顶栏写过 spaceId 时去掉它，由页面重新选（而不是显示无权管理）
    spaces.items = [{ id: 2, name: '研发', role: 'ADMIN' }, { id: 3, name: '数仓', role: 'ADMIN' }]
    const withId = mountView({ tab: 'members', spaceId: '3' }, pinia)
    await flushPromises()
    withId.findComponent(stubs.SpaceAdmin).vm.$emit('revoked')
    await flushPromises()
    expect(routerReplace).toHaveBeenCalledWith({ path: '/settings', query: { tab: 'members' } })
    withId.unmount()
  })

  it('binds the editor only to an authorized management space, including for a non-platform admin', async () => {
    const pinia = createPinia()
    useAuthStore(pinia).currentUser = { userId: '7', role: 'user' }
    vi.spyOn(useSpaceStore(pinia), 'manageable').mockResolvedValue([{ id: 2, name: '研发' }])
    const own = mountView({ tab: 'datasource', spaceId: '2' }, pinia)
    await flushPromises()
    expect(own.get('[data-testid="ds-view"]').attributes('data-space-id')).toBe('2')
    own.unmount()
    const other = mountView({ tab: 'datasource', spaceId: '3' }, pinia)
    await flushPromises()
    expect(other.text()).not.toContain('数据源管理内容')
    expect(other.text()).toContain('你没有该空间的管理权限。')
    other.unmount()
  })

  it('区分管理空间加载失败与无权限，失败时显示重试提示（UI 8）', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    useAuthStore(pinia).currentUser = { userId: '7', role: 'user' }
    const manageableSpy = vi.spyOn(useSpaceStore(pinia), 'manageable')
      .mockRejectedValueOnce(new Error('network error'))
      .mockResolvedValueOnce([{ id: 2, name: '研发' }])
    const wrapper = mountView({ tab: 'datasource', spaceId: '2' }, pinia)
    await flushPromises()
    expect(wrapper.find('[data-testid="spaces-load-error"]').text()).toContain('加载失败，请重试。')
    expect(wrapper.text()).not.toContain('你没有该空间的管理权限。')

    await wrapper.find('[data-testid="spaces-load-error"] button').trigger('click')
    await flushPromises()
    expect(manageableSpy).toHaveBeenCalledTimes(2)
    expect(wrapper.get('[data-testid="ds-view"]').attributes('data-space-id')).toBe('2')
    expect(wrapper.get('[data-testid="ds-view"]').attributes('data-space-name')).toBe('研发')
    wrapper.unmount()
  })

  it('普通成员无可管理空间时提示无管理中心访问权限', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const authStore = useAuthStore()
    authStore.initialized = true
    authStore.currentUser = { userId: '9', role: 'user' }
    const spaces = useSpaceStore()
    spaces.items = [{ id: 1, name: '研发', role: 'VIEWER' }]
    spaces.loaded = true

    const wrapper = mountView({ tab: 'members' }, pinia)
    await flushPromises()
    expect(wrapper.text()).toContain('没有管理中心访问权限')
    wrapper.unmount()
  })

  it('redirects legacy Skill and model query tabs to intelligent query', () => {
    mountView({ tab: 'skills' })
    expect(routerReplace).toHaveBeenCalledWith('/intelligent-query')

    routerReplace.mockReset()
    mountView({ tab: 'dataagent' })
    expect(routerReplace).toHaveBeenCalledWith('/intelligent-query')
  })
})
