import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus, { ElMessageBox } from 'element-plus'

vi.mock('@/api/table', () => ({ tableApi: { retentionDays: vi.fn(), listPendingDeletion: vi.fn(), restore: vi.fn(), purgeNow: vi.fn() } }))
import { tableApi } from '@/api/table'
import { useSpaceStore } from '@/stores/spaces'
import RecycleBin from '../RecycleBin.vue'

const row = { id: 6, clusterId: 2, dbName: 'sales', tableName: 'orders_deprecated_20261217010101', originTableName: 'orders', tableComment: '订单', deprecatedAt: '2026-12-17T01:01:01', remainingDays: 30 }

async function mountAs(role) {
  const pinia = createPinia(); setActivePinia(pinia)
  const spaces = useSpaceStore()
  spaces.items = [{ id: 2, name: '销售分析', role }]
  spaces.lastId = '2'
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/recycle-bin', component: RecycleBin }] })
  await router.push('/recycle-bin?spaceId=2')
  const wrapper = mount({ template: '<router-view />' }, { global: { plugins: [router, pinia, ElementPlus] } })
  await flushPromises()
  return wrapper
}

beforeEach(() => {
  vi.resetAllMocks()
  tableApi.retentionDays.mockResolvedValue(7)
  tableApi.listPendingDeletion.mockResolvedValue([row])
  tableApi.restore.mockResolvedValue({})
})

describe('回收站', () => {
  it('lists deleted tables of the current space with the original name and remaining days', async () => {
    const wrapper = await mountAs('ADMIN')
    const text = wrapper.find('[data-testid="recycle-table"]').text()
    expect(wrapper.text()).toContain('保留 7 天')
    expect(text).toContain('sales.orders')
    expect(text).toContain('30 天')
  })

  it('space admins restore; others only see the list', async () => {
    const admin = await mountAs('ADMIN')
    expect(admin.findAll('button').some(b => b.text() === '恢复')).toBe(true)
    await admin.findComponent(RecycleBin).vm.restore(row)
    await flushPromises()
    expect(tableApi.restore).toHaveBeenCalledWith(6, 2)
    const viewer = await mountAs('DEVELOPER')
    expect(viewer.findAll('button').some(b => b.text() === '恢复')).toBe(false)
    expect(viewer.text()).toContain('仅空间管理员可操作')
  })

  it('asks for a new name only on conflict, with no retry after cancellation', async () => {
    const wrapper = await mountAs('ADMIN')
    const prompt = vi.spyOn(ElMessageBox, 'prompt')
    const restore = () => wrapper.findComponent(RecycleBin).vm.restore(row)
    const conflict = { response: { data: { code: 409 } } }
    tableApi.restore.mockRejectedValueOnce(new Error('权限不足'))
    await restore()
    expect(prompt).not.toHaveBeenCalled()
    tableApi.restore.mockRejectedValueOnce(conflict)
    prompt.mockRejectedValueOnce('cancel')
    await restore()
    expect(tableApi.restore).toHaveBeenCalledTimes(2)
    tableApi.restore.mockRejectedValueOnce(conflict)
    prompt.mockResolvedValueOnce({ value: ' orders_copy ' })
    await restore()
    expect(tableApi.restore).toHaveBeenLastCalledWith(6, 2, 'orders_copy')
    prompt.mockRestore()
    wrapper.unmount()
  })

  it('shows a load failure distinctly from an empty bin', async () => {
    tableApi.listPendingDeletion.mockRejectedValue(new Error('boom'))
    const wrapper = await mountAs('ADMIN')
    expect(wrapper.text()).toContain('回收站加载失败')
  })
})
