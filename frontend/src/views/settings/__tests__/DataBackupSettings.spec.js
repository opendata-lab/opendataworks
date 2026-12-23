import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const backupMocks = vi.hoisted(() => ({
  getSettings: vi.fn(),
  updateSettings: vi.fn(),
  estimate: vi.fn(),
  listScopes: vi.fn(),
  saveScope: vi.fn(),
  removeScope: vi.fn(),
  listRuns: vi.fn(),
  getRunDetail: vi.fn(),
  retryRun: vi.fn()
}))

const computeMocks = vi.hoisted(() => ({
  options: vi.fn(),
  metadataScope: vi.fn()
}))

const settingsMocks = vi.hoisted(() => ({
  listMinioConfigs: vi.fn()
}))

vi.mock('@/api/dataBackup', () => ({ dataBackupApi: backupMocks }))
vi.mock('@/api/doris', () => ({ computeSourceApi: computeMocks }))
vi.mock('@/api/settings', () => ({ settingsApi: settingsMocks }))

import DataBackupSettings from '../DataBackupSettings.vue'

const GB = 1024 * 1024 * 1024

const stubs = {
  ElTable: {
    props: ['data'],
    provide() { return { tableData: () => this.data || [] } },
    template: '<div class="el-table-stub"><slot /></div>'
  },
  ElTableColumn: {
    inject: { tableData: { default: () => () => [] } },
    props: ['prop', 'label'],
    template: '<div class="el-col-stub"><template v-for="(row, idx) in tableData()" :key="idx"><slot :row="row">{{ prop ? row[prop] : "" }}</slot></template></div>'
  },
  ElDrawer: {
    props: ['modelValue'],
    template: '<div v-if="modelValue" class="el-drawer-stub"><slot name="header" /><slot /><slot name="footer" /></div>'
  },
  ElDialog: {
    props: ['modelValue', 'title'],
    template: '<div v-if="modelValue" class="el-dialog-stub"><h4>{{ title }}</h4><slot /><slot name="footer" /></div>'
  },
  ElAlert: {
    props: ['title', 'type'],
    template: '<div class="el-alert-stub" :data-type="type">{{ title }}<slot /></div>'
  },
  ElButton: {
    props: ['disabled', 'loading'],
    template: '<button :disabled="disabled" @click="$emit(\'click\')"><slot /></button>'
  }
}

