import { flushPromises, shallowMount } from '@vue/test-utils'
import { nextTick, reactive, ref } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const { api, prompt, spaces, demo } = vi.hoisted(() => ({
  api: Object.fromEntries(['check', 'producers', 'results', 'rules', 'save', 'summary', 'tableRules']
    .map(key => [key, vi.fn()])),
  prompt: vi.fn(),
  spaces: { currentSpaceId: '1', canWriteTables: true },
  demo: { enabled: false }
}))

vi.mock('@/api/quality', () => ({ qualityApi: api }))
vi.mock('@/api/table', () => ({
  tableApi: { getFields: vi.fn(async () => [{ fieldName: 'loaded_at' }]) }
}))
vi.mock('@/demo/runtime', () => ({ get isDemoMode() { return demo.enabled } }))
vi.mock('@/stores/spaces', () => ({ useSpaceStore: () => spaces }))
vi.mock('element-plus', async (importOriginal) => ({
  ...(await importOriginal()),
  ElMessage: { success: vi.fn(), warning: vi.fn() },
  ElMessageBox: { prompt }
}))

import Panel from '@/views/datastudio/components/DataStudioRightPanelQuality.vue'
import Drawer from '../QualityRuleDrawer.vue'
import QualityView from '../QualityView.vue'

const flow = { workflowName: 'wf_orders', taskName: 'load_orders' }
const table = { id: 1, tableName: 'orders', sourceType: 'DORIS', partitionColumn: 'dt' }
const rowCount = {
  id: 5, ruleType: 'ROW_COUNT', strength: 'WEAK', enabled: true,
  params: { scope: 'BIZ_DATE_PARTITION', partitionColumn: 'dt', minRows: 10 },
  recent: [{ id: 9, status: 'PASS', actualValue: '20', createdAt: '2026-12-23T01:00:00' }]
}
const button = { emits: ['click'], template: '<button @click="$emit(\'click\')"><slot /></button>' }
const slot = { template: '<div><slot /><slot name="footer" /></div>' }
const loading = { mounted() {} }
const mountPanel = (activeTab = ref('one')) => shallowMount(Panel, {
  global: {
    provide: { dataStudioCtx: { activeTab, canWriteTables: ref(true),
      tabStates: reactive({ one: { table }, two: { table: { ...table, id: 2 } } }) } },
    directives: { loading },
    stubs: { ElButton: button }
  }
})
const press = (wrapper, label) => wrapper.findAll('button').find(el => el.text() === label).trigger('click')

beforeEach(() => {
  vi.resetAllMocks()
  demo.enabled = false
  spaces.canWriteTables = true
  api.producers.mockResolvedValue([flow])
  api.tableRules.mockResolvedValue([rowCount])
  api.check.mockResolvedValue({ status: 'PASS' })
})

