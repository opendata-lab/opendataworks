import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { flushPromises, mount } from '@vue/test-utils'
import { useSpaceStore } from '@/stores/spaces'

const getOpsOverview = vi.hoisted(() => vi.fn())
vi.mock('@/api/overview', () => ({ getOpsOverview }))
vi.mock('@/demo/runtime', () => ({ isDemoMode: false }))

import OpsOverview from '../OpsOverview.vue'

const makeOps = (scope = 'current') => ({
  scope,
  spaceId: scope === 'all' ? null : '1',
  updatedAt: '2026-12-17T10:30:00',
  lastSyncedAt: '2026-12-17T10:25:00',
  coverageStart: '2026-12-01T00:00:00',
  unlinkedLocalLogCount: 1,
  hasRunData: true,
  todayFrom: '2026-12-17T00:00:00',
  todayTo: '2026-12-18T00:00:00',
  recent7dFrom: '2026-12-11T00:00:00',
  recent7dTo: '2026-12-18T00:00:00',
  totalTasks: scope === 'all' ? 12 : 7,
  tasksBySpace: [
    { spaceId: '1', spaceName: '空间A', count: 7 },
    { spaceId: '2', spaceName: '空间B', count: 5 }
  ],
  openIssues: scope === 'all' ? 4 : 2,
  criticalIssues: 1,
  issuesBySpace: [
    { spaceId: '1', spaceName: '空间A', openCount: 2, criticalCount: 1 },
    { spaceId: '2', spaceName: '空间B', openCount: 2, criticalCount: 0 }
  ],
  totalExecutions: 20,
  runningExecutions: 1,
  successExecutions: 14,
  failedExecutions: 5,
  killedExecutions: 0,
  executionSuccessRate: 70,
  todayExecutions: scope === 'all' ? 5 : 3,
  todaySuccessExecutions: scope === 'all' ? 2 : 1,
  todayFailedExecutions: scope === 'all' ? 3 : 2,
  todayRunningExecutions: 0,
  todayKilledExecutions: 0,
  todaySuccessRate: scope === 'all' ? 40 : 33.33,
  recent7dExecutions: 10,
  recent7dSuccessExecutions: 6,
  recent7dFailedExecutions: 4,
  recent7dRunningExecutions: 0,
  recent7dKilledExecutions: 0,
  recent7dSuccessRate: 60,
  completionTrend: Array.from({ length: 24 }, (_, hour) => ({
    hour,
    todayCompleted: hour <= 10 ? hour : null,
    avg7dCompleted: hour * 0.8
  })),
  slowestRuns: [
    { runId: '77', spaceId: '1', spaceName: '空间A', workflowId: '10', workflowName: '主订单加工', instanceId: 901, status: 'success', durationMs: 600000, durationSeconds: 600, startTime: '2026-12-17T06:00:00' }
  ],
  topFailedWorkflows: [
    { workflowId: '10', workflowName: '主订单加工', spaceId: '1', spaceName: '空间A', failedCount: 3, latestFailedRunId: '78', latestFailedAt: '2026-12-17T07:00:00' }
  ]
})

const mountOps = async (initialPath = '/ops-overview?scope=current&spaceId=1') => {
  const pinia = createPinia()
  setActivePinia(pinia)
  const spaces = useSpaceStore()
  spaces.items = [
    { id: 1, name: '空间A', role: 'DEVELOPER' },
    { id: 2, name: '空间B', role: 'ADMIN' }
  ]
  spaces.loaded = true
  spaces.remember('1')

  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/ops-overview', component: { template: '<div />' } },
      { path: '/runs', component: { template: '<div />' } },
      { path: '/tasks', component: { template: '<div />' } },
      { path: '/inspection', component: { template: '<div />' } },
      { path: '/workflows/:id', component: { template: '<div />' } }
    ]
  })
  await router.push(initialPath)
  const wrapper = mount(OpsOverview, { global: { plugins: [pinia, router] } })
  await flushPromises()
  return { wrapper, router }
}

