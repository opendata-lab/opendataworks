import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'

const api = vi.hoisted(() => ({ restoreTables: vi.fn(), restorePoints: vi.fn(), restorePreview: vi.fn(), manualSql: vi.fn(), restore: vi.fn() }))
vi.mock('@/api/dataBackup', () => ({ spaceBackupApi: api }))
import RestoreTableDialog from '../RestoreTableDialog.vue'

const GB = 1024 ** 3
const preview = (extra = {}) => ({
  tableExists: true, targetBackupAt: '2026-12-22T22:10:00', stepCount: 2, stepDates: ['2026-12-21', '2026-12-22'], restoreBytes: 168 * GB,
  estimatedMinutes: 40, backupTableName: 'orders_bak_20261223', blockers: [], availableAfterPct: 20.6, maxDiskUsedPct: 40,
  recycle: { available: false }, occupiedUntil: null,
  workflows: [{ workflowName: 'wf_sales_daily', otherSpace: false, writers: ['load_sales_orders'], readers: [], scheduleOnline: true },
    { workflowName: '其他空间的工作流', otherSpace: true, writers: [], readers: [], scheduleOnline: true }],
  ...extra
})

async function open(from = null) {
  const wrapper = mount(RestoreTableDialog, { props: { modelValue: true, spaceId: '11', from }, global: { plugins: [ElementPlus] }, attachTo: document.body })
  await flushPromises()
  return wrapper
}

