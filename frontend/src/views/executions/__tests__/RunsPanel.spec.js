import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { flushPromises, mount } from '@vue/test-utils'
import { useSpaceStore } from '@/stores/spaces'

const getPortalRuns = vi.hoisted(() => vi.fn())
vi.mock('@/api/overview', () => ({ getPortalRuns }))
vi.mock('@/demo/runtime', () => ({ isDemoMode: false }))

import RunsPanel from '../RunsPanel.vue'

const makeResponse = (overrides = {}) => ({
  records: [
    {
      id: '101', spaceId: '1', spaceName: '空间A', workflowId: '10', workflowName: '日批同步',
      workflowOnline: true, ownerId: '5', ownerName: '张三', instanceId: 9001,
      status: 'failed', triggerType: 'schedule', source: 'dolphin', executionSource: 'run',
      startTime: '2026-12-17T08:00:00', durationSeconds: 120, expandable: true, canOperate: true
    }
  ],
  counts: { all: 5, success: 2, failed: 2, running: 1, killed: 0, paused: 0, pending: 0 },
  total: 2,
  page: 1,
  size: 20,
  coverageStart: '2026-12-01T00:00:00',
  unlinkedLocalLogCount: 3,
  workflowOptions: [{ id: '10', name: '日批同步', spaceId: '1', spaceName: '空间A' }],
  ownerOptions: [{ id: '5', displayName: '张三' }],
  ...overrides
})

const mountPanel = async ({ initialPath = '/runs?scope=current&spaceId=1', props = { mode: 'global' } } = {}) => {
  const pinia = createPinia()
  setActivePinia(pinia)
  const spaces = useSpaceStore()
  spaces.items = [
    { id: 1, name: '空间A', role: 'DEVELOPER' },
    { id: 2, name: '空间B', role: 'VIEWER' }
  ]
  spaces.loaded = true
  spaces.remember('1')

  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/runs', component: { template: '<div />' } },
      { path: '/workflows/:id', component: { template: '<div />' } }
    ]
  })
  await router.push(initialPath)
  const wrapper = mount(RunsPanel, {
    props,
    global: {
      plugins: [pinia, router],
      stubs: { WorkflowInstanceTable: true }
    }
  })
  await flushPromises()
  return { wrapper, router }
}

describe('RunsPanel', () => {
  beforeEach(() => {
    getPortalRuns.mockReset().mockResolvedValue(makeResponse())
  })

  afterEach(() => {
    setActivePinia(undefined)
  })

  it('displays pre-filter status counts, updates URL on status pill click, clears filters, and reacts to route back', async () => {
    const { wrapper, router } = await mountPanel({
      initialPath: '/runs?scope=current&spaceId=1&status=failed'
    })

    expect(wrapper.get('[data-testid="status-pill-all"]').text()).toContain('全部 (5)')
    expect(wrapper.get('[data-testid="status-pill-failed"]').text()).toContain('失败 (2)')
    expect(wrapper.text()).toContain('统计起自 2026-12-01')
    expect(wrapper.text()).toContain('3 条未关联历史日志')
    expect(getPortalRuns).toHaveBeenLastCalledWith(
      expect.objectContaining({ scope: 'current', spaceId: 1, status: 'failed' }),
      expect.any(Object)
    )

    // Switch to all status via pill
    await wrapper.get('[data-testid="status-pill-all"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.status).toBeUndefined()

    // Clear filter when runId highlight is present
    await router.push('/runs?scope=current&spaceId=1&runId=101')
    await flushPromises()
    expect(wrapper.find('[data-testid="runs-highlight-banner"]').exists()).toBe(true)
    expect(getPortalRuns).toHaveBeenLastCalledWith(
      expect.objectContaining({ runId: 101 }),
      expect.any(Object)
    )
    await wrapper.get('[data-testid="runs-clear-btn"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.runId).toBeUndefined()

    wrapper.unmount()
  })

  it('locks workflowId and spaceId and hides global selectors in workflow mode', async () => {
    const { wrapper } = await mountPanel({
      initialPath: '/workflows/42?spaceId=1',
      props: { mode: 'workflow', fixedWorkflowId: 42, fixedSpaceId: 1 }
    })

    expect(wrapper.find('[data-testid="runs-scope-select"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="runs-workflow-select"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="runs-owner-select"]').exists()).toBe(false)
    expect(getPortalRuns).toHaveBeenCalledWith(
      expect.objectContaining({ scope: 'current', spaceId: 1, workflowId: 42 }),
      expect.any(Object)
    )
    wrapper.unmount()
  })

  it('clears old records, counts, and options on scope change and hides the table on failure until a matching success arrives', async () => {
    const { wrapper, router } = await mountPanel({ initialPath: '/runs?scope=all' })
    expect(wrapper.findComponent({ name: 'WorkflowInstanceTable' }).exists()).toBe(true)
    expect(wrapper.findComponent({ name: 'WorkflowInstanceTable' }).props('instances')).toHaveLength(1)
    expect(wrapper.get('[data-testid="status-pill-all"]').text()).toContain('全部 (5)')

    // Switching from all -> current space fails: old records/counts/options must be cleared and table hidden
    getPortalRuns.mockRejectedValueOnce(new Error('network error'))
    await router.push('/runs?scope=current&spaceId=2')
    await flushPromises()

    expect(wrapper.find('[data-testid="runs-load-error"]').exists()).toBe(true)
    expect(wrapper.findComponent({ name: 'WorkflowInstanceTable' }).exists()).toBe(false)
    expect(wrapper.get('[data-testid="status-pill-all"]').text()).toContain('全部 (0)')
    expect(wrapper.vm.workflowOptions).toEqual([])
    expect(wrapper.vm.ownerOptions).toEqual([])

    // Retry succeeds with matching space 2 response -> table and operations restore
    getPortalRuns.mockResolvedValueOnce(makeResponse({
      records: [{
        id: '202', spaceId: '2', spaceName: '空间B', workflowId: '20', workflowName: '财务报表',
        workflowOnline: true, status: 'success', expandable: true, canOperate: false
      }],
      counts: { all: 1, success: 1, failed: 0, running: 0, killed: 0, paused: 0, pending: 0 },
      total: 1
    }))
    await wrapper.get('[data-testid="runs-load-error"] button').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-testid="runs-load-error"]').exists()).toBe(false)
    const table = wrapper.findComponent({ name: 'WorkflowInstanceTable' })
    expect(table.exists()).toBe(true)
    expect(table.props('instances')).toHaveLength(1)
    expect(table.props('instances')[0].id).toBe('202')
    wrapper.unmount()
  })
})
