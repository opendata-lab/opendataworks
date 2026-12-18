import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import request from '@/utils/request'
import { dataQueryApi } from '@/api/query'
import appRouter from '@/router'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore, checkSpaces } from '@/stores/spaces'
import Layout from '../../Layout.vue'
import SpaceAdmin from '../SpaceAdmin.vue'
import SpaceList from '../SpaceList.vue'
import ConfigurationManagement from '../../settings/ConfigurationManagement.vue'
import WorkflowDetail from '../../workflows/WorkflowDetail.vue'
import WorkflowList from '../../workflows/WorkflowList.vue'
import TaskList from '../../tasks/TaskList.vue'
import TaskLink from '../TaskLink.vue'

vi.mock('@/router/routeWarmup', () => ({ scheduleRouteWarmup: vi.fn(), preloadRouteComponents: vi.fn() }))
vi.mock('@/utils/dataagentWidgetLoader', () => ({
  loadDataAgentWidgetScript: async () => ({ installWidget: () => ({ on() {}, destroy() {}, getPanelLayout: () => ({}) }) }),
  loadPortalWidgetConfig: async () => ({}), portalWidgetIdentity: () => ({})
}))
const A = { id: 1, name: '研发', workflowCount: 10, role: 'DEVELOPER', dolphinConfigId: 7, projectCode: '99' }
const B = { id: 2, name: '财务', workflowCount: 8, role: 'VIEWER' }
const adapter = request.defaults.adapter
let pinia, router, auth, spaces, rows, wrapper, requests, respond

beforeEach(() => {
  localStorage.clear()
  vi.stubGlobal('ResizeObserver', class { observe() {} unobserve() {} disconnect() {} })
  pinia = createPinia()
  setActivePinia(pinia)
  auth = useAuthStore()
  auth.initialized = true
  auth.currentUser = { userId: '12', role: 'user' }
  spaces = useSpaceStore()
  rows = [A, B]
  requests = []
  respond = config => {
    if (config.url === '/v1/spaces/manageable') return [...rows.map(({ id, name }) => ({ id, name })), { id: 3, name: '运营' }]
    if (config.url === '/v1/spaces') return rows
    if (config.url === '/v1/tasks/23') return { id: 23, taskName: '汇总', taskSql: 'select 1' }
    if (config.url === '/v1/dolphin/datasources') return []
    if (config.url === '/v1/workflows') return { records: [{ id: 5, workflowName: '任务组' + config.params.spaceId }], total: 1 }
    return { records: [], total: 0 }
  }
  request.defaults.adapter = async config => {
    requests.push(config)
    return { config, data: { code: 200, data: await respond(config) } }
  }
  router = createRouter({ history: createMemoryHistory(), routes: [
    { path: '/home', component: { template: '<div />' } },
    { path: '/dashboard', redirect: '/home' },
    { path: '/spaces', redirect: '/datastudio' },
    { path: '/settings', name: 'Settings', component: ConfigurationManagement },
    { path: '/workflows/:id', name: 'WorkflowDetail', component: WorkflowDetail, meta: { space: true } },
    { path: '/workflows', name: 'Workflows', component: WorkflowList, meta: { space: true } },
    { path: '/tasks', name: 'Tasks', component: TaskList, meta: { space: true } },
    { path: '/datastudio', name: 'DataStudio', component: { template: '<p>SQL</p>' }, meta: { space: true } }
  ] })
  router.beforeResolve(checkSpaces)
})
afterEach(() => {
  wrapper?.unmount()
  request.defaults.adapter = adapter
  vi.unstubAllGlobals()
})

async function start(path) {
  await router.push(path)
  wrapper = mount(Layout, { global: { plugins: [pinia, router], stubs: {
    AiAssistantTrigger: true, GlobalSearch: true, NotificationBell: true,
    SqlEditor: true
  } } })
  await flushPromises()
}
async function click(text) {
  await wrapper.findAll('button').find(b => b.text() === text).trigger('click')
  await flushPromises()
}

