import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus from 'element-plus'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const usersApiMock = vi.hoisted(() => ({
  list: vi.fn(),
  create: vi.fn(),
  update: vi.fn(),
  resetPassword: vi.fn(),
  remove: vi.fn(),
  listTokens: vi.fn(),
  createToken: vi.fn(),
  revokeToken: vi.fn(),
  spaces: vi.fn()
}))

const requestMock = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  put: vi.fn(),
  delete: vi.fn()
}))

const messagesMock = vi.hoisted(() => ({
  success: vi.fn(),
  warning: vi.fn(),
  error: vi.fn()
}))

const confirmMock = vi.hoisted(() => vi.fn())

vi.mock('@/api/users', () => ({
  usersApi: usersApiMock,
  default: usersApiMock
}))

vi.mock('@/utils/request', () => ({
  default: requestMock
}))

vi.mock('element-plus', async (importOriginal) => ({
  ...(await importOriginal()),
  ElMessage: messagesMock,
  ElMessageBox: { confirm: confirmMock }
}))

import { useAuthStore } from '@/stores/auth'
import UserManagement from '../UserManagement.vue'
import UserSpacesDrawer from '../components/UserSpacesDrawer.vue'

const allSpacesFixture = [
  { id: 1, name: '销售分析' },
  { id: 2, name: '研发空间' },
  { id: 3, name: '公共数据' }
]

const sampleUsers = [
  {
    id: 1,
    username: 'admin',
    nickname: '系统管理员',
    email: 'admin@example.com',
    role: 'admin',
    enabled: true,
    source: 'LOCAL',
    authSource: 'local',
    spaces: [{ spaceId: 1, spaceName: '销售分析', role: 'ADMIN' }],
    publicSpaceCount: 2,
    lastLoginAt: '2026-11-01T10:00:00'
  },
  {
    id: 2,
    username: 'zhangming',
    nickname: '张明',
    email: 'zhangming@example.com',
    role: 'user',
    enabled: true,
    source: 'SSO',
    authSource: 'sso',
    spaces: [],
    publicSpaceCount: 2,
    lastLoginAt: '2026-11-01T09:00:00'
  },
  {
    id: 3,
    username: 'mcp_user',
    nickname: '王敏',
    email: 'wangmin@example.com',
    role: 'user',
    enabled: true,
    source: 'MCP',
    authSource: 'mcp',
    spaces: [],
    publicSpaceCount: 0,
    lastLoginAt: null
  },
  {
    id: 4,
    username: 'local_dev',
    nickname: '李雷',
    email: 'lilei@example.com',
    role: 'user',
    enabled: true,
    source: 'LOCAL',
    authSource: 'local',
    spaces: [{ spaceId: 2, spaceName: '研发空间', role: 'DEVELOPER' }],
    publicSpaceCount: 0,
    lastLoginAt: '2026-11-02T08:00:00'
  }
]

