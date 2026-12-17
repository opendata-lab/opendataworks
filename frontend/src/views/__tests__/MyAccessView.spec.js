import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus from 'element-plus'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { usersApi } from '@/api/users'
import { useAuthStore } from '@/stores/auth'
import MyAccessView from '../MyAccessView.vue'

vi.mock('@/api/users', () => ({ usersApi: { mySpaces: vi.fn() } }))

let wrapper
let pinia
beforeEach(() => {
  vi.stubGlobal('ResizeObserver', class { observe() {} unobserve() {} disconnect() {} })
  pinia = createPinia()
  setActivePinia(pinia)
  useAuthStore().currentUser = {
    userId: '5',
    username: 'alice',
    nickname: 'Alice',
    role: 'user'
  }
  usersApi.mySpaces.mockReset()
})
afterEach(() => {
  wrapper?.unmount()
  setActivePinia(undefined)
  vi.unstubAllGlobals()
})

it('shows caller platform role and space memberships via /v1/me/spaces', async () => {
  usersApi.mySpaces.mockResolvedValue([
    { spaceId: 1, spaceName: '销售分析', role: 'ADMIN', via: 'MEMBER' },
    { spaceId: 2, spaceName: '研发空间', role: 'DEVELOPER', via: 'MEMBER' },
    { spaceId: 3, spaceName: '公共数据', role: 'VIEWER', via: 'ALL' }
  ])
  wrapper = mount(MyAccessView, { global: { plugins: [pinia, ElementPlus] } })
  await flushPromises()
  expect(usersApi.mySpaces).toHaveBeenCalledWith({ errorNotification: 'silent' })
  for (const text of ['Alice（alice）', '普通用户', '销售分析', '管理员', '研发空间', '开发', '公共数据', '只读', '空间成员', '公开空间（所有用户）']) {
    expect(wrapper.text()).toContain(text)
  }
})

it('shows empty state when user belongs to no spaces', async () => {
  usersApi.mySpaces.mockResolvedValue([])
  wrapper = mount(MyAccessView, { global: { plugins: [pinia, ElementPlus] } })
  await flushPromises()
  expect(wrapper.text()).toContain('你还没有加入任何空间，请联系空间管理员')
})
