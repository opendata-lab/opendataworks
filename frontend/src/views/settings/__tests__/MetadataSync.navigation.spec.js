import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus from 'element-plus'

vi.mock('@/api/doris', () => ({ spaceDatasourceApi: () => ({ collection: vi.fn(async () => []), collect: vi.fn() }), computeSourceApi: { spaceDatasources: vi.fn(async () => []), list: vi.fn(), metadataScope: vi.fn(), getSyncHistory: vi.fn(), getSyncHistoryDetail: vi.fn(), saveMetadataSyncConfig: vi.fn(), auditMetadata: vi.fn(), syncMetadata: vi.fn(), syncDatabaseMetadata: vi.fn(), syncTableMetadataByName: vi.fn() } }))
vi.mock('@/api/table', () => ({ tableApi: { listPendingDeletion: vi.fn() } }))
import { computeSourceApi as dorisClusterApi } from '@/api/doris'
import MetadataSync from '../MetadataSync.vue'

const sources = [
  { id: 1, clusterName: '本地 MySQL', sourceType: 'MYSQL', username: 'collector', feHost: 'localhost', fePort: 3306, status: 'active', autoSync: 0, syncCron: '' },
  { id: 2, clusterName: '分析仓库', sourceType: 'DORIS', username: 'warehouse', feHost: 'doris', fePort: 9030, status: 'inactive', autoSync: 1, syncCron: '0 0 2 * * ?' }
]
const mounted = []
async function setup(url = '/metadata-sync') {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/metadata-sync', component: MetadataSync }, { path: '/settings', component: { template: '<div />' } }] })
  await router.push(url)
  const wrapper = mount({ template: '<router-view />' }, { global: { plugins: [router, ElementPlus] } })
  mounted.push(wrapper)
  await flushPromises()
  return { wrapper, router }
}
const click = async (wrapper, selector, text) => {
  await wrapper.findAll(selector).find(node => node.text() === text).trigger('click')
  await flushPromises()
}
beforeEach(() => {
  vi.resetAllMocks()
  dorisClusterApi.list.mockImplementation(async () => sources.map(source => ({ ...source })))
  dorisClusterApi.metadataScope.mockImplementation(async (_id, database) => database ? { tables: [{ tableName: 'orders' }] } : { databases: ['retail'] })
  dorisClusterApi.getSyncHistory.mockResolvedValue({ records: [], total: 0 })
})
afterEach(() => { mounted.splice(0).forEach(wrapper => wrapper.unmount()) })