describe('RestoreTableDialog', () => {
  beforeEach(() => {
    Object.values(api).forEach(f => f.mockReset())
    api.restoreTables.mockResolvedValue([
      { clusterId: 2, dbName: 'sales', tableName: 'orders', exists: true },
      { clusterId: 2, dbName: 'sales', tableName: 'channel_kpi', exists: false }
    ])
    api.restorePoints.mockResolvedValue({ points: [
      { runId: 2, bizDate: '2026-12-22', backupAt: '2026-12-22T22:10:00', runType: 'DELTA', restoreBytes: 56 * GB },
      { runId: 1, bizDate: '2026-12-21', backupAt: '2026-12-21T22:05:00', runType: 'FULL', restoreBytes: 55 * GB }] })
  })

  it('选表后默认选最近一天，显示容量、受影响工作流和停用提示；必须勾选确认才能开始', async () => {
    api.restorePreview.mockResolvedValue(preview())
    api.restore.mockResolvedValue(101)
    const wrapper = await open()
    wrapper.vm.tableKey = '2|sales|orders'
    await wrapper.vm.onTableChange()
    await flushPromises()
    expect(api.restorePreview).toHaveBeenLastCalledWith('11', expect.objectContaining({ tableName: 'orders', targetRunId: 2, mode: 'RESTORE' }))
    // 选表结束后 loading 要关掉，否则遮住日期和确认框（审查发现）
    expect(wrapper.vm.loading).toBe(false)
    const text = document.body.textContent
    expect(text).toContain('集群空间检查通过')
    expect(text).toContain('wf_sales_daily')
    expect(text).toContain('其他空间的工作流')
    expect(text).toContain('预计约 40 分钟')
    expect(text).toContain('orders_bak_20261223')
    expect(wrapper.vm.canSubmit).toBeFalsy()
    wrapper.vm.confirmed = true
    await flushPromises()
    expect(wrapper.vm.canSubmit).toBeTruthy()
    await wrapper.vm.submit()
    expect(api.restore).toHaveBeenCalledWith('11', expect.objectContaining({ targetRunId: 2, confirmed: true }))
    expect(wrapper.emitted('submitted')).toBeTruthy()
    wrapper.unmount()
  })

  it('有拦截原因时不能开始；手动命令按自选库生成', async () => {
    api.restorePreview.mockResolvedValue(preview({ blockers: ['该库正在备份，预计 03:40 结束，请稍后再试'] }))
    api.manualSql.mockResolvedValue({ sql: 'RESTORE SNAPSHOT `sales_restore`.`odw_r1` ...' })
    const wrapper = await open()
    wrapper.vm.tableKey = '2|sales|orders'
    await wrapper.vm.onTableChange()
    wrapper.vm.confirmed = true
    await flushPromises()
    expect(document.body.textContent).toContain('预计 03:40 结束')
    expect(wrapper.vm.canSubmit).toBeFalsy()
    wrapper.vm.manual.targetDb = 'sales_restore'
    await wrapper.vm.generateManual()
    expect(api.manualSql).toHaveBeenCalledWith('11', expect.objectContaining({ tableName: 'orders' }), 'sales_restore')
    expect(wrapper.vm.manual.sql).toContain('sales_restore')
    wrapper.unmount()
  })

  it('已删的表在回收期内默认直接找回，不需要勾选确认', async () => {
    api.restorePreview.mockResolvedValue(preview({ tableExists: false, backupTableName: null, recycle: { available: true, remainingSeconds: 64800 } }))
    api.restore.mockResolvedValue(102)
    const wrapper = await open()
    wrapper.vm.tableKey = '2|sales|channel_kpi'
    await wrapper.vm.onTableChange()
    await flushPromises()
    expect(wrapper.vm.mode).toBe('RECOVER')
    expect(document.body.textContent).toContain('剩余约 18 小时')
    expect(wrapper.vm.canSubmit).toBeTruthy()
    await wrapper.vm.submit()
    expect(api.restore).toHaveBeenCalledWith('11', expect.objectContaining({ mode: 'RECOVER', targetRunId: null }))
    wrapper.unmount()
  })

  it('从某条备份记录进入：只列该库现存的表，固定恢复到这次备份', async () => {
    api.restorePreview.mockResolvedValue(preview({ targetBackupAt: '2026-12-21T22:05:00' }))
    const wrapper = await open({ clusterId: 2, dbName: 'sales', runId: 1, backupAt: '2026-12-21T22:05:00' })
    // 已删除的表也列出来：误删是最常见的恢复原因
    expect(wrapper.vm.shownTables.map(t => t.tableName)).toEqual(['orders', 'channel_kpi'])
    wrapper.vm.tableKey = '2|sales|orders'
    await wrapper.vm.onTableChange()
    await flushPromises()
    expect(api.restorePreview).toHaveBeenLastCalledWith('11', expect.objectContaining({ targetRunId: 1, mode: 'RESTORE' }))
    expect(document.body.querySelector('[data-testid="restore-points"]')).toBeNull()
    expect(document.body.querySelector('[data-testid="restore-from-point"]').textContent).toContain('2026-12-21 22:05')
    wrapper.unmount()
  })

  it('从备份记录进入但这张表不能恢复到这次备份：不改选别的备份，不能提交', async () => {
    const wrapper = await open({ clusterId: 2, dbName: 'sales', runId: 9, backupAt: '2026-12-20T22:00:00' })
    wrapper.vm.tableKey = '2|sales|orders'
    await wrapper.vm.onTableChange()
    await flushPromises()
    expect(wrapper.vm.pointId).toBe(null)
    expect(wrapper.vm.canSubmit).toBeFalsy()
    expect(document.body.textContent).toContain('这张表不能恢复到这次备份')
    wrapper.unmount()
  })

  it('从备份记录恢复已删除的表：按这次备份回放，回收站里还有时提示可用「恢复表」直接找回', async () => {
    api.restorePreview.mockResolvedValue(preview({ tableExists: false, recycle: { available: true, remainingSeconds: 7200 } }))
    const wrapper = await open({ clusterId: 2, dbName: 'sales', runId: 1, backupAt: '2026-12-21T22:05:00' })
    wrapper.vm.tableKey = '2|sales|channel_kpi'
    await wrapper.vm.onTableChange()
    await flushPromises()
    expect(wrapper.vm.mode).toBe('RESTORE')
    expect(api.restorePreview).toHaveBeenLastCalledWith('11', expect.objectContaining({ tableName: 'channel_kpi', targetRunId: 1, mode: 'RESTORE' }))
    expect(document.body.querySelector('[data-testid="restore-mode"]')).toBeNull()
    expect(document.body.querySelector('[data-testid="restore-from-recycle"]').textContent).toContain('右上角「恢复表」')
    wrapper.unmount()
  })
})
