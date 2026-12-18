import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { mount, flushPromises } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'

vi.mock('@/demo/runtime', () => ({ isDemoMode: false }))
vi.mock('@/router/routeWarmup', () => ({ preloadRouteComponents: vi.fn(), scheduleRouteWarmup: vi.fn() }))
vi.mock('@/utils/dataagentWidgetLoader', () => ({
  loadDataAgentWidgetScript: () => Promise.resolve({ installWidget: () => ({ destroy() {}, on() {}, getPanelLayout: () => ({ side: null, reservedWidth: 0 }) }) }),
  loadPortalWidgetConfig: () => Promise.resolve({ agentId: 'test', websiteId: 'custom-portal' }),
  portalWidgetIdentity: (websiteId) => ({ websiteId })
}))
import Layout from '../Layout.vue'

const dummy = { template: '<div>content</div>' }
const mounted = []

async function mountLayout({ role = 'user', spaceItems = [], initialPath = '/datastudio?spaceId=1' } = {}) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  auth.initialized = true
  auth.currentUser = { userId: '1', username: role === 'admin' ? 'admin' : 'alice', role, authSource: 'local' }
  const spaces = useSpaceStore()
  spaces.items = spaceItems
  spaces.loaded = true
  vi.spyOn(spaces, 'refresh').mockResolvedValue(true)

  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/dashboard', component: dummy },
      { path: '/data-overview', component: dummy },
      { path: '/ops-overview', component: dummy },
      { path: '/runs', component: dummy },
      { path: '/datastudio', component: dummy, meta: { space: true } },
      { path: '/integration', component: dummy, meta: { space: true } },
      { path: '/domains', component: dummy },
      { path: '/workflows', component: dummy, meta: { space: true } },
      { path: '/workflows/:id', component: dummy, meta: { space: true } },
      { path: '/tasks', component: dummy, meta: { space: true } },
      { path: '/tables/:id', component: dummy, meta: { space: true } },
      { path: '/lineage', component: dummy, meta: { space: true } },
      { path: '/inspection', component: dummy, meta: { space: true } },
      { path: '/metadata-sync', component: dummy, meta: { admin: true } },
      { path: '/intelligent-query', component: dummy },
      { path: '/settings', component: dummy, meta: { refreshAuth: true } }
    ]
  })
  await router.push(initialPath)
  const wrapper = mount(Layout, {
    global: {
      plugins: [pinia, router],
      stubs: { AiAssistantTrigger: true, GlobalTableSearch: true }
    }
  })
  mounted.push(wrapper)
  await flushPromises()
  return { wrapper, router, auth, spaces }
}

beforeEach(() => {
  localStorage.clear()
})

afterEach(() => {
  mounted.splice(0).forEach(w => w.unmount())
  setActivePinia(undefined)
})