it('pins requests to the validated route across tab refresh and keeps one run in its original space', async () => {
  localStorage.setItem('odw.space.12', '2')
  await start('/datastudio')
  expect(router.currentRoute.value.query.spaceId).toBe('2')
  localStorage.setItem('odw.space.12', '1')
  await spaces.refresh()
  expect(spaces.currentSpaceId).toBe('2')
  spaces.remember(1) // switch requested, navigation has not committed
  await request.get('/v1/tables')
  expect(requests.at(-1).params.spaceId).toBe('2')
  const normal = respond
  respond = c => c.url.endsWith('/execute') ? { resultSets: [{}] } : normal(c)
  const run = { clientQueryId: 't1' }
  await dataQueryApi.analyze(run)
  await router.push('/datastudio?spaceId=1')
  const result = await dataQueryApi.execute(run)
  await dataQueryApi.stop(run)
  await dataQueryApi.exportFile({}, { params: { spaceId: result.resultSets[0].executedSpaceId } })
  expect(requests.filter(c => c.url.startsWith('/v1/data-query/')).map(c => c.params.spaceId))
    .toEqual(['2', '2', '2', '2'])
  dataQueryApi.releaseTab('t1')
  rows = [B]
  await spaces.refresh()
  await request.get('/v1/tables')
  expect(requests.at(-1).params?.spaceId).toBeUndefined()
})

it('switches via top-bar switcher, aborts old requests and hides writes in a viewer space', async () => {
  await start('/workflows?spaceId=1')
  expect(router.currentRoute.value.query.spaceId).toBe('1')
  expect(wrapper.find('[data-testid="space-switcher"]').exists()).toBe(true)
  expect(wrapper.vm.currentSpaceId).toBe('1')
  expect(wrapper.text()).toContain('新建工作流')
  const listVm = wrapper.getComponent(WorkflowList).vm
  listVm.pagination.pageNum = 3
  let finish
  const normal = respond
  respond = c => c.url === '/v1/workflows' && c.params.pageNum === 3
    ? new Promise(resolve => { finish = resolve }) : normal(c)
  listVm.loadWorkflows()
  await flushPromises()
  const old = requests.find(c => c.params?.pageNum === 3)
  expect(old.params.spaceId).toBe(1)
  wrapper.vm.handleSpaceSwitch('2')
  await flushPromises()
  expect(old.signal.aborted).toBe(true)
  expect(router.currentRoute.value.query.spaceId).toBe('2')
  expect(spaces.lastId).toBe('2')
  finish({ records: [{ id: 99, workflowName: '过期流程' }], total: 15 })
  await flushPromises()
  expect(wrapper.getComponent(WorkflowList).vm.pagination.pageNum).toBe(1)
  expect(wrapper.vm.currentSpaceId).toBe('2')
  expect(wrapper.text()).not.toContain('新建工作流')
  expect(wrapper.findAll('button').some(b => ['发布', '执行', '上线'].includes(b.text()))).toBe(false)
  // In 财务 (VIEWER) nothing is writable even though the user develops in 研发.
  expect(spaces.canWriteTables).toBe(false)
  expect(spaces.canDevelop).toBe(false)
  expect(requests.filter(c => c.url === '/v1/workflows').at(-1).params.spaceId).toBe(2)
  rows = [B]
  await spaces.refresh()
  expect(spaces.canWriteTables).toBe(false)
  rows = []
  await spaces.refresh()
  expect(wrapper.findComponent(WorkflowList).exists()).toBe(false)
  expect(wrapper.text()).toContain('你还没有加入任何空间，请联系空间管理员')
})

