import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const backupMocks = vi.hoisted(() => ({
  getSettings: vi.fn(), updateSettings: vi.fn(), listScopes: vi.fn(), saveScope: vi.fn(),
  removeScope: vi.fn(), listRuns: vi.fn(), getRunDetail: vi.fn(), retryRun: vi.fn()
}))
const computeMocks = vi.hoisted(() => ({ options: vi.fn(), metadataScope: vi.fn() }))
const settingsMocks = vi.hoisted(() => ({ listMinioConfigs: vi.fn() }))

vi.mock('@/api/dataBackup', () => ({ dataBackupApi: backupMocks }))
vi.mock('@/api/doris', () => ({ computeSourceApi: computeMocks }))
vi.mock('@/api/settings', () => ({ settingsApi: settingsMocks }))

import DataBackupSettings from '../DataBackupSettings.vue'

const GB = 1024 * 1024 * 1024
const stubs = {
  ElTable: { props: ['data'], provide() { return { tableData: () => this.data || [] } }, template: '<div><slot /></div>' },
  ElTableColumn: { inject: { tableData: { default: () => () => [] } }, props: ['prop'], template: '<div><template v-for="(row, i) in tableData()" :key="i"><slot :row="row">{{ prop ? row[prop] : "" }}</slot></template></div>' },
  ElDrawer: { props: ['modelValue'], template: '<div v-if="modelValue"><slot name="header" /><slot /><slot name="footer" /></div>' },
  ElDialog: { props: ['modelValue', 'title'], template: '<div v-if="modelValue"><h4>{{ title }}</h4><slot /><slot name="footer" /></div>' },
  ElAlert: { props: ['title', 'type'], template: '<div :data-type="type">{{ title }}<slot /></div>' },
  ElButton: { props: ['disabled'], template: '<button :disabled="disabled" @click="$emit(\'click\')"><slot /></button>' }
}

