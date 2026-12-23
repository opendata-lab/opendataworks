import { describe, it, expect, vi, beforeEach } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

const { taskApi, dorisClusterApi, tableApi, messages } = vi.hoisted(() => ({
  taskApi: {
    fetchDatasources: vi.fn(),
    getById: vi.fn(),
    getTaskLineage: vi.fn(),
    create: vi.fn(),
    update: vi.fn(),
    checkTaskName: vi.fn(() => Promise.resolve(false)),
    analyzeSqlTables: vi.fn(() => Promise.resolve({ inputRefs: [], outputRefs: [], unmatched: [], ambiguous: [] }))
  },
  dorisClusterApi: {
    list: vi.fn()
  },
  tableApi: {
    searchOptions: vi.fn(),
    getById: vi.fn(),
    getFields: vi.fn()
  },
  messages: {
    success: vi.fn(),
    error: vi.fn(),
    warning: vi.fn(),
    info: vi.fn()
  }
}))

vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ isAdmin: false }) }))
vi.mock('@/api/task', () => ({ taskApi }))
vi.mock('@/api/doris', () => ({ dorisClusterApi }))
vi.mock('@/api/workflow', () => ({ workflowApi: { list: vi.fn(() => Promise.resolve({ records: [] })) } }))
vi.mock('@/api/table', () => ({ tableApi }))
vi.mock('vue-router', () => ({ useRoute: () => ({ query: {}, params: {} }), useRouter: () => ({ push: vi.fn() }) }))
vi.mock('element-plus', async (importOriginal) => ({
  ...(await importOriginal()),
  ElMessage: messages,
  ElMessageBox: { confirm: vi.fn(() => Promise.reject(new Error('cancel'))) }
}))

import TaskEditDrawer from '../TaskEditDrawer.vue'

const portalClusters = [
  {
    id: 101,
    clusterName: 'mysql_order',
    sourceType: 'MYSQL',
    typeDefinition: { capabilities: { batchSync: { supported: true } } },
    connectionOptions: { syncUsername: 'sync_mysql' }
  },
  {
    id: 102,
    clusterName: 'pg_crm',
    sourceType: 'POSTGRESQL',
    databaseName: 'crm',
    typeDefinition: { capabilities: { batchSync: { supported: true } } },
    connectionOptions: { syncUsername: 'sync_pg' }
  },
  {
    id: 103,
    clusterName: 'doris_dw',
    sourceType: 'DORIS',
    typeDefinition: { capabilities: { batchSync: { supported: true } } },
    connectionOptions: { syncUsername: 'sync_doris', feHttpPort: 8030 }
  },
  {
    id: 104,
    clusterName: 'mysql_no_sync_user',
    sourceType: 'MYSQL',
    typeDefinition: { capabilities: { batchSync: { supported: true } } },
    connectionOptions: {}
  },
  {
    id: 105,
    clusterName: 'unsupported_db',
    sourceType: 'CLICKHOUSE',
    typeDefinition: { capabilities: { batchSync: { supported: false } } },
    connectionOptions: { syncUsername: 'sync_ch' }
  }
]

const TextCodeEditorStub = {
  name: 'TextCodeEditor',
  props: ['modelValue', 'placeholder'],
  emits: ['update:modelValue'],
  template: '<textarea class="code-stub" :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />'
}

const mountDrawer = () => mount(TaskEditDrawer, {
  global: {
    stubs: {
      ElDrawer: { template: '<div class="drawer"><slot /><slot name="footer" /></div>' },
      SqlEditor: true,
      TextCodeEditor: TextCodeEditorStub
    },
    config: { warnHandler: () => {} }
  },
  attachTo: document.body
})