it('marks data routes space-scoped, leaves cross-space/platform routes unscoped, and keeps legacy redirects', () => {
  const byName = Object.fromEntries(appRouter.getRoutes().filter(r => r.name).map(r => [r.name, r]))
  for (const name of ['DataStudio', 'TableDetail', 'Lineage', 'Inspection', 'Workflows', 'WorkflowDetail', 'Tasks', 'Integration']) {
    expect(byName[name]?.meta?.space, name).toBe(true)
  }
  for (const name of ['Settings', 'MetadataSync', 'Dashboard', 'DataOverview', 'OpsOverview', 'Runs', 'Domains', 'IntelligentQuery']) {
    expect(byName[name]?.meta?.space, name).toBeFalsy()
  }
  const spacesRecord = appRouter.getRoutes().find(r => r.path === '/spaces')
  expect(spacesRecord?.redirect).toBeTruthy()
  const monitorRecord = appRouter.getRoutes().find(r => r.path === '/monitor')
  expect(monitorRecord?.redirect).toBeTruthy()
  expect(byName.Workflows.beforeEnter({ query: { tab: 'tasks', spaceId: '2', taskId: '9' } }))
    .toEqual({ path: '/tasks', query: { spaceId: '2', taskId: '9' }, replace: true })
  expect(byName.Workflows.beforeEnter({ query: { tab: 'monitor', spaceId: '2' } }))
    .toEqual({ path: '/runs', query: { spaceId: '2' }, replace: true })
  expect(byName.Workflows.beforeEnter({ query: { tab: 'workflows', spaceId: '2' } }))
    .toEqual({ path: '/workflows', query: { spaceId: '2' }, replace: true })
})

it('opens the only space, scopes task and workflow bodies, and never puts the Studio draft in the URL', async () => {
  rows = [A]
  await start('/workflows')
  expect(router.currentRoute.value.query.spaceId).toBe('1')
  const { workflowApi, taskApi } = wrapper.getComponent(WorkflowList).vm
  await workflowApi.create({ workflowName: 'daily' })
  await workflowApi.previewImportDefinition({ dolphinConfigId: 7 })
  await taskApi.create({ task: { taskName: 'load' } })
  await taskApi.checkTaskName('load')
  for (const req of requests.filter(c => c.method === 'post')) expect(JSON.parse(req.data).spaceId).toBe(1)
  expect(requests.at(-1).params).toMatchObject({ spaceId: 1, taskName: 'load' })
  await router.push('/datastudio')
  await flushPromises()
  expect(wrapper.vm.currentSpaceId).toBe('1')
  spaces.createTask(router, { taskSql: 'select 42' })
  await flushPromises()
  expect(wrapper.getComponent({ name: 'TaskEditDrawer' }).vm.form.task.taskSql).toBe('select 42')
  expect(router.currentRoute.value.fullPath).not.toContain('select')
  expect(spaces.draft).toBeNull()
})

it('revalidates each login independently and drops a previous identity’s late membership response', async () => {
  await start('/workflows?spaceId=2')
  let finish
  const normal = respond
  respond = () => new Promise(resolve => { finish = resolve })
  const late = spaces.refresh()
  await flushPromises()
  auth.currentUser = { userId: '13', role: 'user' }
  rows = []
  respond = normal
  await router.push('/datastudio')
  finish([A, B])
  await late
  await flushPromises()
  expect(wrapper.text()).toContain('你还没有加入任何空间，请联系空间管理员')
  expect(spaces.lastId).toBe('')
  auth.currentUser = { userId: '12', role: 'user' }
  rows = [A, B]
  await router.push('/workflows')
  expect(router.currentRoute.value.query.spaceId).toBe('2')
})

it('links a readable task to the correct viewer space and redacts the link on revocation', async () => {
  await start('/datastudio')
  const link = mount(TaskLink, { props: { task: { id: 23, spaceId: 2, taskName: '汇总' } }, global: { plugins: [pinia, router] } })
  expect(link.text()).toBe('财务 · 汇总')
  await link.get('a').trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.path).toBe('/tasks')
  expect(router.currentRoute.value.query).toMatchObject({ spaceId: '2' })
  expect(requests.find(c => c.url === '/v1/tasks/23').params.spaceId).toBe(2)
  expect(wrapper.text()).toContain('任务详情')
  expect(wrapper.findAll('button').some(b => b.text() === '保存')).toBe(false)
  rows = [A]
  await spaces.refresh()
  expect(link.text()).toBe('其他空间的任务')
  expect(link.find('a').exists()).toBe(false)
  link.unmount()
})

