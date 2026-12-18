import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus from 'element-plus'

const collection = vi.fn()
const collect = vi.fn()
vi.mock('@/api/doris', () => ({
  spaceDatasourceApi: spaceId => ({ collection: () => collection(spaceId), collect: id => collect(spaceId, id) }),
  computeSourceApi: { list: vi.fn(), spaceDatasources: vi.fn() }
}))
vi.mock('@/api/table', () => ({ tableApi: {} }))
import { computeSourceApi } from '@/api/doris'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import MetadataSync from '../MetadataSync.vue'

async function mountAs({ admin, spaces }) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  auth.initialized = true
  auth.currentUser = { userId: '5', username: 'li', role: admin ? 'admin' : 'user' }
  useSpaceStore().items = spaces
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/metadata-sync', component: MetadataSync }] })
  await router.push('/metadata-sync')
  const wrapper = mount({ template: '<router-view />' }, { global: { plugins: [router, pinia, ElementPlus] } })
  await flushPromises()
  return wrapper
}

beforeEach(() => {
  vi.resetAllMocks()
  collection.mockImplementation(async spaceId => spaceId === 1
    ? [{ id: 11, spaceId: 1, spaceName: '销售分析', name: 'crm_mysql', sourceType: 'MYSQL', feHost: '10.0.3.21', fePort: 3306, autoSync: 1, syncCron: '0 0 2 * * ?', lastSync: { status: 'SUCCESS', finishedAt: '2026-12-17T02:00:05' } }]
    : [])
})

describe('元数据采集 · 空间管理员', () => {
  it('只看到自己管理空间的 MySQL/PG 数据源，不显示计算源，可立即采集', async () => {
    const wrapper = await mountAs({ admin: false, spaces: [{ id: 1, name: '销售分析', role: 'ADMIN' }, { id: 2, name: '财务', role: 'VIEWER' }] })
    expect(collection).toHaveBeenCalledWith(1)
    expect(collection).not.toHaveBeenCalledWith(2)
    expect(computeSourceApi.list).not.toHaveBeenCalled()
    expect(computeSourceApi.spaceDatasources).not.toHaveBeenCalled()
    expect(wrapper.find('.collection-source-table').exists()).toBe(false)
    expect(wrapper.find('.space-source-section').classes()).toContain('space-source-section--solo')
    const table = wrapper.find('[data-testid="space-source-table"]')
    expect(table.text()).toContain('crm_mysql')
    expect(table.text()).toContain('销售分析')
    expect(table.text()).toContain('采集成功')
    await table.findAll('button').find(b => b.text() === '立即采集').trigger('click')
    await flushPromises()
    expect(collect).toHaveBeenCalledWith(1, 11)
  })

  it('同一端点在两个空间分别显示自己的最近结果', async () => {
    const [source] = await collection(1)
    computeSourceApi.list.mockResolvedValue([])
    computeSourceApi.spaceDatasources.mockResolvedValue([source, {
      ...source, id: 12, spaceId: 2, spaceName: '财务', lastSync: { status: 'FAILED', errorSummary: '读取失败' }
    }])
    const wrapper = await mountAs({ admin: true, spaces: [] })
    const rows = wrapper.findAll('[data-testid="space-source-table"] tbody tr')
    expect(rows[0].text()).toMatch(/销售分析.*采集成功/)
    expect(rows[0].text()).not.toContain('读取失败')
    expect(rows[1].text()).toMatch(/财务.*采集失败.*读取失败/)
    wrapper.unmount()
  })

  it('普通成员没有访问权限', async () => {
    const wrapper = await mountAs({ admin: false, spaces: [{ id: 2, name: '财务', role: 'VIEWER' }] })
    expect(wrapper.text()).toContain('没有元数据采集的访问权限')
    expect(collection).not.toHaveBeenCalled()
  })

  it('平台管理员看到计算源和全部空间数据源', async () => {
    computeSourceApi.list.mockResolvedValue([])
    computeSourceApi.spaceDatasources.mockResolvedValue([{ id: 12, spaceId: 3, spaceName: '运营', name: 'ops_pg', sourceType: 'POSTGRESQL', feHost: 'pg', fePort: 5432, autoSync: 1, syncCron: '0 0 2 * * ?', lastSync: null }])
    const wrapper = await mountAs({ admin: true, spaces: [] })
    expect(computeSourceApi.list).toHaveBeenCalled()
    expect(wrapper.find('.collection-source-table').exists()).toBe(true)
    expect(wrapper.find('[data-testid="space-source-table"]').text()).toContain('运营')
  })
})
