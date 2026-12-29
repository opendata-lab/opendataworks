import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

vi.mock('vue-router', () => ({
  useRoute: () => ({ query: {}, path: '/integration' }),
  useRouter: () => ({ push: vi.fn(), replace: vi.fn() })
}))

import TaskTable from '../TaskTable.vue'

const tasks = [
  { id: 10, taskName: 'sync_orders', taskType: 'batch', engine: 'dolphin', dolphinNodeType: 'SEATUNNEL', status: 'draft' },
  { id: 11, taskName: 'dwd_orders', taskType: 'batch', engine: 'dolphin', dolphinNodeType: 'SQL', status: 'draft' }
]
const TooltipStub = {
  name: 'ElTooltip',
  props: ['content', 'disabled'],
  template: '<span class="tooltip-stub" :data-content="content" :data-disabled="String(Boolean(disabled))"><slot /></span>'
}
const mountTable = (role, nodeType = null, records = tasks) => mount(TaskTable, {
  props: { nodeType },
  global: {
    plugins: [ElementPlus],
    provide: {
      development: {
        space: { id: 7, role }, canWrite: true, isSpaceAdmin: role === 'ADMIN',
        taskApi: { list: vi.fn(() => Promise.resolve({ records, total: records.length })), getDolphinWebuiConfig: vi.fn(() => Promise.resolve({ webuiUrl: '' })), delete: vi.fn() },
        workflowApi: { list: vi.fn(() => Promise.resolve({ records: [] })) }, execution: {}
      }
    },
    stubs: { ElTooltip: TooltipStub, TaskEditDrawer: true },
    config: { warnHandler: () => {} }
  }
})
const findBtnTip = (root, text) => root.findAll('.tooltip-stub').find((t) => t.findAll('button').some((b) => b.text().trim() === text))

describe('TaskTable sync-node space-admin states', () => {
  beforeEach(() => vi.clearAllMocks())

  it('disables sync create/edit/delete for DEVELOPER with tooltips while keeping SQL enabled', async () => {
    const integration = mountTable('DEVELOPER', 'SEATUNNEL', [tasks[0]])
    await flushPromises()
    const createTip = findBtnTip(integration.find('.toolbar'), '新建任务')
    expect(createTip.attributes('data-content')).toBe('同步节点仅空间管理员可创建')
    expect(createTip.find('button').attributes('disabled')).toBeDefined()
    expect(integration.find('.toolbar').findAll('button').find((b) => b.text().trim() === '批量同步')).toBeUndefined()
    integration.unmount()

    const list = mountTable('DEVELOPER', null, tasks)
    await flushPromises()
    const rows = list.findAll('.el-table__body-wrapper tbody tr')
    expect(rows[0].findAll('button').find((b) => b.text().trim() === '编辑').attributes('disabled')).toBeDefined()
    expect(rows[0].findAll('button').find((b) => b.text().trim() === '删除').attributes('disabled')).toBeDefined()
    expect(rows[1].findAll('button').find((b) => b.text().trim() === '编辑').attributes('disabled')).toBeUndefined()
    expect(rows[1].findAll('button').find((b) => b.text().trim() === '删除').attributes('disabled')).toBeUndefined()
    list.unmount()
  })

  it('enables sync create/edit/delete for space ADMIN', async () => {
    const wrapper = mountTable('ADMIN', 'SEATUNNEL', [tasks[0]])
    await flushPromises()
    expect(findBtnTip(wrapper.find('.toolbar'), '新建任务').find('button').attributes('disabled')).toBeUndefined()
    const batchBtn = wrapper.find('.toolbar').findAll('button').find((b) => b.text().trim() === '批量同步')
    expect(batchBtn).toBeTruthy()
    await batchBtn.trigger('click')
    expect(wrapper.emitted('batch-sync')).toHaveLength(1)
    const rowBtns = wrapper.find('.el-table__body-wrapper tbody tr').findAll('button')
    expect(rowBtns.find((b) => b.text().trim() === '编辑').attributes('disabled')).toBeUndefined()
    expect(rowBtns.find((b) => b.text().trim() === '删除').attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })
})
