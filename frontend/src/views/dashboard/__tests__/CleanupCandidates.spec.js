import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'

const getCleanupCandidates = vi.hoisted(() => vi.fn())
vi.mock('@/api/overview', () => ({ getCleanupCandidates }))
import CleanupCandidates from '../CleanupCandidates.vue'

async function mountIt() {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/:p(.*)*', component: { template: '<div />' } }] })
  const wrapper = mount(CleanupCandidates, { global: { plugins: [router, ElementPlus] } })
  await flushPromises()
  return wrapper
}

describe('CleanupCandidates', () => {
  it('孤立表和已废弃仍有下游两个页签；别的空间的读者只显示数量', async () => {
    getCleanupCandidates.mockResolvedValue({
      orphans: [{ tableId: '1', spaceId: '11', dbName: 'dw', tableName: 'tmp_order_fix_1108', layer: 'TMP', storageSize: 18.4 * 1024 ** 3, lastAccessTime: '2026-11-08T10:00:00' }],
      deprecated: [{ tableId: '5', spaceId: '11', dbName: 'dw', tableName: 'dwd_trade_order_old', deprecatedAt: '2026-10-12T09:00:00',
        readers: [{ taskId: '70', taskName: 'ads_refund_report_load', workflowName: 'wf_refund', spaceId: '11' }], otherSpaceReaders: 2 }],
      orphanNote: null
    })
    const wrapper = await mountIt()
    expect(wrapper.get('[data-testid="cleanup-tab-orphans"]').text()).toBe('孤立表 1')
    expect(wrapper.get('[data-testid="cleanup-tab-deprecated"]').text()).toBe('已废弃仍有下游 1')
    const orphanText = wrapper.get('[data-testid="orphan-table"]').text()
    expect(orphanText).toContain('dw.tmp_order_fix_1108')
    expect(orphanText).toContain('18.4 GB')
    expect(orphanText).toContain('2026-11-08')
    expect(orphanText).toContain('无上下游血缘、无产出任务、90 天无访问')
    expect(wrapper.find('a[href="/tables/1?spaceId=11"]').exists()).toBe(true)

    await wrapper.get('[data-testid="cleanup-tab-deprecated"]').trigger('click')
    const depText = wrapper.get('[data-testid="deprecated-table"]').text()
    expect(depText).toContain('ads_refund_report_load（wf_refund）、其他空间 2 个任务')
    expect(depText).toContain('2026-10-12')
  })

  it('访问统计不够 90 天时说明原因', async () => {
    getCleanupCandidates.mockResolvedValue({ orphans: [], deprecated: [], orphanNote: '访问统计覆盖不足 90 天' })
    const wrapper = await mountIt()
    expect(wrapper.text()).toContain('访问统计覆盖不足 90 天')
  })
})
