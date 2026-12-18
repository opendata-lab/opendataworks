// SQL 节点使用本空间数据源单一下拉（/v1/spaces/{spaceId}/datasources/options）：
// 必填、显示「使用调度账号运行」、Data Studio「存为任务」按 clusterId 自动预选、未同步时按角色提示。
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

const { taskApi } = vi.hoisted(() => ({
  taskApi: {
    fetchSpaceDatasources: vi.fn(),
    fetchDatasources: vi.fn(),
    getById: vi.fn(),
    getTaskLineage: vi.fn(),
    create: vi.fn(),
    update: vi.fn(),
    checkTaskName: vi.fn(() => Promise.resolve(false)),
    analyzeSql: vi.fn(() => Promise.resolve({ inputRefs: [], outputRefs: [], unmatched: [], ambiguous: [] })),
    analyzeSqlTables: vi.fn(() => Promise.resolve({ inputRefs: [], outputRefs: [], unmatched: [], ambiguous: [] })),
  },
}))

const { authState } = vi.hoisted(() => ({
  authState: { isAdmin: false }
}))

vi.mock('@/stores/auth', () => ({ useAuthStore: () => authState }))
vi.mock('@/api/task', () => ({ taskApi }))
vi.mock('@/api/workflow', () => ({ workflowApi: { list: vi.fn(() => Promise.resolve({ records: [] })) } }))
vi.mock('@/api/table', () => ({ tableApi: { options: vi.fn(() => Promise.resolve([])), getById: vi.fn() } }))
vi.mock('vue-router', () => ({ useRoute: () => ({ query: {}, params: {} }), useRouter: () => ({ push: vi.fn() }) }))

import { tableApi } from '@/api/table'
import TaskEditDrawer from '../TaskEditDrawer.vue'

const mountDrawer = (space = { id: 4, role: 'DEVELOPER' }) =>
  mount(TaskEditDrawer, {
    global: {
      provide: {
        development: {
          workflowApi: { list: vi.fn(() => Promise.resolve({ records: [] })) },
          taskApi,
          execution: {},
          space,
          canWrite: true,
        },
      },
      stubs: {
        ElDrawer: { template: '<div class="drawer"><slot /><slot name="footer" /></div>' },
        SqlEditor: true,
      },
      config: { warnHandler: () => {} },
    },
    attachTo: document.body,
  })

const formItem = (wrapper, label) =>
  wrapper.findAll('.el-form-item').find((item) => item.find('.el-form-item__label').text() === label)

