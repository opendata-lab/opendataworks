import { builtinDefinitions, definition } from '@/utils/__tests__/datasourceFixtures'
import { mount, shallowMount, flushPromises } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useAuthStore } from '@/stores/auth'

const api = vi.hoisted(() => ({
  types: vi.fn(), options: vi.fn(), list: vi.fn(), getById: vi.fn(), create: vi.fn(), update: vi.fn(),
  testConnection: vi.fn(), setDefault: vi.fn(), accountSql: vi.fn()
}))
const messages = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn(), warning: vi.fn() }))
const scoped = vi.hoisted(() => vi.fn(() => api))
const alert = vi.hoisted(() => vi.fn(async () => {}))
vi.mock('@/api/doris', () => ({ dorisClusterApi: api, computeSourceApi: api, spaceDatasourceApi: scoped }))
vi.mock('@/api/table', () => ({ tableApi: {} }))
vi.mock('element-plus', async importOriginal => ({
  ...(await importOriginal()), ElMessage: messages, ElMessageBox: { confirm: vi.fn(), alert }
}))

import DataSourceManagement from '../DataSourceManagement.vue'

const mountView = (props = {}) => shallowMount(DataSourceManagement, {
  props,
  global: {
    stubs: {
      'el-table': { template: '<div><slot /></div>' },
      'el-card': { template: '<div><slot name="header" /><slot /></div>' },
      'el-dialog': { template: '<div><slot /><slot name="footer" /></div>' },
      'el-form': { template: '<form><slot /></form>', methods: { validate: () => Promise.resolve() } },
      'el-form-item': { template: '<div><slot /></div>' },
      'el-select': { template: '<div><slot /></div>' }
    }
  }
})

