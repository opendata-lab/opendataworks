import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import { executeWorkflowInstance, getWorkflowExecutionTasks } from '@/api/execution'
import WorkflowInstanceTable from '../WorkflowInstanceTable.vue'

vi.mock('@/api/execution', () => ({ executeWorkflowInstance: vi.fn(), getWorkflowExecutionTasks: vi.fn() }))
enableAutoUnmount(afterEach)
afterEach(() => {
  vi.useRealTimers()
  vi.resetAllMocks()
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