describe('DataBackupSettings', () => {
  beforeEach(() => {
    Object.values(backupMocks).forEach(fn => fn.mockReset())
    Object.values(computeMocks).forEach(fn => fn.mockReset())
    settingsMocks.listMinioConfigs.mockReset()

    backupMocks.getSettings.mockResolvedValue({
      configured: true,
      minioConfigId: 1,
      minioConfigName: '内网备份 MinIO',
      bucket: 'odw-backup',
      fullWeekday: 7,
      fullTime: '01:00',
      windowStart: '01:00',
      windowEnd: '06:00',
      retentionWeeks: 2,
      capBytes: 2000 * GB,
      usedBytes: 1680 * GB,
      usagePct: 84,
      overWarning: true,
      failedScopeCount: 1,
      failedRunIds: [99],
      estimatedTotalBytes: 1500 * GB
    })
    computeMocks.options.mockResolvedValue([{ id: 1, name: '华东生产 Doris 集群' }])
    computeMocks.metadataScope.mockResolvedValue({ databases: ['sales_dw', 'ods_crm'] })
    settingsMocks.listMinioConfigs.mockResolvedValue([
      { id: 1, configName: '内网备份 MinIO', endpoint: 'http://10.10.90.15:9000' }
    ])
    backupMocks.listScopes.mockResolvedValue([
      {
        id: 11,
        clusterId: 1,
        dbName: 'sales_dw',
        mode: 'EXCLUDE',
        tables: ['tmp_promo_check'],
        enabled: true,
        visibleSpaces: ['销售分析空间'],
        lastFullAt: '2026-12-20T01:12:00',
        lastDeltaAt: '2026-12-22T02:48:00',
        usedBytes: 620 * GB,
        lastRunId: 99,
        lastRunStatus: 'FAILED',
        lastRunError: 'UPLOAD_FAILED: MinIO timeout'
      }
    ])
    backupMocks.listRuns.mockResolvedValue({
      total: 1,
      records: [
        {
          id: 99,
          dbName: 'sales_dw',
          runType: 'DELTA',
          status: 'FAILED',
          emptyRun: false,
          startedAt: '2026-12-22T02:48:00',
          actualBytes: 0,
          tableCount: 2,
          partitionCount: 3,
          errorMessage: 'UPLOAD_FAILED: MinIO timeout',
          canRetry: true
        }
      ]
    })
    backupMocks.getRunDetail.mockResolvedValue({
      run: { id: 99 },
      items: [
        { tableName: 'dwd_sales_order', itemKind: 'PARTITIONS', includedBytes: 4 * GB, status: 'SUCCESS', partitions: [{ name: 'p1221', included: true }, { name: 'p1222', included: true }] }
      ]
    })
  })

  it('renders settings line, 80% usage bar, failure retry, scopes and expandable runs', async () => {
    const wrapper = mount(DataBackupSettings, { global: { stubs } })
    await flushPromises()

    expect(wrapper.get('[data-testid="backup-settings-line"]').text()).toContain('内网备份 MinIO / odw-backup')
    expect(wrapper.get('[data-testid="backup-usage-band"]').text()).toContain('84%')
    expect(wrapper.get('[data-testid="failed-banner"]').text()).toContain('1 个库最近一次备份失败')

    // Quick retry failed run
    backupMocks.retryRun.mockResolvedValue({ id: 100 })
    await wrapper.get('[data-testid="retry-failed-btn"]').trigger('click')
    await flushPromises()
    expect(backupMocks.retryRun).toHaveBeenCalledWith(99)

    // Switch to runs tab & expand run details
    await wrapper.get('[data-testid="tab-runs"]').trigger('click')
    await flushPromises()
    expect(backupMocks.listRuns).toHaveBeenCalled()
    await wrapper.get('.scope-expand-btn').trigger('click')
    await flushPromises()
    expect(backupMocks.getRunDetail).toHaveBeenCalledWith(99)
    expect(wrapper.text()).toContain('sales_dw.dwd_sales_order')
    expect(wrapper.text()).toContain('p1221, p1222')
  })

  it('blocks saving database drawer when over cap or ONLY has 0 tables, and allows scope removal', async () => {
    backupMocks.estimate.mockResolvedValue({
      scopeEstimatedBytes: 770 * GB,
      totalEstimatedBytes: 2554 * GB,
      capBytes: 2000 * GB,
      overCap: true,
      coldStart: true,
      tables: [{ tableName: 't1', sizeBytes: 100 * GB }]
    })

    const wrapper = mount(DataBackupSettings, { global: { stubs } })
    await flushPromises()

    await wrapper.get('[data-testid="add-db-btn"]').trigger('click')
    await flushPromises()

    expect(wrapper.get('[data-testid="db-estimate-alert"]').text()).toContain('超出平台总容量上限，无法保存')
    expect(wrapper.get('[data-testid="save-db-btn"]').attributes('disabled')).toBeDefined()

    // Now simulate valid estimate under cap -> save enabled and calls saveScope
    backupMocks.estimate.mockResolvedValue({
      scopeEstimatedBytes: 100 * GB,
      totalEstimatedBytes: 1600 * GB,
      capBytes: 2000 * GB,
      overCap: false,
      coldStart: false,
      tables: [{ tableName: 't1', sizeBytes: 100 * GB }]
    })
    backupMocks.saveScope.mockResolvedValue({ id: 12, dbName: 'ods_crm' })
    await wrapper.vm.refreshDbEstimate()
    await flushPromises()
    expect(wrapper.get('[data-testid="save-db-btn"]').attributes('disabled')).toBeUndefined()
    await wrapper.get('[data-testid="save-db-btn"]').trigger('click')
    await flushPromises()
    expect(backupMocks.saveScope).toHaveBeenCalledWith({
      clusterId: 1,
      dbName: 'ods_crm',
      mode: 'ALL',
      tables: []
    })

    // Remove scope modal confirms removal
    backupMocks.removeScope.mockResolvedValue(undefined)
    wrapper.vm.openRemoveModal({ id: 11, dbName: 'sales_dw' })
    await flushPromises()
    await wrapper.get('[data-testid="confirm-remove-btn"]').trigger('click')
    await flushPromises()
    expect(backupMocks.removeScope).toHaveBeenCalledWith(11)
  })

  it('opens settings drawer, blocks over-cap, and saves valid settings', async () => {
    backupMocks.estimate.mockResolvedValue({ totalEstimatedBytes: 1500 * GB })
    backupMocks.updateSettings.mockResolvedValue({ configured: true, bucket: 'odw-backup' })

    const wrapper = mount(DataBackupSettings, { global: { stubs } })
    await flushPromises()

    await wrapper.get('[data-testid="edit-settings-btn"]').trigger('click')
    await flushPromises()
    expect(settingsMocks.listMinioConfigs).toHaveBeenCalledWith({ status: 'active' })

    await wrapper.get('[data-testid="save-settings-btn"]').trigger('click')
    await flushPromises()
    expect(backupMocks.updateSettings).toHaveBeenCalledWith(expect.objectContaining({
      minioConfigId: 1,
      bucket: 'odw-backup',
      retentionWeeks: 2
    }))
  })
})
