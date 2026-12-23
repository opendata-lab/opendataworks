import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { useSpaceStore } from '@/stores/spaces'

const api = vi.hoisted(() => ({
  summary: vi.fn(), listRuns: vi.fn(), getRunDetail: vi.fn(), tableStatus: vi.fn()
}))
vi.mock('@/api/dataBackup', () => ({ spaceBackupApi: api, dataBackupApi: {} }))
import BackupRecords from '../BackupRecords.vue'

const run = {
  id: 70, dbName: 'sales_dw', runType: 'DELTA', status: 'FAILED', errorMessage: 'UPLOAD_FAILED: MinIO 不可达',
  startedAt: '2026-12-23T02:48:00', tableCount: 3, partitionCount: 14, actualBytes: 0, emptyRun: false, canRetry: false
}

async function mountAt(path, role) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const spaces = useSpaceStore()
  spaces.items = [{ id: 1, name: '销售', role }]
  spaces.loaded = true
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/backup', component: BackupRecords }] })
  await router.push(path)
  const wrapper = mount(BackupRecords, { global: { plugins: [pinia, router] } })
  await flushPromises()
  return wrapper
}

describe('BackupRecords', () => {
  beforeEach(() => {
    Object.values(api).forEach(fn => fn.mockReset())
    api.summary.mockResolvedValue({ configured: true, capBytes: 2000 * 1024 ** 3, usedBytes: 1680 * 1024 ** 3, usagePct: 84,
      overWarning: true, fullWeekday: 7, fullTime: '01:00', retentionWeeks: 2 })
    api.listRuns.mockResolvedValue({ records: [run], total: 1 })
    api.getRunDetail.mockResolvedValue({ run, items: [{ tableName: 'orders', itemKind: 'PARTITIONS', includedBytes: 0, status: 'FAILED',
      partitions: [{ name: 'p20261222', included: true }] }] })
  })

  it('空间管理员看到用量、周期和本空间的备份记录，从消息进来时只看失败，没有重试', async () => {
    const wrapper = await mountAt('/backup?spaceId=1&status=FAILED', 'ADMIN')
    expect(api.summary).toHaveBeenCalledWith('1')
    expect(api.listRuns).toHaveBeenCalledWith('1', { status: 'FAILED', keyword: undefined, page: 1, size: 10 })
    const text = wrapper.get('[data-testid="backup-summary"]').text()
    expect(text).toContain('备份空间已用 84%（1,680 / 2,000 GB）')
    expect(text).toContain('超过 80%')
    expect(text).toContain('全量周期 每周日 01:00')
    expect(text).toContain('保留期 2 周')
    expect(wrapper.text()).toContain('UPLOAD_FAILED: MinIO 不可达')
    expect(wrapper.text()).not.toContain('重试')

    await wrapper.get('[data-testid="expand-70"]').trigger('click')
    await flushPromises()
    expect(api.getRunDetail).toHaveBeenCalledWith('1', 70)
    expect(wrapper.text()).toContain('sales_dw.orders')
  })

  it('开发看不到记录，也不请求接口', async () => {
    const wrapper = await mountAt('/backup?spaceId=1', 'DEVELOPER')
    expect(wrapper.find('[data-testid="backup-forbidden"]').exists()).toBe(true)
    expect(api.summary).not.toHaveBeenCalled()
    expect(api.listRuns).not.toHaveBeenCalled()
  })
})