describe('TaskEditDrawer space datasource picker', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    authState.isAdmin = false
    taskApi.fetchSpaceDatasources.mockResolvedValue([
      { id: 101, clusterId: 1, name: '演示 Doris 连接', sourceType: 'DORIS', schedulable: true, dolphinSyncStatus: 'SYNCED' },
      { id: 102, clusterId: 2, name: '业务 MySQL', sourceType: 'MYSQL', schedulable: false, dolphinSyncStatus: 'FAILED', dolphinSyncError: '连接超时' },
    ])
  })

  it('存为任务按 clusterId 自动预选本空间数据源，数据源必填且显示调度账号提示', async () => {
    const wrapper = mountDrawer()
    await wrapper.vm.open(null, {
      taskSql: 'SELECT 1',
      taskName: 'q_task',
      taskDesc: 'From DataStudio',
      queryTarget: { sourceId: '1', sourceName: '演示 Doris 连接', dbName: 'dw' },
    })
    await flushPromises()

    expect(taskApi.fetchSpaceDatasources).toHaveBeenCalledWith(4)
    expect(taskApi.fetchDatasources).not.toHaveBeenCalled()
    expect(wrapper.find('[data-test="query-target"]').text()).toContain('演示 Doris 连接（ID 1） / dw')
    expect(wrapper.find('[data-test="datasource-scheduler-hint"]').text()).toContain('使用调度账号运行')
    expect(formItem(wrapper, '数据源').classes()).toContain('is-required')
    expect(formItem(wrapper, '数据源').findComponent({ name: 'ElSelect' }).props('modelValue')).toBe(101)
    wrapper.unmount()
  })

  it('普通入口新建 SQL 任务时数据源同样必填', async () => {
    const wrapper = mountDrawer()
    await wrapper.vm.open(null, { taskSql: 'SELECT 1', taskName: 'q_task' })
    await flushPromises()
    expect(wrapper.find('[data-test="query-target"]').exists()).toBe(false)
    expect(formItem(wrapper, '输出表').classes()).toContain('is-required')
    expect(formItem(wrapper, '数据源').classes()).toContain('is-required')
    wrapper.unmount()
  })

  it('选中未同步数据源时对开发者提示联系空间管理员，对空间管理员提供数据源页链接', async () => {
    const devWrapper = mountDrawer({ id: 4, role: 'DEVELOPER' })
    await devWrapper.vm.open(null, { taskSql: 'SELECT 1' })
    await flushPromises()
    formItem(devWrapper, '数据源').findComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 102)
    await flushPromises()
    expect(devWrapper.find('[data-test="datasource-unsynced-warning"]').text())
      .toContain('数据源 业务 MySQL 未同步到 Dolphin，请联系空间管理员')
    devWrapper.unmount()

    const adminWrapper = mountDrawer({ id: 4, role: 'ADMIN' })
    await adminWrapper.vm.open(null, { taskSql: 'SELECT 1' })
    await flushPromises()
    formItem(adminWrapper, '数据源').findComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 102)
    await flushPromises()
    expect(adminWrapper.find('[data-test="datasource-unsynced-warning"]').text()).toContain('前往数据源页')
    adminWrapper.unmount()
  })

  it('无本空间数据源时显示配置提示，支持重新加载', async () => {
    taskApi.fetchSpaceDatasources.mockResolvedValueOnce([])
    const wrapper = mountDrawer()
    await wrapper.vm.open(null, { taskSql: 'SELECT 1' })
    await flushPromises()
    expect(wrapper.find('[data-test="datasource-status"]').text()).toContain('本空间暂无可用数据源')
    await wrapper.find('[data-test="datasource-status"] button').trigger('click')
    await flushPromises()
    expect(taskApi.fetchSpaceDatasources).toHaveBeenCalledTimes(2)
    expect(wrapper.find('[data-test="datasource-status"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('加载失败清空旧目录并显示重试', async () => {
    const wrapper = mountDrawer()
    await wrapper.vm.open(null, { taskSql: 'SELECT 1' })
    taskApi.fetchSpaceDatasources.mockRejectedValueOnce(new Error('network error'))
    await wrapper.vm.open(null, { taskSql: 'SELECT 2' })
    await flushPromises()
    expect(wrapper.find('[data-test="datasource-status"]').text()).toContain('空间数据源加载失败')
    wrapper.unmount()
  })

  it('先前打开抽屉的迟到响应不覆盖新抽屉及预填 SQL', async () => {
    let finishOld
    taskApi.fetchSpaceDatasources.mockReturnValueOnce(new Promise(resolve => { finishOld = resolve }))
    const wrapper = mountDrawer()
    const firstOpen = wrapper.vm.open(null, { taskSql: 'SELECT old', queryTarget: { sourceId: '1', sourceName: 'Old' } })
    await flushPromises()
    taskApi.fetchSpaceDatasources.mockResolvedValueOnce([])
    await wrapper.vm.open(null, { taskSql: 'SELECT new', queryTarget: { sourceId: '2', sourceName: 'New' } })
    finishOld([{ id: 3, clusterId: 1, name: 'stale-source', sourceType: 'DORIS', schedulable: true }])
    await firstOpen
    await flushPromises()
    expect(wrapper.find('[data-test="query-target"]').text()).toContain('New')
    expect(wrapper.find('[data-test="datasource-status"]').text()).toContain('本空间暂无可用数据源')
    expect(wrapper.findComponent({ name: 'SqlEditor' }).attributes('modelvalue')).toBe('SELECT new')
    wrapper.unmount()
  })

  it('一个表返回 403 时仍展示可见表，保留已有任务关联', async () => {
    taskApi.getById.mockResolvedValue({ id: 9, taskName: 'existing', taskSql: 'SELECT 1', spaceDatasourceId: 101, dolphinNodeType: 'SQL' })
    taskApi.getTaskLineage.mockResolvedValue({ inputTableIds: [1, 2], outputTableIds: [] })
    tableApi.getById.mockRejectedValueOnce({ response: { status: 403 } })
      .mockResolvedValueOnce({ id: 2, tableName: 'visible_orders' })
    const wrapper = mountDrawer()
    await wrapper.vm.open(9)
    await flushPromises()
    const input = formItem(wrapper, '输入表')
    expect(input.findComponent({ name: 'ElSelect' }).props('modelValue')).toEqual([1, 2])
    expect(input.text()).toContain('visible_orders')
    wrapper.unmount()
  })

  it('引用的表已删除时在任务编辑页提示', async () => {
    taskApi.getById.mockResolvedValue({ id: 9, taskName: 'existing', spaceDatasourceId: 101, dolphinNodeType: 'SQL' })
    taskApi.getTaskLineage.mockResolvedValue({ inputTableIds: [17], outputTableIds: [], deletedReference: true })
    const wrapper = mountDrawer()
    await wrapper.vm.open(9)
    await flushPromises()
    expect(wrapper.text()).toContain('引用的表已删除')
    wrapper.unmount()
  })

  it('编辑任务初始化加载目录后保留原空间数据源，未匹配旧任务提示原 Dolphin 源名', async () => {
    taskApi.getById.mockResolvedValue({ id: 9, taskName: 'existing', taskSql: 'SELECT 1', spaceDatasourceId: 101, dolphinNodeType: 'SQL' })
    taskApi.getTaskLineage.mockResolvedValue({ inputTableIds: [], outputTableIds: [] })
    const wrapper = mountDrawer()
    await wrapper.vm.open(9)
    await flushPromises()
    expect(formItem(wrapper, '数据源').findComponent({ name: 'ElSelect' }).props('modelValue')).toBe(101)
    wrapper.unmount()

    taskApi.getById.mockResolvedValue({ id: 10, taskName: 'legacy', taskSql: 'SELECT 1', spaceDatasourceId: null, datasourceName: 'old_manual_ds', dolphinNodeType: 'SQL' })
    const legacyWrapper = mountDrawer()
    await legacyWrapper.vm.open(10)
    await flushPromises()
    expect(legacyWrapper.find('[data-test="legacy-datasource-hint"]').text()).toContain('old_manual_ds')
    legacyWrapper.unmount()
  })
})
