// 运行时挂载冒烟（WorkflowDetail 有状态切片的安全网，同 DataStudio 套路）。
// shallowMount 执行完整 script setup / computed / onMounted（子组件 stub），
// 若后续抽 composable 破坏引用或响应式接线，挂载/渲染会抛错、本测试失败。
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'

const { apiStub } = vi.hoisted(() => {
  const apiStub = () =>
    new Proxy(
      {},
      {
        get: () => () =>
          Promise.resolve({ data: null, records: [], total: 0, code: 0, success: true }),
      }
    )
  return { apiStub }
})

const { getWorkflowExecutionInstances } = vi.hoisted(() => ({
  getWorkflowExecutionInstances: vi.fn(() => Promise.resolve({ records: [], total: 0 })),
}))

vi.mock('@/api/task', () => ({ taskApi: apiStub() }))
vi.mock('@/api/settings', () => ({ settingsApi: apiStub() }))
vi.mock('@/api/execution', () => ({
  getWorkflowExecutionInstances,
  getWorkflowExecutionTasks: vi.fn(() => Promise.resolve([])),
}))

vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { id: '1' }, query: {}, path: '/workflows/1', name: 'workflow-detail' }),
  useRouter: () => ({ push: vi.fn(), replace: vi.fn() }),
}))

vi.mock('element-plus', async (importOriginal) => {
  const actual = await importOriginal()
  const msg = Object.assign(vi.fn(), {
    success: vi.fn(),
    warning: vi.fn(),
    error: vi.fn(),
    info: vi.fn(),
    closeAll: vi.fn(),
  })
  return {
    ...actual,
    ElMessage: msg,
    ElMessageBox: { ...actual.ElMessageBox, confirm: vi.fn(() => Promise.resolve()), alert: vi.fn(() => Promise.resolve()) },
  }
})

import { ElMessage, ElMessageBox } from 'element-plus'
import dayjs from 'dayjs'
import request from '@/utils/request'
import WorkflowDetail from '../WorkflowDetail.vue'
import WorkflowList from '../WorkflowList.vue'
import WorkflowBackfillDialog from '../WorkflowBackfillDialog.vue'
import RunsPanel from '@/views/executions/RunsPanel.vue'

class NoopObserver {
  observe() {}
  unobserve() {}
  disconnect() {}
  takeRecords() {
    return []
  }
}

const mountDetail = () =>
  shallowMount(WorkflowDetail, {
    global: {
      stubs: {
        ElCard: { template: '<div><slot name="header" /><slot /></div>' },
        ElTabs: { template: '<div><slot /></div>' },
        ElTabPane: { template: '<div><slot /></div>' },
        WorkflowTaskManager: true,
        WorkflowBackfillDialog: true,
        WorkflowVersionComparePanel: true,
        WorkflowPublishPreviewDialog: true,
        RunsPanel: true,
        QuartzCronBuilder: true,
      },
      config: { warnHandler: () => {} },
      directives: { loading: {} },
    },
  })

const originalAdapter = request.defaults.adapter
const respond = (config, data) => ({ config, data: { code: 200, data } })

beforeEach(() => {
  vi.stubGlobal('IntersectionObserver', NoopObserver)
  vi.stubGlobal('ResizeObserver', NoopObserver)
  getWorkflowExecutionInstances.mockClear()
  request.defaults.adapter = async (config) => respond(config, {
    workflow: { id: 1 },
    records: [],
    total: 0,
  })
})

afterEach(() => {
  request.defaults.adapter = originalAdapter
  vi.unstubAllGlobals()
})

describe('WorkflowDetail runtime mount smoke', () => {

  it('mounts and renders without throwing (setup + computed + onMounted)', () => {
    const wrapper = mountDetail()
    expect(wrapper.exists()).toBe(true)
    wrapper.unmount()
  })

  it('does not mount RunsPanel until the executions tab is opened', () => {
    const wrapper = mountDetail()
    expect(wrapper.findComponent(RunsPanel).exists()).toBe(false)
    wrapper.unmount()
  })

  // 作用域断言：运行记录页签固定锁定当前工作流，切到 executions 时才挂载 RunsPanel 并传 fixedWorkflowId。
  it('scopes execution history to the current workflow via RunsPanel', async () => {
    const wrapper = mountDetail()
    wrapper.vm.workflow = { workflow: { id: 42 } }
    wrapper.vm.activeTab = 'executions'
    await wrapper.vm.$nextTick()

    const panel = wrapper.findComponent(RunsPanel)
    expect(panel.exists()).toBe(true)
    expect(panel.props('mode')).toBe('workflow')
    expect(panel.props('fixedWorkflowId')).toBe(42)
    wrapper.unmount()
  })
})