it('reads the workflow binding without admin settings and clears the detail on a role change', async () => {
  rows = [{ ...A, configName: '空间环境' }]
  const normal = respond
  respond = c => c.url === '/v1/workflows/5'
    ? { workflow: { id: 5, workflowName: '日报', dolphinConfigId: 8 }, tasks: [] } : normal(c)
  await start('/workflows/5?spaceId=1')
  expect(wrapper.text()).toContain('Dolphin #8')
  expect(requests.find(c => c.url.endsWith('dolphin-webui')).params)
    .toMatchObject({ workflowId: 5, dolphinConfigId: 8, spaceId: 1 })
  expect(requests.some(c => c.url.startsWith('/v1/settings'))).toBe(false)
  const detail = wrapper.getComponent(WorkflowDetail).vm
  detail.activeTab = 'executions'
  rows = [{ ...A, role: 'VIEWER' }]
  await spaces.refresh()
  await flushPromises()
  expect(wrapper.getComponent(WorkflowDetail).vm.activeTab).toBe('tasks')
  expect(wrapper.findAll('button').some(b => ['发布', '执行', '上线'].includes(b.text()))).toBe(false)
}, 15000) // mounts the full layout and admin settings; takes just over 5 s on CI runners

it('creates a project in 平台设置 → 空间 and manages user and service memberships in 空间设置 → 成员', async () => {
  auth.currentUser.role = 'admin'
  const normal = respond
  respond = c => {
    if (c.url === '/v1/settings/dolphin/configs') return [{ id: 7, configName: '环境' }]
    if (c.url === '/v1/users' || c.url.endsWith('/member-options')) return [
      { id: 5, username: 'member', accountType: 'USER' }, { id: 9, username: 'bot', accountType: 'SERVICE' }
    ]
    if (c.url.endsWith('/members')) return []
    return normal(c)
  }
  await start('/settings?tab=spaces')
  expect(wrapper.findComponent(SpaceList).exists()).toBe(true)
  expect(wrapper.text()).toContain('运营未加入')
  expect(spaces.find(3)).toBeUndefined()
  await click('新建空间')
  const form = wrapper.getComponent(SpaceAdmin).vm
  form.allUsersReadOnly = true
  form.name = '新空间'
  form.configId = form.configs[0].id
  form.subject = form.users[0]
  await form.create()
  await flushPromises()
  expect(JSON.parse(requests.find(c => c.method === 'post').data)).toEqual({
    name: '新空间', dolphinConfigId: 7, allUsersReadOnly: true, adminSubjectType: 'USER', adminSubjectId: 5
  })
  await click('成员')
  expect(router.currentRoute.value.query).toEqual({ tab: 'members', spaceId: '1' })
  const members = wrapper.getComponent(SpaceAdmin).vm
  expect(members.available.map(u => u.accountType)).toEqual(['USER', 'SERVICE', 'ALL'])
  for (const user of members.available) {
    members.subject = user
    if (user.accountType === 'ALL') members.role = 'ADMIN'
    await members.add()
    expect(JSON.parse(requests.filter(c => c.method === 'post').at(-1).data)).toEqual({ subjectType: user.accountType, subjectId: user.id, role: 'VIEWER' })
  }
  const service = { subjectType: 'SERVICE', subjectId: 9 }
  await members.change(service, 'DEVELOPER')
  expect(requests.at(-2)).toMatchObject({ url: '/v1/spaces/1/members/SERVICE/9', method: 'put' })
  await members.change(service)
  expect(requests.at(-2)).toMatchObject({ url: '/v1/spaces/1/members/SERVICE/9', method: 'delete' })
})

it('limits member management to my admin space in 空间设置 → 成员 and revokes it after self-demotion', async () => {
  rows = [{ ...A, role: 'ADMIN' }, B]
  const normal = respond
  const me = { subjectType: 'USER', subjectId: 12, role: 'ADMIN' }
  respond = c => {
    if (c.url === '/v1/spaces/1/member-options') return [{ id: 5, accountType: 'USER', username: 'user' }]
    if (c.url === '/v1/spaces/1/members') return [me]
    return normal(c)
  }
  await start('/settings?tab=members')
  const panel = wrapper.getComponent(SpaceAdmin).vm
  expect(requests.some(c => c.url === '/v1/users')).toBe(false)
  panel.subject = panel.available[0]
  panel.role = 'ADMIN'
  await panel.add()
  expect(JSON.parse(requests.at(-2).data)).toEqual({ subjectType: 'USER', subjectId: 5, role: 'ADMIN' })
  rows = [A, B]
  await panel.change(me, 'DEVELOPER')
  await flushPromises()
  expect(wrapper.findComponent(SpaceAdmin).exists()).toBe(false)
  expect(wrapper.text()).toContain('没有管理中心访问权限')
  expect(requests.at(-1).url).toBe('/v1/spaces')
})

