import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import { executeWorkflowInstance, getWorkflowExecutionTasks, createSpaceExecutionApi } from '@/api/execution'
import WorkflowInstanceTable from '../WorkflowInstanceTable.vue'

const spaceClients = {}
vi.mock('@/api/execution', () => {
  const executeWorkflowInstance = vi.fn()
  const getWorkflowExecutionTasks = vi.fn()
  const createSpaceExecutionApi = vi.fn((spaceId) => {
    if (!spaceClients[spaceId]) {
      spaceClients[spaceId] = {
        executeWorkflowInstance: vi.fn(),
        getWorkflowExecutionTasks: vi.fn()
      }
    }
    return spaceClients[spaceId]
  })
  return { executeWorkflowInstance, getWorkflowExecutionTasks, createSpaceExecutionApi }
})
enableAutoUnmount(afterEach)
afterEach(() => {
  vi.useRealTimers()
  vi.resetAllMocks()
  Object.keys(spaceClients).forEach((k) => delete spaceClients[k])
})

const instance = { workflowId: 10, workflowName: '同步', instanceId: 456, expandable: true, workflowOnline: true }
const task = { taskInstanceId: 8001, dolphinTaskCode: 7001, taskName: '入库', flag: 'YES' }
const render = async (status, overrides = {}) => {
  const wrapper = mount(WorkflowInstanceTable, {
    props: { expandable: true, instances: [{ ...instance, status, ...overrides }] },
    global: {
      stubs: { ElDialog: { template: '<section><slot /><footer><slot name="footer" /></footer></section>' } }
    }
  })
  await flushPromises()
  return wrapper
}
const buttons = wrapper => wrapper.findAll('button.el-button').map(button => button.text())
const click = async (wrapper, label) => {
  await wrapper.findAll('button').find(button => button.text() === label).trigger('click')
  await flushPromises()
}
const expand = async wrapper => {
  await wrapper.get('.el-table__expand-icon').trigger('click')
  await flushPromises()
}

it.each([
  ['running', ['停止']], ['success', ['重跑']], ['killed', ['重跑']],
  ['failed', ['重跑', '从失败处重跑']], ['paused', []], ['pending', []]
])('shows valid actions for %s', async (status, expected) => {
  getWorkflowExecutionTasks.mockResolvedValue([task])
  const wrapper = await render(status)
  expect(buttons(wrapper)).toEqual(expected)
  await expand(wrapper)
  expect(buttons(wrapper).includes('运行')).toBe(expected.includes('重跑'))
})

it('hides reruns for offline workflows and failures before submission', async () => {
  expect(buttons(await render('failed', { workflowOnline: false }))).toEqual([])
  expect(buttons(await render('failed', { expandable: false, instanceId: null }))).toEqual([])
})

it.each([
  ['failed', '从失败处重跑', 'START_FAILURE_TASK_PROCESS'],
  ['success', '重跑', 'REPEAT_RUNNING'],
  ['running', '停止', 'STOP']
])('requires confirmation for %s instance action', async (status, label, action) => {
  const wrapper = await render(status)
  await click(wrapper, label)
  await click(wrapper, '取消')
  await click(wrapper, label)
  expect(executeWorkflowInstance).not.toHaveBeenCalled()
  await click(wrapper, '确认' + label)
  expect(executeWorkflowInstance).toHaveBeenCalledWith(10, 456, action, undefined)
  expect(wrapper.emitted('refresh')).toHaveLength(1)
})

it('refreshes once more when Dolphin still shows the original state', async () => {
  const wrapper = await render('running')
  await click(wrapper, '停止')
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
  await click(wrapper, '确认停止')
  expect(wrapper.emitted('refresh')).toHaveLength(1)
  vi.advanceTimersByTime(5000)
  expect(wrapper.emitted('refresh')).toHaveLength(2)
})

it.each(['TASK_ONLY', 'TASK_POST'])('confirms %s with the task code and reloads on refresh', async scope => {
  getWorkflowExecutionTasks.mockResolvedValue([task])
  const wrapper = await render('success')
  await expand(wrapper)
  await click(wrapper, '运行')
  expect(wrapper.findAll('label').map(label => label.text())).toEqual(['只跑本节点', '加下游'])
  if (scope === 'TASK_POST') await wrapper.get('input[value="TASK_POST"]').setValue()
  expect(executeWorkflowInstance).not.toHaveBeenCalled()
  await click(wrapper, '确认运行')
  expect(executeWorkflowInstance).toHaveBeenCalledWith(10, 456, scope, 7001)
  expect(wrapper.emitted('refresh')).toHaveLength(1)
  await wrapper.setProps({ instances: [{ ...instance, status: 'running' }] })
  await flushPromises()
  await expand(wrapper)
  expect(getWorkflowExecutionTasks).toHaveBeenCalledTimes(2)
})

