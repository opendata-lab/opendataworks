import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { id: '1' }, query: {}, path: '/workflows/1', name: 'workflow-detail' }),
  useRouter: () => ({ push: vi.fn(), replace: vi.fn() })
}))

import WorkflowList from '../WorkflowList.vue'
import WorkflowDetail from '../WorkflowDetail.vue'
import { rollbackDisabledReason, SYNC_PUBLISH_DISABLED_TIP } from '../workflowVersion'

const TooltipStub = {
  name: 'ElTooltip',
  props: ['content', 'disabled'],
  template: '<span class="tooltip-stub" :data-content="content" :data-disabled="String(Boolean(disabled))"><slot /></span>'
}

const mountWorkflowList = ({ role, workflows }) => {
  const workflowApi = {
    list: vi.fn(() => Promise.resolve({ records: workflows, total: workflows.length })),
    publish: vi.fn(() => Promise.resolve({}))
  }
  const taskApi = {
    getDolphinWebuiConfig: vi.fn(() => Promise.resolve({ webuiUrl: '' }))
  }
  return mount(WorkflowList, {
    global: {
      plugins: [ElementPlus],
      provide: {
        development: {
          space: { id: 7, role },
          canWrite: role === 'DEVELOPER' || role === 'ADMIN',
          isSpaceAdmin: role === 'ADMIN',
          workflowApi,
          taskApi,
          execution: {}
        }
      },
      stubs: {
        ElTooltip: TooltipStub,
        WorkflowCreateDrawer: true,
        WorkflowBackfillDialog: true,
        WorkflowImportDialog: true
      },
      config: { warnHandler: () => {} }
    }
  })
}

const mountWorkflowDetail = ({ role, detail }) => {
  const workflowApi = {
    detail: vi.fn(() => Promise.resolve(detail)),
    publish: vi.fn(() => Promise.resolve({}))
  }
  const taskApi = {
    getDolphinWebuiConfig: vi.fn(() => Promise.resolve({ webuiUrl: '' }))
  }
  return mount(WorkflowDetail, {
    global: {
      plugins: [ElementPlus],
      provide: {
        development: {
          space: { id: 7, role },
          canWrite: role === 'DEVELOPER' || role === 'ADMIN',
          isSpaceAdmin: role === 'ADMIN',
          workflowApi,
          taskApi,
          execution: {}
        }
      },
      stubs: {
        ElTooltip: TooltipStub,
        WorkflowTaskManager: true,
        WorkflowBackfillDialog: true,
        WorkflowVersionComparePanel: true,
        WorkflowPublishPreviewDialog: true,
        RunsPanel: true,
        QuartzCronBuilder: true,
        FavoriteButton: true
      },
      config: { warnHandler: () => {} }
    }
  })
}

describe('WorkflowList & WorkflowDetail sync-node publish/rollback states', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('disables deploy only when touchesSyncNodes=true for DEVELOPER, while keeping online/offline/execute enabled', async () => {
    const wrapper = mountWorkflowList({
      role: 'DEVELOPER',
      workflows: [
        { id: 1, workflowName: 'wf_sync_changed', status: 'online', workflowCode: 9001, touchesSyncNodes: true },
        { id: 2, workflowName: 'wf_sql_only_change', status: 'offline', workflowCode: 9002, touchesSyncNodes: false }
      ]
    })
    await flushPromises()

    const rows = wrapper.findAll('.el-table__body-wrapper tbody tr')
    expect(rows.length).toBe(2)

    // Row 0: touchesSyncNodes=true -> 发布 disabled with tooltip, 下线 & 执行 enabled
    const row0Tip = rows[0].find('.tooltip-stub')
    expect(row0Tip.attributes('data-content')).toBe(SYNC_PUBLISH_DISABLED_TIP)
    expect(row0Tip.attributes('data-disabled')).toBe('false')
    expect(row0Tip.find('button').attributes('disabled')).toBeDefined()
    const row0Buttons = rows[0].findAll('button')
    expect(row0Buttons.find((b) => b.text().trim() === '下线').attributes('disabled')).toBeUndefined()
    expect(row0Buttons.find((b) => b.text().trim() === '执行').attributes('disabled')).toBeUndefined()

    // Row 1: touchesSyncNodes=false -> 发布 & 上线 enabled
    const row1Tip = rows[1].find('.tooltip-stub')
    expect(row1Tip.attributes('data-disabled')).toBe('true')
    expect(row1Tip.find('button').attributes('disabled')).toBeUndefined()
    const row1Buttons = rows[1].findAll('button')
    expect(row1Buttons.find((b) => b.text().trim() === '上线').attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('enables deploy for space ADMIN even when touchesSyncNodes=true', async () => {
    const wrapper = mountWorkflowList({
      role: 'ADMIN',
      workflows: [
        { id: 1, workflowName: 'wf_sync_changed', status: 'offline', workflowCode: 9001, touchesSyncNodes: true }
      ]
    })
    await flushPromises()

    const rowTip = wrapper.find('.el-table__body-wrapper tbody tr .tooltip-stub')
    expect(rowTip.attributes('data-disabled')).toBe('true')
    expect(rowTip.find('button').attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('disables WorkflowDetail header deploy for DEVELOPER only when touchesSyncNodes=true and keeps online/offline enabled', async () => {
    const detail = {
      workflow: {
        id: 1,
        spaceId: 7,
        workflowName: 'wf_sync',
        status: 'online',
        workflowCode: 9001,
        currentVersionId: 102,
        touchesSyncNodes: true
      },
      taskRelations: [],
      versions: [
        { id: 101, versionNo: 1, snapshotSchemaVersion: 3, rollbackTouchesSyncNodes: true },
        { id: 102, versionNo: 2, snapshotSchemaVersion: 3, rollbackTouchesSyncNodes: false }
      ],
      publishRecords: [],
      recentInstances: []
    }
    const wrapper = mountWorkflowDetail({ role: 'DEVELOPER', detail })
    await flushPromises()

    const headerActions = wrapper.find('.header .actions')
    const deployTip = headerActions.find('.tooltip-stub')
    expect(deployTip.attributes('data-content')).toBe(SYNC_PUBLISH_DISABLED_TIP)
    expect(deployTip.attributes('data-disabled')).toBe('false')
    expect(deployTip.find('button').attributes('disabled')).toBeDefined()

    const headerButtons = headerActions.findAll('button')
    expect(headerButtons.find((b) => b.text().trim() === '下线').attributes('disabled')).toBeUndefined()
    expect(headerButtons.find((b) => b.text().trim() === '执行').attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('rollbackDisabledReason blocks DEVELOPER only when rollbackTouchesSyncNodes=true', () => {
    const vSyncChanged = { id: 101, snapshotSchemaVersion: 3, rollbackTouchesSyncNodes: true }
    const vSqlOnly = { id: 102, snapshotSchemaVersion: 3, rollbackTouchesSyncNodes: false }

    expect(rollbackDisabledReason(vSyncChanged, 103, { isSpaceAdmin: false })).toBe(SYNC_PUBLISH_DISABLED_TIP)
    expect(rollbackDisabledReason(vSqlOnly, 103, { isSpaceAdmin: false })).toBe('')
    expect(rollbackDisabledReason(vSyncChanged, 103, { isSpaceAdmin: true })).toBe('')
  })
})
