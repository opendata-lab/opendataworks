import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { ElSelect } from 'element-plus'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { tableApi } from '@/api/table'
import GlobalTableSearch from '../GlobalTableSearch.vue'

vi.mock('@/api/table', () => ({ tableApi: { globalSearch: vi.fn() } }))
const rows = [
  { tableId: 42, clusterId: 1, clusterName: '生产', dbName: 'dw', tableName: 'orders', layer: 'DWD',
    owner: '王', fields: [{ fieldName: 'amount', fieldComment: '订单金额（元）' }] },
  { tableId: 43, clusterId: 2, clusterName: '分析', dbName: 'dw', tableName: 'sales', layer: 'ODS',
    owner: '张', tableComment: '订单金额汇总', fields: [] }
]
let wrapper, router
beforeEach(async () => {
  vi.useFakeTimers()
  tableApi.globalSearch.mockReset().mockResolvedValue(rows)
  router = createRouter({ history: createMemoryHistory(), routes: ['/','/datastudio','/lineage','/tables/:id','/my-access']
    .map(path => ({ path, component: { template: '<div />' } })) })
  await router.push('/')
  wrapper = mount(GlobalTableSearch, { props: { space: { id: 7, name: '销售' } }, global: { plugins: [router] } })
})
afterEach(() => { wrapper.unmount(); vi.useRealTimers() })

async function type(term) {
  await wrapper.get('input').setValue(term)
  await vi.advanceTimersByTimeAsync(200)
}

it('shows the field hit and filters visible tables by layer, datasource and owner', async () => {
  await type('订单金额')
  expect(wrapper.get('input').attributes('placeholder')).toContain('销售')
  expect(wrapper.get('.search-scope').text()).toContain('销售')
  expect(tableApi.globalSearch).toHaveBeenCalledWith('订单金额', expect.any(AbortSignal), 7)
  expect(wrapper.get('.matches').text()).toMatch(/字段注释\s+amount\s+订单金额（元）/)
  expect(wrapper.get('.matches').text()).toContain('表注释 订单金额汇总')
  const [source, layer, owner] = wrapper.findAllComponents(ElSelect)
  for (const [select, value, expected] of [[layer, 'DWD', 'dw.orders'], [source, 2, 'dw.sales'], [owner, '王', 'dw.orders']]) {
    select.vm.$emit('update:modelValue', value)
    await flushPromises()
    expect(wrapper.findAll('.matches li').map(li => li.get('a').text())).toEqual([expected])
    select.vm.$emit('update:modelValue', undefined)
  }
  expect(tableApi.globalSearch).toHaveBeenCalledTimes(1)
})

it('navigates to Data Studio and lineage for the selected table', async () => {
  await type('订单金额')
  await wrapper.get('.links a').trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.path).toBe('/datastudio')
  expect(router.currentRoute.value.query).toEqual({ spaceId: '7', clusterId: '1', database: 'dw', tableId: '42', tableName: 'orders' })
  expect(wrapper.find('.search-panel').exists()).toBe(false)
  await wrapper.get('input').trigger('focus')
  await vi.advanceTimersByTimeAsync(200)
  await wrapper.get('.links a:last-child').trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.fullPath).toBe('/lineage?tableId=42&spaceId=7')
  await type('订单')
  await wrapper.get('.link-group a:first-child').trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.fullPath).toBe('/tables/42?spaceId=7')
})

it('ignores stale results after a new search', async () => {
  let finish
  tableApi.globalSearch.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
  await type('旧')
  await type('订单金额')
  finish([])
  await flushPromises()
  expect(wrapper.findAll('.matches li')).toHaveLength(2)
})