it.each([
  ['从产出任务重跑', 'TASK_POST', 7001],
  ['重跑检查', 'TASK_ONLY', 7002]
])('shows rule values under the producer and submits %s', async (label, action, code) => {
  const producer = { ...task, platformTaskId: 11 }
  const check = {
    taskInstanceId: 8002, dolphinTaskCode: 7002, flag: 'YES', taskName: '质量检查：orders',
    qualityNodeActive: true, qualityProducerTaskId: 11, qualityProducerTaskCode: 7001,
    qualityResults: [{ rule: '行数下限 ≥ 100', status: 'FAIL', actualValue: '50' }]
  }
  getWorkflowExecutionTasks.mockResolvedValue([producer, { ...task, taskName: '独立任务' }, check])
  const wrapper = await render('failed')
  await expand(wrapper)
  const names = wrapper.findAll('td').map(item => item.text())
  expect(names.indexOf('↳ 质量检查：orders')).toBeLessThan(names.indexOf('独立任务'))
  expect(wrapper.text()).toContain('实际 50')
  await click(wrapper, label)
  expect(wrapper.findAll('label')).toHaveLength(0)
  await click(wrapper, '确认' + label)
  expect(executeWorkflowInstance).toHaveBeenCalledWith(10, 456, action, code)
})

it('folds superseded attempts and retains their logs without run buttons', async () => {
  getWorkflowExecutionTasks.mockResolvedValue([{ ...task, taskInstanceId: 3, taskName: '旧记录', flag: 'NO' }, task])
  const wrapper = await render('failed')
  await expand(wrapper)
  expect(wrapper.text()).not.toContain('旧记录')
  expect(wrapper.text()).toContain('入库')
  await click(wrapper, '历史（1）')
  expect(wrapper.text()).toContain('旧记录')
  expect(buttons(wrapper).filter(label => label === '日志')).toHaveLength(2)
  expect(buttons(wrapper).filter(label => label === '运行')).toHaveLength(1)
  await click(wrapper, '收起历史（1）')
  expect(wrapper.text()).not.toContain('旧记录')
})

it('uses per-row permissions and row spaceId client in cross-space mode instead of default canWrite', async () => {
  createSpaceExecutionApi.mockImplementation((spaceId) => {
    if (!spaceClients[spaceId]) {
      spaceClients[spaceId] = {
        executeWorkflowInstance: vi.fn(),
        getWorkflowExecutionTasks: vi.fn().mockResolvedValue([task])
      }
    }
    return spaceClients[spaceId]
  })
  const viewerRow = { ...instance, id: '1', spaceId: '2', spaceName: '只读空间', status: 'failed', canOperate: false }
  const devRow = { ...instance, id: '2', workflowId: 20, instanceId: 456, spaceId: '1', spaceName: '开发空间', status: 'failed', canOperate: true }
  const wrapper = mount(WorkflowInstanceTable, {
    props: {
      expandable: true,
      rowScopedPermissions: true,
      showSpace: true,
      instances: [viewerRow, devRow]
    },
    global: {
      stubs: {
        RouterLink: { template: '<a><slot /></a>' },
        ElDialog: { template: '<section><slot /><footer><slot name="footer" /></footer></section>' }
      }
    }
  })
  await flushPromises()
  // Only devRow gets rerun actions; viewerRow gets NONE even without DevelopmentScope!
  expect(buttons(wrapper)).toEqual(['重跑', '从失败处重跑'])
  await click(wrapper, '从失败处重跑')
  await click(wrapper, '确认从失败处重跑')
  expect(createSpaceExecutionApi).toHaveBeenCalledWith('1', expect.anything())
  expect(spaceClients['1'].executeWorkflowInstance).toHaveBeenCalledWith(20, 456, 'START_FAILURE_TASK_PROCESS', undefined)

  // Expanding viewerRow still calls spaceId='2' client for tasks
  spaceClients['2'] = { executeWorkflowInstance: vi.fn(), getWorkflowExecutionTasks: vi.fn().mockResolvedValue([task]) }
  await wrapper.findAll('.el-table__expand-icon')[0].trigger('click')
  await flushPromises()
  expect(createSpaceExecutionApi).toHaveBeenCalledWith('2', expect.anything())
  expect(spaceClients['2'].getWorkflowExecutionTasks).toHaveBeenCalledWith(10, 456)
})
