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
      { path: '/home', component: dummy },
      { path: '/dashboard', redirect: '/home' },
      { path: '/search', component: dummy },
      { path: '/catalog', component: dummy },
      { path: '/notifications', component: dummy },
      { path: '/notifications/settings', component: dummy },
      { path: '/me/pending', component: dummy },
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
  const focusSpy = vi.fn()
  const wrapper = mount(Layout, {
    global: {
      plugins: [pinia, router],
      stubs: {
        AiAssistantTrigger: true,
        NotificationBell: true,
        GlobalSearch: {
          name: 'GlobalSearch',
          props: ['variant', 'modelValue', 'currentSpaceId'],
          template: '<div class="global-search-stub" :data-variant="variant" :data-q="modelValue" />',
          methods: { focus: focusSpy }
        }
      }
    }
  })
  mounted.push(wrapper)
  await flushPromises()
  return { wrapper, router, auth, spaces, focusSpy }
}

beforeEach(() => {
  localStorage.clear()
})

afterEach(() => {
  mounted.splice(0).forEach(w => w.unmount())
  setActivePinia(undefined)
})

describe('Layout 导航与空间切换器可见性', () => {
  it('首页隐藏顶栏搜索并展示铃铛，非首页展示顶栏搜索并支持 ⌘K 聚焦（含 0 空间用户与 /dashboard 重定向）', async () => {
    const { wrapper, router, focusSpy } = await mountLayout({ role: 'user', initialPath: '/dashboard' })
    expect(router.currentRoute.value.path).toBe('/home')
    expect(wrapper.get('.logo').attributes('href')).toBe('/home')
    expect(wrapper.find('.global-search-stub').exists()).toBe(false)
    expect(wrapper.find('notification-bell-stub').exists()).toBe(true)
    expect(wrapper.get('.portal-page-content').text()).toContain('content')

    // 搜索结果页有自己的搜索框，顶栏不再重复显示
    await router.push('/search?q=订单')
    await flushPromises()
    expect(wrapper.find('.global-search-stub').exists()).toBe(false)

    await router.push('/catalog')
    await flushPromises()
    expect(wrapper.find('.global-search-stub').exists()).toBe(true)

    // ⌘⇧K 留给 SQL 编辑器（删除整行），不抢焦点
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'K', metaKey: true, shiftKey: true, cancelable: true }))
    expect(focusSpy).not.toHaveBeenCalled()

    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'k', metaKey: true, cancelable: true }))
    expect(focusSpy).toHaveBeenCalledTimes(1)
  })

  it('普通成员看不到管理中心模块，点击数据开发进入 /datastudio、数据治理进入 /catalog', async () => {
    const { wrapper, router } = await mountLayout({
      role: 'user',
      spaceItems: [{ id: 1, name: '研发', role: 'DEVELOPER' }],
      initialPath: '/home'
    })
    const topLabels = wrapper.findAll('.menu > .el-menu-item').map(item => item.text().trim())
    expect(topLabels).toEqual(['首页', '数据开发', '数据治理', '智能问数'])
    expect(topLabels).not.toContain('管理中心')

    await wrapper.findAll('.menu > .el-menu-item').find(item => item.text().includes('数据开发')).trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/datastudio')

    await wrapper.findAll('.menu > .el-menu-item').find(item => item.text().includes('数据治理')).trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/catalog')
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
    expect(topLabels).toEqual(['首页', '数据开发', '数据治理', '智能问数', '管理中心'])

    const groupTitles = wrapper.findAll('.module-menu .el-menu-item-group__title').map(n => n.text().trim())
    expect(groupTitles).toEqual(['空间设置', '平台设置'])
    const leafLabels = wrapper.findAll('.module-menu .el-menu-item').map(n => n.text().trim())
    expect(leafLabels).toEqual(['成员', '数据源', '空间', '计算源', '数据备份', '账号管理', '调度引擎', 'MinIO', '回收站设置', '智能助手'])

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

    for (const path of ['/home', '/search', '/catalog', '/notifications', '/me/pending', '/intelligent-query', '/settings?tab=members', '/data-overview', '/ops-overview', '/runs', '/domains', '/metadata-sync']) {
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