const createDeferred = () => {
  let resolve
  let reject
  const promise = new Promise((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

describe('TaskEditDrawer batch sync (SEATUNNEL)', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    dorisClusterApi.list.mockResolvedValue(portalClusters)
    taskApi.fetchDatasources.mockResolvedValue([])
    tableApi.searchOptions.mockResolvedValue([])
    tableApi.getById.mockResolvedValue({ id: 1, dbName: 'shop', tableName: 'orders', isSynced: 1, tableModel: null })
    tableApi.getFields.mockResolvedValue([
      { fieldName: 'id', fieldType: 'BIGINT', deleted: 0 },
      { fieldName: 'amt', fieldType: 'DECIMAL', deleted: 0 }
    ])
    taskApi.create.mockImplementation(async (payload) => ({
      id: 901,
      ...payload.task
    }))
    taskApi.update.mockImplementation(async (id, payload) => ({
      id,
      ...payload.task
    }))
  })

  it('removes DATAX option, filters portal datasources by batchSync + syncUsername, and submits syncConfig from form', async () => {
    const wrapper = mountDrawer()
    await wrapper.vm.open(null, { dolphinNodeType: 'SEATUNNEL' })
    await flushPromises()

    // DATAX 不存在，SEATUNNEL 已就位且展示为 SeaTunnel
    const nodeTypeOptionComponents = wrapper.findAllComponents({ name: 'ElOption' })
    const nodeTypeOptions = nodeTypeOptionComponents.map((opt) => opt.props('value'))
    expect(nodeTypeOptions).not.toContain('DATAX')
    expect(nodeTypeOptions).toContain('SEATUNNEL')
    const seatunnelOption = nodeTypeOptionComponents.find((opt) => opt.props('value') === 'SEATUNNEL')
    expect(seatunnelOption.props('label')).toBe('SeaTunnel')

    // 仅列出具备 batchSync 能力且配置了 syncUsername 的门户数据源
    const sourceSelect = wrapper.find('[data-test="batch-sync-source-ds"]').findComponent({ name: 'ElSelect' })
    const sourceOptionValues = sourceSelect.findAllComponents({ name: 'ElOption' }).map((opt) => opt.props('value'))
    expect(sourceOptionValues).toEqual(['mysql_order', 'pg_crm', 'doris_dw'])

    // 选择源数据源 mysql_order -> 目标数据源自动过滤为 DORIS
    sourceSelect.vm.$emit('update:modelValue', 'mysql_order')
    sourceSelect.vm.$emit('change', 'mysql_order')
    await flushPromises()

    const targetSelect = wrapper.find('[data-test="batch-sync-target-ds"]').findComponent({ name: 'ElSelect' })
    const targetOptionValues = targetSelect.findAllComponents({ name: 'ElOption' }).map((opt) => opt.props('value'))
    expect(targetOptionValues).toEqual(['doris_dw'])

    // 按 clusterId 搜索源表并选中
    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', qualifiedName: 'shop.orders', isSynced: 1 }
    ])
    const sourceTableSelect = wrapper.find('[data-test="batch-sync-source-table"]').findComponent({ name: 'ElSelect' })
    sourceTableSelect.props('remoteMethod')('shop.ord')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()
    expect(tableApi.searchOptions).toHaveBeenCalledWith({
      clusterId: 101,
      dbName: 'shop',
      keyword: 'ord',
      limit: 30
    })

    tableApi.getById.mockResolvedValueOnce({ id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', isSynced: 1 })
    tableApi.getFields.mockResolvedValueOnce([
      { fieldName: 'id', fieldType: 'BIGINT', deleted: 0 },
      { fieldName: 'amt', fieldType: 'DECIMAL', deleted: 0 }
    ])
    sourceTableSelect.vm.$emit('update:modelValue', 'shop.orders')
    sourceTableSelect.vm.$emit('change', 'shop.orders')
    await flushPromises()

    // 选择目标数据源和目标表（Doris UNIQUE）
    targetSelect.vm.$emit('update:modelValue', 'doris_dw')
    targetSelect.vm.$emit('change', 'doris_dw')
    await flushPromises()

    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 301, clusterId: 103, dbName: 'ods', tableName: 'ods_orders', qualifiedName: 'ods.ods_orders', isSynced: 1 }
    ])
    const targetTableSelect = wrapper.find('[data-test="batch-sync-target-table"]').findComponent({ name: 'ElSelect' })
    targetTableSelect.props('remoteMethod')('ods_orders')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()

    tableApi.getById.mockResolvedValueOnce({
      id: 301,
      clusterId: 103,
      dbName: 'ods',
      tableName: 'ods_orders',
      tableModel: 'UNIQUE',
      keyColumns: '`biz_date`, `order_id`',
      partitionColumn: 'biz_date',
      isSynced: 1
    })
    tableApi.getFields.mockResolvedValueOnce([
      { fieldName: 'id', fieldType: 'BIGINT', deleted: 0 },
      { fieldName: 'amount', fieldType: 'DECIMAL', deleted: 0 }
    ])
    targetTableSelect.vm.$emit('update:modelValue', 'ods.ods_orders')
    targetTableSelect.vm.$emit('change', 'ods.ods_orders')
    await flushPromises()

    expect(wrapper.find('[data-test="batch-sync-target-meta"]').text()).toContain('UNIQUE')
    expect(wrapper.find('[data-test="batch-sync-lineage"]').text()).toContain('mysql_order / shop.orders')
    expect(wrapper.find('[data-test="batch-sync-lineage"]').text()).toContain('doris_dw / ods.ods_orders')

    // 填写任务名称并提交
    const nameInput = wrapper.find('input[placeholder="请输入任务名称"]')
    await nameInput.setValue('sync_orders_to_doris')
    const saveBtn = wrapper.findAll('button').find((btn) => btn.text().trim() === '保存')
    await saveBtn.trigger('click')
    await flushPromises()

    expect(taskApi.create).toHaveBeenCalledTimes(1)
    const sentPayload = taskApi.create.mock.calls[0][0]
    expect(sentPayload.inputTableIds).toBeUndefined()
    expect(sentPayload.outputTableIds).toBeUndefined()
    expect(sentPayload.task.dolphinNodeType).toBe('SEATUNNEL')
    expect(sentPayload.task).not.toHaveProperty('sourceTable')
    expect(sentPayload.task).not.toHaveProperty('targetTable')
    expect(sentPayload.task).not.toHaveProperty('targetDatasourceName')
    expect(sentPayload.task).not.toHaveProperty('columnMapping')
    expect(sentPayload.task.syncConfig).toEqual({
      source: {
        datasource: 'mysql_order',
        table: 'shop.orders'
      },
      target: {
        datasource: 'doris_dw',
        table: 'ods.ods_orders',
        writeMode: 'append'
      },
      settings: {
        parallelism: 1,
        batchSize: 1000
      }
    })

    wrapper.unmount()
  })

  it('switches between Form and Code views, blocks switch/submit on syntax error while preserving text, and submits valid JSON/YAML', async () => {
    const wrapper = mountDrawer()
    await wrapper.vm.open(null, { dolphinNodeType: 'SEATUNNEL', taskName: 'sync_pg_to_doris' })
    await flushPromises()

    // 切到代码视图
    const modeToggle = wrapper.findComponent({ name: 'ElRadioGroup' })
    const batchModeToggle = wrapper.find('[data-test="batch-sync-mode-toggle"]').findComponent({ name: 'ElRadioGroup' })
    expect(modeToggle.exists()).toBe(true)
    batchModeToggle.vm.$emit('update:modelValue', 'code')
    await flushPromises()

    const editor = wrapper.find('.code-stub')
    expect(editor.exists()).toBe(true)

    // 输入重复键错误 -> 显示行列、保留文本、阻止切回表单和提交
    const invalidYaml = 'source:\n  datasource: pg_crm\n  datasource: mysql_order\n'
    await editor.setValue(invalidYaml)
    await flushPromises()

    const errBanner = wrapper.find('[data-test="batch-sync-code-error"]')
    expect(errBanner.exists()).toBe(true)
    expect(errBanner.text()).toContain('第 3 行第 3 列')
    expect(wrapper.find('.code-stub').element.value).toBe(invalidYaml)

    // 尝试切回表单 -> 被阻止，仍留在代码模式
    batchModeToggle.vm.$emit('update:modelValue', 'form')
    await flushPromises()
    expect(wrapper.find('.code-stub').exists()).toBe(true)
    expect(wrapper.find('.code-stub').element.value).toBe(invalidYaml)

    // 尝试保存 -> 被阻止
    const saveBtn = wrapper.findAll('button').find((btn) => btn.text().trim() === '保存')
    await saveBtn.trigger('click')
    await flushPromises()
    expect(taskApi.create).not.toHaveBeenCalled()

    // 粘贴合法 JSON -> 清除错误，切回表单可回填并加载表元数据，再次切回代码并提交
    const validJson = JSON.stringify({
      source: {
        datasource: 'doris_dw',
        table: 'ads.sales_daily',
        where: 'status = 1'
      },
      target: {
        datasource: 'pg_crm',
        table: 'analytics.sales_daily',
        writeMode: 'overwrite',
        partitionColumn: 'biz_date'
      },
      columns: [
        { source: 'biz_date', target: 'biz_date' },
        { source: 'amt', target: 'amount' }
      ],
      settings: {
        parallelism: 2,
        batchSize: 500
      }
    })
    await editor.setValue(validJson)
    await flushPromises()
    expect(wrapper.find('[data-test="batch-sync-code-error"]').exists()).toBe(false)

    tableApi.searchOptions
      .mockResolvedValueOnce([{ id: 401, clusterId: 103, dbName: 'ads', tableName: 'sales_daily', isSynced: 1 }])
      .mockResolvedValueOnce([{ id: 402, clusterId: 102, dbName: 'analytics', tableName: 'sales_daily', isSynced: 1 }])
    tableApi.getById
      .mockResolvedValueOnce({ id: 401, clusterId: 103, dbName: 'ads', tableName: 'sales_daily', isSynced: 1 })
      .mockResolvedValueOnce({ id: 402, clusterId: 102, dbName: 'analytics', tableName: 'sales_daily', isSynced: 1 })
    tableApi.getFields
      .mockResolvedValueOnce([{ fieldName: 'biz_date', deleted: 0 }, { fieldName: 'amt', deleted: 0 }])
      .mockResolvedValueOnce([{ fieldName: 'biz_date', deleted: 0 }, { fieldName: 'amount', deleted: 0 }])

    batchModeToggle.vm.$emit('update:modelValue', 'form')
    await flushPromises()

    expect(wrapper.find('.code-stub').exists()).toBe(false)
    expect(wrapper.find('[data-test="batch-sync-lineage"]').text()).toContain('doris_dw / ads.sales_daily')
    expect(wrapper.find('[data-test="batch-sync-lineage"]').text()).toContain('pg_crm / analytics.sales_daily')

    // 切回代码视图并提交
    batchModeToggle.vm.$emit('update:modelValue', 'code')
    await flushPromises()
    expect(wrapper.find('.code-stub').element.value).toContain('writeMode: overwrite')
    expect(wrapper.find('.code-stub').element.value).toContain('partitionColumn: biz_date')

    await saveBtn.trigger('click')
    await flushPromises()
    expect(taskApi.create).toHaveBeenCalledTimes(1)
    expect(taskApi.create.mock.calls[0][0].task.syncConfig).toEqual({
      source: {
        datasource: 'doris_dw',
        table: 'ads.sales_daily',
        where: 'status = 1'
      },
      target: {
        datasource: 'pg_crm',
        table: 'analytics.sales_daily',
        writeMode: 'overwrite',
        partitionColumn: 'biz_date'
      },
      columns: [
        { source: 'biz_date', target: 'biz_date' },
        { source: 'amt', target: 'amount' }
      ],
      settings: {
        parallelism: 2,
        batchSize: 500
      }
    })

    wrapper.unmount()
  })

  it('prevents stale search and table metadata responses from backfilling after switching source datasource', async () => {
    const slowSearch = createDeferred()
    const slowMeta = createDeferred()
    const slowFields = createDeferred()

    const wrapper = mountDrawer()
    await wrapper.vm.open(null, { dolphinNodeType: 'SEATUNNEL' })
    await flushPromises()

    const sourceSelect = wrapper.find('[data-test="batch-sync-source-ds"]').findComponent({ name: 'ElSelect' })
    const sourceTableSelect = wrapper.find('[data-test="batch-sync-source-table"]').findComponent({ name: 'ElSelect' })

    // 1. 选源 mysql_order，触发一个慢速搜索请求
    sourceSelect.vm.$emit('update:modelValue', 'mysql_order')
    sourceSelect.vm.$emit('change', 'mysql_order')
    await flushPromises()

    tableApi.searchOptions.mockReturnValueOnce(slowSearch.promise)
    sourceTableSelect.props('remoteMethod')('old_table')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()

    // 2. 在旧搜索返回前切换源到 pg_crm，再完成新搜索与表元数据加载
    sourceSelect.vm.$emit('update:modelValue', 'pg_crm')
    sourceSelect.vm.$emit('change', 'pg_crm')
    await flushPromises()

    // 旧搜索迟到返回 -> 不应回填到 pg_crm 的选项中
    slowSearch.resolve([
      { id: 999, clusterId: 101, dbName: 'shop', tableName: 'stale_mysql_table' }
    ])
    await flushPromises()
    const optionsAfterStaleSearch = sourceTableSelect.findAllComponents({ name: 'ElOption' }).map((o) => o.props('value'))
    expect(optionsAfterStaleSearch).not.toContain('shop.stale_mysql_table')

    // 3. 在 pg_crm 选一张表触发慢速元数据请求，然后切换源到 doris_dw
    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 501, clusterId: 102, dbName: 'public', tableName: 'pg_customers', isSynced: 1 }
    ])
    sourceTableSelect.props('remoteMethod')('pg_customers')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()

    tableApi.getById.mockReturnValueOnce(slowMeta.promise)
    tableApi.getFields.mockReturnValueOnce(slowFields.promise)
    sourceTableSelect.vm.$emit('update:modelValue', 'public.pg_customers')
    sourceTableSelect.vm.$emit('change', 'public.pg_customers')
    await flushPromises()

    // 切源到 doris_dw -> 立即清空旧状态并废弃旧元数据请求
    sourceSelect.vm.$emit('update:modelValue', 'doris_dw')
    sourceSelect.vm.$emit('change', 'doris_dw')
    await flushPromises()

    slowMeta.resolve({ id: 501, clusterId: 102, dbName: 'public', tableName: 'pg_customers', isSynced: 1 })
    slowFields.resolve([{ fieldName: 'stale_col', deleted: 0 }])
    await flushPromises()

    expect(wrapper.find('[data-test="batch-sync-source-meta"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('hydrates existing SEATUNNEL task for editing and reads back server name model on save', async () => {
    taskApi.getById.mockResolvedValue({
      id: 77,
      taskName: 'existing_batch_sync',
      dolphinNodeType: 'SEATUNNEL',
      dolphinFlag: 'YES',
      syncConfig: {
        source: { datasource: 'mysql_order', table: 'shop.orders', where: 'status = 1' },
        target: { datasource: 'doris_dw', table: 'ods.ods_orders', writeMode: 'append' },
        columns: [{ source: 'id', target: 'id' }],
        settings: { parallelism: 2, batchSize: 500 }
      }
    })
    taskApi.getTaskLineage.mockResolvedValue({
      inputTableIds: [201],
      outputTableIds: [301]
    })
    tableApi.getById
      .mockResolvedValueOnce({ id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', isSynced: 1 })
      .mockResolvedValueOnce({ id: 301, clusterId: 103, dbName: 'ods', tableName: 'ods_orders', tableModel: 'UNIQUE', isSynced: 1 })
    tableApi.getFields
      .mockResolvedValueOnce([{ fieldName: 'id', deleted: 0 }])
      .mockResolvedValueOnce([{ fieldName: 'id', deleted: 0 }])

    const wrapper = mountDrawer()
    await wrapper.vm.open(77)
    await flushPromises()

    expect(wrapper.find('[data-test="batch-sync-lineage"]').text()).toContain('mysql_order / shop.orders')
    expect(wrapper.find('[data-test="batch-sync-lineage"]').text()).toContain('doris_dw / ods.ods_orders')
    expect(wrapper.find('[data-test="batch-sync-target-meta"]').text()).toContain('UNIQUE')

    taskApi.update.mockResolvedValueOnce({
      id: 77,
      taskName: 'existing_batch_sync',
      dolphinNodeType: 'SEATUNNEL',
      syncConfig: {
        source: { datasource: 'mysql_order_renamed', table: 'shop.orders', where: 'status = 1' },
        target: { datasource: 'doris_dw', table: 'ods.ods_orders', writeMode: 'append' },
        columns: [{ source: 'id', target: 'id' }],
        settings: { parallelism: 2, batchSize: 500 }
      }
    })

    const saveBtn = wrapper.findAll('button').find((btn) => btn.text().trim() === '保存')
    await saveBtn.trigger('click')
    await flushPromises()

    expect(taskApi.update).toHaveBeenCalledTimes(1)
    expect(taskApi.update.mock.calls[0][0]).toBe(77)
    expect(taskApi.update.mock.calls[0][1].task.syncConfig.source.datasource).toBe('mysql_order')
    expect(wrapper.vm.batchSync.source.datasource).toBe('mysql_order_renamed')
    expect(wrapper.vm.batchSyncCodeText).toContain('datasource: mysql_order_renamed')
    expect(messages.success).toHaveBeenCalled()

    wrapper.unmount()
  })

  it('warns and blocks submit when Doris target table is not UNIQUE under append mode', async () => {
    const wrapper = mountDrawer()
    await wrapper.vm.open(null, { dolphinNodeType: 'SEATUNNEL', taskName: 'sync_dup_doris' })
    await flushPromises()

    const sourceSelect = wrapper.find('[data-test="batch-sync-source-ds"]').findComponent({ name: 'ElSelect' })
    sourceSelect.vm.$emit('update:modelValue', 'mysql_order')
    sourceSelect.vm.$emit('change', 'mysql_order')
    await flushPromises()

    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', isSynced: 1 }
    ])
    const sourceTableSelect = wrapper.find('[data-test="batch-sync-source-table"]').findComponent({ name: 'ElSelect' })
    sourceTableSelect.props('remoteMethod')('orders')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()

    tableApi.getById.mockResolvedValueOnce({ id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', isSynced: 1 })
    tableApi.getFields.mockResolvedValueOnce([{ fieldName: 'id', deleted: 0 }])
    sourceTableSelect.vm.$emit('update:modelValue', 'shop.orders')
    sourceTableSelect.vm.$emit('change', 'shop.orders')
    await flushPromises()

    const targetSelect = wrapper.find('[data-test="batch-sync-target-ds"]').findComponent({ name: 'ElSelect' })
    targetSelect.vm.$emit('update:modelValue', 'doris_dw')
    targetSelect.vm.$emit('change', 'doris_dw')
    await flushPromises()

    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 302, clusterId: 103, dbName: 'ods', tableName: 'ods_events_dup', isSynced: 1 }
    ])
    const targetTableSelect = wrapper.find('[data-test="batch-sync-target-table"]').findComponent({ name: 'ElSelect' })
    targetTableSelect.props('remoteMethod')('ods_events_dup')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()

    tableApi.getById.mockResolvedValueOnce({
      id: 302,
      clusterId: 103,
      dbName: 'ods',
      tableName: 'ods_events_dup',
      tableModel: 'DUPLICATE',
      isSynced: 1
    })
    tableApi.getFields.mockResolvedValueOnce([{ fieldName: 'id', deleted: 0 }])
    targetTableSelect.vm.$emit('update:modelValue', 'ods.ods_events_dup')
    targetTableSelect.vm.$emit('change', 'ods.ods_events_dup')
    await flushPromises()

    expect(wrapper.find('[data-test="batch-sync-doris-model-warning"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="batch-sync-doris-model-warning"]').text()).toContain('UNIQUE')
    expect(wrapper.find('[data-test="batch-sync-doris-write-mode-hint"]').text()).toContain('Duplicate Key')

    const writeModeRadios = wrapper
      .find('[data-test="batch-sync-write-mode"]')
      .findAllComponents({ name: 'ElRadio' })
    const appendRadio = writeModeRadios.find((r) => r.props('value') === 'append')
    const upsertRadio = writeModeRadios.find((r) => r.props('value') === 'upsert')
    const overwriteRadio = writeModeRadios.find((r) => r.props('value') === 'overwrite')
    expect(appendRadio.props('disabled')).toBe(true)
    expect(upsertRadio.props('disabled')).toBe(true)
    expect(overwriteRadio.props('disabled')).toBe(false)

    const saveBtn = wrapper.findAll('button').find((btn) => btn.text().trim() === '保存')
    await saveBtn.trigger('click')
    await flushPromises()

    expect(taskApi.create).not.toHaveBeenCalled()
    expect(messages.error).toHaveBeenCalledWith(expect.stringContaining('UNIQUE'))
    wrapper.unmount()
  })

  it('allows Doris target overwrite for DUPLICATE and UNIQUE tables with partitionColumn slice control', async () => {
    const wrapper = mountDrawer()
    await wrapper.vm.open(null, { dolphinNodeType: 'SEATUNNEL', taskName: 'sync_doris_overwrite' })
    await flushPromises()

    const sourceSelect = wrapper.find('[data-test="batch-sync-source-ds"]').findComponent({ name: 'ElSelect' })
    sourceSelect.vm.$emit('update:modelValue', 'mysql_order')
    sourceSelect.vm.$emit('change', 'mysql_order')
    await flushPromises()

    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', isSynced: 1 }
    ])
    const sourceTableSelect = wrapper.find('[data-test="batch-sync-source-table"]').findComponent({ name: 'ElSelect' })
    sourceTableSelect.props('remoteMethod')('orders')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()

    tableApi.getById.mockResolvedValueOnce({ id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', isSynced: 1 })
    tableApi.getFields.mockResolvedValueOnce([
      { fieldName: 'biz_date', fieldType: 'DATE', deleted: 0 },
      { fieldName: 'id', fieldType: 'BIGINT', deleted: 0 }
    ])
    sourceTableSelect.vm.$emit('update:modelValue', 'shop.orders')
    sourceTableSelect.vm.$emit('change', 'shop.orders')
    await flushPromises()

    const targetSelect = wrapper.find('[data-test="batch-sync-target-ds"]').findComponent({ name: 'ElSelect' })
    targetSelect.vm.$emit('update:modelValue', 'doris_dw')
    targetSelect.vm.$emit('change', 'doris_dw')
    await flushPromises()

    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 302, clusterId: 103, dbName: 'ods', tableName: 'ods_events_dup', isSynced: 1 }
    ])
    const targetTableSelect = wrapper.find('[data-test="batch-sync-target-table"]').findComponent({ name: 'ElSelect' })
    targetTableSelect.props('remoteMethod')('ods_events_dup')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()

    tableApi.getById.mockResolvedValueOnce({
      id: 302,
      clusterId: 103,
      dbName: 'ods',
      tableName: 'ods_events_dup',
      tableModel: 'DUPLICATE',
      isSynced: 1
    })
    tableApi.getFields.mockResolvedValueOnce([
      { fieldName: 'biz_date', fieldType: 'DATEV2', deleted: 0 },
      { fieldName: 'id', fieldType: 'BIGINT', deleted: 0 }
    ])
    targetTableSelect.vm.$emit('update:modelValue', 'ods.ods_events_dup')
    targetTableSelect.vm.$emit('change', 'ods.ods_events_dup')
    await flushPromises()

    // 切换为 overwrite -> 告警消失，显示切片列控件，提交成功
    const writeModeGroup = wrapper.find('[data-test="batch-sync-write-mode"]').findComponent({ name: 'ElRadioGroup' })
    writeModeGroup.vm.$emit('update:modelValue', 'overwrite')
    writeModeGroup.vm.$emit('change', 'overwrite')
    await flushPromises()

    expect(wrapper.find('[data-test="batch-sync-doris-model-warning"]').exists()).toBe(false)
    const partitionSelect = wrapper.find('[data-test="batch-sync-partition-column"]').findComponent({ name: 'ElSelect' })
    expect(partitionSelect.exists()).toBe(true)
    const sliceOptionValues = partitionSelect.findAllComponents({ name: 'ElOption' }).map((opt) => opt.props('value'))
    expect(sliceOptionValues).toContain('biz_date')

    partitionSelect.vm.$emit('update:modelValue', 'biz_date')
    await flushPromises()

    const saveBtn = wrapper.findAll('button').find((btn) => btn.text().trim() === '保存')
    await saveBtn.trigger('click')
    await flushPromises()

    expect(taskApi.create).toHaveBeenCalledTimes(1)
    expect(taskApi.create.mock.calls[0][0].task.syncConfig.target).toEqual({
      datasource: 'doris_dw',
      table: 'ods.ods_events_dup',
      writeMode: 'overwrite',
      partitionColumn: 'biz_date'
    })
    wrapper.unmount()

    // Also verify Doris UNIQUE table allows both append and overwrite (upsert disabled) and submits overwrite
    const uniqueWrapper = mountDrawer()
    await uniqueWrapper.vm.open(null, { dolphinNodeType: 'SEATUNNEL', taskName: 'sync_doris_unique_overwrite' })
    await flushPromises()

    const uSourceSelect = uniqueWrapper.find('[data-test="batch-sync-source-ds"]').findComponent({ name: 'ElSelect' })
    uSourceSelect.vm.$emit('update:modelValue', 'mysql_order')
    uSourceSelect.vm.$emit('change', 'mysql_order')
    await flushPromises()

    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', isSynced: 1 }
    ])
    const uSourceTableSelect = uniqueWrapper.find('[data-test="batch-sync-source-table"]').findComponent({ name: 'ElSelect' })
    uSourceTableSelect.props('remoteMethod')('orders')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()
    tableApi.getById.mockResolvedValueOnce({ id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', isSynced: 1 })
    tableApi.getFields.mockResolvedValueOnce([{ fieldName: 'biz_date', fieldType: 'DATE', deleted: 0 }])
    uSourceTableSelect.vm.$emit('update:modelValue', 'shop.orders')
    uSourceTableSelect.vm.$emit('change', 'shop.orders')
    await flushPromises()

    const uTargetSelect = uniqueWrapper.find('[data-test="batch-sync-target-ds"]').findComponent({ name: 'ElSelect' })
    uTargetSelect.vm.$emit('update:modelValue', 'doris_dw')
    uTargetSelect.vm.$emit('change', 'doris_dw')
    await flushPromises()

    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 301, clusterId: 103, dbName: 'ods', tableName: 'ods_orders', isSynced: 1 }
    ])
    const uTargetTableSelect = uniqueWrapper.find('[data-test="batch-sync-target-table"]').findComponent({ name: 'ElSelect' })
    uTargetTableSelect.props('remoteMethod')('ods_orders')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()
    tableApi.getById.mockResolvedValueOnce({
      id: 301,
      clusterId: 103,
      dbName: 'ods',
      tableName: 'ods_orders',
      tableModel: 'UNIQUE',
      keyColumns: '`biz_date`, `order_id`',
      partitionColumn: 'biz_date',
      isSynced: 1
    })
    tableApi.getFields.mockResolvedValueOnce([{ fieldName: 'biz_date', fieldType: 'DATEV2', deleted: 0 }])
    uTargetTableSelect.vm.$emit('update:modelValue', 'ods.ods_orders')
    uTargetTableSelect.vm.$emit('change', 'ods.ods_orders')
    await flushPromises()

    const uRadios = uniqueWrapper.find('[data-test="batch-sync-write-mode"]').findAllComponents({ name: 'ElRadio' })
    expect(uRadios.find((r) => r.props('value') === 'append').props('disabled')).toBe(false)
    expect(uRadios.find((r) => r.props('value') === 'upsert').props('disabled')).toBe(true)
    expect(uRadios.find((r) => r.props('value') === 'overwrite').props('disabled')).toBe(false)
    expect(uniqueWrapper.find('[data-test="batch-sync-doris-write-mode-hint"]').text()).toContain('Unique Key')

    const uModeGroup = uniqueWrapper.find('[data-test="batch-sync-write-mode"]').findComponent({ name: 'ElRadioGroup' })
    uModeGroup.vm.$emit('update:modelValue', 'overwrite')
    uModeGroup.vm.$emit('change', 'overwrite')
    await flushPromises()
    const uPartitionSelect = uniqueWrapper.find('[data-test="batch-sync-partition-column"]').findComponent({ name: 'ElSelect' })
    uPartitionSelect.vm.$emit('update:modelValue', 'biz_date')
    await flushPromises()

    const uSaveBtn = uniqueWrapper.findAll('button').find((btn) => btn.text().trim() === '保存')
    await uSaveBtn.trigger('click')
    await flushPromises()
    expect(taskApi.create).toHaveBeenCalledTimes(2)
    expect(taskApi.create.mock.calls[1][0].task.syncConfig.target).toEqual({
      datasource: 'doris_dw',
      table: 'ods.ods_orders',
      writeMode: 'overwrite',
      partitionColumn: 'biz_date'
    })
    uniqueWrapper.unmount()
  })

  it('warns and disables all write modes for Doris AGGREGATE target tables', async () => {
    const wrapper = mountDrawer()
    await wrapper.vm.open(null, { dolphinNodeType: 'SEATUNNEL', taskName: 'sync_doris_agg' })
    await flushPromises()

    const sourceSelect = wrapper.find('[data-test="batch-sync-source-ds"]').findComponent({ name: 'ElSelect' })
    sourceSelect.vm.$emit('update:modelValue', 'mysql_order')
    sourceSelect.vm.$emit('change', 'mysql_order')
    await flushPromises()

    const targetSelect = wrapper.find('[data-test="batch-sync-target-ds"]').findComponent({ name: 'ElSelect' })
    targetSelect.vm.$emit('update:modelValue', 'doris_dw')
    targetSelect.vm.$emit('change', 'doris_dw')
    await flushPromises()

    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 304, clusterId: 103, dbName: 'ods', tableName: 'ods_agg', isSynced: 1 }
    ])
    const targetTableSelect = wrapper.find('[data-test="batch-sync-target-table"]').findComponent({ name: 'ElSelect' })
    targetTableSelect.props('remoteMethod')('ods_agg')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()

    tableApi.getById.mockResolvedValueOnce({
      id: 304,
      clusterId: 103,
      dbName: 'ods',
      tableName: 'ods_agg',
      tableModel: 'AGGREGATE',
      isSynced: 1
    })
    tableApi.getFields.mockResolvedValueOnce([{ fieldName: 'biz_date', fieldType: 'DATE', deleted: 0 }])
    targetTableSelect.vm.$emit('update:modelValue', 'ods.ods_agg')
    targetTableSelect.vm.$emit('change', 'ods.ods_agg')
    await flushPromises()

    expect(wrapper.find('[data-test="batch-sync-doris-model-warning"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="batch-sync-doris-model-warning"]').text()).toContain('AGGREGATE')
    const writeModeRadios = wrapper
      .find('[data-test="batch-sync-write-mode"]')
      .findAllComponents({ name: 'ElRadio' })
    writeModeRadios.forEach((radio) => {
      expect(radio.props('disabled')).toBe(true)
    })
    wrapper.unmount()
  })

  it('disables all modes and blocks submit when loaded Doris table has empty tableModel, and checks Unique Key / partition constraints', async () => {
    const wrapper = mountDrawer()
    await wrapper.vm.open(null, { dolphinNodeType: 'SEATUNNEL', taskName: 'sync_doris_unknown_model' })
    await flushPromises()

    const sourceSelect = wrapper.find('[data-test="batch-sync-source-ds"]').findComponent({ name: 'ElSelect' })
    sourceSelect.vm.$emit('update:modelValue', 'mysql_order')
    sourceSelect.vm.$emit('change', 'mysql_order')
    await flushPromises()

    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', isSynced: 1 }
    ])
    const sourceTableSelect = wrapper.find('[data-test="batch-sync-source-table"]').findComponent({ name: 'ElSelect' })
    sourceTableSelect.props('remoteMethod')('orders')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()
    tableApi.getById.mockResolvedValueOnce({ id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', isSynced: 1 })
    tableApi.getFields.mockResolvedValueOnce([{ fieldName: 'biz_date', fieldType: 'DATE', deleted: 0 }])
    sourceTableSelect.vm.$emit('update:modelValue', 'shop.orders')
    sourceTableSelect.vm.$emit('change', 'shop.orders')
    await flushPromises()

    const targetSelect = wrapper.find('[data-test="batch-sync-target-ds"]').findComponent({ name: 'ElSelect' })
    targetSelect.vm.$emit('update:modelValue', 'doris_dw')
    targetSelect.vm.$emit('change', 'doris_dw')
    await flushPromises()

    // 元数据尚未加载时，append/overwrite 可选
    let radios = wrapper.find('[data-test="batch-sync-write-mode"]').findAllComponents({ name: 'ElRadio' })
    expect(radios.find((r) => r.props('value') === 'overwrite').props('disabled')).toBe(false)

    // 选中已加载但 tableModel 为空的 Doris 表 -> 禁用所有写入模式、提示重新采集并阻断提交
    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 305, clusterId: 103, dbName: 'ods', tableName: 'ods_unknown', isSynced: 1 }
    ])
    const targetTableSelect = wrapper.find('[data-test="batch-sync-target-table"]').findComponent({ name: 'ElSelect' })
    targetTableSelect.props('remoteMethod')('ods_unknown')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()
    tableApi.getById.mockResolvedValueOnce({
      id: 305,
      clusterId: 103,
      dbName: 'ods',
      tableName: 'ods_unknown',
      tableModel: '',
      isSynced: 1
    })
    tableApi.getFields.mockResolvedValueOnce([{ fieldName: 'biz_date', fieldType: 'DATE', deleted: 0 }])
    targetTableSelect.vm.$emit('update:modelValue', 'ods.ods_unknown')
    targetTableSelect.vm.$emit('change', 'ods.ods_unknown')
    await flushPromises()

    expect(wrapper.find('[data-test="batch-sync-doris-model-warning"]').text()).toContain('重新采集')
    radios = wrapper.find('[data-test="batch-sync-write-mode"]').findAllComponents({ name: 'ElRadio' })
    radios.forEach((radio) => {
      expect(radio.props('disabled')).toBe(true)
    })

    const saveBtn = wrapper.findAll('button').find((btn) => btn.text().trim() === '保存')
    await saveBtn.trigger('click')
    await flushPromises()
    expect(taskApi.create).not.toHaveBeenCalled()
    expect(messages.error).toHaveBeenCalledWith(expect.stringContaining('tableModel'))

    // 切换为 UNIQUE 表但 keyColumns 不含 biz_date -> overwrite 时告警并阻断保存
    messages.error.mockClear()
    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 306, clusterId: 103, dbName: 'ods', tableName: 'ods_uniq_id', isSynced: 1 }
    ])
    targetTableSelect.props('remoteMethod')('ods_uniq_id')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()
    tableApi.getById.mockResolvedValueOnce({
      id: 306,
      clusterId: 103,
      dbName: 'ods',
      tableName: 'ods_uniq_id',
      tableModel: 'UNIQUE',
      keyColumns: '`order_id`',
      partitionColumn: null,
      isSynced: 1
    })
    tableApi.getFields.mockResolvedValueOnce([{ fieldName: 'biz_date', fieldType: 'DATE', deleted: 0 }])
    targetTableSelect.vm.$emit('update:modelValue', 'ods.ods_uniq_id')
    targetTableSelect.vm.$emit('change', 'ods.ods_uniq_id')
    await flushPromises()

    const writeModeGroup = wrapper.find('[data-test="batch-sync-write-mode"]').findComponent({ name: 'ElRadioGroup' })
    writeModeGroup.vm.$emit('update:modelValue', 'overwrite')
    writeModeGroup.vm.$emit('change', 'overwrite')
    await flushPromises()
    const partitionSelect = wrapper.find('[data-test="batch-sync-partition-column"]').findComponent({ name: 'ElSelect' })
    partitionSelect.vm.$emit('update:modelValue', 'biz_date')
    await flushPromises()

    expect(wrapper.find('[data-test="batch-sync-doris-model-warning"]').text()).toContain('order_id')
    await saveBtn.trigger('click')
    await flushPromises()
    expect(taskApi.create).not.toHaveBeenCalled()
    expect(messages.error).toHaveBeenCalledWith(expect.stringContaining('order_id'))
    wrapper.unmount()
  })

  it('does not silently default writeMode or drop primaryKeys when switching code -> form', async () => {
    const wrapper = mountDrawer()
    await wrapper.vm.open(null, { dolphinNodeType: 'SEATUNNEL', taskName: 'sync_missing_write_mode' })
    await flushPromises()

    const batchModeToggle = wrapper.find('[data-test="batch-sync-mode-toggle"]').findComponent({ name: 'ElRadioGroup' })
    batchModeToggle.vm.$emit('update:modelValue', 'code')
    await flushPromises()

    const yamlWithoutWriteMode = [
      'source:',
      '  datasource: doris_dw',
      '  table: ads.sales_daily',
      'target:',
      '  datasource: pg_crm',
      '  table: analytics.sales_daily',
      '  primaryKeys:',
      '    - id'
    ].join('\n')
    await wrapper.find('.code-stub').setValue(yamlWithoutWriteMode)
    await flushPromises()

    // 在代码视图直接保存 -> 拒绝
    const saveBtn = wrapper.findAll('button').find((btn) => btn.text().trim() === '保存')
    await saveBtn.trigger('click')
    await flushPromises()
    expect(taskApi.create).not.toHaveBeenCalled()

    tableApi.searchOptions
      .mockResolvedValueOnce([{ id: 401, clusterId: 103, dbName: 'ads', tableName: 'sales_daily', isSynced: 1 }])
      .mockResolvedValueOnce([{ id: 402, clusterId: 102, dbName: 'analytics', tableName: 'sales_daily', isSynced: 1 }])
    tableApi.getById
      .mockResolvedValueOnce({ id: 401, clusterId: 103, dbName: 'ads', tableName: 'sales_daily', isSynced: 1 })
      .mockResolvedValueOnce({ id: 402, clusterId: 102, dbName: 'analytics', tableName: 'sales_daily', isSynced: 1 })
    tableApi.getFields
      .mockResolvedValueOnce([{ fieldName: 'id', deleted: 0 }])
      .mockResolvedValueOnce([{ fieldName: 'id', deleted: 0 }])

    // 切回表单 -> 不应补写 append，也不应丢弃 primaryKeys
    batchModeToggle.vm.$emit('update:modelValue', 'form')
    await flushPromises()

    expect(wrapper.vm.batchSync.target.writeMode).toBe('')
    expect(wrapper.vm.batchSync.target.primaryKeys).toEqual(['id'])
    expect(wrapper.find('[data-test="batch-sync-primary-keys"]').exists()).toBe(true)

    // 表单视图点击保存 -> 依然被拒绝，不会变成可保存的 append 任务
    await saveBtn.trigger('click')
    await flushPromises()
    expect(taskApi.create).not.toHaveBeenCalled()

    // 切回代码 -> writeMode 依然为空，primaryKeys 保留
    batchModeToggle.vm.$emit('update:modelValue', 'code')
    await flushPromises()
    expect(wrapper.vm.batchSyncCodeText).not.toContain('writeMode: append')
    expect(wrapper.vm.batchSyncCodeText).toContain('primaryKeys:')
    expect(wrapper.vm.batchSyncCodeText).toContain('- id')

    wrapper.unmount()
  })

  it('clears stale Doris model on code table change, blocks save until new metadata loads, and reports/clears load errors', async () => {
    const wrapper = mountDrawer()
    await wrapper.vm.open(null, { dolphinNodeType: 'SEATUNNEL', taskName: 'sync_table_switch_code' })
    await flushPromises()

    // 先在表单选 MySQL -> Doris DUPLICATE 表
    const sourceSelect = wrapper.find('[data-test="batch-sync-source-ds"]').findComponent({ name: 'ElSelect' })
    sourceSelect.vm.$emit('update:modelValue', 'mysql_order')
    sourceSelect.vm.$emit('change', 'mysql_order')
    await flushPromises()
    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', isSynced: 1 }
    ])
    const sourceTableSelect = wrapper.find('[data-test="batch-sync-source-table"]').findComponent({ name: 'ElSelect' })
    sourceTableSelect.props('remoteMethod')('orders')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()
    tableApi.getById.mockResolvedValueOnce({ id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', isSynced: 1 })
    tableApi.getFields.mockResolvedValueOnce([{ fieldName: 'id', deleted: 0 }])
    sourceTableSelect.vm.$emit('update:modelValue', 'shop.orders')
    sourceTableSelect.vm.$emit('change', 'shop.orders')
    await flushPromises()

    const targetSelect = wrapper.find('[data-test="batch-sync-target-ds"]').findComponent({ name: 'ElSelect' })
    targetSelect.vm.$emit('update:modelValue', 'doris_dw')
    targetSelect.vm.$emit('change', 'doris_dw')
    await flushPromises()
    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 302, clusterId: 103, dbName: 'ods', tableName: 'ods_dup', isSynced: 1 }
    ])
    const targetTableSelect = wrapper.find('[data-test="batch-sync-target-table"]').findComponent({ name: 'ElSelect' })
    targetTableSelect.props('remoteMethod')('ods_dup')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()
    tableApi.getById.mockResolvedValueOnce({ id: 302, clusterId: 103, dbName: 'ods', tableName: 'ods_dup', tableModel: 'DUPLICATE', isSynced: 1 })
    tableApi.getFields.mockResolvedValueOnce([{ fieldName: 'id', deleted: 0 }])
    targetTableSelect.vm.$emit('update:modelValue', 'ods.ods_dup')
    targetTableSelect.vm.$emit('change', 'ods.ods_dup')
    await flushPromises()
    expect(wrapper.find('[data-test="batch-sync-doris-model-warning"]').exists()).toBe(true)

    // 切到代码视图把目标表改为同集群 UNIQUE 表 ods.ods_unique
    const batchModeToggle = wrapper.find('[data-test="batch-sync-mode-toggle"]').findComponent({ name: 'ElRadioGroup' })
    batchModeToggle.vm.$emit('update:modelValue', 'code')
    await flushPromises()

    const updatedYaml = wrapper.vm.batchSyncCodeText.replace('ods.ods_dup', 'ods.ods_unique')
    await wrapper.find('.code-stub').setValue(updatedYaml)
    await flushPromises()

    // 切回表单：模拟目标表元数据查询挂起
    const pendingTargetSearch = createDeferred()
    tableApi.searchOptions.mockReturnValueOnce(pendingTargetSearch.promise)

    const switchPromise = batchModeToggle.vm.$emit('update:modelValue', 'form')
    await flushPromises()

    // 旧 DUPLICATE 警告已立即清除，显示加载中，点击保存被阻断（不能用旧 DUPLICATE 报错）
    expect(wrapper.find('[data-test="batch-sync-doris-model-warning"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="batch-sync-target-loading"]').exists()).toBe(true)

    messages.error.mockClear()
    const saveBtn = wrapper.findAll('button').find((btn) => btn.text().trim() === '保存')
    await saveBtn.trigger('click')
    await flushPromises()
    expect(taskApi.create).not.toHaveBeenCalled()
    expect(messages.warning).toHaveBeenCalledWith(expect.stringContaining('元数据正在加载中'))
    expect(messages.error).not.toHaveBeenCalledWith(expect.stringContaining('DUPLICATE'))

    // 查询失败 -> 显示绑定到新表 ods.ods_unique 的错误，且阻止保存
    pendingTargetSearch.reject(new Error('network down'))
    await switchPromise
    await flushPromises()

    const errEl = wrapper.find('[data-test="batch-sync-target-meta-error"]')
    expect(errEl.exists()).toBe(true)
    expect(errEl.text()).toContain('ods.ods_unique')

    await saveBtn.trigger('click')
    await flushPromises()
    expect(taskApi.create).not.toHaveBeenCalled()

    // 重试加载成功（返回 UNIQUE 表） -> 清除旧错误状态，可正常保存
    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 303, clusterId: 103, dbName: 'ods', tableName: 'ods_unique', isSynced: 1 }
    ])
    tableApi.getById.mockResolvedValueOnce({
      id: 303,
      clusterId: 103,
      dbName: 'ods',
      tableName: 'ods_unique',
      tableModel: 'UNIQUE',
      isSynced: 1
    })
    tableApi.getFields.mockResolvedValueOnce([{ fieldName: 'id', deleted: 0 }])

    await errEl.find('button').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-test="batch-sync-target-meta-error"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="batch-sync-target-meta"]').text()).toContain('UNIQUE')

    await saveBtn.trigger('click')
    await flushPromises()
    expect(taskApi.create).toHaveBeenCalledTimes(1)
    expect(taskApi.create.mock.calls[0][0].task.syncConfig.target.table).toBe('ods.ods_unique')

    wrapper.unmount()
  })

  it('disables uncollected tables (isSynced !== 1) in table pickers and blocks selecting them', async () => {
    const wrapper = mountDrawer()
    await wrapper.vm.open(null, { dolphinNodeType: 'SEATUNNEL', taskName: 'sync_synced_guard' })
    await flushPromises()

    const sourceSelect = wrapper.find('[data-test="batch-sync-source-ds"]').findComponent({ name: 'ElSelect' })
    sourceSelect.vm.$emit('update:modelValue', 'mysql_order')
    sourceSelect.vm.$emit('change', 'mysql_order')
    await flushPromises()

    tableApi.searchOptions.mockResolvedValueOnce([
      { id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', isSynced: 1 },
      { id: 202, clusterId: 101, dbName: 'shop', tableName: 'orders_draft', isSynced: 0 }
    ])
    const sourceTableSelect = wrapper.find('[data-test="batch-sync-source-table"]').findComponent({ name: 'ElSelect' })
    sourceTableSelect.props('remoteMethod')('orders')
    await new Promise((r) => setTimeout(r, 250))
    await flushPromises()

    const options = sourceTableSelect.findAllComponents({ name: 'ElOption' })
    const collectedOpt = options.find((opt) => opt.props('value') === 'shop.orders')
    const uncollectedOpt = options.find((opt) => opt.props('value') === 'shop.orders_draft')

    expect(collectedOpt.props('disabled')).toBe(false)
    expect(uncollectedOpt.props('disabled')).toBe(true)
    expect(uncollectedOpt.props('label')).toContain('未采集物理元数据')

    // 即使强行触发 change，也不允许选中未采集表
    sourceTableSelect.vm.$emit('update:modelValue', 'shop.orders_draft')
    sourceTableSelect.vm.$emit('change', 'shop.orders_draft')
    await flushPromises()
    expect(wrapper.vm.batchSync.source.table).toBe('')
    expect(messages.warning).toHaveBeenCalledWith(expect.stringContaining('未采集物理元数据'))

    wrapper.unmount()
  })

  it('sends explicit null workflowId when user clears workflow binding during edit', async () => {
    taskApi.getById.mockResolvedValue({
      id: 77,
      taskName: 'bound_batch_sync',
      workflowId: 10,
      dolphinNodeType: 'SEATUNNEL',
      dolphinFlag: 'YES',
      syncConfig: {
        source: { datasource: 'mysql_order', table: 'shop.orders' },
        target: { datasource: 'doris_dw', table: 'ods.ods_orders', writeMode: 'append' },
        columns: [{ source: 'id', target: 'id' }],
        settings: { parallelism: 1, batchSize: 1000 }
      }
    })
    taskApi.getTaskLineage.mockResolvedValue({
      inputTableIds: [201],
      outputTableIds: [301]
    })
    tableApi.getById
      .mockResolvedValueOnce({ id: 201, clusterId: 101, dbName: 'shop', tableName: 'orders', isSynced: 1 })
      .mockResolvedValueOnce({ id: 301, clusterId: 103, dbName: 'ods', tableName: 'ods_orders', tableModel: 'UNIQUE', isSynced: 1 })
    tableApi.getFields
      .mockResolvedValueOnce([{ fieldName: 'id', deleted: 0 }])
      .mockResolvedValueOnce([{ fieldName: 'id', deleted: 0 }])

    const wrapper = mountDrawer()
    await wrapper.vm.open(77)
    await flushPromises()

    const workflowSelect = wrapper.findAllComponents({ name: 'ElSelect' })
      .find((sel) => sel.props('placeholder') === '可选择工作流（可选）')
    expect(workflowSelect).toBeTruthy()
    expect(workflowSelect.props('valueOnClear')).toBeNull()

    // 模拟用户点击清除按钮（即使组件发出 undefined，也应归一化为显式 null）
    workflowSelect.vm.$emit('update:modelValue', undefined)
    await flushPromises()

    taskApi.update.mockResolvedValueOnce({
      id: 77,
      taskName: 'bound_batch_sync',
      workflowId: null,
      dolphinNodeType: 'SEATUNNEL'
    })

    const saveBtn = wrapper.findAll('button').find((btn) => btn.text().trim() === '保存')
    await saveBtn.trigger('click')
    await flushPromises()

    expect(taskApi.update).toHaveBeenCalledTimes(1)
    const sentPayload = JSON.parse(JSON.stringify(taskApi.update.mock.calls[0][1]))
    expect(Object.prototype.hasOwnProperty.call(sentPayload.task, 'workflowId')).toBe(true)
    expect(sentPayload.task.workflowId).toBeNull()

    wrapper.unmount()
  })
})
