import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { flushPromises, mount } from '@vue/test-utils'

const inspectionApi = vi.hoisted(() => ({
  runInspection: vi.fn(),
  getInspectionRecords: vi.fn(),
  getInspectionIssues: vi.fn(),
  updateIssueStatus: vi.fn(),
  fixInspectionIssue: vi.fn(),
  getInspectionIssueFixPlan: vi.fn(),
  getInspectionOverview: vi.fn(),
  getInspectionRules: vi.fn(),
  updateRuleEnabled: vi.fn(),
  updateRule: vi.fn()
}))
vi.mock('@/api/inspection', () => inspectionApi)
vi.mock('@/api/doris', () => ({ dorisClusterApi: { list: vi.fn().mockResolvedValue([]) } }))
vi.mock('@/api/table', () => ({ tableApi: { listDatabases: vi.fn().mockResolvedValue([]), list: vi.fn().mockResolvedValue([]) } }))

import InspectionView from '../InspectionView.vue'

describe('InspectionView URL filter deep link', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    inspectionApi.getInspectionOverview.mockResolvedValue({ totalOpenIssues: 2, severityDistribution: { critical: 1 } })
    inspectionApi.getInspectionRecords.mockResolvedValue([])
    inspectionApi.getInspectionRules.mockResolvedValue([])
    inspectionApi.getInspectionIssues.mockResolvedValue([
      { id: 101, issueType: 'replica_count', severity: 'critical', status: 'open', resourceType: 'table', resourceName: 'orders' }
    ])
  })

  afterEach(() => {
    setActivePinia(undefined)
  })

  it('opens the filtered issue list across records when URL carries status and severity', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/inspection', component: { template: '<div />' } }]
    })
    await router.push('/inspection?spaceId=1&status=open&severity=critical')

    const wrapper = mount(InspectionView, {
      global: {
        plugins: [pinia, router],
        stubs: {
          ElDialog: { props: ['modelValue'], template: '<div v-if="modelValue" data-testid="issues-dlg"><slot /></div>' }
        }
      }
    })
    await flushPromises()

    expect(inspectionApi.getInspectionIssues).toHaveBeenCalledWith(
      expect.objectContaining({
        recordId: undefined,
        status: 'open',
        severity: 'critical'
      })
    )
    expect(wrapper.find('[data-testid="issues-dlg"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('orders')
    wrapper.unmount()
  })
})
