import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ref } from 'vue'
import { flushPromises, shallowMount } from '@vue/test-utils'

const { handleForbidden, handleUnauthorized, messageError, messageWarning } = vi.hoisted(() => ({
  handleForbidden: vi.fn(),
  handleUnauthorized: vi.fn(),
  messageError: vi.fn(),
  messageWarning: vi.fn(),
}))

vi.mock('@/utils/authRedirect', () => ({ handleForbidden, handleUnauthorized }))
vi.mock('@/demo/runtime', () => ({ isDemoMode: false }))
vi.mock('@/demo/mockServer', () => ({ demoAdapter: vi.fn() }))
vi.mock('element-plus', async (importOriginal) => {
  const actual = await importOriginal()
  const msg = Object.assign(vi.fn(), {
    success: vi.fn(),
    warning: messageWarning,
    error: messageError,
    info: vi.fn(),
  })
  return {
    ...actual,
    ElMessage: msg,
  }
})

import request from '@/utils/request'
import { taskApi } from '@/api/task'
import { workflowApi } from '@/api/workflow'

vi.mock('@/views/spaces/development', () => ({
  useDevelopment: () => ({ taskApi, workflowApi, space: { projectCode: '99' } }),
}))
import WorkflowCreateDrawer from '../WorkflowCreateDrawer.vue'
import { useInlineFieldEditing } from '../composables/useInlineFieldEditing'

const originalAdapter = request.defaults.adapter

const createHttpError = (config, status, data = {}) => {
  const error = new Error(`Request failed with status code ${status}`)
  error.config = config
  error.response = { status, data, config }
  return error
}

describe('Dolphin task group loading error notifications', () => {
  beforeEach(() => {
    handleUnauthorized.mockClear()
    messageError.mockClear()
    messageWarning.mockClear()
  })

  afterEach(() => {
    request.defaults.adapter = originalAdapter
    vi.restoreAllMocks()
  })

  it('shows exactly one error toast and no warning when WorkflowCreateDrawer fails to load task groups', async () => {
    request.defaults.adapter = async (config) => {
      if (config.url === '/v1/dolphin/task-groups') {
        throw createHttpError(config, 500, { code: 500, message: 'Dolphin 任务组查询失败' })
      }
      if (config.url === '/v1/tasks') {
        return {
          status: 200,
          config,
          headers: {},
          data: { code: 200, data: { records: [] } },
        }
      }
      return { status: 200, config, headers: {}, data: { code: 200, data: null } }
    }

    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {})
    const wrapper = shallowMount(WorkflowCreateDrawer, {
      props: { modelValue: false },
      global: {
        config: { warnHandler: () => {} },
        directives: { loading: {} },
      },
    })

    try {
      await wrapper.setProps({ modelValue: true })
      await flushPromises()

      expect(messageError).toHaveBeenCalledTimes(1)
      expect(messageError).toHaveBeenCalledWith('Dolphin 任务组查询失败')
      expect(messageWarning).not.toHaveBeenCalled()
      expect(consoleError).toHaveBeenCalledWith('加载任务组失败', expect.any(Error))
    } finally {
      wrapper.unmount()
    }
  })

  it('shows exactly one error toast and no warning when useInlineFieldEditing fails to load task groups', async () => {
    request.defaults.adapter = async (config) => {
      if (config.url === '/v1/dolphin/task-groups') {
        throw createHttpError(config, 500, { code: 500, message: 'Dolphin 任务组查询失败' })
      }
      return { status: 200, config, headers: {}, data: { code: 200, data: null } }
    }

    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {})
    const editing = useInlineFieldEditing({
      workflow: ref({ workflow: { id: 1, taskGroupName: 'tg_default' } }),
      workflowTaskIds: ref([]),
      loadWorkflowDetail: vi.fn(),
      buildDolphinConfigParams: () => ({}),
    })

    await editing.startEditTaskGroup()

    expect(messageError).toHaveBeenCalledTimes(1)
    expect(messageError).toHaveBeenCalledWith('Dolphin 任务组查询失败')
    expect(messageWarning).not.toHaveBeenCalled()
    expect(editing.taskGroupsLoading.value).toBe(false)
    expect(consoleError).toHaveBeenCalledWith('加载任务组失败', expect.any(Error))
  })

  it('shows no warning or error toast on 401 when loading task groups', async () => {
    request.defaults.adapter = async (config) => {
      if (config.url === '/v1/dolphin/task-groups') {
        throw createHttpError(config, 401, { message: '未登录' })
      }
      return { status: 200, config, headers: {}, data: { code: 200, data: null } }
    }

    vi.spyOn(console, 'error').mockImplementation(() => {})
    const editing = useInlineFieldEditing({
      workflow: ref({ workflow: { id: 1, taskGroupName: '' } }),
      workflowTaskIds: ref([]),
      loadWorkflowDetail: vi.fn(),
      buildDolphinConfigParams: () => ({}),
    })

    await editing.loadTaskGroupOptions()

    expect(handleUnauthorized).toHaveBeenCalledTimes(1)
    expect(messageError).not.toHaveBeenCalled()
    expect(messageWarning).not.toHaveBeenCalled()
  })
})