describe('DataBackupSettings', () => {
  beforeEach(() => {
    Object.values(backupMocks).forEach(fn => fn.mockReset())
    Object.values(computeMocks).forEach(fn => fn.mockReset())
    settingsMocks.listMinioConfigs.mockReset()

    backupMocks.getSettings.mockResolvedValue({
      configured: true, storageLocked: true, minioConfigId: 1, minioConfigName: '内网备份 MinIO',
      bucket: 'odw-backup', fullWeekday: 7, fullTime: '01:00', windowStart: '01:00', windowEnd: '06:00',
      retentionWeeks: 2, capBytes: 2000 * GB, usedBytes: 1680 * GB, usagePct: 84, overWarning: true,
      overCap: false, failedScopeCount: 1, failedRunIds: [99]
    })
    computeMocks.options.mockResolvedValue([{ id: 1, name: '华东生产 Doris 集群' }])
    computeMocks.metadataScope.mockImplementation((_id, db) => Promise.resolve(
      db ? { tables: [{ tableName: 'dwd_sales_order' }, { tableName: 'tmp_promo_check' }] } : { databases: ['sales_dw', 'ods_crm'] }
    ))
    settingsMocks.listMinioConfigs.mockResolvedValue([{ id: 1, configName: '内网备份 MinIO', endpoint: 'http://10.10.90.15:9000' }])
    backupMocks.listScopes.mockResolvedValue([{
      id: 11, clusterId: 1, dbName: 'sales_dw', mode: 'EXCLUDE', tables: ['tmp_promo_check'], enabled: true,
      visibleSpaces: ['销售分析空间'], lastFullAt: '2026-12-20T01:12:00', lastDeltaAt: '2026-12-22T02:48:00',
      usedBytes: 620 * GB, lastRunId: 99, lastRunStatus: 'FAILED', lastRunError: 'UPLOAD_FAILED'
    }])
    backupMocks.listRuns.mockResolvedValue({
      total: 1,
      records: [{ id: 99, dbName: 'sales_dw', runType: 'DELTA', status: 'FAILED', emptyRun: false,
        startedAt: '2026-12-22T02:48:00', actualBytes: 0, tableCount: 2, partitionCount: 3, errorMessage: 'UPLOAD_FAILED', canRetry: true }]
    })
    backupMocks.getRunDetail.mockResolvedValue({
      run: { id: 99 },
      items: [{ tableName: 'dwd_sales_order', itemKind: 'PARTITIONS', includedBytes: 4 * GB, status: 'SUCCESS',
        partitions: [{ name: 'p1221', included: true }, { name: 'p1222', included: true }] }]
    })
  })

  it('renders settings line, 80% usage bar, failure retry, scopes and expandable runs', async () => {
    const wrapper = mount(DataBackupSettings, { global: { stubs } })
    await flushPromises()
    expect(wrapper.get('[data-testid="backup-settings-line"]').text()).toContain('内网备份 MinIO / odw-backup')
    expect(wrapper.get('[data-testid="backup-usage-band"]').text()).toContain('84%')
    expect(wrapper.get('[data-testid="failed-banner"]').text()).toContain('1 个库最近一次备份失败')

    backupMocks.retryRun.mockResolvedValue({ id: 100 })
    await wrapper.get('[data-testid="retry-failed-btn"]').trigger('click')
    await flushPromises()
    expect(backupMocks.retryRun).toHaveBeenCalledWith(99)

    await wrapper.get('[data-testid="tab-runs"]').trigger('click')
    await flushPromises()
    await wrapper.get('.scope-expand-btn').trigger('click')
    await flushPromises()
    expect(backupMocks.getRunDetail).toHaveBeenCalledWith(99)
    expect(wrapper.text()).toContain('sales_dw.dwd_sales_order')
    expect(wrapper.text()).toContain('p1221, p1222')
  })

  it('locks MinIO and bucket in settings drawer once a repository exists', async () => {
    backupMocks.updateSettings.mockResolvedValue({ configured: true, storageLocked: true, bucket: 'odw-backup' })
    const wrapper = mount(DataBackupSettings, { global: { stubs } })
    await flushPromises()

    await wrapper.get('[data-testid="edit-settings-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="storage-locked-hint"]').text()).toContain('已创建备份仓库')

    await wrapper.get('[data-testid="save-settings-btn"]').trigger('click')
    await flushPromises()
    expect(backupMocks.updateSettings).toHaveBeenCalledWith(expect.objectContaining({ minioConfigId: 1, bucket: 'odw-backup' }))
  })

  it('blocks adding/widening when actual usage >= cap, allows narrowing and removal', async () => {
    backupMocks.getSettings.mockResolvedValue({
      configured: true, storageLocked: true, minioConfigId: 1, minioConfigName: '内网备份 MinIO',
      bucket: 'odw-backup', fullWeekday: 7, fullTime: '01:00', windowStart: '01:00', windowEnd: '06:00',
      retentionWeeks: 2, capBytes: 2000 * GB, usedBytes: 2050 * GB, usagePct: 103, overWarning: true,
      overCap: true, failedScopeCount: 0, failedRunIds: []
    })
    const wrapper = mount(DataBackupSettings, { global: { stubs } })
    await flushPromises()

    // Adding new db blocked when over cap
    await wrapper.get('[data-testid="add-db-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="db-usage-alert"]').text()).toContain('已达平台总上限')
    expect(wrapper.get('[data-testid="save-db-btn"]').attributes('disabled')).toBeDefined()

    // Narrowing existing scope (adding an exclusion) is allowed
    await wrapper.vm.openDbDrawer({ id: 11, dbName: 'sales_dw', mode: 'EXCLUDE', tables: ['tmp_promo_check'], usedBytes: 620 * GB })
    await flushPromises()
    wrapper.vm.toggleDbTable('dwd_sales_order')
    await flushPromises()
    expect(wrapper.get('[data-testid="save-db-btn"]').attributes('disabled')).toBeUndefined()
    backupMocks.saveScope.mockResolvedValue({ id: 11 })
    await wrapper.get('[data-testid="save-db-btn"]').trigger('click')
    await flushPromises()
    expect(backupMocks.saveScope).toHaveBeenCalledWith(expect.objectContaining({ dbName: 'sales_dw', mode: 'EXCLUDE' }))

    // Removal is always allowed
    backupMocks.removeScope.mockResolvedValue(undefined)
    wrapper.vm.openRemoveModal({ id: 11, dbName: 'sales_dw' })
    await flushPromises()
    await wrapper.get('[data-testid="confirm-remove-btn"]').trigger('click')
    await flushPromises()
    expect(backupMocks.removeScope).toHaveBeenCalledWith(11)
  })
})
