import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'

const { apiStub } = vi.hoisted(() => {
  const apiStub = () =>
    new Proxy({}, { get: () => () => Promise.resolve({ data: null, records: [], total: 0 }) })
  return { apiStub }
})

vi.mock('@/api/task', () => ({ taskApi: apiStub() }))
vi.mock('@/api/settings', () => ({ settingsApi: apiStub() }))
vi.mock('@/api/execution', () => ({
  getWorkflowExecutionInstances: vi.fn(() => Promise.resolve({ records: [], total: 0 })),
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

import { ElMessage } from 'element-plus'
import WorkflowDetail from '../WorkflowDetail.vue'

class NoopObserver {
  observe() {}
  unobserve() {}
  disconnect() {}
  takeRecords() { return [] }
}

const createWorkflowApiMock = (detailWorkflow) => ({
  detail: vi.fn(() => Promise.resolve({ workflow: detailWorkflow, taskRelations: [], versions: [], publishRecords: [] })),
  ownerOptions: vi.fn(() => Promise.resolve([
    { id: 5, displayName: 'Alice' },
    { id: 6, displayName: 'Bob Admin' },
  ])),
  updateOwner: vi.fn((_id, ownerUserId) => Promise.resolve({
    ...detailWorkflow,
    ownerUserId,
    ownerDisplayName: ownerUserId === 6 ? 'Bob Admin' : (ownerUserId === 5 ? 'Alice' : null),
  })),
  update: vi.fn(() => Promise.resolve(detailWorkflow)),
})

const mountWithDevelopment = ({ workflowApi, canWrite }) =>
  shallowMount(WorkflowDetail, {
    global: {
      provide: {
        development: {
          workflowApi,
          taskApi: apiStub(),
          execution: { getWorkflowExecutionInstances: vi.fn(() => Promise.resolve({ records: [], total: 0 })) },
          space: { id: 1, name: 'Space A' },
          canWrite,
        },
      },
      stubs: {
        WorkflowTaskManager: true,
        WorkflowBackfillDialog: true,
        WorkflowVersionComparePanel: true,
        WorkflowPublishPreviewDialog: true,
        WorkflowInstanceTable: true,
        QuartzCronBuilder: true,
      },
      config: { warnHandler: () => {} },
      directives: { loading: {} },
    },
  })

beforeEach(() => {
  vi.stubGlobal('IntersectionObserver', NoopObserver)
  vi.stubGlobal('ResizeObserver', NoopObserver)
  ElMessage.success.mockClear()
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('WorkflowDetail owner display and dedicated update', () => {
  it('shows 未指定 when owner is empty and prevents editing for read-only viewer', async () => {
    const workflowApi = createWorkflowApiMock({ id: 1, workflowName: 'wf_ro', ownerUserId: null, ownerDisplayName: null })
    const wrapper = mountWithDevelopment({ workflowApi, canWrite: false })
    await flushPromises()

    expect(wrapper.vm.ownerDisplayText).toBe('未指定')
    expect(wrapper.vm.isEditingOwner).toBe(false)
    expect(workflowApi.ownerOptions).not.toHaveBeenCalled()
    expect(workflowApi.updateOwner).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('loads space owner options, transfers owner, and clears owner without calling workflowApi.update', async () => {
    const workflowApi = createWorkflowApiMock({ id: 1, workflowName: 'wf_dev', ownerUserId: 5, ownerDisplayName: 'Alice' })
    const wrapper = mountWithDevelopment({ workflowApi, canWrite: true })
    await flushPromises()

    expect(wrapper.vm.ownerDisplayText).toBe('Alice')

    await wrapper.vm.startEditOwner()
    expect(workflowApi.ownerOptions).toHaveBeenCalledTimes(1)
    expect(wrapper.vm.ownerOptions).toEqual([
      { id: 5, displayName: 'Alice' },
      { id: 6, displayName: 'Bob Admin' },
    ])
    expect(wrapper.vm.editingOwnerId).toBe(5)

    // Transfer to Bob Admin
    wrapper.vm.editingOwnerId = 6
    await wrapper.vm.saveOwnerField()
    expect(workflowApi.updateOwner).toHaveBeenCalledWith(1, 6)
    expect(workflowApi.update).not.toHaveBeenCalled()
    expect(wrapper.vm.ownerDisplayText).toBe('Bob Admin')
    expect(wrapper.vm.isEditingOwner).toBe(false)
    expect(ElMessage.success).toHaveBeenCalledWith('负责人更新成功')

    // Clear owner
    await wrapper.vm.startEditOwner()
    wrapper.vm.editingOwnerId = null
    await wrapper.vm.saveOwnerField()
    expect(workflowApi.updateOwner).toHaveBeenCalledWith(1, null)
    expect(wrapper.vm.ownerDisplayText).toBe('未指定')
    wrapper.unmount()
  })
})
