import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { id: '1' }, query: {}, path: '/workflows/1', name: 'workflow-detail' }),
  useRouter: () => ({ push: vi.fn(), replace: vi.fn() })
}))

import WorkflowList from '../WorkflowList.vue'
import WorkflowDetail from '../WorkflowDetail.vue'
import { rollbackDisabledReason, SYNC_PUBLISH_DISABLED_TIP, SYNC_ROLLBACK_DISABLED_TIP } from '../workflowVersion'

const TooltipStub = {
  name: 'ElTooltip',
  props: ['content', 'disabled'],
  template: '<span class="tooltip-stub" :data-content="content" :data-disabled="String(Boolean(disabled))"><slot /></span>'
}
const devCtx = (role, workflowApi) => ({
  space: { id: 7, role }, canWrite: true, isSpaceAdmin: role === 'ADMIN',
  workflowApi, taskApi: { getDolphinWebuiConfig: vi.fn(() => Promise.resolve({ webuiUrl: '' })) }, execution: {}
})

describe('WorkflowList & WorkflowDetail sync-node publish/rollback states', () => {
  beforeEach(() => vi.clearAllMocks())

  it('disables deploy only when touchesSyncNodes=true for DEVELOPER and keeps online/offline/execute enabled', async () => {
    const workflows = [
      { id: 1, workflowName: 'wf_sync_changed', status: 'online', workflowCode: 9001, touchesSyncNodes: true },
      { id: 2, workflowName: 'wf_sql_only', status: 'offline', workflowCode: 9002, touchesSyncNodes: false }
    ]
    const wrapper = mount(WorkflowList, {
      global: {
        plugins: [ElementPlus],
        provide: { development: devCtx('DEVELOPER', { list: vi.fn(() => Promise.resolve({ records: workflows, total: 2 })) }) },
        stubs: { ElTooltip: TooltipStub, WorkflowCreateDrawer: true, WorkflowBackfillDialog: true, WorkflowImportDialog: true },
        config: { warnHandler: () => {} }
      }
    })
    await flushPromises()
    const rows = wrapper.findAll('.el-table__body-wrapper tbody tr')
    const row0Tip = rows[0].find('.tooltip-stub')
    expect(row0Tip.attributes('data-content')).toBe(SYNC_PUBLISH_DISABLED_TIP)
    expect(row0Tip.find('button').attributes('disabled')).toBeDefined()
    expect(rows[0].findAll('button').find((b) => b.text().trim() === '下线').attributes('disabled')).toBeUndefined()
    expect(rows[0].findAll('button').find((b) => b.text().trim() === '执行').attributes('disabled')).toBeUndefined()
    expect(rows[1].find('.tooltip-stub button').attributes('disabled')).toBeUndefined()
    expect(rows[1].findAll('button').find((b) => b.text().trim() === '上线').attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('disables WorkflowDetail deploy and rollback only when sync nodes are touched for DEVELOPER, allows ADMIN', async () => {
    const detail = {
      workflow: { id: 1, spaceId: 7, workflowName: 'wf_sync', status: 'online', workflowCode: 9001, currentVersionId: 102, touchesSyncNodes: true },
      taskRelations: [], versions: [], publishRecords: [], recentInstances: []
    }
    const devDetail = mount(WorkflowDetail, {
      global: {
        plugins: [ElementPlus],
        provide: { development: devCtx('DEVELOPER', { detail: vi.fn(() => Promise.resolve(detail)) }) },
        stubs: { ElTooltip: TooltipStub, WorkflowTaskManager: true, WorkflowBackfillDialog: true, WorkflowVersionComparePanel: true, WorkflowPublishPreviewDialog: true, RunsPanel: true, QuartzCronBuilder: true, FavoriteButton: true },
        config: { warnHandler: () => {} }
      }
    })
    await flushPromises()
    const tip = devDetail.find('.header .actions .tooltip-stub')
    expect(tip.attributes('data-content')).toBe(SYNC_PUBLISH_DISABLED_TIP)
    expect(tip.find('button').attributes('disabled')).toBeDefined()
    expect(devDetail.findAll('.header .actions button').find((b) => b.text().trim() === '下线').attributes('disabled')).toBeUndefined()
    devDetail.unmount()

    expect(rollbackDisabledReason({ id: 101, snapshotSchemaVersion: 3, rollbackTouchesSyncNodes: true }, 103, { isSpaceAdmin: false })).toBe(SYNC_ROLLBACK_DISABLED_TIP)
    expect(rollbackDisabledReason({ id: 102, snapshotSchemaVersion: 3, rollbackTouchesSyncNodes: false }, 103, { isSpaceAdmin: false })).toBe('')
    expect(rollbackDisabledReason({ id: 101, snapshotSchemaVersion: 3, rollbackTouchesSyncNodes: true }, 103, { isSpaceAdmin: true })).toBe('')
  })
})
