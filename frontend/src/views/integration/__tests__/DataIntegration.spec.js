import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

const { taskApi, workflowApi, drawerOpenSpy } = vi.hoisted(() => ({
  taskApi: {
    list: vi.fn(),
    getDolphinWebuiConfig: vi.fn()
  },
  workflowApi: {
    list: vi.fn()
  },
  drawerOpenSpy: vi.fn()
}))

vi.mock('@/api/task', () => ({ taskApi }))
vi.mock('@/api/workflow', () => ({ workflowApi }))
vi.mock('@/demo/runtime', () => ({ isDemoMode: false, showDemoReadonlyMessage: vi.fn() }))
vi.mock('@/components/TaskEditDrawer.vue', () => ({
  default: {
    name: 'TaskEditDrawer',
    template: '<div class="task-edit-drawer-stub" />',
    setup(_, { expose }) {
      expose({ open: drawerOpenSpy })
      return {}
    }
  }
}))

import DataIntegration from '../DataIntegration.vue'
import TaskTable from '@/views/tasks/TaskTable.vue'

describe('DataIntegration', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    taskApi.list.mockResolvedValue({ records: [], total: 0 })
    taskApi.getDolphinWebuiConfig.mockResolvedValue({ webuiUrl: '' })
    workflowApi.list.mockResolvedValue({ records: [] })
  })

  it('filters tasks by SEATUNNEL and opens TaskEditDrawer with SEATUNNEL as default node type', async () => {
    const wrapper = mount(DataIntegration, {
      global: {
        config: { warnHandler: () => {} }
      }
    })
    await flushPromises()

    expect(taskApi.list).toHaveBeenCalledWith(expect.objectContaining({
      dolphinNodeType: 'SEATUNNEL'
    }))

    const createBtn = wrapper.findAll('button').find((btn) => btn.text().includes('新建任务'))
    expect(createBtn).toBeTruthy()
    await createBtn.trigger('click')

    expect(drawerOpenSpy).toHaveBeenCalledTimes(1)
    expect(drawerOpenSpy).toHaveBeenCalledWith(null, expect.objectContaining({
      dolphinNodeType: 'SEATUNNEL'
    }))

    wrapper.unmount()
  })

  it('keeps default behavior for generic TaskTable without nodeType prop', async () => {
    const wrapper = mount(TaskTable, {
      global: {
        config: { warnHandler: () => {} }
      }
    })
    await flushPromises()

    const listParams = taskApi.list.mock.calls[0][0]
    expect(listParams).not.toHaveProperty('dolphinNodeType')

    const createBtn = wrapper.findAll('button').find((btn) => btn.text().includes('新建任务'))
    await createBtn.trigger('click')

    expect(drawerOpenSpy).toHaveBeenCalledWith(null, {})

    wrapper.unmount()
  })
})
