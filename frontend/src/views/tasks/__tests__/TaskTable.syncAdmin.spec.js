import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

vi.mock('vue-router', () => ({
  useRoute: () => ({ query: {}, path: '/integration' }),
  useRouter: () => ({ push: vi.fn(), replace: vi.fn() })
}))

import TaskTable from '../TaskTable.vue'

const sampleTasks = [
  {
    id: 10,
    taskName: 'sync_orders',
    taskType: 'batch',
    engine: 'dolphin',
    dolphinNodeType: 'SEATUNNEL',
    status: 'draft'
  },
  {
    id: 11,
    taskName: 'dwd_orders',
    taskType: 'batch',
    engine: 'dolphin',
    dolphinNodeType: 'SQL',
    status: 'draft'
  }
]

const TooltipStub = {
  name: 'ElTooltip',
  props: ['content', 'disabled'],
  template: '<span class="tooltip-stub" :data-content="content" :data-disabled="String(Boolean(disabled))"><slot /></span>'
}

const mountTaskTable = ({ role, nodeType = null, records = sampleTasks }) => {
  const isSpaceAdmin = role === 'ADMIN'
  const taskApi = {
    list: vi.fn(() => Promise.resolve({ records, total: records.length })),
    getDolphinWebuiConfig: vi.fn(() => Promise.resolve({ webuiUrl: '' })),
    delete: vi.fn(() => Promise.resolve())
  }
  const workflowApi = {
    list: vi.fn(() => Promise.resolve({ records: [] }))
  }
  return mount(TaskTable, {
    props: { nodeType },
    global: {
      plugins: [ElementPlus],
      provide: {
        development: {
          space: { id: 7, role },
          canWrite: role === 'DEVELOPER' || role === 'ADMIN',
          isSpaceAdmin,
          taskApi,
          workflowApi,
          execution: {}
        }
      },
      stubs: {
        ElTooltip: TooltipStub,
        TaskEditDrawer: true
      },
      config: { warnHandler: () => {} }
    }
  })
}

const findButtonTooltip = (root, buttonText) => (
  root.findAll('.tooltip-stub').find((tip) => tip.findAll('button').some((btn) => btn.text().trim() === buttonText))
)

describe('TaskTable sync-node space-admin states', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('disables sync task creation, edit, and delete for DEVELOPER with tooltips', async () => {
    const wrapper = mountTaskTable({
      role: 'DEVELOPER',
      nodeType: 'SEATUNNEL',
      records: [sampleTasks[0]]
    })
    await flushPromises()

    // Toolbar create button in DataIntegration (nodeType=SEATUNNEL)
    const toolbarTooltip = findButtonTooltip(wrapper.find('.toolbar'), '新建任务')
    expect(toolbarTooltip).toBeTruthy()
    expect(toolbarTooltip.attributes('data-content')).toBe('同步节点仅空间管理员可创建')
    expect(toolbarTooltip.attributes('data-disabled')).toBe('false')
    expect(toolbarTooltip.find('button').attributes('disabled')).toBeDefined()

    // Sync row edit & delete disabled with tooltips
    const rowTooltips = wrapper.findAll('.el-table__body-wrapper .tooltip-stub')
    const editTip = rowTooltips.find((n) => n.attributes('data-content') === '同步节点仅空间管理员可编辑')
    const deleteTip = rowTooltips.find((n) => n.attributes('data-content') === '同步节点仅空间管理员可删除')
    expect(editTip).toBeTruthy()
    expect(editTip.attributes('data-disabled')).toBe('false')
    expect(editTip.find('button').attributes('disabled')).toBeDefined()
    expect(deleteTip).toBeTruthy()
    expect(deleteTip.find('button').attributes('disabled')).toBeDefined()
    wrapper.unmount()
  })

  it('keeps SQL task create/edit/delete enabled for DEVELOPER while disabling SEATUNNEL rows', async () => {
    const wrapper = mountTaskTable({
      role: 'DEVELOPER',
      nodeType: null,
      records: sampleTasks
    })
    await flushPromises()

    const toolbarTooltip = findButtonTooltip(wrapper.find('.toolbar'), '新建任务')
    expect(toolbarTooltip).toBeTruthy()
    expect(toolbarTooltip.attributes('data-disabled')).toBe('true')
    expect(toolbarTooltip.find('button').attributes('disabled')).toBeUndefined()

    const rows = wrapper.findAll('.el-table__body-wrapper tbody tr')
    expect(rows.length).toBe(2)

    // Row 0: SEATUNNEL -> edit & delete disabled
    const syncButtons = rows[0].findAll('button')
    expect(syncButtons.find((b) => b.text().trim() === '编辑').attributes('disabled')).toBeDefined()
    expect(syncButtons.find((b) => b.text().trim() === '删除').attributes('disabled')).toBeDefined()

    // Row 1: SQL -> edit & delete enabled
    const sqlButtons = rows[1].findAll('button')
    expect(sqlButtons.find((b) => b.text().trim() === '编辑').attributes('disabled')).toBeUndefined()
    expect(sqlButtons.find((b) => b.text().trim() === '删除').attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('enables sync task create, edit, and delete for space ADMIN', async () => {
    const wrapper = mountTaskTable({
      role: 'ADMIN',
      nodeType: 'SEATUNNEL',
      records: [sampleTasks[0]]
    })
    await flushPromises()

    const toolbarTooltip = findButtonTooltip(wrapper.find('.toolbar'), '新建任务')
    expect(toolbarTooltip).toBeTruthy()
    expect(toolbarTooltip.attributes('data-disabled')).toBe('true')
    expect(toolbarTooltip.find('button').attributes('disabled')).toBeUndefined()

    const rows = wrapper.findAll('.el-table__body-wrapper tbody tr')
    const syncButtons = rows[0].findAll('button')
    expect(syncButtons.find((b) => b.text().trim() === '编辑').attributes('disabled')).toBeUndefined()
    expect(syncButtons.find((b) => b.text().trim() === '删除').attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })
})