describe('OpsOverview', () => {
  beforeEach(() => {
    getOpsOverview.mockReset().mockImplementation((params) => Promise.resolve(makeOps(params.scope)))
  })

  afterEach(() => {
    setActivePinia(undefined)
  })

  it('renders all legacy metrics + additions, has no refresh button, and links today failed with exact [from, to)', async () => {
    const { wrapper, router } = await mountOps()
    expect(wrapper.get('[data-testid="ops-kpi-tasks"]').text()).toContain('7')
    expect(wrapper.get('[data-testid="ops-kpi-today-failed"]').text()).toContain('2')
    expect(wrapper.get('[data-testid="ops-kpi-critical"]').text()).toContain('严重 1')
    expect(wrapper.get('[data-testid="ops-cumulative-strip"]').text()).toContain('总执行次数 20')
    expect(wrapper.get('[data-testid="ops-cumulative-strip"]').text()).toContain('累计成功率 70%')
    expect(wrapper.get('[data-testid="ops-freshness"]').text()).toContain('最近同步 2026-12-17 10:25:00')
    expect(wrapper.get('[data-testid="ops-freshness"]').text()).toContain('查询于 2026-12-17 10:30:00')
    expect(wrapper.get('[data-testid="ops-freshness"]').text()).toContain('运行统计起自 2026-12-01')
    expect(wrapper.get('[data-testid="slowest-runs-section"]').text()).toContain('主订单加工')
    expect(wrapper.get('[data-testid="top-failed-section"]').text()).toContain('3 次')
    expect(wrapper.text()).not.toContain('刷新')

    await wrapper.get('[data-testid="ops-kpi-today-failed"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/runs')
    expect(router.currentRoute.value.query).toEqual({
      scope: 'current',
      spaceId: '1',
      status: 'failed',
      timeRange: 'today',
      from: '2026-12-17T00:00:00',
      to: '2026-12-18T00:00:00'
    })
    wrapper.unmount()
  })

  it('follows the top-bar 全部空间 (scope=all), shows combined count, and opens per-space picker for tasks', async () => {
    const { wrapper, router } = await mountOps()
    expect(wrapper.find('[data-testid="ops-scope-all"]').exists()).toBe(false)
    await router.push({ path: '/ops-overview', query: { scope: 'all' } })
    await flushPromises()
    expect(getOpsOverview).toHaveBeenLastCalledWith({ scope: 'all' }, expect.any(Object))
    expect(wrapper.get('[data-testid="ops-kpi-today-failed"]').text()).toContain('3')

    // Clicking tasks in all scope opens per-space breakdown dialog instead of jumping blindly
    await wrapper.get('[data-testid="ops-kpi-tasks"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/ops-overview')
    expect(wrapper.vm.spacePicker.visible).toBe(true)
    expect(wrapper.vm.spacePicker.items).toHaveLength(2)

    wrapper.unmount()
  })

  it('shows run metrics as unavailable instead of fake zeros when hasRunData is false while preserving task and inspection stats', async () => {
    getOpsOverview.mockResolvedValueOnce({
      ...makeOps('current'),
      hasRunData: false,
      lastSyncedAt: null,
      coverageStart: null,
      todayExecutions: 0,
      todaySuccessExecutions: 0,
      todayFailedExecutions: 0,
      runningExecutions: 0
    })
    const { wrapper, router } = await mountOps()
    expect(wrapper.find('[data-testid="ops-runs-unavailable"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="ops-kpi-today-failed"]').text()).toContain('不可用')
    expect(wrapper.get('[data-testid="ops-kpi-today-success"]').text()).not.toContain('0%')
    expect(wrapper.find('[data-testid="ops-cumulative-strip"]').exists()).toBe(false)
    expect(wrapper.get('[data-testid="ops-kpi-tasks"]').text()).toContain('7')
    expect(wrapper.get('[data-testid="ops-kpi-issues"]').text()).toContain('2')

    // Clicking unavailable run KPI does not navigate; clicking critical issues still works
    await wrapper.get('[data-testid="ops-kpi-today-failed"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/ops-overview')

    await wrapper.get('[data-testid="ops-kpi-critical"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/inspection')
    expect(router.currentRoute.value.query).toEqual({ spaceId: '1', status: 'open', severity: 'critical' })
    wrapper.unmount()
  })
})