describe('UserManagement 用户管理组件测试', () => {
  let pinia

  beforeEach(() => {
    vi.clearAllMocks()
    pinia = createPinia()
    setActivePinia(pinia)
    const authStore = useAuthStore()
    authStore.currentUser = { id: 1, userId: '1', username: 'admin', role: 'admin' }
    authStore.initialized = true

    requestMock.get.mockImplementation(async (url) => {
      if (url === '/v1/spaces/manageable') return allSpacesFixture
      if (url === '/v1/spaces') return []
      return []
    })
    requestMock.post.mockResolvedValue({})
    requestMock.put.mockResolvedValue({})
    requestMock.delete.mockResolvedValue({})

    usersApiMock.list.mockResolvedValue(sampleUsers.map((u) => ({ ...u })))
    usersApiMock.create.mockResolvedValue({ id: 5, username: 'newuser', nickname: '新用户', role: 'user', enabled: true })
    usersApiMock.update.mockResolvedValue({})
    usersApiMock.resetPassword.mockResolvedValue({})
    usersApiMock.remove.mockResolvedValue({})
    usersApiMock.listTokens.mockResolvedValue([])
    usersApiMock.spaces.mockResolvedValue([])
    confirmMock.mockResolvedValue('confirm')
  })

  const mountView = async () => {
    const wrapper = mount(UserManagement, {
      global: {
        plugins: [pinia, ElementPlus],
        stubs: {
          'el-dialog': {
            props: ['modelValue', 'title'],
            template: '<div v-if="modelValue" class="dialog-stub"><slot /><slot name="footer" /></div>'
          },
          'el-drawer': {
            props: ['modelValue', 'title'],
            emits: ['update:modelValue', 'open'],
            watch: {
              modelValue(val) {
                if (val) this.$emit('open')
              }
            },
            template: '<div v-if="modelValue" class="drawer-stub"><h3>{{ title }}</h3><slot /></div>'
          }
        }
      }
    })
    await flushPromises()
    return wrapper
  }

  it('渲染所在空间列（显式标签、公开空间文案、未加入空间）与来源列，并支持空间筛选', async () => {
    const wrapper = await mountView()
    const text = wrapper.text()

    expect(text).toContain('销售分析 · 管理员')
    expect(text).toContain('+ 2 个公开空间')
    expect(text).toContain('仅公开空间（2 个）')
    expect(text).toContain('未加入空间')
    expect(text).toContain('研发空间 · 开发')
    expect(text).toContain('本地')
    expect(text).toContain('SSO')
    expect(text).toContain('智能体自动创建')
    expect(text).not.toContain('数据权限')
    expect(text).not.toContain('回收全部权限')

    wrapper.vm.filters.spaceId = '1'
    await wrapper.vm.loadUsers()
    expect(usersApiMock.list).toHaveBeenLastCalledWith({
      keyword: '',
      enabled: '',
      accountType: 'USER',
      spaceId: '1'
    })

    wrapper.vm.filters.spaceId = 'none'
    await wrapper.vm.loadUsers()
    expect(usersApiMock.list).toHaveBeenLastCalledWith({
      keyword: '',
      enabled: '',
      accountType: 'USER',
      spaceId: 'none'
    })
  })

  it('空间抽屉区分 MEMBER（可改角色与移出）和 ALL（灰显只读与设为成员）并支持加入空间', async () => {
    usersApiMock.spaces.mockResolvedValue([
      { spaceId: 1, spaceName: '销售分析', role: 'ADMIN', via: 'MEMBER' },
      { spaceId: 3, spaceName: '公共数据', role: 'VIEWER', via: 'ALL' }
    ])
    const wrapper = await mountView()

    await wrapper.get('[data-testid="manage-spaces-2"]').trigger('click')
    await flushPromises()

    const drawer = wrapper.find('.drawer-stub')
    expect(drawer.exists()).toBe(true)
    expect(drawer.text()).toContain('张明 · 空间')
    expect(drawer.text()).not.toContain('回收全部权限')

    // MEMBER 行：可改角色（el-select）且有「移出」按钮
    expect(drawer.find('[data-testid="space-role-1"]').exists()).toBe(true)
    expect(drawer.find('[data-testid="remove-space-1"]').text()).toContain('移出')

    // ALL 行：灰显行样式、无角色下拉（纯文本只读）、有「设为成员」链接
    const rows = drawer.findAll('.el-table__row')
    expect(rows[1].classes()).toContain('public-space-row')
    expect(drawer.find('[data-testid="space-role-3"]').element.tagName).toBe('SPAN')
    expect(drawer.find('[data-testid="space-role-3"]').text()).toBe('只读')
    expect(drawer.find('[data-testid="remove-space-3"]').exists()).toBe(false)
    expect(drawer.find('[data-testid="promote-space-3"]').text()).toContain('设为成员')

    const drawerVm = wrapper.getComponent(UserSpacesDrawer).vm

    // 修改 MEMBER 角色 -> PUT /v1/spaces/1/members/USER/2
    await drawerVm.updateRole({ spaceId: 1, spaceName: '销售分析', role: 'ADMIN', via: 'MEMBER' }, 'DEVELOPER')
    expect(requestMock.put).toHaveBeenCalledWith('/v1/spaces/1/members/USER/2', { role: 'DEVELOPER' })

    // 移出 MEMBER 先确认，确认后 DELETE /v1/spaces/1/members/USER/2
    await drawer.get('[data-testid="remove-space-1"]').trigger('click')
    await flushPromises()
    expect(requestMock.delete).not.toHaveBeenCalled()
    await drawerVm.removeMember({ spaceId: 1, spaceName: '销售分析', role: 'ADMIN', via: 'MEMBER' })
    await flushPromises()
    expect(requestMock.delete).toHaveBeenCalledWith('/v1/spaces/1/members/USER/2')

    // 设为成员 -> POST /v1/spaces/3/members
    await drawer.get('[data-testid="promote-space-3"]').trigger('click')
    await flushPromises()
    expect(requestMock.post).toHaveBeenCalledWith('/v1/spaces/3/members', {
      subjectType: 'USER',
      subjectId: 2,
      role: 'VIEWER'
    })

    // 底部加入空间 -> POST /v1/spaces/2/members
    drawerVm.newSpaceId = '2'
    drawerVm.newRole = 'DEVELOPER'
    await drawerVm.addMember()
    expect(requestMock.post).toHaveBeenCalledWith('/v1/spaces/2/members', {
      subjectType: 'USER',
      subjectId: 2,
      role: 'DEVELOPER'
    })
  })

  it('校验新建用户表单并在成功后打开空间抽屉', async () => {
    const wrapper = await mountView()
    const vm = wrapper.vm

    vm.openCreate()
    await flushPromises()

    await vm.submitUser()
    expect(vm.formError).toContain('请输入平台用户名')
    expect(usersApiMock.create).not.toHaveBeenCalled()

    vm.form.username = 'zhangming'
    vm.form.nickname = '重复用户'
    vm.form.password = '12345678'
    await vm.submitUser()
    expect(vm.formError).toContain('用户名已存在')

    vm.form.username = 'lihua'
    vm.form.nickname = ''
    await vm.submitUser()
    expect(vm.formError).toContain('请输入姓名')

    vm.form.nickname = '李华'
    vm.form.password = 'short7!'
    await vm.submitUser()
    expect(vm.formError).toContain('至少 8 位，最多 72 字节')
    expect(usersApiMock.create).not.toHaveBeenCalled()

    vm.form.password = '三个字'
    await vm.submitUser()
    expect(vm.formError).toContain('至少 8 位，最多 72 字节')

    vm.form.password = 'a'.repeat(73)
    await vm.submitUser()
    expect(vm.formError).toContain('至少 8 位，最多 72 字节')

    vm.form.password = 'validPass123'
    await vm.submitUser()
    expect(usersApiMock.create).toHaveBeenCalledWith({
      accountType: 'USER',
      username: 'lihua',
      nickname: '李华',
      email: '',
      password: 'validPass123',
      role: 'user',
      enabled: true
    })
    expect(vm.form.password).toBe('')
    expect(messagesMock.success).toHaveBeenCalledWith('用户已创建，可在此分配空间')
    expect(vm.spacesVisible).toBe(true)
    expect(vm.spacesTarget.id).toBe(5)
  })

  it('编辑用户时不回显密码、本地用户名只读，且禁止停用/删除/降级自己或最后一个管理员', async () => {
    const wrapper = await mountView()
    const vm = wrapper.vm

    const adminRow = sampleUsers[0]
    expect(vm.getProtectionReason(adminRow, 'disable')).toContain('不能停用')
    expect(vm.getProtectionReason(adminRow, 'delete')).toContain('不能删除')
    expect(vm.getProtectionReason(adminRow, 'demote')).toContain('不能降级')

    vm.openEdit(sampleUsers[1])
    await flushPromises()
    expect(vm.isEdit).toBe(true)
    expect(vm.form.username).toBe('zhangming')
    expect(vm.form.password).toBe('')

    vm.form.nickname = '张明-更新'
    vm.form.role = 'admin'
    await vm.submitUser()
    expect(usersApiMock.update).toHaveBeenCalledWith(2, {
      nickname: '张明-更新',
      email: 'zhangming@example.com',
      role: 'admin'
    })
  })

  it('重置密码仅允许本地账号，SSO 与 MCP 账号拒绝设置本地密码', async () => {
    const wrapper = await mountView()
    const vm = wrapper.vm

    vm.openResetPassword(sampleUsers[1])
    expect(vm.resetDialogVisible).toBe(false)
    vm.openResetPassword(sampleUsers[2])
    expect(vm.resetDialogVisible).toBe(false)
    expect(messagesMock.warning).toHaveBeenCalledWith('非本地账号不支持设置本地密码')

    vm.openResetPassword(sampleUsers[3])
    expect(vm.resetDialogVisible).toBe(true)

    vm.resetForm.password = '12345'
    await vm.submitResetPassword()
    expect(vm.resetError).toContain('至少 8 位，最多 72 字节')
    expect(usersApiMock.resetPassword).not.toHaveBeenCalled()

    vm.resetForm.password = 'newStrongPass88'
    await vm.submitResetPassword()
    expect(usersApiMock.resetPassword).toHaveBeenCalledWith(4, { password: 'newStrongPass88' })
    expect(vm.resetForm.password).toBe('')
    expect(messagesMock.success).toHaveBeenCalledWith('密码已重置')
  })

  it('服务账号 tab 渲染所在空间列与 Token 列，停用和删除直接确认且无回收数据库权限勾选框', async () => {
    const service = {
      id: 7,
      accountType: 'SERVICE',
      username: 'svc_agent',
      nickname: '问数服务',
      description: 'DataAgent 查询',
      activeTokenCount: 2,
      lastTokenUsedAt: '2026-12-01T10:00:00',
      spaces: [{ spaceId: 1, spaceName: '销售分析', role: 'VIEWER' }],
      publicSpaceCount: 0,
      enabled: true
    }
    usersApiMock.list.mockResolvedValue([service])
    const wrapper = await mountView()
    wrapper.vm.filters.accountType = 'SERVICE'
    await wrapper.vm.loadUsers()
    await flushPromises()

    expect(wrapper.text()).toContain('问数服务')
    expect(wrapper.text()).toContain('2 个')
    expect(wrapper.text()).toContain('销售分析 · 只读')
    expect(wrapper.find('[data-testid="revoke-with-action"]').exists()).toBe(false)

    await wrapper.vm.handleToggleEnabled(service)
    expect(confirmMock).toHaveBeenCalled()
    expect(usersApiMock.update).toHaveBeenLastCalledWith(7, { enabled: false })

    await wrapper.vm.handleDelete(service)
    expect(usersApiMock.remove).toHaveBeenCalledWith(7)

    confirmMock.mockRejectedValueOnce('cancel')
    usersApiMock.remove.mockClear()
    await wrapper.vm.handleDelete(service)
    expect(usersApiMock.remove).not.toHaveBeenCalled()
  })

  it('账号筛选文案为「无显式空间成员关系」，操作列将低频操作收进「更多」且时间展示到分并在 tooltip 保留秒（UI 11 & Product 11）', async () => {
    const wrapper = await mountView()
    const spaceFilterOptions = wrapper.findAllComponents({ name: 'ElOption' }).map(o => o.props('label'))
    expect(spaceFilterOptions).toContain('无显式空间成员关系')
    expect(spaceFilterOptions).not.toContain('未加入任何空间')

    // Direct buttons are 空间 / 编辑 + 更多 dropdown; compact timestamp YYYY-MM-DD HH:mm with full seconds in title
    expect(wrapper.find('[data-testid="more-actions-1"]').exists()).toBe(true)
    const timeCells = wrapper.findAll('.time-cell')
    expect(timeCells[0].text()).toBe('2026-11-01 10:00')
    expect(timeCells[0].attributes('title')).toBe('2026-11-01 10:00:00')

    // Command routing through 更多 menu
    await wrapper.vm.handleMoreCommand('resetPassword', sampleUsers[3])
    expect(wrapper.vm.resetDialogVisible).toBe(true)

    // UserSpacesDrawer explains retained public read-only access when removing explicit member from a public space
    usersApiMock.spaces.mockResolvedValue([
      { spaceId: 1, spaceName: '销售分析', role: 'DEVELOPER', via: 'MEMBER', publicReadOnly: true },
      { spaceId: 2, spaceName: '研发空间', role: 'DEVELOPER', via: 'MEMBER', publicReadOnly: false }
    ])
    await wrapper.get('[data-testid="manage-spaces-2"]').trigger('click')
    await flushPromises()
    const drawerVm = wrapper.getComponent(UserSpacesDrawer).vm
    expect(drawerVm.removeConfirmTitle({ spaceId: 1, spaceName: '销售分析', role: 'DEVELOPER', via: 'MEMBER', publicReadOnly: true })).toContain('保留只读权限')
    expect(drawerVm.removeConfirmTitle({ spaceId: 2, spaceName: '研发空间', role: 'DEVELOPER', via: 'MEMBER', publicReadOnly: false })).not.toContain('保留只读权限')
    await drawerVm.removeMember({ spaceId: 1, spaceName: '销售分析', role: 'DEVELOPER', via: 'MEMBER', publicReadOnly: true })
    await flushPromises()
    expect(messagesMock.success).toHaveBeenCalledWith(expect.stringContaining('当前生效角色仍为只读'))
  })
})
