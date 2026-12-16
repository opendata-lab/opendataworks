import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import { getTaskInstanceLog } from '@/api/execution'
import TaskInstanceLogDialog from '../TaskInstanceLogDialog.vue'

vi.mock('@/api/execution', () => ({ getTaskInstanceLog: vi.fn() }))
enableAutoUnmount(afterEach)
afterEach(() => vi.resetAllMocks())

const mountDialog = (status = 'running') => mount(TaskInstanceLogDialog, {
  props: { workflowId: 10, instanceId: 9001, task: { taskInstanceId: 456, taskName: '批同步', status } },
  global: {
    stubs: { ElDialog: { template: '<section><slot /><footer><slot name="footer" /></footer></section>' } }
  }
})

const clickButton = (wrapper, label) => wrapper.findAll('button')
  .find((button) => button.text() === label).trigger('click')

it('loads from zero on open and appends the next page', async () => {
  getTaskInstanceLog
    .mockResolvedValueOnce({ content: 'first\r\n', nextSkipLineNum: 1000, hasMore: true })
    .mockResolvedValueOnce({ content: 'second\r\n', nextSkipLineNum: 1001, hasMore: false })
  const wrapper = mountDialog()
  await flushPromises()

  expect(getTaskInstanceLog).toHaveBeenNthCalledWith(1, 10, 9001, 456, { skipLineNum: 0 })
  await clickButton(wrapper, '加载更多')
  await flushPromises()

  expect(getTaskInstanceLog).toHaveBeenNthCalledWith(2, 10, 9001, 456, { skipLineNum: 1000 })
  expect(wrapper.get('pre').element.textContent).toBe('first\r\nsecond\r\n')
  expect(wrapper.text()).not.toContain('加载更多')
})

it('refreshes from the current offset and appends new output', async () => {
  getTaskInstanceLog
    .mockResolvedValueOnce({ content: 'first\n', nextSkipLineNum: 1, hasMore: false })
    .mockResolvedValueOnce({ content: 'new\n', nextSkipLineNum: 2, hasMore: false })
  const wrapper = mountDialog()
  await flushPromises()

  await clickButton(wrapper, '刷新')
  await flushPromises()

  expect(getTaskInstanceLog).toHaveBeenNthCalledWith(2, 10, 9001, 456, { skipLineNum: 1 })
  expect(wrapper.get('pre').element.textContent).toBe('first\nnew\n')
})

it('refreshes a header-only log without duplicating the header', async () => {
  const header = '[LOG-PATH]: /task.log, [HOST]:  worker\n'
  getTaskInstanceLog
    .mockResolvedValueOnce({ content: header, nextSkipLineNum: 0, hasMore: false })
    .mockResolvedValueOnce({ content: `${header}new\r\n`, nextSkipLineNum: 1, hasMore: false })
  const wrapper = mountDialog()
  await flushPromises()

  await clickButton(wrapper, '刷新')
  await flushPromises()

  expect(getTaskInstanceLog).toHaveBeenNthCalledWith(2, 10, 9001, 456, { skipLineNum: 0 })
  expect(wrapper.get('pre').element.textContent).toBe(`${header}new\r\n`)
})

it('scrolls a failed task log to the end on open, but not a running one', async () => {
  const spy = vi.spyOn(HTMLElement.prototype, 'scrollHeight', 'get').mockReturnValue(900)
  getTaskInstanceLog.mockResolvedValue({ content: 'a\nERROR boom\n', nextSkipLineNum: 2, hasMore: true })

  const failed = mountDialog('failed')
  await flushPromises()
  expect(failed.find('pre').element.scrollTop).toBe(900)

  const running = mountDialog('running')
  await flushPromises()
  expect(running.find('pre').element.scrollTop).toBe(0)
  spy.mockRestore()
})
