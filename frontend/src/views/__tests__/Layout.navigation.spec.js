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

  it('普通成员看不到管理中心模块，点击数据开发进入 /datastudio、数据治理进入 /data-overview', async () => {
    const { wrapper, router } = await mountLayout({
      role: 'user',
      spaceItems: [{ id: 1, name: '研发', role: 'DEVELOPER' }],
      initialPath: '/home'
    })
    const topLabels = wrapper.findAll('.menu > .el-menu-item').map(item => item.text().trim())
    expect(topLabels).toEqual(['首页', '数据开发', '运维中心', '数据治理', '智能问数'])
    expect(topLabels).not.toContain('管理中心')

    await wrapper.findAll('.menu > .el-menu-item').find(item => item.text().includes('数据开发')).trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/datastudio')

    await wrapper.findAll('.menu > .el-menu-item').find(item => item.text().includes('数据治理')).trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/data-overview')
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
    expect(leafLabels).toEqual(['成员', '数据源', '告警规则', '操作审计'])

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
    expect(topLabels).toEqual(['首页', '数据开发', '运维中心', '数据治理', '智能问数', '管理中心'])

    const groupTitles = wrapper.findAll('.module-menu .el-menu-item-group__title').map(n => n.text().trim())
    expect(groupTitles).toEqual(['空间设置', '平台设置'])
    const leafLabels = wrapper.findAll('.module-menu .el-menu-item').map(n => n.text().trim())
    expect(leafLabels).toEqual(['成员', '数据源', '告警规则', '操作审计', '空间', '计算源', '数据备份', '账号管理', '调度引擎', 'MinIO', '回收站设置', '智能助手', '告警通道', '操作审计'])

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

  it('顶栏空间切换器：空间页面单空间，汇总页带「全部空间」，空间设置只列可管理空间，全局页隐藏', async () => {
    const { wrapper, router, spaces } = await mountLayout({
      role: 'admin',
      spaceItems: [{ id: 1, name: '研发', role: 'ADMIN' }, { id: 2, name: '财务', role: 'VIEWER' }],
      initialPath: '/datastudio?spaceId=1'
    })
    const switcher = () => wrapper.find('[data-testid="space-switcher"]')
    const optionValues = () => wrapper.vm.switcherOptions.map(o => o.value)
    expect(switcher().exists()).toBe(true)
    expect(optionValues()).toEqual(['1', '2'])

    for (const path of ['/integration?spaceId=1', '/workflows?spaceId=1', '/workflows/5?spaceId=1', '/tasks?spaceId=1', '/tables/9?spaceId=1', '/lineage?spaceId=1', '/inspection?spaceId=1']) {
      await router.push(path)
      await flushPromises()
      expect(switcher().exists(), path).toBe(true)
      expect(optionValues(), path).not.toContain('all')
    }

    for (const path of ['/search', '/catalog', '/notifications', '/me/pending', '/ops-overview', '/runs']) {
      await router.push(path)
      await flushPromises()
      expect(switcher().exists(), path).toBe(true)
      expect(optionValues()[0], path).toBe('all')
    }
    // 平台管理员在消息中心多一个「平台级消息」
    await router.push('/notifications')
    await flushPromises()
    expect(optionValues()).toEqual(['all', '1', '2', 'platform'])

    for (const path of ['/home', '/intelligent-query', '/settings?tab=members', '/settings?tab=compute', '/data-overview', '/domains', '/metadata-sync']) {
      await router.push(path)
      await flushPromises()
      expect(switcher().exists(), path).toBe(false)
    }

    // 空间设置页发布可管理空间后显示，只列这些空间
    await router.push('/settings?tab=datasource')
    spaces.adminSpaces = [{ id: 1, name: '研发' }, { id: 7, name: '外部空间' }]
    spaces.adminSelected = 1
    await flushPromises()
    expect(switcher().exists()).toBe(true)
    expect(wrapper.vm.switcherOptions).toEqual([{ value: '1', label: '研发' }, { value: '7', label: '外部空间' }])
    wrapper.vm.handleSpaceSwitch('7')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ tab: 'datasource', spaceId: '7' })

    await router.push('/datastudio?spaceId=1')
    await flushPromises()
    wrapper.vm.goManageSpaces()
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/settings')
    expect(router.currentRoute.value.query.tab).toBe('spaces')
  })

  it('汇总页切换空间改写各自的查询参数，并清掉只属于某个空间的筛选', async () => {
    const { wrapper, router } = await mountLayout({
      role: 'user',
      spaceItems: [{ id: 1, name: '研发', role: 'DEVELOPER' }, { id: 2, name: '财务', role: 'VIEWER' }],
      initialPath: '/runs?scope=current&spaceId=1&workflowId=9&status=failed&page=3'
    })
    expect(wrapper.vm.switcherValue).toBe('1')
    wrapper.vm.handleSpaceSwitch('all')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ scope: 'all', status: 'failed' })
    expect(wrapper.vm.switcherValue).toBe('all')

    await router.push('/ops-overview')
    await flushPromises()
    expect(wrapper.vm.switcherValue).toBe('all') // 汇总页默认全部空间（与原型一致）
    await router.push('/ops-overview?scope=current')
    await flushPromises()
    expect(wrapper.vm.switcherValue).toBe('1') // 旧链接 scope=current 仍指当前空间

    await router.push('/catalog?q=订单&spaceId=1&sourceId=3')
    await flushPromises()
    wrapper.vm.handleSpaceSwitch('2')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ q: '订单', spaceId: '2' })

    await router.push('/search?q=订单&type=table&scope=all&layer=DWD')
    await flushPromises()
    expect(wrapper.vm.switcherValue).toBe('all')
    wrapper.vm.handleSpaceSwitch('2')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ q: '订单', type: 'table', scope: 'space', spaceId: '2' })

    await router.push('/me/pending?spaceId=2')
    await flushPromises()
    wrapper.vm.handleSpaceSwitch('all')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({})
  })
  it('顶栏选择器的边界：带尾斜杠的路径、仅有平台级消息、设置页回退到成员、目录保留浏览维度', async () => {
    const { wrapper, router, spaces } = await mountLayout({ role: 'admin', spaceItems: [], initialPath: '/notifications?spaceId=platform' })
    const switcher = () => wrapper.find('[data-testid="space-switcher"]')
    // 没加入任何空间的平台管理员仍可在全部空间与平台级消息之间切换
    expect(switcher().exists()).toBe(true)
    expect(wrapper.vm.switcherOptions.map(o => o.value)).toEqual(['all', 'platform'])
    expect(wrapper.vm.switcherValue).toBe('platform')

    spaces.items = [{ id: 1, name: '研发', role: 'ADMIN' }, { id: 2, name: '财务', role: 'VIEWER' }]
    await router.push('/runs/?scope=current&spaceId=1')
    await flushPromises()
    expect(switcher().exists()).toBe(true)
    expect(wrapper.vm.switcherValue).toBe('1')

    // 设置页把不能打开的页签回退到成员时，仍按它发布的可管理空间显示
    await router.push('/settings/?tab=compute')
    spaces.adminSpaces = [{ id: 1, name: '研发' }]
    spaces.adminSelected = 1
    await flushPromises()
    expect(switcher().exists()).toBe(true)
    spaces.adminSpaces = null

    await router.push('/catalog?spaceId=1&dim=domain&businessDomain=Sales&sort=hot_desc&favoriteOnly=1&page=3')
    await flushPromises()
    wrapper.vm.handleSpaceSwitch('2')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ dim: 'domain', sort: 'hot_desc', favoriteOnly: '1', spaceId: '2' })
  })
})
