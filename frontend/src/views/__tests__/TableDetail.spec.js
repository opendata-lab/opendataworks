import { createPinia } from 'pinia'
import { flushPromises, mount, shallowMount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import appRouter from '@/router'
import request from '@/utils/request'
import TableDetail from '../TableDetail.vue'
import LineageView from '../lineage/LineageView.vue'

vi.mock('@/utils/request', () => ({ default: { get: vi.fn() } }))
vi.mock('@/components/TaskEditDrawer.vue', () => ({ default: {} }))

const detail = {
  dbName: 'dw', tableName: 'orders', tableComment: '订单明细', owner: 'Alice',
  layer: 'DWD', businessDomain: '交易', dataDomain: '销售',
  maxLoadedAt: '2026-12-12T09:00:00', accessCount30d: 17,
  fields: [
    { fieldName: 'id', fieldType: 'BIGINT', fieldComment: '订单编号' },
    { fieldName: 'name', fieldType: 'STRING', fieldComment: '商品名称' }
  ],
  lineage: {
    upstreamTables: [{ id: 2, tableName: 'raw' }],
    downstreamTables: [{ id: 3, tableName: 'daily' }]
  }
}

let router, wrapper
beforeEach(() => {
  vi.stubGlobal('ResizeObserver', class { observe() {} unobserve() {} disconnect() {} })
  request.get.mockReset()
  router = createRouter({
    history: createMemoryHistory(),
    routes: appRouter.getRoutes().filter(r => ['TableDetail', 'Lineage', 'MyAccess'].includes(r.name))
  })
})
afterEach(() => {
  wrapper?.unmount()
  vi.unstubAllGlobals()
})

it('renders metadata, freshness and 30-day usage and links to neighbors and the graph', async () => {
  request.get.mockImplementation(url => Promise.resolve(url.endsWith('/quality-summary')
    ? { ruleCount: 2, latest: { status: 'PASS' } } : detail))
  await router.push('/tables/1')
  wrapper = mount(TableDetail, { global: { plugins: [createPinia(), router] } })
  await flushPromises()
  expect(request.get).toHaveBeenCalledWith('/v1/tables/1/detail', expect.anything())
  for (const text of ['dw.orders', '订单明细', 'Alice', 'DWD', '交易', '销售', '2026-12-12 09:00:00', '17', '字段（2）', '2 条规则 · 最近结果 通过']) {
    expect(wrapper.text()).toContain(text)
  }
  const rows = wrapper.findAll('.el-table__row')
  expect(rows.map(row => row.text())).toEqual(['idBIGINT订单编号', 'nameSTRING商品名称'])
  expect(wrapper.get('a[href="/lineage?tableId=1"]').exists()).toBe(true)
  expect(wrapper.get('a[href="/tables/3"]').text()).toBe('daily')
  await wrapper.get('a[href="/tables/2"]').trigger('click')
  await flushPromises()
  expect(request.get).toHaveBeenCalledWith('/v1/tables/2/detail', expect.anything())
})

it('shows the backup status read-only: latest backup, pending first backup, or out of scope', async () => {
  let status = { state: 'BACKED_UP', lastBackupAt: '2026-12-22T02:14:05', lastRunType: 'DELTA' }
  request.get.mockImplementation(url => Promise.resolve(url.endsWith('/backup-status') ? status
    : url.endsWith('/quality-summary') ? null : detail))
  await router.push('/tables/1')
  wrapper = mount(TableDetail, { global: { plugins: [createPinia(), router] } })
  await flushPromises()
  expect(request.get).toHaveBeenCalledWith('/v1/tables/1/backup-status')
  expect(wrapper.get('[data-testid="table-backup-status"]').text()).toBe('最近备份：12-22 02:14（增量）')

  status = { state: 'NOT_IN_SCOPE' }
  await router.push('/tables/2')
  await flushPromises()
  expect(wrapper.get('[data-testid="table-backup-status"]').text()).toBe('未备份（不在备份范围，可联系平台管理员）')
})

it('clears structure on navigation and ignores late success after denial', async () => {
  let finish
  request.get.mockImplementation(url => {
    if (url === '/v1/tables/1/detail') return Promise.resolve(detail)
    if (url === '/v1/tables/2/detail') return new Promise(resolve => { finish = resolve })
    if (url === '/v1/tables/3/detail') return Promise.reject({ response: { data: { code: 403 } } })
    return Promise.resolve({})
  })
  await router.push('/tables/1')
  wrapper = mount(TableDetail, { global: { plugins: [createPinia(), router] } })
  await flushPromises()
  expect(wrapper.text()).toContain('订单编号')
  await router.push('/tables/2')
  expect(wrapper.find('article').exists()).toBe(false)
  await router.push('/tables/3')
  await flushPromises()
  finish(detail)
  await flushPromises()
  expect(wrapper.text()).toContain('无权查看')
  expect(wrapper.text()).toContain('联系管理员')
  const myAccessLink = wrapper.get('a[href="/my-access"]')
  expect(myAccessLink.text()).toBe('查看我的权限')
  expect(wrapper.find('table').exists()).toBe(false)
  await myAccessLink.trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.fullPath).toBe('/my-access')
})

it('reloads table detail on spaceId switch and ignores stale responses from the previous space', async () => {
  let resolveSpace1
  request.get
    .mockReturnValueOnce(new Promise(resolve => { resolveSpace1 = resolve }))
    .mockResolvedValueOnce({ ...detail, tableComment: '空间2注释' })
    .mockResolvedValueOnce({ writeTasks: [], readTasks: [] })
  await router.push('/tables/1?spaceId=1')
  wrapper = mount(TableDetail, { global: { plugins: [createPinia(), router] } })
  await flushPromises()
  await router.push('/tables/1?spaceId=2')
  await flushPromises()
  resolveSpace1({ ...detail, tableComment: '空间1旧注释' })
  await flushPromises()
  expect(wrapper.text()).toContain('空间2注释')
  expect(wrapper.text()).not.toContain('空间1旧注释')
})

it('opens the selected graph node as a table detail route', async () => {
  request.get.mockImplementation(async path => path === '/v1/lineage' ? { nodes: [{ id: 8 }] } : [])
  await router.push('/lineage')
  wrapper = shallowMount(LineageView, { global: {
    plugins: [createPinia(), router],
    stubs: {
      ElCard: { template: '<div><slot /></div>' },
      LineageFlow: { template: '<button @click="$emit(\'nodeClick\', { tableId: 8 })" />' },
      ElDialog: { template: '<footer><slot name="footer" /></footer>' },
      ElButton: { template: '<button><slot /></button>' }
    }
  } })
  await flushPromises()
  await wrapper.get('.chart-container button').trigger('click')
  await wrapper.findAll('footer button').find(b => b.text() === '查看表详情').trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.fullPath).toBe('/tables/8')
})
