import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'

const listObjectsMock = vi.hoisted(() => vi.fn())
const setFavoriteMock = vi.hoisted(() => vi.fn())
const listPendingMock = vi.hoisted(() => vi.fn())
const getPlatformStatusMock = vi.hoisted(() => vi.fn())

vi.mock('@/demo/runtime', () => ({ isDemoMode: false }))
vi.mock('@/api/personalObjects', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    personalObjectsApi: {
      ...actual.personalObjectsApi,
      list: listObjectsMock,
      setFavorite: setFavoriteMock
    }
  }
})
vi.mock('@/api/notifications', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    notificationsApi: {
      ...actual.notificationsApi,
      listPending: listPendingMock
    }
  }
})
vi.mock('@/api/overview', () => ({
  getPlatformStatus: getPlatformStatusMock
}))

import HomeView from '../HomeView.vue'
import { emitFavoriteChanged } from '@/api/personalObjects'

const dummy = { template: '<div />' }
const mounted = []

async function mountHome({ user = { userId: '10', username: 'alice', nickname: 'Alice', role: 'user' }, spaceItems = [], spacesFailed = false } = {}) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  auth.initialized = true
  auth.currentUser = user
  const spaces = useSpaceStore()
  spaces.items = spaceItems
  spaces.loaded = true
  spaces.failed = spacesFailed
  vi.spyOn(spaces, 'refresh').mockImplementation(async () => {
    spaces.failed = false
    spaces.loaded = true
    return true
  })

  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      '/home', '/catalog', '/datastudio', '/workflows', '/workflows/:id',
      '/tables/:id', '/tasks', '/runs', '/me/pending', '/settings',
      '/metadata-sync', '/my-access', '/search'
    ].map((path) => ({ path, component: dummy }))
  })
  await router.push('/home')

  const wrapper = mount(HomeView, {
    global: {
      plugins: [pinia, router],
      stubs: {
        GlobalSearch: { template: '<div class="global-search-stub" />', methods: { focus: vi.fn() } },
        ElDialog: {
          props: ['modelValue', 'title'],
          template: '<div v-if="modelValue" class="el-dialog-stub"><h4>{{ title }}</h4><slot /></div>'
        }
      }
    }
  })
  mounted.push(wrapper)
  await flushPromises()
  return { wrapper, router, auth, spaces }
}

beforeEach(() => {
  localStorage.clear()
  listObjectsMock.mockReset().mockResolvedValue([])
  setFavoriteMock.mockReset().mockResolvedValue({ favorite: false })
  listPendingMock.mockReset().mockResolvedValue({ items: [], total: 0, bySpace: {} })
  getPlatformStatusMock.mockReset().mockResolvedValue({
    asOf: '2026-12-17T10:00:00',
    compute: { state: 'OK', asOf: '2026-12-17T09:30:00', totalCount: 2, okCount: 2, failedCount: 0, untestedCount: 0 },
    metadata: { state: 'FAILED', asOf: '2026-12-17T09:40:00', totalCount: 2, okCount: 1, failedCount: 1, untestedCount: 0 },
    scheduler: { state: 'UNTESTED', asOf: null, totalCount: 1, okCount: 0, failedCount: 0, untestedCount: 1 },
    backup: { state: 'FAILED', asOf: '2026-12-17T03:00:00', configuredCount: 2, enabledCount: 2, primaryClusterId: '1', usedBytes: 1680 * 1024 ** 3, capBytes: 2000 * 1024 ** 3, failedCount: 1 }
  })
})

afterEach(() => {
  mounted.splice(0).forEach((w) => w.unmount())
  setActivePinia(undefined)
})