describe('Data Studio table quality', () => {
  it('shows recent results and requests a business date for the manual check', async () => {
    prompt.mockResolvedValue({ value: '2026-12-22' })
    const wrapper = mountPanel()
    await flushPromises()
    expect(wrapper.text()).toContain('业务日期分区（dt = ${biz_date}）')
    expect(wrapper.text()).toContain('最近 2026-12-23 01:00')
    expect(wrapper.text()).not.toContain('绿 通过')
    await press(wrapper, '立即检查')
    await flushPromises()
    expect(api.check).toHaveBeenCalledWith(1, 5, { bizDate: '2026-12-22' })
    expect(api.tableRules).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('ignores late results when switching tables', async () => {
    let finish
    api.tableRules.mockReturnValueOnce(new Promise(resolve => { finish = resolve })).mockResolvedValueOnce([])
    const activeTab = ref('one')
    const wrapper = mountPanel(activeTab)
    activeTab.value = 'two'
    await nextTick()
    finish([rowCount])
    await flushPromises()
    expect(wrapper.text()).toContain('0 条规则')
    expect(wrapper.text()).not.toContain('行数下限')
    wrapper.unmount()
  })

  it('lets demo users inspect the result history without offering mutations', async () => {
    demo.enabled = true
    const wrapper = mountPanel()
    await flushPromises()
    expect(wrapper.text()).not.toContain('立即检查')
    expect(wrapper.text()).not.toContain('添加规则')
    expect(wrapper.text()).toContain('查看')
    wrapper.unmount()
  })
})

describe('shared quality rule drawer', () => {
  const mountDrawer = rule => shallowMount(Drawer, {
    props: { table, rule, modelValue: true },
    global: { stubs: { ElDrawer: slot, ElForm: slot, ElFormItem: { name: 'ElFormItem', props: ['label'], template: '<div><slot /></div>' }, ElButton: button } }
  })

  it('switches weak freshness thresholds to strong business-date inputs', async () => {
    const wrapper = mountDrawer({ id: 5, ruleType: 'FRESHNESS', strength: 'WEAK', enabled: true,
      params: { mode: 'column', loadedAtField: 'loaded_at', errorAfterCount: 1, errorAfterPeriod: 'day' } })
    await flushPromises()
    expect(wrapper.findAllComponents({ name: 'ElFormItem' }).map(c => c.props('label'))).toContain('失败阈值')
    // 规则类型改成下拉后，强弱是第一个单选组
    const radios = wrapper.findAllComponents({ name: 'ElRadioGroup' })
    radios[0].vm.$emit('update:modelValue', 'STRONG')
    radios[0].vm.$emit('change', 'STRONG')
    await nextTick()
    expect(wrapper.text()).toContain('最新数据必须到达业务日期 ${biz_date}')
    expect(wrapper.text()).toContain('wf_orders')
    expect(wrapper.findAllComponents({ name: 'ElFormItem' }).map(c => c.props('label'))).not.toContain('失败阈值')
    wrapper.unmount()
  })

  it('template rules trial-run with a business date and send only the fields their mode uses', async () => {
    api.check.mockResolvedValue({ status: 'FAIL', ruleType: 'VALUE_RANGE', actualValue: '3', message: '有 3 行超出取值范围，允许 0 行' })
    const params = { scope: 'BIZ_DATE_PARTITION', column: 'status', mode: 'ENUM', values: ['paid'], min: 1, max: null, maxViolations: 0 }
    const wrapper = mountDrawer({ id: 9, ruleType: 'VALUE_RANGE', strength: 'STRONG', params, enabled: true })
    await flushPromises()
    prompt.mockResolvedValue({ value: '2026-12-22' })
    await press(wrapper, '试运行')
    await flushPromises()
    expect(prompt).toHaveBeenCalled()
    const sent = api.check.mock.calls.at(-1)[2]
    expect(sent.bizDate).toBe('2026-12-22')
    expect(sent.draft.params).toEqual({ scope: 'BIZ_DATE_PARTITION', partitionColumn: 'dt', column: 'status', mode: 'ENUM', values: ['paid'], maxViolations: 0 })
    expect(wrapper.text()).toContain('未通过 3 行超出范围')
    wrapper.unmount()
  })

  it('weak rules choose when to check: after the producing task and/or daily at a time', async () => {
    api.save.mockResolvedValue({ strength: 'WEAK', producers: [] })
    const params = { scope: 'TABLE', minRows: 10 }
    const wrapper = mountDrawer({ id: 12, ruleType: 'ROW_COUNT', strength: 'WEAK', params, enabled: true, checkAfterRun: false, checkDailyAt: '08:30' })
    await flushPromises()
    expect(wrapper.vm.dailyEnabled).toBe(true)
    expect(wrapper.find('[data-testid="check-timing"]').exists()).toBe(true)
    await press(wrapper, '保存')
    await flushPromises()
    expect(api.save).toHaveBeenCalledWith(1, 12, expect.objectContaining({ checkAfterRun: false, checkDailyAt: '08:30' }))
    wrapper.vm.toggleDaily(false)
    expect(wrapper.vm.form.checkDailyAt).toBe(null)
    wrapper.unmount()
  })

  it('trial runs the draft SQL and shows its actual value without saving', async () => {
    const params = { sql: 'SELECT COUNT(*) FROM orders WHERE amount < 0', op: '=', expected: 0 }
    api.check.mockResolvedValue({ status: 'FAIL', ruleType: 'CUSTOM_SQL', actualValue: '2' })
    const wrapper = mountDrawer({ id: 8, ruleType: 'CUSTOM_SQL', strength: 'WEAK', params, enabled: true })
    await flushPromises()
    await press(wrapper, '试运行')
    await flushPromises()
    expect(api.check).toHaveBeenCalledWith(1, 8, { bizDate: undefined,
      draft: { ruleType: 'CUSTOM_SQL', strength: 'WEAK', enabled: true, checkAfterRun: true, checkDailyAt: null, params } })
    expect(wrapper.text()).toContain('未通过 2')
    expect(api.save).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})

it('loads the dashboard, paginated rules and result filters in their respective tabs', async () => {
  api.summary.mockResolvedValue({ counts: { today: 3, strongFailed: 1, weakFailed: 1, weekPassed: 3, weekTotal: 4 },
    coveredTables: 1, totalTables: 5, problems: [] })
  api.rules.mockResolvedValue({ records: [], total: 0 })
  api.results.mockResolvedValue({ records: [], total: 0 })
  const wrapper = shallowMount(QualityView, { global: { directives: { loading }, stubs: { ElButton: button, RouterLink: true } } })
  await flushPromises()
  expect(wrapper.text()).toContain('75%')
  const tabs = wrapper.getComponent({ name: 'ElTabs' })
  for (const name of ['rules', 'results']) {
    tabs.vm.$emit('update:modelValue', name)
    tabs.vm.$emit('tab-change', name)
    await flushPromises()
  }
  expect(api.rules).toHaveBeenCalledWith({ keyword: '', page: 1, size: 20, strength: '' })
  expect(api.results).toHaveBeenCalledWith({ keyword: '', page: 1, size: 20, status: '', days: 7, tableId: undefined })
  wrapper.unmount()
})

describe('freshness age label', () => {
  it('picks seconds, minutes, hours or days by size', async () => {
    const { valueLabel } = await import('../qualityDisplay')
    const fresh = seconds => valueLabel({ ruleType: 'FRESHNESS', strength: 'WEAK', actualValue: seconds })
    expect(fresh(7980)).toBe('数据年龄 2 小时 13 分')
    expect(fresh(93600)).toBe('数据年龄 1 天 2 小时')
    expect(fresh(600)).toBe('数据年龄 10 分')
    expect(fresh(750)).toBe('数据年龄 12 分 30 秒')
    expect(fresh(20)).toBe('数据年龄 20 秒')
  })
})
