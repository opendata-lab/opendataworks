import { builtinDefinitions, definition } from '@/utils/__tests__/datasourceFixtures'
import { mount, shallowMount, flushPromises } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useAuthStore } from '@/stores/auth'

const api = vi.hoisted(() => ({
  types: vi.fn(), options: vi.fn(), list: vi.fn(), getById: vi.fn(), create: vi.fn(), update: vi.fn(),
  testConnection: vi.fn(), testDraft: vi.fn(), setDefault: vi.fn(), accountSql: vi.fn()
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
      'el-drawer': { template: '<div><slot /><slot name="footer" /></div>' },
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
        ElDialog: { template: '<div><slot /><slot name="footer" /></div>' },
        ElDrawer: { template: '<div><slot /><slot name="footer" /></div>' }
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
    Object.assign(vm.form, { clusterId: 7, clusterName: '生产', defaultDatabase: 'sales_dw' })
    // 建号脚本弹窗：默认带入默认数据库，后端按库名生成；复制并填入 4 个账号
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
    vm.openScript()
    await flushPromises()
    expect(vm.scriptForm.databases).toEqual(['sales_dw'])
    expect(api.accountSql).toHaveBeenCalledWith({ databases: ['sales_dw'], prefix: vm.scriptForm.prefix, passwords: null })
    await vm.copyAndFill()
    expect(writeText).toHaveBeenCalledWith('CREATE USER ...')
    expect(vm.slots.ADMIN).toEqual({ username: 'shared', password: 'secret' })
    expect(vm.scriptVisible).toBe(false)
    // 再次生成时带回本次抽屉已生成的密码
    vm.scriptForm.databases = ['sales_dw', 'ads_sales']
    await vm.refreshScript()
    expect(api.accountSql).toHaveBeenLastCalledWith(expect.objectContaining({
      databases: ['sales_dw', 'ads_sales'], passwords: { ADMIN: 'secret', DEVELOPER: 'secret', VIEWER: 'secret', SCHEDULER: 'secret' }
    }))
    expect(wrapper.text()).toContain('Dolphin 定时任务执行')
    expect(wrapper.findAll('input[type=password][data-testid^="account-"]')).toHaveLength(4)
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
    expect(vm.scriptResult).toBe(null)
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
        ElDrawer: { template: '<div><slot /></div>' },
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
      expect(wrapper.text()).toContain('平台后台账号只用于元数据采集、审计、质量检查和备份')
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
    // MySQL 只保留「默认数据库」一个库名字段（连接数据库从未被保存过）
    vm.form.sourceType = 'MYSQL'
    expect(vm.rules.databaseName).toBeUndefined()
    expect(vm.fields.map(f => f.key)).not.toContain('databaseName')
    expect(vm.showDefaultDatabase).toBe(true)
    vm.form.sourceType = 'POSTGRESQL'
    expect(vm.showDefaultDatabase).toBe(false)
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

  it('编辑 PostgreSQL 数据源时保留已保存的默认数据库', async () => {
    api.getById.mockResolvedValue({
      id: 12, clusterId: 32, clusterName: 'pg', sourceType: 'POSTGRESQL', feHost: 'pg', fePort: 5432,
      databaseName: 'business', defaultDatabase: 'legacy_db', connectionOptions: {},
      accounts: { ADMIN: { user: 'a' }, DEVELOPER: { user: 'b' }, VIEWER: { user: 'c' }, SCHEDULER: { user: 'd' } }
    })
    const vm = mountView({ spaceId: 4 }).vm
    await flushPromises()
    await vm.openEdit(12)
    await flushPromises()
    vm.form.clusterName = 'pg-renamed'
    await vm.handleSubmit()
    expect(api.update.mock.calls.at(-1)[1].defaultDatabase).toBe('legacy_db')
  })

  it('建号脚本：删掉最后一个库后，之前未返回的请求不会把旧 SQL 带回来', async () => {
    let resolve
    api.accountSql.mockReturnValue(new Promise(r => { resolve = r }))
    const vm = mountView({ spaceId: 4 }).vm
    await flushPromises()
    vm.scriptForm.prefix = 'odw_abc'
    vm.scriptForm.databases = ['sales']
    const pending = vm.refreshScript()
    vm.scriptForm.databases = []
    await vm.refreshScript()
    resolve({ accounts: {}, sql: 'GRANT ... ON sales.*' })
    await pending
    expect(vm.scriptResult).toBe(null)
    expect(vm.scriptLoading).toBe(false)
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

    // 计算源不再显示同步用户名和同步密码变量（只在空间数据源的批同步配置里）
    expect(wrapper.vm.fields.map(f => f.key)).not.toContain('syncUsername')
    expect(wrapper.vm.fields.map(f => f.key)).not.toContain('databaseName')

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
    await wrapper.vm.handleSubmit()
    expect(api.create).toHaveBeenCalledWith(expect.objectContaining({
      connectionOptions: { feHttpPort: 8031 }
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
    wrapper.unmount()
  })

  it('空间数据源的批同步配置：默认折叠，开启时保存去空格的同步用户名，关闭时送空，密码变量按物理端点 id', async () => {
    const mysqlDef = definition('MYSQL', 3306, {
      connectionFields: [
        ...definition('MYSQL', 3306).connectionFields,
        { key: 'syncUsername', label: '同步用户名', control: 'text', required: false, defaultValue: '' }
      ],
      capabilities: { ...definition('MYSQL', 3306).capabilities, batchSync: { supported: true, reason: '' } }
    })
    api.types.mockResolvedValue([mysqlDef])
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
    api.getById.mockResolvedValue({
      id: 11, clusterId: 31, clusterName: '订单库', sourceType: 'MYSQL', feHost: 'db', fePort: 3306,
      connectionOptions: { syncUsername: 'sync_order' },
      accounts: { ADMIN: { user: 'a' }, DEVELOPER: { user: 'b' }, VIEWER: { user: 'c' }, SCHEDULER: { user: 'd' } }
    })
    const wrapper = mountView({ spaceId: 4 })
    await flushPromises()
    const vm = wrapper.vm

    vm.openCreate()
    await flushPromises()
    expect(vm.batchOpen).toBe(false)
    expect(vm.batchEnabled).toBe(false)
    expect(vm.syncPasswordVar).toBe('') // 新建的 MySQL 保存后才知道端点 id

    await vm.openEdit(11)
    await flushPromises()
    expect(vm.batchEnabled).toBe(true)
    expect(vm.syncPasswordVar).toBe('ODW_DS_31_SYNC_PWD')
    await vm.copySyncPasswordTemplate()
    expect(writeText).toHaveBeenCalledWith("export ODW_DS_31_SYNC_PWD='<替换为同步账号密码>'")
    // 改了 MySQL 地址后可能存成另一个端点 id，变量名等保存后再显示
    vm.form.feHost = 'db2'
    expect(vm.syncPasswordVar).toBe('')
    vm.form.feHost = 'db'
    expect(vm.syncPasswordVar).toBe('ODW_DS_31_SYNC_PWD')

    vm.form.syncUsername = '  sync_order2  '
    await vm.handleSubmit()
    expect(api.update.mock.calls[0][1].connectionOptions.syncUsername).toBe('sync_order2')

    vm.batchEnabled = false
    await vm.handleSubmit()
    expect(api.update.mock.calls[1][1].connectionOptions.syncUsername).toBe('')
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
          ElTable: { template: '<div />' }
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
        stubs: { ElDialog: { template: '<div><slot /><slot name="footer" /></div>' },
        ElDrawer: { template: '<div><slot /><slot name="footer" /></div>' } }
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
    expect(wrapper.text()).toContain('SQL 里没写库名时，默认在这个库执行；不填时 SQL 需写 库名.表名')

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
      global: { stubs: { ElDialog: { template: '<div><slot /><slot name="footer" /></div>' },
        ElDrawer: { template: '<div><slot /><slot name="footer" /></div>' } } }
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
      global: { stubs: { ElDialog: { template: '<div><slot /><slot name="footer" /></div>' },
        ElDrawer: { template: '<div><slot /><slot name="footer" /></div>' } } }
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
      global: { stubs: { ElDialog: { template: '<div />' } } }
    })
    await flushPromises()
    const timeEl = computeList.find('.time-cell')
    expect(timeEl.text()).toBe('2026-12-17 08:15')
    expect(timeEl.attributes('title')).toBe('2026-12-17 08:15:42')
    computeList.unmount()
  })

  it('计算源已绑定空间时锁定地址和查询端口，并按表单测试查询连接（只测查询端口）', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    useAuthStore().currentUser = { id: 1, username: 'admin', role: 'admin' }
    api.getById.mockResolvedValue({ id: 5, clusterName: '生产 Doris', sourceType: 'DORIS', feHost: '10.0.0.11', fePort: 9030, username: 'odw_sys', boundSpaceCount: 2 })
    api.testDraft.mockResolvedValueOnce(true).mockRejectedValueOnce(new Error('无法连接到 Doris 计算源，请核对地址、端口和平台账号'))
    const wrapper = mountView()
    await flushPromises()
    await wrapper.vm.openEdit(5)
    await flushPromises()
    expect(wrapper.vm.endpointLocked).toBe(true)
    expect(wrapper.find('[data-testid="endpoint-locked"]').attributes('title')).toContain('2 个空间')
    await wrapper.vm.handleTestDraft()
    expect(api.testDraft).toHaveBeenCalledWith(5, expect.objectContaining({ feHost: '10.0.0.11', fePort: 9030, username: 'odw_sys', password: '' }))
    expect(wrapper.vm.draftTest.ok).toBe(true)
    expect(wrapper.vm.draftTest.message).toContain('没有测 HTTP 端口')
    await wrapper.vm.handleTestDraft()
    expect(wrapper.vm.draftTest).toEqual({ ok: false, message: '无法连接到 Doris 计算源，请核对地址、端口和平台账号' })

    wrapper.vm.openCreate()
    expect(wrapper.vm.endpointLocked).toBe(false)
    expect(wrapper.vm.draftTest).toBe(null)
    wrapper.unmount()
    setActivePinia(undefined)
  })

  it('用同一账号填充和建号脚本都先确认覆盖；剪贴板不可用时填入账号并提示手动复制', async () => {
    const { ElMessageBox } = await import('element-plus')
    api.accountSql.mockResolvedValue({
      sql: 'CREATE USER ...',
      accounts: Object.fromEntries(['ADMIN', 'DEVELOPER', 'VIEWER', 'SCHEDULER'].map(r => [r, { username: `odw_x_${r}`, password: `p_${r}` }]))
    })
    const wrapper = mountView({ spaceId: 4 })
    await flushPromises()
    const vm = wrapper.vm
    vm.openCreate()
    await flushPromises()

    vm.openSameAccount()
    vm.sameForm.username = 'shared'
    vm.sameForm.password = 'pw'
    await vm.applySameAccount()
    expect(ElMessageBox.confirm).not.toHaveBeenCalled() // 还没填过，不用确认
    expect(Object.values(vm.slots).every(slot => slot.username === 'shared' && slot.password === 'pw')).toBe(true)

    // 已经填过：拒绝覆盖时不动
    ElMessageBox.confirm.mockRejectedValueOnce('cancel')
    vm.scriptForm.databases = ['sales_dw']
    vm.scriptForm.prefix = 'odw_x'
    await vm.refreshScript()
    await vm.copyAndFill()
    expect(vm.slots.ADMIN.username).toBe('shared')

    // 同意覆盖、剪贴板被拒：账号照样填入，弹窗保留并提示手动复制
    ElMessageBox.confirm.mockResolvedValueOnce('confirm')
    Object.defineProperty(navigator, 'clipboard', { value: { writeText: vi.fn().mockRejectedValue(new Error('denied')) }, configurable: true })
    vm.scriptVisible = true
    await vm.copyAndFill()
    expect(vm.slots.ADMIN).toEqual({ username: 'odw_x_ADMIN', password: 'p_ADMIN' })
    expect(vm.manualCopy).toBe(true)
    expect(vm.scriptVisible).toBe(true)

    // 库名为空时不请求后端
    api.accountSql.mockClear()
    vm.scriptForm.databases = []
    await vm.refreshScript()
    expect(api.accountSql).not.toHaveBeenCalled()
    expect(vm.scriptError).toBe('请至少填写一个授权数据库')
    wrapper.unmount()
  })
})
