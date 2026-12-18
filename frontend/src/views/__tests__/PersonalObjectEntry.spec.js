import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, shallowMount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { useSpaceStore } from '@/stores/spaces'

const { recordVisitMock, getStateMock, setFavoriteMock } = vi.hoisted(() => ({
  recordVisitMock: vi.fn(),
  getStateMock: vi.fn(),
  setFavoriteMock: vi.fn()
}))

vi.mock('@/demo/runtime', () => ({ isDemoMode: false, showDemoReadonlyMessage: vi.fn() }))
vi.mock('@/api/personalObjects', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    personalObjectsApi: {
      ...actual.personalObjectsApi,
      recordVisit: recordVisitMock,
      getState: getStateMock,
      setFavorite: setFavoriteMock
    }
  }
})
vi.mock('@/api/table', () => ({
  tableApi: {
    getDetail: vi.fn().mockResolvedValue({
      dbName: 'dw', tableName: 'orders', tableComment: '订单', owner: 'Alice',
      layer: 'DWD', businessDomain: '交易', dataDomain: '销售',
      fields: [], lineage: { upstreamTables: [], downstreamTables: [] }
    }),
    getTasks: vi.fn().mockResolvedValue({ writeTasks: [], readTasks: [] }),
    getById: vi.fn()
  }
}))

import TableDetail from '../TableDetail.vue'
import WorkflowList from '../workflows/WorkflowList.vue'
import { emitFavoriteChanged } from '@/api/personalObjects'

const mounted = []

beforeEach(() => {
  vi.stubGlobal('ResizeObserver', class { observe() {} unobserve() {} disconnect() {} })
  recordVisitMock.mockReset().mockResolvedValue(null)
  getStateMock.mockReset().mockResolvedValue({ favorite: true })
  setFavoriteMock.mockReset().mockResolvedValue({ favorite: false })
})

afterEach(() => {
  mounted.splice(0).forEach((w) => w.unmount())
  vi.unstubAllGlobals()
  setActivePinia(undefined)
})

describe('PersonalObjectEntry (visits, favorites, and createWorkflow deep link)', () => {
  it('TableDetail records visit, loads favorite state, and syncs star bidirectionally', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const spaces = useSpaceStore()
    spaces.items = [{ id: 2, name: '销售', role: 'VIEWER' }]
    spaces.remember('2')

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/tables/:id', component: TableDetail },
        { path: '/lineage', component: { template: '<div />' } },
        { path: '/my-access', component: { template: '<div />' } }
      ]
    })
    await router.push('/tables/42?spaceId=2')

    const wrapper = mount(TableDetail, { global: { plugins: [pinia, router] } })
    mounted.push(wrapper)
    await flushPromises()

    expect(recordVisitMock).toHaveBeenCalledWith({ type: 'TABLE', id: '42', spaceId: '2' })
    expect(getStateMock).toHaveBeenCalledWith({ type: 'TABLE', id: '42', spaceId: '2' })
    expect(wrapper.get('.favorite-btn').classes()).toContain('starred')

    // 外部事件取消收藏 -> 详情页星标同步更新
    emitFavoriteChanged({ ref: { type: 'TABLE', id: '42', spaceId: '2' }, favorite: false })
    await flushPromises()
    expect(wrapper.get('.favorite-btn').classes()).not.toContain('starred')
  })

  it('WorkflowList opens create drawer on createWorkflow=1 for DEVELOPER and consumes query param', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/workflows', component: WorkflowList }]
    })
    await router.push('/workflows?spaceId=2&createWorkflow=1')

    const workflowApi = { list: vi.fn().mockResolvedValue({ records: [], total: 0 }) }
    const taskApi = { getDolphinWebuiConfig: vi.fn().mockResolvedValue({ webuiUrl: '' }) }
    const wrapper = shallowMount(WorkflowList, {
      global: {
        plugins: [pinia, router],
        provide: {
          development: {
            workflowApi,
            taskApi,
            space: { id: 2, name: '研发', role: 'DEVELOPER', projectCode: 1 },
            canWrite: true
          }
        },
        stubs: {
          WorkflowCreateDrawer: { props: ['modelValue'], template: '<div data-testid="create-drawer" :data-open="String(modelValue)" />' },
          WorkflowBackfillDialog: true,
          WorkflowImportDialog: true,
          WorkflowPublishPreviewDialog: true
        },
        directives: { loading: {} }
      }
    })
    mounted.push(wrapper)
    await flushPromises()

    expect(wrapper.get('[data-testid="create-drawer"]').attributes('data-open')).toBe('true')
    expect(router.currentRoute.value.query).toEqual({ spaceId: '2' })
  })

  it('WorkflowList does not open create drawer for VIEWER on createWorkflow=1 and still consumes param', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/workflows', component: WorkflowList }]
    })
    await router.push('/workflows?spaceId=2&createWorkflow=1')

    const wrapper = shallowMount(WorkflowList, {
      global: {
        plugins: [pinia, router],
        provide: {
          development: {
            workflowApi: { list: vi.fn().mockResolvedValue({ records: [], total: 0 }) },
            taskApi: { getDolphinWebuiConfig: vi.fn().mockResolvedValue({ webuiUrl: '' }) },
            space: { id: 2, name: '研发', role: 'VIEWER', projectCode: 1 },
            canWrite: false
          }
        },
        stubs: {
          WorkflowCreateDrawer: { props: ['modelValue'], template: '<div data-testid="create-drawer" :data-open="String(modelValue)" />' },
          WorkflowBackfillDialog: true,
          WorkflowImportDialog: true,
          WorkflowPublishPreviewDialog: true
        },
        directives: { loading: {} }
      }
    })
    mounted.push(wrapper)
    await flushPromises()

    expect(wrapper.find('[data-testid="create-drawer"]').exists()).toBe(false)
    expect(router.currentRoute.value.query).toEqual({ spaceId: '2' })
  })
})
