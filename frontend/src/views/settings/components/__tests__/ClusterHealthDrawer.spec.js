import { flushPromises, mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'

const api = vi.hoisted(() => ({ health: vi.fn(), saveHealthThresholds: vi.fn(), healthThresholds: vi.fn() }))
vi.mock('@/api/doris', () => ({ computeSourceApi: api }))
import ClusterHealthDrawer from '../ClusterHealthDrawer.vue'

const TB = 1024 ** 4
const health = (thresholds = { maxTabletGb: 10, smallPartitionGb: 1, largeUnpartitionedTableGb: 200, slowQuerySeconds: 60 }) => ({
  checkedAt: '2026-12-23T10:42:05', clusterName: 'doris-prod', thresholds,
  nodes: { items: [
    { host: '10.0.8.21', alive: true, maxDiskUsedPct: 71.02, availBytes: 1.16 * TB, totalBytes: 4 * TB, tabletNum: 18204 },
    { host: '10.0.8.22', alive: false, maxDiskUsedPct: 58, availBytes: 1.68 * TB, totalBytes: 4 * TB, tabletNum: 17990 }
  ], error: null },
  slowQueries: { items: [{ startedAt: '2026-12-23T08:12:00', user: 'bi_reader', database: 'ads', durationMs: 184000, scanRows: 210000000, statement: 'SELECT 1' }], error: null },
  tabletIssues: { items: [{ target: '库 dw', problem: '2 个 tablet 副本不健康', suggestion: '查 ADMIN SHOW REPLICA STATUS' }], error: null },
  unpartitioned: { items: [], error: '未分区大表读取失败：超时' }
})

describe('ClusterHealthDrawer', () => {
  it('显示节点（内存不可用）、慢查询、异常和分块的失败原因；改阈值后重新查询', async () => {
    api.health.mockResolvedValue(health())
    api.saveHealthThresholds.mockResolvedValue({})
    // 已保存的 tablet 阈值是 20 GB：打开设置时以服务端为准
    api.healthThresholds.mockResolvedValue({ maxTabletGb: 20, smallPartitionGb: 1, largeUnpartitionedTableGb: 200, slowQuerySeconds: 60 })
    const wrapper = mount(ClusterHealthDrawer, {
      props: { modelValue: true, source: { id: 2, clusterName: 'doris-prod' } },
      global: { plugins: [ElementPlus] },
      attachTo: document.body
    })
    await flushPromises()
    const text = document.body.textContent
    expect(api.health).toHaveBeenCalledWith(2)
    expect(text).toContain('集群健康 · doris-prod')
    expect(text).toContain('1 / 2')
    expect(text).toContain('71%')
    const nodes = document.querySelector('[data-testid="health-nodes"]').textContent
    expect(nodes).toContain('1.16 TB / 4.00 TB')
    expect(nodes).toContain('不可用')
    expect(nodes).toContain('离线')
    expect(text).toContain('3 分 4 秒')
    expect(text).toContain('2 个 tablet 副本不健康')
    expect(text).toContain('未分区大表读取失败：超时')

    await wrapper.vm.openThresholds()
    await flushPromises()
    expect(api.healthThresholds).toHaveBeenCalled()
    wrapper.vm.form.slowQuerySeconds = 30
    await wrapper.vm.saveThresholds()
    await flushPromises()
    expect(api.saveHealthThresholds).toHaveBeenCalledWith({ maxTabletGb: 20, smallPartitionGb: 1, largeUnpartitionedTableGb: 200, slowQuerySeconds: 30 })
    expect(api.health).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })
})