describe('Layout 导航与空间切换器可见性', () => {
  it('无空间时控制台显示加入提示，不挂载统计与搜索，仍可访问全局管理页面', async () => {
    const { wrapper, router, spaces } = await mountLayout({ role: 'admin', initialPath: '/dashboard' })
    expect(wrapper.text()).toContain('你还没有加入任何空间')
    expect(wrapper.find('global-table-search-stub').exists()).toBe(false)
    expect(wrapper.get('.portal-page-content').text()).not.toContain('content')
    await router.push('/settings?tab=spaces')
    await flushPromises()
    expect(wrapper.get('.portal-page-content').text()).toContain('content')
    spaces.items = [{ id: 3, name: '研发' }, { id: 5, name: '财务' }]
    spaces.remember(5)
    await router.push('/dashboard')
    await flushPromises()
    expect(wrapper.getComponent({ name: 'GlobalTableSearch' }).props('space').id).toBe(5)
  })

  it('普通成员看不到管理中心模块，点击数据开发进入 /datastudio', async () => {
    const { wrapper, router } = await mountLayout({
      role: 'user',
      spaceItems: [{ id: 1, name: '研发', role: 'DEVELOPER' }],
      initialPath: '/dashboard'
    })
    const topLabels = wrapper.findAll('.menu > .el-menu-item').map(item => item.text().trim())
    expect(topLabels).toEqual(['数据开发', '数据治理', '智能问数'])
    expect(topLabels).not.toContain('管理中心')

    await wrapper.findAll('.menu > .el-menu-item').find(item => item.text().includes('数据开发')).trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/datastudio')
  })

  it('空间管理员可见管理中心，左侧仅显示空间设置（成员、数据源）', async () => {
    const { wrapper, router } = await mountLayout({
      role: 'user',
      spaceItems: [
        { id: 1, name: '研发', role: 'ADMIN' },
        { id: 2, name: '财务', role: 'VIEWER' }
      ],
      initialPath: '/settings?tab=members'
    })
    const topLabels = wrapper.findAll('.menu > .el-menu-item').map(item => item.text().trim())
    expect(topLabels).toContain('管理中心')

    const groupTitles = wrapper.findAll('.module-menu .el-menu-item-group__title').map(n => n.text().trim())
    expect(groupTitles).toEqual(['空间设置'])
    const leafLabels = wrapper.findAll('.module-menu .el-menu-item').map(n => n.text().trim())
    expect(leafLabels).toEqual(['成员', '数据源'])

    await wrapper.findAll('.module-menu .el-menu-item').find(n => n.text().includes('数据源')).trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.tab).toBe('datasource')
  })

  it('平台管理员在管理中心可见空间设置与平台设置两组，顶部点击数据开发进 /datastudio', async () => {
    const { wrapper, router } = await mountLayout({
      role: 'admin',
      spaceItems: [{ id: 1, name: '研发', role: 'ADMIN' }],
      initialPath: '/settings?tab=members'
    })
    const topLabels = wrapper.findAll('.menu > .el-menu-item').map(item => item.text().trim())
    expect(topLabels).toEqual(['数据开发', '数据治理', '智能问数', '管理中心'])

    const groupTitles = wrapper.findAll('.module-menu .el-menu-item-group__title').map(n => n.text().trim())
    expect(groupTitles).toEqual(['空间设置', '平台设置'])
    const leafLabels = wrapper.findAll('.module-menu .el-menu-item').map(n => n.text().trim())
    expect(leafLabels).toEqual(['成员', '数据源', '空间', '计算源', '账号管理', '调度引擎', 'MinIO', '回收站设置', '智能助手'])

    await router.push('/settings?tab=minio')
    await flushPromises()
    expect(wrapper.find('.module-menu .el-menu-item.is-active').text()).toBe('MinIO')

    await wrapper.findAll('.module-menu .el-menu-item').find(item => item.text().includes('调度引擎')).trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.tab).toBe('dolphin')

    await wrapper.findAll('.menu > .el-menu-item').find(item => item.text().includes('数据开发')).trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/datastudio')
    expect(wrapper.find('.module-menu .el-menu-item.is-active').text()).toBe('数据开发')

    await wrapper.findAll('.menu > .el-menu-item').find(item => item.text().includes('智能问数')).trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/intelligent-query')
    expect(wrapper.find('.module-sidebar').exists()).toBe(false)
  })

  it('顶栏空间切换器仅在空间页面显示，在 /intelligent-query 与 /settings 等全局页隐藏，平台管理员底部为管理空间', async () => {
    const { wrapper, router } = await mountLayout({
      role: 'admin',
      spaceItems: [{ id: 1, name: '研发', role: 'ADMIN' }],
      initialPath: '/datastudio?spaceId=1'
    })
    expect(wrapper.find('[data-testid="space-switcher"]').exists()).toBe(true)

    for (const path of ['/integration?spaceId=1', '/workflows?spaceId=1', '/workflows/5?spaceId=1', '/tasks?spaceId=1', '/tables/9?spaceId=1', '/lineage?spaceId=1', '/inspection?spaceId=1']) {
      await router.push(path)
      await flushPromises()
      expect(wrapper.find('[data-testid="space-switcher"]').exists(), path).toBe(true)
    }

    for (const path of ['/intelligent-query', '/settings?tab=members', '/dashboard', '/data-overview', '/ops-overview', '/runs', '/domains', '/metadata-sync']) {
      await router.push(path)
      await flushPromises()
      expect(wrapper.find('[data-testid="space-switcher"]').exists(), path).toBe(false)
    }

    await router.push('/datastudio?spaceId=1')
    await flushPromises()
    wrapper.vm.goManageSpaces()
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/settings')
    expect(router.currentRoute.value.query.tab).toBe('spaces')
  })
})