describe('HomeView', () => {
  it('shows only the contact-admin box (no greeting, no search) when user has 0 spaces (A8)', async () => {
    const { wrapper } = await mountHome({ spaceItems: [] })
    expect(wrapper.text()).not.toContain('你好，Alice')
    expect(wrapper.find('.global-search-stub').exists()).toBe(false)
    expect(wrapper.get('[data-testid="no-spaces-empty"]').text()).toContain('你还没有加入任何空间，请联系空间管理员')
    expect(wrapper.find('[data-testid="quick-new-query"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="quick-create-workflow"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="pending-section"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="platform-section"]').exists()).toBe(false)
    expect(getPlatformStatusMock).not.toHaveBeenCalled()
  })

  it('没加入任何空间的平台管理员也看到备份失败和容量待处理（失败红点、容量橙点）', async () => {
    listPendingMock.mockResolvedValue({ total: 2, bySpace: {}, items: [
      { key: 'BACKUP:run:70:platform', category: 'BACKUP', ref: { type: 'BACKUP_RUN', id: '70', spaceId: null }, title: '数据备份失败：sales_dw', summary: 'UPLOAD_FAILED', openedAt: '2026-12-23T02:48:00' },
      { key: 'BACKUP:capacity', category: 'BACKUP', ref: { type: 'BACKUP_CAPACITY', id: '1', spaceId: null }, title: '数据备份空间已用 84%', summary: '超过 80% 预警线', openedAt: '2026-12-23T03:00:00' }
    ] })
    const { wrapper } = await mountHome({ user: { userId: '1', username: 'admin', nickname: '管理员', role: 'admin' }, spaceItems: [] })
    expect(wrapper.find('[data-testid="no-spaces-empty"]').exists()).toBe(true)
    const items = wrapper.findAll('[data-testid="pending-item"]')
    expect(items.map(i => i.text())).toEqual([expect.stringContaining('数据备份失败：sales_dw'), expect.stringContaining('数据备份空间已用 84%')])
    expect(items[0].find('.todo-dot').classes()).toContain('high')
    expect(items[1].find('.todo-dot').classes()).toContain('medium')
  })

  it('distinguishes spaces load failure from 0 spaces and allows retry', async () => {
    const { wrapper, spaces } = await mountHome({ spaceItems: [], spacesFailed: true })
    expect(wrapper.find('[data-testid="spaces-error"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="no-spaces-empty"]').exists()).toBe(false)
    await wrapper.get('[data-testid="spaces-error"] button').trigger('click')
    await flushPromises()
    expect(spaces.refresh).toHaveBeenCalledTimes(1)
  })

  it('shows platform status cards for platform admin with 0 spaces and navigates to all four targets (A7)', async () => {
    const { wrapper, router } = await mountHome({
      user: { userId: '1', username: 'admin', nickname: '管理员', role: 'admin' },
      spaceItems: []
    })
    expect(wrapper.find('[data-testid="no-spaces-empty"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="platform-section"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="platform-card-compute"]').text()).toContain('正常 2/2')
    expect(wrapper.get('[data-testid="platform-card-metadata"]').text()).toContain('1 项异常')
    expect(wrapper.get('[data-testid="platform-card-scheduler"]').text()).toContain('未测试')
    // 与原型 01 一致：失败库数 + 已用占比，描述里有最近成功时间和用量/上限
    expect(wrapper.get('[data-testid="platform-card-backup"]').text()).toContain('1 项失败 · 已用 84%')
    expect(wrapper.get('[data-testid="platform-card-backup"]').text()).toContain('已用 1,680/2,000 GB（84%）')
    expect(wrapper.get('[data-testid="platform-card-backup"]').text()).toContain('最近成功')

    await wrapper.get('[data-testid="platform-card-compute"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/settings?tab=compute')

    await wrapper.get('[data-testid="platform-card-metadata"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/metadata-sync')

    await wrapper.get('[data-testid="platform-card-scheduler"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/settings?tab=dolphin')

    await wrapper.get('[data-testid="platform-card-backup"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/settings?tab=backup')
  })

  it('renders recent & favorites side by side, syncs unfavorite immediately, and hides pending/workflow-create for VIEWER (A4/A5)', async () => {
    listObjectsMock.mockImplementation(async (kind) => {
      if (kind === 'recent') {
        return [{ ref: { type: 'QUERY_HISTORY', id: '9', spaceId: '1' }, name: 'dw · 10:00', spaceName: '研发', time: '2026-12-17T10:00:00', sub: '查询历史' }]
      }
      return [{ ref: { type: 'TABLE', id: '42', spaceId: '1' }, name: 'orders', db: 'dw', spaceName: '研发', time: '2026-12-17T09:00:00', favorite: true }]
    })
    const { wrapper, router } = await mountHome({
      spaceItems: [{ id: 1, name: '研发', role: 'VIEWER' }]
    })

    expect(wrapper.findAll('[data-testid="recent-item"]')).toHaveLength(1)
    expect(wrapper.findAll('[data-testid="favorite-item"]')).toHaveLength(1)
    expect(wrapper.find('[data-testid="quick-create-workflow"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="pending-section"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="space-settings-btn"]').exists()).toBe(false)

    // 点击最近查询跳到 Studio 带 historyId
    await wrapper.get('[data-testid="recent-item"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/datastudio?spaceId=1&historyId=9')

    // 外部取消收藏后立即从我的收藏消失，最近访问保留
    emitFavoriteChanged({ ref: { type: 'TABLE', id: '42', spaceId: '1' }, favorite: false })
    await flushPromises()
    expect(wrapper.findAll('[data-testid="favorite-item"]')).toHaveLength(0)
    expect(wrapper.findAll('[data-testid="recent-item"]')).toHaveLength(1)
  })

  it('shows pending items, per-space counts, admin-only space settings, and space picker for quick workflow creation', async () => {
    listPendingMock.mockResolvedValue({
      items: [
        {
          key: 'RUN_FAILED:100',
          category: 'RUN_FAILED',
          ref: { type: 'RUN', id: '100', spaceId: '2' },
          spaceName: '研发',
          title: '工作流「订单日批」运行失败',
          summary: '实例 #55 · 当前状态：failed',
          openedAt: '2026-12-17T08:00:00',
          actionLabel: '去处理'
        }
      ],
      total: 6,
      bySpace: { '2': 2 }
    })

    const { wrapper, router, spaces } = await mountHome({
      spaceItems: [
        { id: 1, name: '只读空间', role: 'VIEWER' },
        { id: 2, name: '研发', role: 'DEVELOPER' },
        { id: 3, name: '财务', role: 'ADMIN' }
      ]
    })
    spaces.remember('1') // 当前空间是 VIEWER
    await flushPromises()

    expect(wrapper.find('[data-testid="pending-section"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="pending-view-all"]').text()).toContain('查看全部 (6)')
    const cards = wrapper.findAll('[data-testid="space-card"]')
    expect(cards).toHaveLength(3)
    expect(cards[1].text()).toContain('2 项未解决异常')
    expect(cards[1].find('[data-testid="space-settings-btn"]').exists()).toBe(false)
    expect(cards[2].find('[data-testid="space-settings-btn"]').exists()).toBe(true)

    // 点击「创建工作流」时当前空间是 VIEWER 且有 2 个有资格空间 -> 弹出选择器仅列研发/财务
    await wrapper.get('[data-testid="quick-create-workflow"]').trigger('click')
    await flushPromises()
    const options = wrapper.findAll('[data-testid="space-picker-option"]')
    expect(options.map((o) => o.text())).toEqual(['研发开发', '财务空间管理员'])
    await options[1].trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/workflows?spaceId=3&createWorkflow=1')

    // 点击待处理项进入运行记录定位
    await wrapper.get('[data-testid="pending-item"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/runs?scope=current&spaceId=2&runId=100')
  })

  it('shows error state with retry instead of fake zeros when pending or platform requests fail, and resets on user switch', async () => {
    listPendingMock.mockRejectedValueOnce(new Error('network'))
    getPlatformStatusMock.mockRejectedValueOnce(new Error('network'))
    const { wrapper, auth } = await mountHome({
      user: { userId: '1', username: 'admin', nickname: 'Admin', role: 'admin' },
      spaceItems: [{ id: 1, name: '研发', role: 'ADMIN' }]
    })
    expect(wrapper.find('[data-testid="pending-error"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="platform-error"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="space-card"]').text()).toContain('待处理状态加载失败')

    // 切用户清空旧状态并重新拉取
    listPendingMock.mockResolvedValue({ items: [], total: 0, bySpace: {} })
    auth.currentUser = { userId: '2', username: 'bob', nickname: 'Bob', role: 'user' }
    await flushPromises()
    expect(wrapper.text()).toContain('你好，Bob')
    expect(wrapper.find('[data-testid="platform-section"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="pending-error"]').exists()).toBe(false)
  })
})
