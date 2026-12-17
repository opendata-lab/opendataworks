import { builtinDefinitions, definition } from '@/utils/__tests__/datasourceFixtures'
import { mount, shallowMount, flushPromises } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useAuthStore } from '@/stores/auth'

const api = vi.hoisted(() => ({
  types: vi.fn(), list: vi.fn(), getById: vi.fn(), create: vi.fn(), update: vi.fn(), testConnection: vi.fn(),
  permissionSummary: vi.fn(), setDefault: vi.fn(), accountSql: vi.fn()
}))
const messages = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))
const scoped = vi.hoisted(() => vi.fn(() => api))
const alert = vi.hoisted(() => vi.fn(async () => {}))
vi.mock('@/api/doris', () => ({ dorisClusterApi: api, spaceDatasourceApi: scoped }))
vi.mock('@/api/table', () => ({ tableApi: {} }))
vi.mock('element-plus', async importOriginal => ({
  ...(await importOriginal()), ElMessage: messages, ElMessageBox: { confirm: vi.fn(), alert }
}))

import DataSourceManagement from '../DataSourceManagement.vue'

const mountView = () => shallowMount(DataSourceManagement, {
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

describe('DataSourceManagement PostgreSQL', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    api.types.mockResolvedValue(builtinDefinitions)
    api.list.mockResolvedValue([])
    api.create.mockResolvedValue({})
    api.update.mockResolvedValue({})
  })

  it('空间管理员可生成 Doris SQL、同号保存并显示只读未隔离，关闭后清空密码', async () => {
    const pinia = createPinia()
    useAuthStore(pinia).currentUser = { userId: '5', role: 'user' }
    const roles = ['ADMIN', 'DEVELOPER', 'VIEWER']
    const same = Object.fromEntries(roles.map(key => [key, { username: 'shared', password: 'secret' }]))
    api.accountSql.mockResolvedValue({ accounts: same, sql: 'CREATE USER ...' })
    api.create.mockResolvedValue({ warnings: ['三个账号位均使用 shared，只读未隔离'] })
    api.list.mockResolvedValueOnce([]).mockResolvedValueOnce([{
      id: 9, clusterName: '生产', sourceType: 'DORIS', roIsolated: false, accounts: { VIEWER: { user: 'shared' } }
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
    expect(wrapper.text()).toContain('新增数据源')
    expect(wrapper.text()).not.toContain('权限配置')
    vm.openCreate()
    Object.assign(vm.form, { clusterName: '生产', feHost: 'db' })
    await vm.generate()
    expect(vm.sql).toContain('CREATE USER')
    expect(wrapper.findAll('input[type=password]')).toHaveLength(3)
    await vm.handleSubmit()
    await flushPromises()
    expect(api.create).toHaveBeenCalledWith(expect.objectContaining({ accounts: same }))
    expect(api.create.mock.calls[0][0]).not.toHaveProperty('password')
    expect(alert).toHaveBeenCalled()
    expect(wrapper.text()).toContain('只读未隔离')
    expect(vm.sql).toBe('')
    expect(vm.slots.VIEWER.password).toBe('')
    wrapper.unmount()
    setActivePinia(undefined)
  })

  it('编辑时不回填密码，跨空间 403 后不关闭或误报成功', async () => {
    api.getById.mockResolvedValue({
      id: 9, sourceType: 'MYSQL', accounts: { ADMIN: { user: 'a' }, DEVELOPER: { user: 'b' }, VIEWER: { user: 'c' } }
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

  it('普通用户不显示配置写入口，管理员可配置权限', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    try {
      const auth = useAuthStore()
      auth.currentUser = { id: 2, username: 'reader', role: 'user' }
      const wrapper = mountView()
      await flushPromises()
      expect(wrapper.findComponent({ name: 'DatasourcePermissionCenter' }).exists()).toBe(false)
      expect(wrapper.findAllComponents({ name: 'ElTableColumn' }).some(column => column.props('label') === '操作')).toBe(false)
      auth.currentUser = { id: 1, username: 'admin', role: 'admin' }
      await flushPromises()
      expect(wrapper.findComponent({ name: 'DatasourcePermissionCenter' }).exists()).toBe(true)
      expect(wrapper.findAllComponents({ name: 'ElTableColumn' }).some(column => column.props('label') === '操作')).toBe(true)
      wrapper.unmount()
    } finally {
      setActivePinia(undefined)
    }
  })

  it('offers PostgreSQL and switches default ports while retaining custom ports', async () => {
    const wrapper = mountView()
    await flushPromises()
    wrapper.vm.openCreate()
    expect(wrapper.findAllComponents({ name: 'ElOption' }).some(o => o.attributes('value') === 'POSTGRESQL')).toBe(true)
    const vm = wrapper.vm
    vm.handleTypeChange('POSTGRESQL')
    expect(vm.form.fePort).toBe(5432)
    vm.handleTypeChange('MYSQL')
    expect(vm.form.fePort).toBe(3306)
    vm.form.fePort = 15432
    vm.handleTypeChange('POSTGRESQL')
    expect(vm.form.fePort).toBe(15432)
  })

  it('requires a database only when declared by the descriptor', async () => {
    const wrapper = mountView()
    await flushPromises()
    const vm = wrapper.vm
    vm.form.sourceType = 'POSTGRESQL'
    expect(vm.rules.databaseName[0].required).toBe(true)
    vm.form.sourceType = 'MYSQL'
    expect(vm.rules.databaseName).toEqual([])
  })

  it('renders a newly registered type and uses its fields and port without engine branches', async () => {
    api.types.mockResolvedValue([definition('TEST_DB', 15400)])
    const wrapper = mountView()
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
    const wrapper = mountView()
    await flushPromises()
    wrapper.vm.openCreate()
    expect(wrapper.vm.rules.serviceName[0].required).toBe(true)
    wrapper.vm.form.accessToken = 'secret'
    await wrapper.vm.handleSubmit()
    expect(api.create.mock.calls[0][0].connectionOptions).toEqual({ serviceName: 'sales', accessToken: 'secret' })
    expect(api.create.mock.calls[0][0]).not.toHaveProperty('serviceName')
    api.getById.mockResolvedValue({ sourceType: 'TEST_DB', connectionOptions: { serviceName: 'other' } })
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

  it('creates a PostgreSQL datasource with its database', async () => {
    const vm = mountView().vm
    await flushPromises()
    Object.assign(vm.form, {
      clusterName: 'pgsql', sourceType: 'POSTGRESQL', databaseName: ' business ',
      feHost: '127.0.0.1', fePort: 5432, username: 'reader', password: 'secret'
    })
    await vm.handleSubmit()
    expect(api.create).toHaveBeenCalledWith(expect.objectContaining({
      sourceType: 'POSTGRESQL', databaseName: 'business', fePort: 5432, password: 'secret'
    }))
  })

  it('restores the database when editing and omits a blank password', async () => {
    api.getById.mockResolvedValue({
      id: 9, clusterName: 'pgsql', sourceType: 'POSTGRESQL', databaseName: 'business',
      feHost: '127.0.0.1', fePort: 5432, username: 'reader', isDefault: 0
    })
    const vm = mountView().vm
    await flushPromises()
    await vm.openEdit(9)
    expect(vm.form.databaseName).toBe('business')
    await vm.handleSubmit()
    const payload = api.update.mock.calls[0][1]
    expect(payload.databaseName).toBe('business')
    expect(payload).not.toHaveProperty('password')
    vm.handleTypeChange('DORIS')
    expect(vm.form.fePort).toBe(9030)
    vm.openCreate()
    expect(vm.form.databaseName).toBe('')
    await flushPromises()
  })

  it('reports a failed connection instead of showing success for false', async () => {
    api.testConnection.mockResolvedValue(false)
    await mountView().vm.handleTestConnection(9)
    expect(messages.error).toHaveBeenCalled()
    expect(messages.success).not.toHaveBeenCalled()
  })

  it('opens permission configuration drawer with the selected datasource context', async () => {
    const row = { id: 15, clusterName: '生产 Doris', sourceType: 'DORIS' }
    const wrapper = mountView()
    await flushPromises()
    wrapper.vm.openPermissions(row)
    expect(wrapper.vm.permissionVisible).toBe(true)
    expect(wrapper.vm.permissionCluster).toEqual(row)
  })

  it('shows per-source permission counts for admins and routes 更多 commands', async () => {
    setActivePinia(createPinia())
    try {
      useAuthStore().currentUser = { id: 1, username: 'admin', role: 'admin' }
      api.permissionSummary.mockResolvedValue([{ sourceId: 3, memberCount: 4, roleCount: 2, errorCount: 1 }])
      api.setDefault.mockResolvedValue({})
      const wrapper = mountView()
      await flushPromises()
      expect(wrapper.vm.permissionSummaryText(3)).toBe('4 位成员 · 2 个角色')
      expect(wrapper.vm.permissionSummaryText(99)).toBe('-')
      wrapper.vm.handleMoreCommand('setDefault', { id: 3 })
      await flushPromises()
      expect(api.setDefault).toHaveBeenCalledWith(3)
      wrapper.unmount()
    } finally {
      setActivePinia(undefined)
    }
  })

  it('validates Doris feHttpPort bounds, persists trimmed syncUsername, and exposes copyable placeholder template only for saved datasources', async () => {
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

    // 新建时未分配 ID，不生成带具体 ID 的模板
    expect(wrapper.vm.syncPasswordEnvTemplate).toBe('')

    // feHttpPort 端口边界校验（1-65535 整数，空值放行）
    const portValidator = wrapper.vm.rules.feHttpPort[0].validator
    const runValidator = (val) => new Promise((resolve) => portValidator({}, val, (err) => resolve(err || null)))
    expect(await runValidator(null)).toBeNull()
    expect(await runValidator(8030)).toBeNull()
    expect(await runValidator(1)).toBeNull()
    expect(await runValidator(65535)).toBeNull()
    expect(await runValidator(0)).toBeInstanceOf(Error)
    expect(await runValidator(65536)).toBeInstanceOf(Error)
    expect(await runValidator(8030.5)).toBeInstanceOf(Error)

    // 表单上的 feHttpPort 数字输入框不应通过 max 静默钳制，越界值由表单校验拒绝
    const numberInputs = wrapper.findAllComponents({ name: 'ElInputNumber' })
    expect(numberInputs.length).toBe(2)
    expect(numberInputs[1].props('min')).toBeLessThan(1)
    expect(numberInputs[1].props('max')).toBeGreaterThan(65535)

    // 提交时裁剪 syncUsername 并保存到 connectionOptions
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

    // 编辑已保存数据源 -> 显示带真实 ID 且仅含占位符（不含真实密码）的可复制模板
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

    // B 先返回，A 后返回 -> 最终表单与密码模板必须保持为 B（ID 20）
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
          DatasourcePermissionCenter: true,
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

    // 输入越界端口 65536 -> 不应被钳制为 65535，提交时表单校验拒绝且不调用 create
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

    // 输入非整数 8030.5 同样被拒绝，不会被静默取整
    await feHttpInput.setValue('8030.5')
    await feHttpInput.trigger('change')
    await flushPromises()
    expect(wrapper.vm.form.feHttpPort).toBe(8030.5)
    await saveBtn.trigger('click')
    await flushPromises()
    expect(api.create).not.toHaveBeenCalled()

    // 输入合法端口 8031 -> 通过校验并提交 8031
    await feHttpInput.setValue('8031')
    await feHttpInput.trigger('change')
    await flushPromises()

    await saveBtn.trigger('click')
    await flushPromises()
    expect(api.create).toHaveBeenCalledTimes(1)
    expect(api.create.mock.calls[0][0].connectionOptions.feHttpPort).toBe(8031)

    wrapper.unmount()
  })
})
