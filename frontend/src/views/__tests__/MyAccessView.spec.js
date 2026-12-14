import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { usersApi } from '@/api/users'
import MyAccessView from '../MyAccessView.vue'

vi.mock('@/api/users', () => ({ usersApi: { myDatasourceAccess: vi.fn() } }))

let wrapper
beforeEach(() => {
  vi.stubGlobal('ResizeObserver', class { observe() {} unobserve() {} disconnect() {} })
  usersApi.myDatasourceAccess.mockReset()
})
afterEach(() => {
  wrapper?.unmount()
  vi.unstubAllGlobals()
})

it('shows caller platform role, datasource roles and DB mapping status via self endpoint', async () => {
  usersApi.myDatasourceAccess.mockResolvedValue({
    username: 'alice',
    nickname: 'Alice',
    role: 'user',
    sources: [
      { sourceId: 1, clusterName: 'PG Prod', engine: 'POSTGRESQL', roles: [{ id: 10, name: 'PG只读' }], accountStatus: 'READY' },
      { sourceId: 2, clusterName: 'MySQL Err', engine: 'MYSQL', roles: [], accountStatus: 'ERROR' },
      { sourceId: 3, clusterName: 'Doris New', engine: 'DORIS', roles: [], accountStatus: 'UNCONFIGURED' },
    ],
  })
  wrapper = mount(MyAccessView, { global: { plugins: [ElementPlus] } })
  await flushPromises()
  expect(usersApi.myDatasourceAccess).toHaveBeenCalledWith({ errorNotification: 'silent' })
  for (const text of ['Alice（alice）', '普通用户', 'PG Prod', 'PG只读', '正常', '异常', '未配置']) {
    expect(wrapper.text()).toContain(text)
  }
})
