import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { reactive } from 'vue'
import ElementPlus from 'element-plus'

const { routerPush, dorisApi } = vi.hoisted(() => ({
  routerPush: vi.fn(),
  dorisApi: { list: vi.fn(), getDatabases: vi.fn() }
}))

vi.mock('vue-router', () => ({ useRouter: () => ({ push: routerPush }) }))
vi.mock('@/api/doris', () => ({ dorisClusterApi: dorisApi }))

import BatchSyncWizard from '../BatchSyncWizard.vue'

const EIGHT_TABLES = [
  { sourceTableId: 1, tableName: 'orders', tableComment: '订单主表', fieldCount: 18, primaryKeys: ['id'], rowCount: 1200000, existingTasks: [] },
  { sourceTableId: 2, tableName: 'order_items', tableComment: '订单明细', fieldCount: 12, primaryKeys: ['id'], rowCount: 3400000, existingTasks: [] },
  { sourceTableId: 3, tableName: 'customers', tableComment: '客户', fieldCount: 22, primaryKeys: ['id'], rowCount: 300000, existingTasks: [] },
  { sourceTableId: 4, tableName: 'products', tableComment: '商品', fieldCount: 15, primaryKeys: ['id'], rowCount: 50000, existingTasks: [{ taskId: 90, taskName: 'sync_ods_trade_products' }] },
  { sourceTableId: 5, tableName: 'payments', tableComment: '支付流水', fieldCount: 11, primaryKeys: ['id'], rowCount: 1100000, existingTasks: [] },
  { sourceTableId: 6, tableName: 'refunds', tableComment: '退款', fieldCount: 9, primaryKeys: ['id'], rowCount: 80000, existingTasks: [] },
  { sourceTableId: 7, tableName: 'coupons', tableComment: '优惠券', fieldCount: 8, primaryKeys: ['id'], rowCount: 20000, existingTasks: [] },
  { sourceTableId: 8, tableName: 'audit_log', tableComment: '操作日志', fieldCount: 6, primaryKeys: [], rowCount: 9800000, existingTasks: [] }
]

const buildPreview = (req) => {
  const targets = EIGHT_TABLES.filter(t => t.tableName !== 'coupons').map(t => ({ targetTableId: 100 + t.sourceTableId, tableName: `ods_trade_${t.tableName}` }))
  const rows = req.rows.map(r => {
    const src = EIGHT_TABLES.find(t => t.sourceTableId === r.sourceTableId)
    const mode = r.mode || (src.tableName === 'audit_log' ? 'append' : req.mode || 'overwrite')
    const targetId = r.targetTableId ?? (src.tableName === 'coupons' ? null : 100 + src.sourceTableId)
    const target = targets.find(t => t.targetTableId === targetId)
    let status = 'ok', reason = '可以生成'
    if (!target) { status = 'block'; reason = '目标表 ods_trade_coupons 不存在' }
    else if (src.tableName === 'audit_log' && mode === 'append') { status = 'block'; reason = '按主键更新需要源表主键' }
    else if (src.tableName === 'refunds') { status = 'warn'; reason = '目标缺列 reason，不自动同步该列' }
    else if (src.tableName === 'products') { status = 'warn'; reason = '已有节点 sync_ods_trade_products，会再建一个' }
    const selected = status === 'block' ? false : r.selected !== false
    const columns = src.tableName === 'refunds'
      ? [{ source: 'id', sourceType: 'BIGINT', target: 'id', targetType: 'BIGINT' }, { source: 'reason', sourceType: 'VARCHAR(255)', target: null, targetType: null }]
      : [{ source: 'id', sourceType: 'BIGINT', target: 'id', targetType: 'BIGINT' }]
    return {
      sourceTableId: src.sourceTableId, sourceTable: src.tableName, targetTableId: target?.targetTableId ?? null,
      targetTable: target?.tableName ?? `ods_trade_${src.tableName}`, mode, partitionColumn: mode === 'overwrite' ? 'dt' : null,
      taskName: target ? `sync_${target.tableName}` : null, columns, primaryKeys: src.primaryKeys, targetKeys: ['id'], selected, status, reason
    }
  })
  const selectedCount = rows.filter(r => r.selected).length
  return {
    sourceId: req.sourceId, db: req.db, targetSourceId: req.targetSourceId, targetDb: req.targetDb, parallelism: req.parallelism || 1,
    workflowId: req.workflowId ?? null, newWorkflowName: req.newWorkflowName ?? null, ownerUserId: req.ownerUserId ?? 11,
    rows, selectedCount, skippedCount: rows.length - selectedCount, publishHint: '只生成草稿，需空间管理员发布工作流。', targets
  }
}

