import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import TableProfile from '../TableProfile.vue'
import { tableApi } from '@/api/table'

vi.mock('@/api/table', () => ({
  tableApi: {
    profileOptions: vi.fn(),
    profilePreview: vi.fn(),
    profileRun: vi.fn(),
    profileCancel: vi.fn()
  }
}))

const field = (id, name, category, extra = {}) =>
  ({ id, name, comment: `${name} 说明`, type: category === 'NUMERIC' ? 'BIGINT' : 'VARCHAR(16)', category, selectable: true, disabledReason: null, ...extra })

const options = {
  supported: true, sourceType: 'DORIS', partitioned: true, defaultPartitionId: 202, tableEstimatedRows: 480000,
  maxColumns: 5, sampleLimit: 10000,
  fields: [
    field(1, 'status', 'TEXT'), field(2, 'amount', 'NUMERIC'), field(3, 'c3', 'NUMERIC'), field(4, 'c4', 'NUMERIC'),
    field(5, 'c5', 'NUMERIC'), field(6, 'c6', 'NUMERIC'),
    field(7, 'buyer_phone', 'TEXT', { selectable: false, disabledReason: '无权限' })
  ],
  partitions: [
    { partitionId: 202, partitionName: 'p20261227', range: '', estimatedRows: 100, latest: true },
    { partitionId: 201, partitionName: 'p20261226', range: '', estimatedRows: 90, latest: false }
  ]
}

const runResponse = {
  queryId: 'q', cancelled: false, scope: { type: 'PARTITION', partitionId: 202, partitionName: 'p20261227' },
  sampleRows: 100, limit: 10000, estimatedRows: 100, elapsedMs: 1800, sql: 'SELECT `status` FROM `dw`.`orders`',
  columns: [{
    fieldId: 1, fieldName: 'status', fieldType: 'VARCHAR(16)', category: 'TEXT', nullCount: 10, nullRate: 0.1,
    distinctCount: 2, allUnique: false, topValues: [{ value: 'A', count: 60 }, { value: 'B', count: 30 }]
  }]
}

let wrapper
const mountIt = async (tableId = 10) => {
  wrapper = mount(TableProfile, { props: { tableId }, global: { plugins: [ElementPlus] }, attachTo: document.body })
  await flushPromises()
}
const checkbox = name => wrapper.findAll('.columns .col-row').find(l => l.text().includes(name)).find('input')
const button = text => wrapper.findAll('button').find(b => b.text() === text)

beforeEach(() => {
  vi.stubGlobal('ResizeObserver', class { observe() {} unobserve() {} disconnect() {} })
  tableApi.profileOptions.mockResolvedValue(options)
  tableApi.profilePreview.mockResolvedValue({ sql: 'SELECT `status`\nFROM `dw`.`orders` PARTITION (`p20261227`)\nLIMIT 10000' })
  tableApi.profileCancel.mockResolvedValue({ cancelled: true })
})
afterEach(() => {
  wrapper?.unmount()
  vi.clearAllMocks()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

it('defaults to the latest partition, locks unreadable columns and caps the selection at five', async () => {
  await mountIt()
  expect(tableApi.profileOptions).toHaveBeenCalledWith(10)
  expect(wrapper.text()).toContain('buyer_phone')
  expect(checkbox('buyer_phone').attributes('disabled')).toBeDefined()
  expect(button('开始剖析').attributes('disabled')).toBeDefined()

  for (const name of ['status', 'amount', 'c3', 'c4', 'c5']) await checkbox(name).setValue(true)
  expect(wrapper.text()).toContain('已选 5/5')
  expect(checkbox('c6').attributes('disabled')).toBeDefined()

  // filtering does not drop the selection
  await wrapper.find('.picker input[type="text"]').setValue('amount')
  expect(wrapper.findAll('.columns .col-row')).toHaveLength(1)
  await wrapper.find('.picker input[type="text"]').setValue('')
  expect(wrapper.text()).toContain('已选 5/5')
})

it('shows the SQL, runs and renders summary and distribution for the sample', async () => {
  tableApi.profileRun.mockResolvedValue(runResponse)
  await mountIt()
  await checkbox('status').setValue(true)

  await button('查看 SQL').trigger('click')
  await flushPromises()
  expect(tableApi.profilePreview).toHaveBeenCalledWith(10, { fieldIds: [1], partitionId: 202 })
  expect(document.body.textContent).toContain('PARTITION (`p20261227`)')

  await button('开始剖析').trigger('click')
  await flushPromises()
  const [, body] = tableApi.profileRun.mock.calls[0]
  expect(body).toMatchObject({ fieldIds: [1], partitionId: 202 })
  expect(body.queryId).toBeTruthy()
  const info = wrapper.get('[data-testid="profile-info"]').text()
  expect(info).toContain('样本 100 行')
  expect(info).toContain('分区 p20261227')
  expect(wrapper.text()).toContain('10%')
  expect(wrapper.findAll('.bar').map(b => b.text().replace(/\s+/g, ''))).toEqual(['A60', 'B30', 'NULL10'])
})

it('cancels a running query, ignores its late response and resets when the table changes', async () => {
  let resolveRun
  tableApi.profileRun.mockImplementation(() => new Promise(resolve => { resolveRun = resolve }))
  await mountIt()
  await checkbox('status').setValue(true)
  await button('开始剖析').trigger('click')
  await flushPromises()
  expect(wrapper.text()).toContain('正在查询')

  await button('取消查询').trigger('click')
  await flushPromises()
  const queryId = tableApi.profileRun.mock.calls[0][1].queryId
  expect(tableApi.profileCancel).toHaveBeenCalledWith(10, queryId)
  expect(wrapper.text()).toContain('已取消')

  resolveRun(runResponse)
  await flushPromises()
  expect(wrapper.text()).not.toContain('样本 100 行')

  await wrapper.setProps({ tableId: 11 })
  await flushPromises()
  expect(tableApi.profileOptions).toHaveBeenLastCalledWith(11)
  expect(wrapper.text()).toContain('已选 0/5')
  expect(wrapper.text()).not.toContain('已取消')
})

it('explains unsupported tables instead of showing the picker', async () => {
  tableApi.profileOptions.mockResolvedValue({ ...options, supported: false, unsupportedReason: '仅支持 Doris 表' })
  await mountIt()
  expect(wrapper.text()).toContain('仅支持 Doris 表')
  expect(wrapper.find('.picker').exists()).toBe(false)
})
