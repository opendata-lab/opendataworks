import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

const getDataOverview = vi.hoisted(() => vi.fn())
vi.mock('@/api/overview', () => ({ getDataOverview }))

import DataOverview from '../DataOverview.vue'

const sampleOverview = (overrides = {}) => ({
  asOf: '2026-12-17T10:00:00',
  assetAsOfNote: '截至本次查询',
  sourceCount: 2,
  totalTables: 15,
  totalDomains: 4,
  layerDistribution: [
    { name: 'ODS', count: 6 },
    { name: 'DWD', count: 5 },
    { name: '未分层', count: 4 }
  ],
  businessDomainDistribution: [
    { name: '交易', count: 9 },
    { name: '未归类', count: 6 }
  ],
  hotWindowDays: 30,
  coldWindowDays: 90,
  hotTables: [
    { tableId: '1', spaceId: '10', dbName: 'dw', tableName: 'orders', accessCount: 120, lastAccessTime: '2026-12-17T09:00:00' }
  ],
  longUnusedTables: [
    { tableId: '2', spaceId: '10', dbName: 'dw', tableName: 'legacy', lastAccessTime: '2026-08-01T00:00:00', daysSinceLastAccess: 138 }
  ],
  dorisAuditEnabled: true,
  tableAccessSyncStatus: 'READY',
  tableAccessCoverageComplete: true,
  tableAccessLastSyncedAt: '2026-12-17T08:00:00',
  tableAccessNote: null,
  storage: {
    totalBytes: 5 * 1024 * 1024 * 1024,
    totalRows: 123456,
    topTables: [{ tableId: '1', spaceId: '10', dbName: 'dw', tableName: 'orders', layer: 'ODS', storageSize: 2 * 1024 * 1024 * 1024, rowCount: 50000 }],
    asOf: '2026-12-17T10:00:00'
  },
  storageTrend: {
    windowDays: 30,
    points: [
      { date: '2026-12-15', totalBytes: 4 * 1024 * 1024 * 1024 },
      { date: '2026-12-17', totalBytes: 5 * 1024 * 1024 * 1024 }
    ],
    asOf: '2026-12-17T10:00:00'
  },
  completeness: {
    totalTables: 15,
    withCommentCount: 12, withCommentRate: 80,
    withOwnerCount: 9, withOwnerRate: 60,
    withLayerCount: 11, withLayerRate: 73.33,
    leastCompleteTables: [{ tableId: '3', spaceId: '10', dbName: 'dw', tableName: 'raw_events', missingFields: ['表说明', '负责人', '分层'] }],
    asOf: '2026-12-17T10:00:00'
  },
  ...overrides
})

const mountPage = async () => {
  const wrapper = mount(DataOverview, {
    global: {
      stubs: { RouterLink: { props: ['to'], template: '<a :data-to="JSON.stringify(to)"><slot /></a>' } }
    }
  })
  await flushPromises()
  return wrapper
}

describe('DataOverview', () => {
  beforeEach(() => {
    getDataOverview.mockReset().mockResolvedValue(sampleOverview())
  })

  it('renders visible asset KPIs, distributions, storage, trend, completeness, hot/cold tables without filters or refresh button', async () => {
    const wrapper = await mountPage()
    expect(wrapper.get('[data-testid="kpi-sources"]').text()).toContain('2')
    expect(wrapper.get('[data-testid="kpi-tables"]').text()).toContain('15')
    expect(wrapper.get('[data-testid="kpi-domains"]').text()).toContain('4')
    expect(wrapper.get('[data-testid="storage-section"]').text()).toContain('5.0 GB')
    expect(wrapper.get('[data-testid="storage-trend-section"] svg').exists()).toBe(true)
    expect(wrapper.get('[data-testid="completeness-section"]').text()).toContain('80%')
    expect(wrapper.get('[data-testid="completeness-section"]').text()).toContain('dw.raw_events')
    expect(wrapper.get('[data-testid="hot-tables-ranking"]').text()).toContain('dw.orders')
    expect(wrapper.get('[data-testid="cold-tables-ranking"]').text()).toContain('dw.legacy')
    expect(wrapper.text()).not.toContain('刷新')
    wrapper.unmount()
  })

  it('hides cold table conclusions when audit coverage is incomplete', async () => {
    getDataOverview.mockResolvedValue(sampleOverview({
      tableAccessCoverageComplete: false,
      tableAccessNote: '审计历史覆盖不足，冷表统计暂停。'
    }))
    const wrapper = await mountPage()
    expect(wrapper.text()).toContain('审计历史覆盖不足')
    expect(wrapper.get('[data-testid="cold-tables-ranking"]').text()).not.toContain('dw.legacy')
    wrapper.unmount()
  })

  it.each(['BACKFILLING', 'DEGRADED', 'DISABLED', 'UNAVAILABLE'])(
    'hides cold table conclusions when tableAccessSyncStatus is %s',
    async (status) => {
      getDataOverview.mockResolvedValue(sampleOverview({
        tableAccessSyncStatus: status,
        tableAccessCoverageComplete: true,
        hotTables: [],
        longUnusedTables: [{ tableId: '2', spaceId: '10', dbName: 'dw', tableName: 'legacy' }]
      }))
      const wrapper = await mountPage()
      expect(wrapper.get('[data-testid="cold-tables-ranking"]').text()).not.toContain('dw.legacy')
      wrapper.unmount()
    }
  )
})