const createApis = () => ({
  taskApi: {
    batchSyncCandidates: vi.fn(async () => EIGHT_TABLES),
    batchSyncPreview: vi.fn(async (req) => buildPreview(req)),
    batchSyncGenerate: vi.fn(async (req) => ({
      workflowId: req.workflowId ?? null,
      created: req.confirmed.rows.filter(r => r.selected).map((r, i) => ({
        sourceTableId: r.sourceTableId, sourceTable: r.sourceTable, taskId: 500 + i, taskName: r.taskName, reason: '已生成'
      })),
      skipped: req.confirmed.rows.filter(r => !r.selected).map(r => ({
        sourceTableId: r.sourceTableId, sourceTable: r.sourceTable, taskId: null, taskName: null, reason: r.status === 'block' ? r.reason : '未勾选'
      }))
    }))
  },
  workflowApi: {
    list: vi.fn(async () => ({ records: [{ id: 88, workflowName: 'ods_trade_sync' }] })),
    ownerOptions: vi.fn(async () => [{ id: 11, displayName: '张敏' }, { id: 12, displayName: '王芳' }])
  }
})

const DialogStub = { props: ['modelValue'], template: '<div v-if="modelValue"><slot /><slot name="footer" /></div>' }

const mountWizard = (apis = createApis(), space = reactive({ id: 7, role: 'ADMIN' })) => ({
  apis, space,
  wrapper: mount(BatchSyncWizard, {
    global: {
      plugins: [ElementPlus],
      provide: { development: { ...apis, space, canWrite: true, isSpaceAdmin: true } },
      stubs: { ElDialog: DialogStub, ElDrawer: DialogStub },
      config: { warnHandler: () => {} }
    }
  })
})

const findBtn = (w, text) => w.findAll('button').find(b => b.text().trim() === text)