describe('元数据采集列表与详情交互', () => {
  it('从列表搜索平台账号，进入配置并返回列表，不自动采集，并使用计算源与平台账号术语（UI 10）', async () => {
    const { wrapper, router } = await setup()
    expect(wrapper.find('.collection-source-table').exists()).toBe(true)
    expect(dorisClusterApi.metadataScope).not.toHaveBeenCalled()
    const searchInput = wrapper.find('input[aria-label="搜索计算源"]')
    expect(searchInput.attributes('placeholder')).toBe('搜索计算源名称 / 平台账号')
    const tableHeader = wrapper.find('.collection-source-table .el-table__header').text()
    expect(tableHeader).toContain('计算源')
    expect(tableHeader).toContain('平台账号')
    expect(tableHeader).toContain('计算源状态')
    await searchInput.setValue('collector')
    await flushPromises()
    expect(wrapper.findAll('.collection-source-table .el-table__body tbody tr')).toHaveLength(1)
    await click(wrapper, 'button', '配置采集')
    expect(router.currentRoute.value.query).toEqual({ sourceId: '1', tab: 'basic' })
    expect(wrapper.find('.el-tabs__item.is-active').text()).toBe('基本信息')
    expect(wrapper.find('.source-summary').text()).toContain('collector')
    expect(wrapper.find('.scope-note').text()).toContain('SQL 工作区使用当前空间角色对应的访问账号，可见范围可能不同。')
    expect(wrapper.text()).not.toContain('个人映射账号')
    await click(wrapper, 'button', '返回列表')
    expect(router.currentRoute.value.query).toEqual({})
    expect(wrapper.find('.collection-source-table').exists()).toBe(true)
  })

  it('库表深链进入数据范围；切换页签保留范围及未保存的周期配置', async () => {
    const { wrapper, router } = await setup('/metadata-sync?sourceId=1&database=retail&tableName=orders')
    expect(wrapper.find('.el-tabs__item.is-active').text()).toBe('数据范围')
    expect(wrapper.find('#pane-scope').text()).toContain('orders')
    await click(wrapper, '.el-tabs__item', '基本信息')
    await wrapper.find('#pane-basic input[type="radio"][value="1"]').setValue(true)
    await wrapper.find('#pane-basic input[placeholder="0 0 2 * * ?"]').setValue('0 0 3 * * ?')
    await click(wrapper, '.el-tabs__item', '数据范围')
    await click(wrapper, '.el-tabs__item', '基本信息')
    expect(wrapper.find('#pane-basic input[placeholder="0 0 2 * * ?"]').element.value).toBe('0 0 3 * * ?')
    expect(router.currentRoute.value.query.tableName).toBe('orders')
    expect(dorisClusterApi.metadataScope).toHaveBeenCalledTimes(2)
    expect(dorisClusterApi.saveMetadataSyncConfig).not.toHaveBeenCalled()
  })

  it('运行记录深链展示真实历史并打开明细', async () => {
    dorisClusterApi.getSyncHistory.mockResolvedValue({ records: [{ id: 7, status: 'SUCCESS', scopeTarget: 'retail.orders' }], total: 1 })
    dorisClusterApi.getSyncHistoryDetail.mockResolvedValue({ id: 7, status: 'SUCCESS', scopeTarget: 'retail.orders' })
    const { wrapper } = await setup('/metadata-sync?sourceId=1&tab=history')
    expect(wrapper.find('.el-tabs__item.is-active').text()).toBe('运行记录')
    expect(dorisClusterApi.getSyncHistory).toHaveBeenCalledWith(1, { pageNum: 1, pageSize: 20 })
    expect(wrapper.find('#pane-history').text()).toContain('retail.orders')
    await click(wrapper, '#pane-history button', '详情')
    expect(dorisClusterApi.getSyncHistoryDetail).toHaveBeenCalledWith(1, 7)
  })

  it('运行记录加载失败时显示错误并可刷新重试', async () => {
    dorisClusterApi.getSyncHistory.mockRejectedValueOnce(new Error('连接失败'))
    const { wrapper } = await setup('/metadata-sync?sourceId=1&tab=history')
    expect(wrapper.find('#pane-history .el-alert').text()).toContain('加载运行记录失败：连接失败')
    expect(wrapper.find('#pane-history .el-table').exists()).toBe(false)
    await click(wrapper, 'button', '刷新记录')
    expect(wrapper.find('#pane-history .el-alert').exists()).toBe(false)
    expect(wrapper.find('#pane-history .el-table').exists()).toBe(true)
  })

  it('切换源后忽略迟到的旧源运行记录', async () => {
    let resolveOld
    dorisClusterApi.getSyncHistory.mockImplementation(id => id === 1 ? new Promise(resolve => { resolveOld = resolve }) : Promise.resolve({ records: [{ id: 9, status: 'FAILED', scopeTarget: 'warehouse.events' }], total: 1 }))
    const { wrapper, router } = await setup('/metadata-sync?sourceId=1&tab=history')
    await router.push('/metadata-sync?sourceId=2&tab=history')
    await flushPromises()
    resolveOld({ records: [{ id: 7, status: 'SUCCESS', scopeTarget: 'retail.orders' }], total: 1 })
    await flushPromises()
    expect(wrapper.find('#pane-history').text()).toContain('warehouse.events')
    expect(wrapper.find('#pane-history').text()).not.toContain('retail.orders')
  })

  it('从异常通知跳转自动按异常筛选、高亮并打开对应采集历史详情，支持切换状态筛选', async () => {
    dorisClusterApi.getSyncHistory.mockResolvedValue({
      records: [
        { id: 7, status: 'PARTIAL', scopeTarget: 'retail.orders', errorSummary: '表同步失败' },
        { id: 8, status: 'FAILED', scopeTarget: 'all', errorSummary: '连接超时' }
      ],
      total: 2
    })
    dorisClusterApi.getSyncHistoryDetail.mockResolvedValue({
      id: 7,
      status: 'PARTIAL',
      scopeTarget: 'retail.orders',
      errorCount: 1,
      errorSummary: '表同步失败',
      errorDetails: '["表 retail.orders 同步失败"]'
    })
    const { wrapper, router } = await setup('/metadata-sync?sourceId=1&tab=history&status=ABNORMAL&historyId=7')
    expect(dorisClusterApi.getSyncHistory).toHaveBeenCalledWith(1, { pageNum: 1, pageSize: 20, status: 'FAILED,PARTIAL' })
    expect(dorisClusterApi.getSyncHistoryDetail).toHaveBeenCalledWith(1, 7)
    const rows = wrapper.findAll('[data-testid="sync-history-table"] tbody tr')
    expect(rows[0].classes()).toContain('is-target-row')
    expect(rows[1].classes()).not.toContain('is-target-row')

    // Change status filter to FAILED via ElSelect
    const select = wrapper.findComponent({ name: 'ElSelect' })
    await select.vm.$emit('update:modelValue', 'FAILED')
    await select.vm.$emit('change', 'FAILED')
    await flushPromises()
    expect(dorisClusterApi.getSyncHistory).toHaveBeenLastCalledWith(1, { pageNum: 1, pageSize: 20, status: 'FAILED' })
    expect(router.currentRoute.value.query.status).toBe('FAILED')
    expect(router.currentRoute.value.query.historyId).toBeUndefined()

    // Reset filter to all ('')
    await select.vm.$emit('update:modelValue', '')
    await select.vm.$emit('change', '')
    await flushPromises()
    expect(dorisClusterApi.getSyncHistory).toHaveBeenLastCalledWith(1, { pageNum: 1, pageSize: 20 })
    expect(router.currentRoute.value.query.status).toBeUndefined()
  })

  it('采集历史详情将 JSON 数组错误明细渲染为带序号列表，非数组回退展示原文并保留滚动容器类', async () => {
    dorisClusterApi.getSyncHistory.mockResolvedValue({
      records: [
        { id: 11, status: 'PARTIAL', scopeTarget: 'all', errorCount: 3, errorSummary: '第一条错误' },
        { id: 12, status: 'FAILED', scopeTarget: 'all', errorCount: 1, errorSummary: '原始文本错误' }
      ],
      total: 2
    })
    dorisClusterApi.getSyncHistoryDetail
      .mockResolvedValueOnce({
        id: 11,
        status: 'PARTIAL',
        scopeTarget: 'all',
        errorCount: 3,
        errorSummary: '表 dw.t1 写入失败',
        errorDetails: JSON.stringify(['表 dw.t1: Data too long', '表 dw.t2: timeout', '表 dw.t3: permission denied']),
        changeDetails: '{"added":[],"updated":[],"deleted":[]}'
      })
      .mockResolvedValueOnce({
        id: 12,
        status: 'FAILED',
        scopeTarget: 'all',
        errorCount: 1,
        errorSummary: '原始文本错误',
        errorDetails: 'plain raw stacktrace line1\nline2',
        changeDetails: '{"added":[],"updated":[],"deleted":[]}'
      })

    const { wrapper } = await setup('/metadata-sync?sourceId=1&tab=history')
    const detailButtons = wrapper.findAll('#pane-history button').filter(b => b.text() === '详情')

    await detailButtons[0].trigger('click')
    await flushPromises()
    const dialog = wrapper.find('.sync-history-detail-dialog').exists()
      ? wrapper.find('.sync-history-detail-dialog').element
      : document.body.querySelector('.sync-history-detail-dialog')
    expect(dialog).not.toBeNull()
    expect(dialog.querySelector('[data-testid="error-summary-box"]')?.textContent).toContain('表 dw.t1 写入失败')
    expect(dialog.querySelector('[data-testid="change-detail-section"]')).not.toBeNull()
    const items = [...dialog.querySelectorAll('[data-testid="error-detail-item"]')]
    expect(items).toHaveLength(3)
    expect(items[0].querySelector('.error-detail-index')?.textContent).toBe('1')
    expect(items[0].textContent).toContain('表 dw.t1: Data too long')
    expect(items[2].querySelector('.error-detail-index')?.textContent).toBe('3')
    expect(items[2].textContent).toContain('表 dw.t3: permission denied')
    expect(dialog.querySelector('[data-testid="error-detail-fallback"]')).toBeNull()

    await detailButtons[1].trigger('click')
    await flushPromises()
    const dialogAfter = wrapper.find('.sync-history-detail-dialog').exists()
      ? wrapper.find('.sync-history-detail-dialog').element
      : document.body.querySelector('.sync-history-detail-dialog')
    expect(dialogAfter.querySelector('[data-testid="error-detail-list"]')).toBeNull()
    expect(dialogAfter.querySelector('[data-testid="error-detail-fallback"]')?.textContent).toBe('plain raw stacktrace line1\nline2')
  })
})