describe.each([
  ['WorkflowDetail', mountDetail],
  ['WorkflowList', () => shallowMount(WorkflowList, {
    global: { config: { warnHandler: () => {} }, directives: { loading: {} } },
  })],
])('%s publish errors', (_view, mount) => {
  it.each([
    ['deploy', '/publish', false, false],
    ['continue without repair', '/publish', true, true],
    ['repair metadata', '/publish/repair-metadata', true, false],
    ['load publish preview', '/publish/preview', false, false],
  ])('shows one backend message when %s fails', async (_action, path, needsRepair, continueWithoutRepair) => {
    const wrapper = mount()
    const handleMountRequest = request.defaults.adapter
    const message = '任务[t_env_only_a] 缺少 datasourceId 元数据(数据源=ds_only_a)'
    const failedRequest = vi.fn()
    request.defaults.adapter = async (config) => {
      if (config.url === `/v1/workflows/1${path}`) {
        failedRequest()
        throw Object.assign(new Error('Request failed with status code 400'), {
          config,
          response: { status: 400, data: { message }, config },
        })
      }
      if (config.url === '/v1/workflows/1/publish/preview') {
        return respond(config, {
          canPublish: true,
          repairIssues: needsRepair ? [{ field: 'task.datasourceId', message }] : [],
        })
      }
      return handleMountRequest(config)
    }

    await flushPromises()
    ElMessage.error.mockClear()
    ElMessageBox.confirm.mockClear()
    if (continueWithoutRepair) {
      ElMessageBox.confirm.mockRejectedValueOnce('cancel')
    }
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {})
    try {
      await wrapper.vm.handleDeploy({ id: 1 })

      expect(ElMessageBox.confirm).toHaveBeenCalledTimes(needsRepair ? 1 : 0)
      expect(failedRequest).toHaveBeenCalledTimes(1)
      expect(ElMessage.error).toHaveBeenCalledTimes(1)
      expect(ElMessage.error).toHaveBeenCalledWith(message)
    } finally {
      consoleError.mockRestore()
      wrapper.unmount()
    }
  })
})

describe('Workflow real-adapter single-toast and loading recovery regressions', () => {
  it('shows one toast and clears loading when WorkflowDetail execute fails', async () => {
    const wrapper = mountDetail()
    const handleMountRequest = request.defaults.adapter
    const message = '工作流执行失败：Dolphin 节点不可达'
    request.defaults.adapter = async (config) => {
      if (config.url === '/v1/workflows/1/execute') {
        throw Object.assign(new Error('Request failed with status code 400'), {
          config,
          response: { status: 400, data: { code: 500, message }, config },
        })
      }
      return handleMountRequest(config)
    }

    await flushPromises()
    ElMessage.error.mockClear()
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {})
    try {
      await wrapper.vm.handleExecute({ id: 1, status: 'online' })
      expect(ElMessage.error).toHaveBeenCalledTimes(1)
      expect(ElMessage.error).toHaveBeenCalledWith(message)
      expect(wrapper.vm.getActionLoading(1, 'execute')).toBe(false)
    } finally {
      consoleError.mockRestore()
      wrapper.unmount()
    }
  })

  it('shows one toast and clears loading when WorkflowDetail saveGlobalParams fails', async () => {
    const wrapper = mountDetail()
    const handleMountRequest = request.defaults.adapter
    const message = '全局变量格式不合法'
    request.defaults.adapter = async (config) => {
      if (config.url === '/v1/workflows/1' && config.method === 'put') {
        throw Object.assign(new Error('Request failed with status code 400'), {
          config,
          response: { status: 400, data: { code: 500, message }, config },
        })
      }
      return handleMountRequest(config)
    }

    await flushPromises()
    ElMessage.error.mockClear()
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {})
    try {
      await wrapper.vm.saveGlobalParams()
      expect(ElMessage.error).toHaveBeenCalledTimes(1)
      expect(ElMessage.error).toHaveBeenCalledWith(message)
      expect(wrapper.vm.savingParams).toBe(false)
    } finally {
      consoleError.mockRestore()
      wrapper.unmount()
    }
  })

  it('shows one toast and clears loading when WorkflowList execute fails', async () => {
    const wrapper = shallowMount(WorkflowList, {
      global: { config: { warnHandler: () => {} }, directives: { loading: {} } },
    })
    const handleMountRequest = request.defaults.adapter
    const message = '列表触发执行失败：调度器繁忙'
    request.defaults.adapter = async (config) => {
      if (config.url === '/v1/workflows/1/execute') {
        throw Object.assign(new Error('Request failed with status code 400'), {
          config,
          response: { status: 400, data: { code: 500, message }, config },
        })
      }
      return handleMountRequest(config)
    }

    await flushPromises()
    ElMessage.error.mockClear()
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {})
    try {
      await wrapper.vm.handleExecute({ id: 1, status: 'online' })
      expect(ElMessage.error).toHaveBeenCalledTimes(1)
      expect(ElMessage.error).toHaveBeenCalledWith(message)
      expect(wrapper.vm.getActionLoading(1, 'execute')).toBe(false)
    } finally {
      consoleError.mockRestore()
      wrapper.unmount()
    }
  })

  it('shows one toast and clears submitting when WorkflowBackfillDialog submit fails through real workflowApi', async () => {
    const message = '补数失败：时间范围超出允许窗口'
    request.defaults.adapter = async (config) => {
      if (config.url === '/v1/workflows/1/backfill') {
        throw Object.assign(new Error('Request failed with status code 400'), {
          config,
          response: { status: 400, data: { code: 500, message }, config },
        })
      }
      return respond(config, {})
    }

    const wrapper = shallowMount(WorkflowBackfillDialog, {
      props: {
        modelValue: true,
        workflow: { id: 1, workflowName: 'wf_demo', workflowCode: 1001, status: 'online' },
      },
      global: { config: { warnHandler: () => {} } },
    })

    const format = 'YYYY-MM-DD HH:mm:ss'
    wrapper.vm.form.dateRange = [
      dayjs().subtract(2, 'day').format(format),
      dayjs().subtract(1, 'day').format(format),
    ]
    ElMessage.error.mockClear()
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {})
    try {
      await wrapper.vm.handleSubmit()
      expect(ElMessage.error).toHaveBeenCalledTimes(1)
      expect(ElMessage.error).toHaveBeenCalledWith(message)
      expect(wrapper.vm.submitting).toBe(false)
    } finally {
      consoleError.mockRestore()
      wrapper.unmount()
    }
  })
})