describe('DataSourceManagement', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    api.types.mockResolvedValue(builtinDefinitions)
    api.options.mockResolvedValue([{ id: 7, name: '生产 Doris' }])
    api.list.mockResolvedValue([])
    api.create.mockResolvedValue({})
    api.update.mockResolvedValue({})
  })

  it('空间管理员可生成 Doris SQL、选计算源且无主机字段、同号保存并显示只读未隔离，切换 MySQL 显示主机字段', async () => {
    const pinia = createPinia()
    useAuthStore(pinia).currentUser = { userId: '5', role: 'user' }
    const roles = ['ADMIN', 'DEVELOPER', 'VIEWER', 'SCHEDULER']
    const same = Object.fromEntries(roles.map(key => [key, { username: 'shared', password: 'secret' }]))
    api.accountSql.mockResolvedValue({ accounts: same, sql: 'CREATE USER ...' })
    api.create.mockResolvedValue({ warnings: ['四个账号位均使用 shared，只读未隔离'], dolphinSyncStatus: 'FAILED', dolphinSyncError: 'Dolphin 不可达' })
    api.list.mockResolvedValueOnce([]).mockResolvedValueOnce([{
      id: 9, clusterId: 7, computeSourceName: '生产 Doris', clusterName: '生产', sourceType: 'DORIS',
      roIsolated: false, dolphinSyncStatus: 'FAILED', dolphinSyncError: 'Dolphin 不可达',
      accounts: { VIEWER: { user: 'shared' } }
    }])
    const wrapper = mount(DataSourceManagement, {
      props: { spaceId: 4 },
      global: { plugins: [pinia], stubs: {
        ElDialog: { template: '<div><slot /><slot name="footer" /></div>' }
      } }
    })
    await flushPromises()
    const vm = wrapper.vm
    expect(scoped).toHaveBeenCalledWith(4)
    expect(api.options).toHaveBeenCalled()
    expect(wrapper.text()).toContain('新增数据源')
    expect(wrapper.text()).not.toContain('权限配置')
    expect(wrapper.text()).not.toContain('元数据采集')
    vm.openCreate()
    await flushPromises()
    // Doris dialog shows compute-source select and NO host/port fields
    expect(wrapper.find('[data-testid="compute-source-select"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="field-feHost"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="field-fePort"]').exists()).toBe(false)
    // Switching to MYSQL shows host/port fields and hides compute-source select
    vm.form.sourceType = 'MYSQL'
    vm.handleTypeChange('MYSQL')
    await flushPromises()
    expect(wrapper.find('[data-testid="compute-source-select"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="field-feHost"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="field-fePort"]').exists()).toBe(true)
    // Switch back to DORIS and submit with clusterId
    vm.form.sourceType = 'DORIS'
    vm.handleTypeChange('DORIS')
    await flushPromises()
    Object.assign(vm.form, { clusterId: 7, clusterName: '生产' })
    await vm.generate()
    expect(vm.sql).toContain('CREATE USER')
    expect(wrapper.text()).toContain('Dolphin 定时运行使用')
    expect(wrapper.findAll('input[type=password]')).toHaveLength(4)
    await vm.handleSubmit()
    await flushPromises()
    expect(api.create).toHaveBeenCalledWith(expect.objectContaining({ clusterId: 7, sourceType: 'DORIS', accounts: same }))
    expect(api.create.mock.calls[0][0]).not.toHaveProperty('feHost')
    expect(api.create.mock.calls[0][0]).not.toHaveProperty('fePort')
    expect(api.create.mock.calls[0][0]).not.toHaveProperty('password')
    expect(messages.warning).toHaveBeenCalled()
    expect(alert).toHaveBeenCalled()
    expect(wrapper.text()).toContain('只读未隔离')
    expect(wrapper.text()).toContain('调度未同步')
    expect(vm.sql).toBe('')
    expect(vm.slots.VIEWER.password).toBe('')
    expect(vm.slots.SCHEDULER.password).toBe('')
    wrapper.unmount()
    setActivePinia(undefined)
  })

  it('编辑时不回填密码，跨空间 403 后不关闭或误报成功', async () => {
    api.getById.mockResolvedValue({
      id: 9, sourceType: 'MYSQL', accounts: { ADMIN: { user: 'a' }, DEVELOPER: { user: 'b' }, VIEWER: { user: 'c' }, SCHEDULER: { user: 'd' } }
    })
    api.update.mockRejectedValueOnce({ response: { status: 403 } })
    const wrapper = shallowMount(DataSourceManagement, {
      props: { spaceId: 3 },
      global: { stubs: {
        ElDialog: { template: '<div><slot /></div>' },
        ElForm: { template: '<form />', methods: { validate: () => Promise.resolve() } }
      } }
    })
    await flushPromises()
    await wrapper.vm.openEdit(9)
    await flushPromises()
    await wrapper.vm.handleSubmit()
    expect(api.update.mock.calls[0][1].accounts.VIEWER).toEqual({ username: 'c', password: '' })
    expect(wrapper.vm.dialogVisible).toBe(true)
    expect(messages.success).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('计算源模式仅展示 Doris 与平台账号提示，普通用户不显示操作列', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    try {
      const auth = useAuthStore()
      auth.currentUser = { id: 2, username: 'reader', role: 'user' }
      const wrapper = mountView()
      await flushPromises()
      expect(wrapper.find('.page-title').exists()).toBe(false)
      expect(wrapper.find('.source-heading').exists()).toBe(false)
      expect(wrapper.text()).toContain('平台账号只用于元数据采集、巡检、审计、备份等后台作业')
      expect(wrapper.vm.availableTypes.map(t => t.type)).toEqual(['DORIS'])
      expect(wrapper.findAllComponents({ name: 'ElTableColumn' }).some(column => column.props('label') === '操作')).toBe(false)
      auth.currentUser = { id: 1, username: 'admin', role: 'admin' }
      await flushPromises()
      expect(wrapper.find('.source-heading').exists()).toBe(true)
      expect(wrapper.findAllComponents({ name: 'ElTableColumn' }).some(column => column.props('label') === '操作')).toBe(true)
      wrapper.unmount()
    } finally {
      setActivePinia(undefined)
    }
  })

  it('offers PostgreSQL in space mode and switches default ports while retaining custom ports', async () => {
    const wrapper = mountView({ spaceId: 4 })
    await flushPromises()
    wrapper.vm.openCreate()
    expect(wrapper.findAllComponents({ name: 'ElOption' }).some(o => o.attributes('value') === 'POSTGRESQL')).toBe(true)
    const vm = wrapper.vm
    vm.form.sourceType = 'POSTGRESQL'
    vm.handleTypeChange('POSTGRESQL')
    expect(vm.form.fePort).toBe(5432)
    vm.form.sourceType = 'MYSQL'
    vm.handleTypeChange('MYSQL')
    expect(vm.form.fePort).toBe(3306)
    vm.form.fePort = 15432
    vm.form.sourceType = 'POSTGRESQL'
    vm.handleTypeChange('POSTGRESQL')
    expect(vm.form.fePort).toBe(15432)
  })

  it('requires a database only when declared by the descriptor', async () => {
    const wrapper = mountView({ spaceId: 4 })
    await flushPromises()
    const vm = wrapper.vm
    vm.form.sourceType = 'POSTGRESQL'
    expect(vm.rules.databaseName[0].required).toBe(true)
    vm.form.sourceType = 'MYSQL'
    expect(vm.rules.databaseName).toEqual([])
  })

  it('renders a newly registered type in space mode and uses its fields and port without engine branches', async () => {
    api.types.mockResolvedValue([definition('TEST_DB', 15400)])
    const wrapper = mountView({ spaceId: 4 })
    await flushPromises()
    wrapper.vm.openCreate()
    expect(wrapper.vm.form.sourceType).toBe('TEST_DB')
    expect(wrapper.vm.form.fePort).toBe(15400)
    expect(wrapper.vm.rules.feHost[0].required).toBe(true)
    expect(wrapper.findAllComponents({ name: 'ElOption' }).some(o => o.attributes('value') === 'TEST_DB')).toBe(true)
    await wrapper.vm.handleSubmit()
    expect(api.create).toHaveBeenCalledWith(expect.objectContaining({ sourceType: 'TEST_DB', fePort: 15400 }))
  })

  it('saves and restores adapter-declared extra fields under connectionOptions', async () => {
    const descriptor = definition('TEST_DB', 15400)
    descriptor.connectionFields = [...descriptor.connectionFields,
      { key: 'serviceName', label: '服务名', control: 'text', required: true, defaultValue: 'sales' },
      { key: 'accessToken', label: '令牌', control: 'password', required: false, defaultValue: '' }]
    api.types.mockResolvedValue([descriptor])
    const wrapper = mountView({ spaceId: 4 })
    await flushPromises()
    wrapper.vm.openCreate()
    expect(wrapper.vm.rules.serviceName[0].required).toBe(true)
    wrapper.vm.form.accessToken = 'secret'
    await wrapper.vm.handleSubmit()
    expect(api.create.mock.calls[0][0].connectionOptions).toEqual({ serviceName: 'sales', accessToken: 'secret' })
    expect(api.create.mock.calls[0][0]).not.toHaveProperty('serviceName')
    api.getById.mockResolvedValue({
      sourceType: 'TEST_DB', connectionOptions: { serviceName: 'other' },
      accounts: { ADMIN: { user: 'a' }, DEVELOPER: { user: 'b' }, VIEWER: { user: 'c' } }
    })
    await wrapper.vm.openEdit(9)
    expect(wrapper.vm.form.serviceName).toBe('other')
    expect(wrapper.vm.form.accessToken).toBe('')
  })

  it('reports descriptor failure and disables creating a guessed type', async () => {
    api.types.mockRejectedValue(new Error('描述不可用'))
    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.vm.typeError).toBe('描述不可用')
    expect(wrapper.vm.typeDefinitions).toEqual([])
  })

  it('creates a PostgreSQL space datasource with its database', async () => {
    const vm = mountView({ spaceId: 4 }).vm
    await flushPromises()
    Object.assign(vm.form, {
      clusterName: 'pgsql', sourceType: 'POSTGRESQL', databaseName: ' business ',
      feHost: '127.0.0.1', fePort: 5432
    })
    await vm.handleSubmit()
    expect(api.create).toHaveBeenCalledWith(expect.objectContaining({
      sourceType: 'POSTGRESQL', databaseName: 'business', fePort: 5432
    }))
  })

  it('omits blank password when editing a Doris compute source', async () => {
    api.getById.mockResolvedValue({
      id: 9, clusterName: 'doris-prod', sourceType: 'DORIS',
      feHost: '127.0.0.1', fePort: 9030, username: 'root', isDefault: 0
    })
    const vm = mountView().vm
    await flushPromises()
    await vm.openEdit(9)
    await vm.handleSubmit()
    const payload = api.update.mock.calls[0][1]
    expect(payload.fePort).toBe(9030)
    expect(payload).not.toHaveProperty('password')
  })

  it('reports a failed connection instead of showing success for false', async () => {
    api.testConnection.mockResolvedValue(false)
    await mountView().vm.handleTestConnection(9)
    expect(messages.error).toHaveBeenCalled()
    expect(messages.success).not.toHaveBeenCalled()
  })

  it('routes 更多 commands for admins', async () => {
    setActivePinia(createPinia())
    try {
      useAuthStore().currentUser = { id: 1, username: 'admin', role: 'admin' }
      api.setDefault.mockResolvedValue({})
      const wrapper = mountView()
      await flushPromises()
      wrapper.vm.handleMoreCommand('setDefault', { id: 3 })
      await flushPromises()
      expect(api.setDefault).toHaveBeenCalledWith(3)
      wrapper.unmount()
    } finally {
      setActivePinia(undefined)
    }
  })

  it('validates Doris feHttpPort bounds, persists trimmed syncUsername, and exposes copyable placeholder template only for saved compute sources', async () => {
    const dorisDef = definition('DORIS', 9030, {
      connectionFields: [
        ...definition('DORIS', 9030).connectionFields,
        { key: 'feHttpPort', label: 'FE HTTP 端口', control: 'number', required: false, defaultValue: 8030 },
        { key: 'syncUsername', label: '同步用户名', control: 'text', required: false, defaultValue: '' }
      ],
      capabilities: {
        ...definition('DORIS', 9030).capabilities,
        batchSync: { supported: true, reason: '' }
      }
    })
    api.types.mockResolvedValue([dorisDef])

    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText },
      configurable: true
    })

    const wrapper = mountView()
    await flushPromises()
    wrapper.vm.openCreate()
    await flushPromises()

    expect(wrapper.vm.syncPasswordEnvTemplate).toBe('')

    const portValidator = wrapper.vm.rules.feHttpPort[0].validator
    const runValidator = (val) => new Promise((resolve) => portValidator({}, val, (err) => resolve(err || null)))
    expect(await runValidator(null)).toBeNull()
    expect(await runValidator(8030)).toBeNull()
    expect(await runValidator(1)).toBeNull()
    expect(await runValidator(65535)).toBeNull()
    expect(await runValidator(0)).toBeInstanceOf(Error)
    expect(await runValidator(65536)).toBeInstanceOf(Error)
    expect(await runValidator(8030.5)).toBeInstanceOf(Error)

    const numberInputs = wrapper.findAllComponents({ name: 'ElInputNumber' })
    expect(numberInputs.length).toBe(2)
    expect(numberInputs[1].props('min')).toBeLessThan(1)
    expect(numberInputs[1].props('max')).toBeGreaterThan(65535)

    wrapper.vm.form.clusterName = 'doris_prod'
    wrapper.vm.form.feHost = '10.0.0.1'
    wrapper.vm.form.username = 'admin'
    wrapper.vm.form.password = 'super_secret_pwd'
    wrapper.vm.form.feHttpPort = 8031
    wrapper.vm.form.syncUsername = '  doris_sync_user  '
    await wrapper.vm.handleSubmit()
    expect(api.create).toHaveBeenCalledWith(expect.objectContaining({
      connectionOptions: { feHttpPort: 8031, syncUsername: 'doris_sync_user' }
    }))

    api.getById.mockResolvedValue({
      id: 42,
      clusterName: 'doris_prod',
      sourceType: 'DORIS',
      feHost: '10.0.0.1',
      fePort: 9030,
      username: 'admin',
      connectionOptions: { feHttpPort: 8031, syncUsername: 'doris_sync_user' }
    })
    await wrapper.vm.openEdit(42)
    await flushPromises()

    expect(wrapper.vm.form.feHttpPort).toBe(8031)
    expect(wrapper.vm.form.syncUsername).toBe('doris_sync_user')
    expect(wrapper.vm.syncPasswordEnvTemplate).toBe("export ODW_DS_42_SYNC_PWD='<替换为同步账号密码>'")
    expect(wrapper.vm.syncPasswordEnvTemplate).not.toContain('super_secret_pwd')

    await wrapper.vm.copySyncPasswordTemplate()
    expect(writeText).toHaveBeenCalledWith("export ODW_DS_42_SYNC_PWD='<替换为同步账号密码>'")
    expect(messages.success).toHaveBeenCalled()
    wrapper.unmount()
  })

  it('ignores stale out-of-order openEdit responses so currentId, form, and password template stay matched', async () => {
    const dorisDef = definition('DORIS', 9030, {
      connectionFields: [
        ...definition('DORIS', 9030).connectionFields,
        { key: 'syncUsername', label: '同步用户名', control: 'text', required: false, defaultValue: '' }
      ],
      capabilities: {
        ...definition('DORIS', 9030).capabilities,
        batchSync: { supported: true, reason: '' }
      }
    })
    api.types.mockResolvedValue([dorisDef])

    let resolveA
    let resolveB
    api.getById.mockImplementation((id) => new Promise((resolve) => {
      if (id === 10) resolveA = resolve
      else resolveB = resolve
    }))

    const wrapper = mountView()
    await flushPromises()

    const openA = wrapper.vm.openEdit(10)
    const openB = wrapper.vm.openEdit(20)

    resolveB({
      id: 20,
      clusterName: 'ds_B',
      sourceType: 'DORIS',
      feHost: '10.0.0.20',
      fePort: 9030,
      username: 'user_b',
      connectionOptions: { syncUsername: 'sync_b' }
    })
    await openB
    await flushPromises()

    resolveA({
      id: 10,
      clusterName: 'ds_A',
      sourceType: 'DORIS',
      feHost: '10.0.0.10',
      fePort: 9030,
      username: 'user_a',
      connectionOptions: { syncUsername: 'sync_a' }
    })
    await openA
    await flushPromises()

    expect(wrapper.vm.currentId).toBe(20)
    expect(wrapper.vm.form.clusterName).toBe('ds_B')
    expect(wrapper.vm.syncPasswordEnvTemplate).toBe("export ODW_DS_20_SYNC_PWD='<替换为同步账号密码>'")

    await wrapper.vm.handleSubmit()
    expect(api.update).toHaveBeenCalledWith(20, expect.objectContaining({ clusterName: 'ds_B' }))
    wrapper.unmount()
  })

  it('rejects out-of-range feHttpPort input through the real ElInputNumber control without clamping and saving', async () => {
    const dorisDef = definition('DORIS', 9030, {
      connectionFields: [
        ...definition('DORIS', 9030).connectionFields,
        { key: 'feHttpPort', label: 'FE HTTP 端口', control: 'number', required: false, defaultValue: 8030 },
        { key: 'syncUsername', label: '同步用户名', control: 'text', required: false, defaultValue: '' }
      ],
      capabilities: {
        ...definition('DORIS', 9030).capabilities,
        batchSync: { supported: true, reason: '' }
      }
    })
    api.types.mockResolvedValue([dorisDef])

    const wrapper = mount(DataSourceManagement, {
      global: {
        stubs: {
          ElDialog: { template: '<div class="dialog-stub"><slot /><slot name="footer" /></div>' },
          ElTable: { template: '<div />' },
          SchemaBackupManager: true
        },
        config: { warnHandler: () => {} }
      },
      attachTo: document.body
    })
    await flushPromises()

    wrapper.vm.openCreate()
    await flushPromises()

    wrapper.vm.form.clusterName = 'doris_real_check'
    wrapper.vm.form.feHost = '10.0.0.8'
    wrapper.vm.form.username = 'admin'
    wrapper.vm.form.password = 'pwd'
    await flushPromises()

    const feHttpInput = wrapper.find('[data-testid="field-feHttpPort"] input')
    expect(feHttpInput.exists()).toBe(true)

    await feHttpInput.setValue('65536')
    await feHttpInput.trigger('change')
    await flushPromises()
    expect(wrapper.vm.form.feHttpPort).toBe(65536)

    const saveBtn = wrapper.findAll('button').find((btn) => btn.text().trim() === '保存')
    await saveBtn.trigger('click')
    await flushPromises()

    expect(api.create).not.toHaveBeenCalled()
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('FE HTTP 端口必须为 1-65535 之间的整数')
    })

    await feHttpInput.setValue('8030.5')
    await feHttpInput.trigger('change')
    await flushPromises()
    expect(wrapper.vm.form.feHttpPort).toBe(8030.5)
    await saveBtn.trigger('click')
    await flushPromises()
    expect(api.create).not.toHaveBeenCalled()

    await feHttpInput.setValue('8031')
    await feHttpInput.trigger('change')
    await flushPromises()

    await saveBtn.trigger('click')
    await flushPromises()
    expect(api.create).toHaveBeenCalledTimes(1)
    expect(api.create.mock.calls[0][0].connectionOptions.feHttpPort).toBe(8031)

    wrapper.unmount()
  })

  it('空间数据源展示默认数据库列与表单项（含提示文案），支持新增、回填编辑与清空', async () => {
    const pinia = createPinia()
    useAuthStore(pinia).currentUser = { userId: '5', role: 'user' }
    api.list.mockResolvedValue([
      {
        id: 11, clusterId: 7, computeSourceName: '生产 Doris', clusterName: 'sales_doris',
        sourceType: 'DORIS', defaultDatabase: 'sales_dw', roIsolated: true, status: 'active', isDefault: 1,
        accounts: { VIEWER: { user: 'ro_u' } }
      },
      {
        id: 12, clusterId: 8, clusterName: 'crm_mysql', sourceType: 'MYSQL',
        feHost: '10.0.0.2', fePort: 3306, defaultDatabase: null, roIsolated: true, status: 'active', isDefault: 0,
        accounts: { VIEWER: { user: 'ro_m' } }
      }
    ])
    api.getById.mockResolvedValue({
      id: 11, clusterId: 7, clusterName: 'sales_doris', sourceType: 'DORIS',
      defaultDatabase: 'sales_dw', isDefault: 1, status: 'active',
      accounts: {
        ADMIN: { user: 'adm' }, DEVELOPER: { user: 'dev' },
        VIEWER: { user: 'ro_u' }, SCHEDULER: { user: 'sched' }
      }
    })
    const wrapper = mount(DataSourceManagement, {
      props: { spaceId: 4 },
      global: {
        plugins: [pinia],
        stubs: { ElDialog: { template: '<div><slot /><slot name="footer" /></div>' } }
      }
    })
    await flushPromises()

    // List shows defaultDatabase column with value and '-' fallback
    const cells = wrapper.findAll('[data-testid="default-database-cell"]').map(c => c.text().trim())
    expect(cells).toEqual(['sales_dw', '-'])

    // Create dialog shows optional 默认数据库 field and hint
    wrapper.vm.openCreate()
    await flushPromises()
    expect(wrapper.find('[data-testid="field-defaultDatabase"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('默认数据库')
    expect(wrapper.text()).toContain('定时调度的 SQL 默认在这个库执行；不填时 SQL 需写 库名.表名')

    Object.assign(wrapper.vm.form, { clusterId: 7, clusterName: 'new_doris', defaultDatabase: '  ods_sales  ' })
    for (const role of ['ADMIN', 'DEVELOPER', 'VIEWER', 'SCHEDULER']) {
      wrapper.vm.slots[role] = { username: role.toLowerCase(), password: 'pwd' }
    }
    await wrapper.vm.handleSubmit()
    await flushPromises()
    expect(api.create).toHaveBeenCalledWith(expect.objectContaining({ defaultDatabase: 'ods_sales' }))

    // Edit dialog restores defaultDatabase and sends null when cleared
    await wrapper.vm.openEdit(11)
    await flushPromises()
    expect(wrapper.vm.form.defaultDatabase).toBe('sales_dw')

    wrapper.vm.form.defaultDatabase = '   '
    await wrapper.vm.handleSubmit()
    await flushPromises()
    expect(api.update).toHaveBeenCalledWith(11, expect.objectContaining({ defaultDatabase: null }))

    wrapper.unmount()
    setActivePinia(undefined)
  })

  it('展示空间/计算源专属空状态、加载失败重试、Doris 计算源选项空/失败提示及紧凑时间格式（UI 8 & UI 11）', async () => {
    // 1. Space datasource empty state includes space name
    api.options.mockResolvedValueOnce([])
    const spaceEmpty = mount(DataSourceManagement, {
      props: { spaceId: 4, spaceName: '销售分析' },
      global: { stubs: { ElDialog: { template: '<div><slot /><slot name="footer" /></div>' } } }
    })
    await flushPromises()
    expect(spaceEmpty.text()).toContain('「销售分析」尚未接入数据源。点击「新增数据源」配置连接和访问账号。')
    spaceEmpty.vm.openCreate()
    await flushPromises()
    expect(spaceEmpty.find('[data-testid="compute-options-empty"]').text()).toContain('暂无可用的 Doris 计算源，请联系平台管理员。')
    spaceEmpty.unmount()

    // 2. Compute options failure shows retryable error instead of empty hint
    api.options.mockRejectedValueOnce(new Error('timeout'))
    const optFail = mount(DataSourceManagement, {
      props: { spaceId: 4, spaceName: '销售分析' },
      global: { stubs: { ElDialog: { template: '<div><slot /><slot name="footer" /></div>' } } }
    })
    await flushPromises()
    optFail.vm.openCreate()
    await flushPromises()
    expect(optFail.find('[data-testid="compute-options-error"]').text()).toContain('加载失败，请重试。')
    optFail.unmount()

    // 3. Platform compute source empty state & list load error
    api.list.mockResolvedValueOnce([])
    const computeEmpty = mount(DataSourceManagement, {
      props: { spaceId: 0 },
      global: { stubs: { ElDialog: { template: '<div><slot /></div>' } } }
    })
    await flushPromises()
    expect(computeEmpty.text()).toContain('暂无计算源。请先登记 Doris 计算源及平台账号。')
    computeEmpty.unmount()

    api.list.mockRejectedValueOnce(new Error('500'))
    const loadFail = mountView({ spaceId: 0 })
    await flushPromises()
    expect(loadFail.find('[data-testid="clusters-load-error"]').exists()).toBe(true)
    loadFail.unmount()

    // 4. Compact timestamp YYYY-MM-DD HH:mm with full seconds in tooltip
    api.list.mockResolvedValueOnce([{
      id: 1, clusterName: 'doris-main', sourceType: 'DORIS', feHost: '10.0.0.1', fePort: 9030,
      username: 'odw_acc_sp_global', status: 'active', isDefault: 1, updatedAt: '2026-12-17T08:15:42'
    }])
    const computeList = mount(DataSourceManagement, {
      props: { spaceId: 0 },
      global: { stubs: { ElDialog: { template: '<div />' }, SchemaBackupManager: true } }
    })
    await flushPromises()
    const timeEl = computeList.find('.time-cell')
    expect(timeEl.text()).toBe('2026-12-17 08:15')
    expect(timeEl.attributes('title')).toBe('2026-12-17 08:15:42')
    computeList.unmount()
  })
})