it('derives business actions from the current space role only', async () => {
  const pinia = createPinia(); setActivePinia(pinia)
  const store = useSpaceStore()
  store.items = [{ id: 1, name: '研发', role: 'DEVELOPER' }, { id: 2, name: '财务', role: 'VIEWER' }, { id: 3, name: '运营', role: 'ADMIN' }]
  const expectations = { 1: [true, false], 2: [false, false], 3: [true, true] }
  for (const [id, [develop, tables]] of Object.entries(expectations)) {
    store.lastId = id
    expect([store.canDevelop, store.canWriteTables], `space ${id}`).toEqual([develop, tables])
  }
  expect(store.canAdmin).toBe(true)
})

it('renders new-space required labels, admin/public hints, empty dolphin hint and aligned footer (UI 7)', async () => {
  auth.currentUser.role = 'admin'
  const normal = respond
  respond = c => {
    if (c.url === '/v1/settings/dolphin/configs') return []
    if (c.url === '/v1/users') return [{ id: 5, username: 'alice', nickname: 'Alice', accountType: 'USER' }]
    return normal(c)
  }
  const dlg = mount(SpaceAdmin, {
    props: { space: {} },
    global: {
      plugins: [pinia],
      stubs: {
        ElDialog: { template: '<div class="dlg"><slot /><div class="dlg-footer"><slot name="footer" /></div></div>' }
      }
    }
  })
  await flushPromises()
  const text = dlg.text()
  expect(text).toContain('空间名称')
  expect(text).toContain('调度环境')
  expect(text).toContain('其他空间管理员')
  expect(text).toContain('创建者自动成为空间管理员')
  expect(text).toContain('允许所有用户只读访问')
  expect(text).toContain('勾选后，所有用户均可只读访问此空间')
  expect(dlg.find('[data-testid="no-dolphin-env-hint"]').text()).toContain('暂无启用的调度环境，请先在平台设置 → 调度引擎中配置')
  expect(dlg.findAll('.el-form-item.is-required')).toHaveLength(2)
  const footerButtons = dlg.findAll('.dlg-footer button').map(b => b.text())
  expect(footerButtons).toEqual(['取消', '创建空间及 Dolphin 项目'])
  dlg.unmount()
})

it('explains retained public read-only access when removing an explicit user from a public space (Product 11)', async () => {
  auth.currentUser.role = 'admin'
  const { ElMessage } = await import('element-plus')
  const successSpy = vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
  const normal = respond
  respond = c => {
    if (c.url === '/v1/spaces/1/member-options') return [
      { id: 5, username: 'bob', nickname: 'Bob', accountType: 'USER' },
      { id: 9, username: 'bot', nickname: 'Bot', accountType: 'SERVICE' }
    ]
    if (c.url === '/v1/spaces/1/members') return [
      { subjectType: 'ALL', subjectId: 0, role: 'VIEWER' },
      { subjectType: 'USER', subjectId: 5, role: 'DEVELOPER' },
      { subjectType: 'SERVICE', subjectId: 9, role: 'VIEWER' }
    ]
    return normal(c)
  }
  const panel = mount(SpaceAdmin, {
    props: { space: { id: 1, name: '销售分析' }, inline: true },
    global: { plugins: [pinia] }
  })
  await flushPromises()
  const bobRow = { subjectType: 'USER', subjectId: 5, role: 'DEVELOPER' }
  const botRow = { subjectType: 'SERVICE', subjectId: 9, role: 'VIEWER' }
  expect(panel.vm.removeTitle(bobRow)).toContain('保留只读权限')
  expect(panel.vm.removeTitle(botRow)).not.toContain('保留只读权限')
  await panel.vm.change(bobRow)
  await flushPromises()
  expect(successSpy).toHaveBeenCalledWith(expect.stringContaining('当前生效角色仍为只读'))
  successSpy.mockRestore()
  panel.unmount()
})