describe('BatchSyncWizard', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    dorisApi.list.mockResolvedValue([
      { id: 1, clusterName: 'mysql-trade', sourceType: 'MYSQL', typeDefinition: { capabilities: { batchSync: { supported: true } } } },
      { id: 2, clusterName: 'doris-main', sourceType: 'DORIS', typeDefinition: { capabilities: { batchSync: { supported: true } } } }
    ])
    dorisApi.getDatabases.mockImplementation(async id => (id === 1 ? ['trade'] : ['trade_ods']))
  })

  it('supports paste dedupe/missed, hide synced without dropping selection, template sample, and back navigation', async () => {
    const { wrapper } = mountWizard()
    await flushPromises()
    expect(findBtn(wrapper, '下一步').attributes('disabled')).toBeDefined()

    // Paste with duplicates and missing table
    await findBtn(wrapper, '批量粘贴表名').trigger('click')
    await flushPromises()
    await wrapper.find('textarea').setValue('orders, products\norders\nnot_exist_table')
    await findBtn(wrapper, '勾选').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('已选 2 张')
    expect(wrapper.text()).toContain('未找到：not_exist_table')

    // Hide synced hides products row but keeps it selected
    const hideBox = wrapper.find('.chk input[type="checkbox"]')
    await hideBox.setValue(true)
    expect(wrapper.findAll('tbody tr').map(r => r.text()).join(' ')).not.toContain('products')
    expect(wrapper.text()).toContain('已选 2 张')

    // Step 2 template sample + only 2 write modes + back preserves selection
    await findBtn(wrapper, '下一步').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('示例：trade.orders → ods_trade_orders')
    await wrapper.find('input[aria-label="目标表名模板"]').setValue('raw_{源库}_{源表}')
    expect(wrapper.text()).toContain('示例：trade.orders → raw_trade_orders')
    const modeOptions = wrapper.findAllComponents({ name: 'ElOption' }).map(o => o.props('label'))
    expect(modeOptions).toContain('按业务日期覆盖')
    expect(modeOptions).toContain('按主键更新')
    expect(modeOptions.join(' ')).not.toContain('Upsert')

    await findBtn(wrapper, '上一步').trigger('click')
    expect(wrapper.text()).toContain('已选 2 张')
    wrapper.unmount()
  })

  it('handles 8-table prototype fixture: filter keeps selection, block disabled, warn toggleable, edit, recheck, 6 created / 2 skipped with links', async () => {
    const { wrapper, apis } = mountWizard()
    await flushPromises()
    await wrapper.find('input[aria-label="全选"]').setValue(true)
    await findBtn(wrapper, '下一步').trigger('click')
    await flushPromises()
    await findBtn(wrapper, '下一步').trigger('click')
    await flushPromises()

    // Filter chips show totals; filtering does not change selection
    expect(wrapper.text()).toContain('全部 8')
    expect(wrapper.text()).toContain('可以生成 4')
    expect(wrapper.text()).toContain('有警告 2')
    expect(wrapper.text()).toContain('有问题 2')
    expect(wrapper.find('input[aria-label="生成 coupons"]').attributes('disabled')).toBeDefined()
    expect(wrapper.find('input[aria-label="生成 coupons"]').element.checked).toBe(false)
    expect(wrapper.find('input[aria-label="生成 refunds"]').attributes('disabled')).toBeUndefined()
    expect(wrapper.find('input[aria-label="生成 refunds"]').element.checked).toBe(true)

    // Filtering by warn keeps only 2 rows, totals unchanged
    await wrapper.findAll('.chip').find(c => c.text().includes('有警告')).trigger('click')
    expect(wrapper.findAll('tbody tr')).toHaveLength(2)
    expect(wrapper.text()).toContain('全部 8')

    // Field drawer opens for refunds showing unmatched column
    const warnRows = wrapper.findAll('tbody tr')
    await warnRows.find(r => r.text().includes('refunds')).find('button.link').trigger('click')
    await flushPromises()
    const drawer = wrapper.findComponent({ name: 'BatchSyncFieldDrawer' })
    expect(drawer.props('row').sourceTable).toBe('refunds')
    expect(drawer.text()).toContain('目标没有，不同步')

    // Toggle warn row off then back on, single-row edit, and recheck
    await wrapper.find('input[aria-label="生成 refunds"]').setValue(false)
    await flushPromises()
    expect(apis.taskApi.batchSyncPreview).toHaveBeenLastCalledWith(expect.objectContaining({
      rows: expect.arrayContaining([expect.objectContaining({ sourceTableId: 6, selected: false })])
    }))
    await wrapper.find('input[aria-label="生成 refunds"]').setValue(true)
    await flushPromises()

    await wrapper.findAll('.chip').find(c => c.text().includes('全部')).trigger('click')
    const modeSelects = wrapper.findAllComponents({ name: 'ElSelect' }).filter(s => s.props('ariaLabel') === '写入方式' || s.find('[aria-label="写入方式"]').exists())
    await modeSelects[0].vm.$emit('update:modelValue', 'append')
    await flushPromises()
    expect(apis.taskApi.batchSyncPreview).toHaveBeenLastCalledWith(expect.objectContaining({
      rows: expect.arrayContaining([expect.objectContaining({ sourceTableId: 1, mode: 'append' })])
    }))

    const callsBeforeRecheck = apis.taskApi.batchSyncPreview.mock.calls.length
    await findBtn(wrapper, '重新检查').trigger('click')
    await flushPromises()
    expect(apis.taskApi.batchSyncPreview.mock.calls.length).toBe(callsBeforeRecheck + 1)

    // Step 4: select existing workflow, verify in-flight double-submit guard
    await findBtn(wrapper, '下一步').trigger('click')
    await flushPromises()
    const wfSelect = wrapper.findAllComponents({ name: 'ElSelect' }).find(s => s.props('ariaLabel') === '放进工作流' || s.find('[aria-label="放进工作流"]').exists())
    await wfSelect.vm.$emit('update:modelValue', 'existing:88')
    await wfSelect.vm.$emit('change', 'existing:88')
    await flushPromises()
    expect(wrapper.text()).toContain('将生成 6 个同步节点，跳过 2 张有问题的表')

    let resolveGen
    apis.taskApi.batchSyncGenerate.mockImplementationOnce(() => new Promise(r => { resolveGen = r }))
    const genBtn = findBtn(wrapper, '生成 6 个节点')
    await genBtn.trigger('click')
    await genBtn.trigger('click')
    expect(apis.taskApi.batchSyncGenerate).toHaveBeenCalledTimes(1)
    const lastPreview = await apis.taskApi.batchSyncPreview.mock.results.at(-1).value
    resolveGen({
      workflowId: 88,
      created: lastPreview.rows.filter(r => r.selected).map((r, i) => ({ sourceTableId: r.sourceTableId, sourceTable: r.sourceTable, taskId: 500 + i, taskName: r.taskName, reason: '已生成' })),
      skipped: lastPreview.rows.filter(r => !r.selected).map(r => ({ sourceTableId: r.sourceTableId, sourceTable: r.sourceTable, taskId: null, taskName: null, reason: r.reason }))
    })
    await flushPromises()

    // Result page: 6 created + 2 skipped + TASK and WORKFLOW links
    expect(wrapper.text()).toContain('已生成 6 个同步节点，放进工作流 ods_trade_sync')
    expect(wrapper.text()).toContain('跳过：目标表 ods_trade_coupons 不存在')
    expect(wrapper.text()).toContain('跳过：按主键更新需要源表主键')
    await wrapper.findAll('button.link').find(b => b.text().trim() === 'sync_ods_trade_orders').trigger('click')
    expect(routerPush).toHaveBeenCalledWith({ path: '/tasks', query: { spaceId: '7', taskId: '500' } })
    await findBtn(wrapper, '去工作流发布').trigger('click')
    expect(routerPush).toHaveBeenCalledWith({ path: '/workflows/88', query: { spaceId: '7' } })
    wrapper.unmount()
  })

  it('hides publish button when unbound and resets state when space changes', async () => {
    const { wrapper, space } = mountWizard()
    await flushPromises()
    await wrapper.find('input[aria-label="选择 orders"]').setValue(true)
    await findBtn(wrapper, '下一步').trigger('click')
    await flushPromises()
    await findBtn(wrapper, '下一步').trigger('click')
    await flushPromises()
    await findBtn(wrapper, '下一步').trigger('click')
    await flushPromises()
    await findBtn(wrapper, '生成 1 个节点').trigger('click')
    await flushPromises()

    expect(findBtn(wrapper, '去工作流发布')).toBeUndefined()
    expect(wrapper.text()).toContain('已生成 1 个同步节点')

    // Switch space clears wizard back to step 1 with 0 picked
    space.id = 9
    await flushPromises()
    expect(wrapper.find('.step.on').text()).toContain('1. 选源表')
    expect(wrapper.text()).toContain('已选 0 张')
    wrapper.unmount()
  })
})
