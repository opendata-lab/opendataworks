import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const usersApiMock = vi.hoisted(() => ({ datasourceAccess: vi.fn() }))
const permissionsApiMock = vi.hoisted(() => ({ assignMemberRoles: vi.fn(), removeMember: vi.fn() }))
const confirmMock = vi.hoisted(() => vi.fn())
const messagesMock = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn(), warning: vi.fn() }))

vi.mock('@/api/users', () => ({ usersApi: usersApiMock }))
vi.mock('@/api/permissions', () => ({ permissionsApi: permissionsApiMock }))
vi.mock('element-plus', async (importOriginal) => ({
  ...(await importOriginal()),
  ElMessage: messagesMock,
  ElMessageBox: { confirm: confirmMock },
}))

import SubjectAccessDrawer from '../components/SubjectAccessDrawer.vue'

const access = (overrides = {}) => ({
  userId: 2,
  accountType: 'USER',
  enabled: true,
  sources: [
    {
      sourceId: 10,
      clusterName: 'MySQL A',
      engine: 'MYSQL',
      managementConfigured: true,
      roles: [
        {
          id: 1,
          name: '销售只读',
          status: 'ACTIVE',
          grants: [
            { resourceType: 'TABLE', database: 'sales', tableName: 'orders', actions: ['QUERY'] },
          ],
        },
        { id: 2, name: '财务只读', status: 'DRAFT', grants: [] },
        { id: 3, name: '运营只读', status: 'ACTIVE', grants: [] },
      ],
      member: {
        roleIds: [1],
        revision: 4,
        status: 'ACTIVE',
        account: { configured: true, managed: true, username: 'odw_m_1' },
      },
      lastFailedOperation: null,
    },
    {
      sourceId: 11,
      clusterName: 'PG B',
      engine: 'POSTGRESQL',
      managementConfigured: true,
      roles: [{ id: 5, name: '报表只读', grants: [] }],
      member: null,
    },
    {
      sourceId: 12,
      clusterName: 'Doris C',
      engine: 'DORIS',
      managementConfigured: false,
      roles: [{ id: 7, name: '只读', grants: [] }],
      member: { roleIds: [7], revision: 1, status: 'ERROR' },
      lastFailedOperation: { state: 'FAILED', message: '激活失败' },
    },
  ],
  ...overrides,
})

const mountDrawer = async (account = { id: 2, username: 'zhangming', nickname: '张明', enabled: true }) => {
  const wrapper = mount(SubjectAccessDrawer, {
    props: { modelValue: true, account },
    global: { plugins: [ElementPlus], stubs: { 'el-drawer': { template: '<div><slot /></div>' } } },
  })
  await wrapper.vm.load()
  await flushPromises()
  return wrapper
}

describe('SubjectAccessDrawer 按人跨数据源权限', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    usersApiMock.datasourceAccess.mockResolvedValue(access())
    confirmMock.mockResolvedValue('confirm')
  })

  it('展示各源角色摘要、账号与最近失败，并按规则限制保存', async () => {
    const wrapper = await mountDrawer()
    const text = wrapper.text()
    expect(text).toContain('已在 2 / 3 个数据源有访问权限')
    expect(text).toContain('sales.orders (查询数据)')
    expect(text).toContain('odw_m_1')
    expect(text).toContain('最近失败：激活失败')
    const vm = wrapper.vm
    const [a, b, c] = access().sources
    expect(vm.saveBlockedReason(a)).toBe('角色未变化')
    vm.drafts[10] = []
    expect(vm.saveBlockedReason(a)).toContain('移除')
    expect(vm.saveBlockedReason(b)).toBe('角色未变化')
    // 未单独配置管理连接时后端回退使用数据源账号，不在前端拦截
    vm.drafts[12] = [7, 99]
    expect(vm.saveBlockedReason(c)).toBe('')
  })

  it('保存某个数据源时提交该源角色和当前版本号', async () => {
    const wrapper = await mountDrawer()
    const vm = wrapper.vm
    vm.drafts[10] = [1, 3]
    permissionsApiMock.assignMemberRoles.mockResolvedValueOnce({})
    await vm.save(access().sources[0])
    expect(permissionsApiMock.assignMemberRoles).toHaveBeenCalledWith(
      10,
      'USER',
      '2',
      {
        roleIds: [1, 3],
        expectedRevision: 4,
      },
      { errorNotification: 'silent' }
    )
    vm.drafts[11] = [5]
    permissionsApiMock.assignMemberRoles.mockResolvedValueOnce({})
    await vm.save(access().sources[1])
    expect(permissionsApiMock.assignMemberRoles).toHaveBeenLastCalledWith(
      11,
      'USER',
      '2',
      {
        roleIds: [5],
        expectedRevision: 0,
      },
      { errorNotification: 'silent' }
    )
    expect(wrapper.emitted('changed')).toHaveLength(2)
  })

  it('切换账号或加载失败时清空旧账号数据并禁用全部变更操作', async () => {
    const wrapper = await mountDrawer()
    const vm = wrapper.vm
    const sourceA = access().sources[0]
    vm.rowErrors[10] = '旧错误'
    vm.revokeFailures = [{ sourceId: 10, clusterName: 'MySQL A', message: '旧回收失败' }]
    expect(wrapper.text()).toContain('MySQL A')
    expect(wrapper.text()).toContain('odw_m_1')

    usersApiMock.datasourceAccess.mockRejectedValueOnce(new Error('权限接口超时'))
    await wrapper.setProps({ account: { id: 9, username: 'lisi', nickname: '李四', enabled: true } })
    await wrapper.vm.load()
    await flushPromises()

    expect(wrapper.text()).not.toContain('MySQL A')
    expect(wrapper.text()).not.toContain('odw_m_1')
    expect(wrapper.text()).not.toContain('旧回收失败')
    expect(wrapper.text()).toContain('权限接口超时')
    expect(Object.keys(vm.drafts)).toHaveLength(0)
    expect(Object.keys(vm.rowErrors)).toHaveLength(0)
    expect(vm.revokeFailures).toHaveLength(0)
    expect(wrapper.find('[data-testid="revoke-all-btn"]').attributes('disabled')).toBeDefined()
    expect(vm.saveBlockedReason(sourceA)).toBeTruthy()
    await vm.save(sourceA)
    await vm.remove(sourceA)
    await vm.revokeAll()
    expect(permissionsApiMock.assignMemberRoles).not.toHaveBeenCalled()
    expect(permissionsApiMock.removeMember).not.toHaveBeenCalled()
  })

  it('保存单个数据源成功或失败后均保留其他数据源未保存草稿', async () => {
    const wrapper = await mountDrawer()
    const vm = wrapper.vm
    const updatedAfterSave = access()
    updatedAfterSave.sources[0].member.roleIds = [1, 3]
    updatedAfterSave.sources[0].member.revision = 5

    vm.drafts[10] = [1, 3]
    vm.drafts[11] = [5]
    permissionsApiMock.assignMemberRoles.mockResolvedValueOnce({})
    usersApiMock.datasourceAccess.mockResolvedValueOnce(updatedAfterSave)

    await vm.save(vm.access.sources[0])
    await flushPromises()

    expect(vm.drafts[10]).toEqual([1, 3])
    expect(vm.drafts[11]).toEqual([5])
    expect(vm.saveBlockedReason(vm.access.sources[0])).toBe('角色未变化')
    expect(vm.saveBlockedReason(vm.access.sources[1])).toBe('')

    vm.drafts[10] = [3]
    permissionsApiMock.assignMemberRoles.mockRejectedValueOnce(new Error('写库失败'))
    usersApiMock.datasourceAccess.mockResolvedValueOnce(updatedAfterSave)

    await vm.save(vm.access.sources[0])
    await flushPromises()

    expect(vm.rowErrors[10]).toBe('写库失败')
    expect(vm.drafts[10]).toEqual([3])
    expect(vm.drafts[11]).toEqual([5])
  })

  it('不可分配角色和已停用账号禁用授权并展示原因，仍允许移除已有权限', async () => {
    const wrapper = await mountDrawer()
    const vm = wrapper.vm
    const draftRole = wrapper.find('[data-testid="role-10-2"]')
    const activeRole = wrapper.find('[data-testid="role-10-1"]')
    expect(draftRole.classes()).toContain('is-disabled')
    expect(draftRole.text()).toContain('草稿')
    expect(draftRole.text()).toContain('不可分配')
    expect(activeRole.classes()).not.toContain('is-disabled')

    vm.drafts[10] = [1, 2]
    expect(vm.saveBlockedReason(vm.access.sources[0])).toContain('不可分配')
    await vm.save(vm.access.sources[0])
    expect(permissionsApiMock.assignMemberRoles).not.toHaveBeenCalled()

    usersApiMock.datasourceAccess.mockResolvedValueOnce(access({ enabled: false }))
    const disabledWrapper = await mountDrawer({
      id: 2,
      username: 'zhangming',
      nickname: '张明',
      enabled: false,
    })
    const dvm = disabledWrapper.vm
    expect(disabledWrapper.find('[data-testid="disabled-account-alert"]').text()).toContain('账号已停用')
    expect(disabledWrapper.find('[data-testid="role-10-1"]').classes()).toContain('is-disabled')
    expect(disabledWrapper.find('[data-testid="role-11-5"]').classes()).toContain('is-disabled')
    expect(dvm.saveBlockedReason(dvm.access.sources[1])).toContain('停用')
    expect(disabledWrapper.find('[data-testid="save-11"]').attributes('disabled')).toBeDefined()
    expect(disabledWrapper.find('[data-testid="remove-10"]').attributes('disabled')).toBeUndefined()
    expect(disabledWrapper.find('[data-testid="revoke-all-btn"]').attributes('disabled')).toBeUndefined()

    permissionsApiMock.removeMember.mockResolvedValueOnce({})
    usersApiMock.datasourceAccess.mockResolvedValueOnce(access({ enabled: false }))
    await dvm.remove(dvm.access.sources[0])
    expect(permissionsApiMock.removeMember).toHaveBeenCalledWith(10, 'USER', '2', {
      errorNotification: 'silent',
    })
  })

  it('ERROR 成员显示「重新应用」，确认后按当前版本号调用原重新应用接口并保留其他源草稿', async () => {
    const wrapper = await mountDrawer()
    const vm = wrapper.vm
    expect(wrapper.find('[data-testid="reapply-10"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="reapply-11"]').exists()).toBe(false)
    const reapplyBtn = wrapper.find('[data-testid="reapply-12"]')
    expect(reapplyBtn.exists()).toBe(true)
    expect(reapplyBtn.text()).toBe('重新应用')
    expect(reapplyBtn.attributes('disabled')).toBeUndefined()

    // 取消确认不发起调用
    confirmMock.mockRejectedValueOnce('cancel')
    await reapplyBtn.trigger('click')
    await flushPromises()
    expect(confirmMock).toHaveBeenCalledTimes(1)
    expect(permissionsApiMock.assignMemberRoles).not.toHaveBeenCalled()

    // 确认后以已保存角色和当前 revision 重试，且保留其他数据源草稿
    vm.drafts[11] = [5]
    const recovered = access()
    recovered.sources[2].member = { roleIds: [7], revision: 2, status: 'ACTIVE' }
    recovered.sources[2].lastFailedOperation = null
    permissionsApiMock.assignMemberRoles.mockResolvedValueOnce({})
    usersApiMock.datasourceAccess.mockResolvedValueOnce(recovered)

    await reapplyBtn.trigger('click')
    await flushPromises()

    expect(confirmMock).toHaveBeenCalledTimes(2)
    expect(permissionsApiMock.assignMemberRoles).toHaveBeenCalledWith(
      12,
      'USER',
      '2',
      { roleIds: [7], expectedRevision: 1 },
      { errorNotification: 'silent' }
    )
    expect(wrapper.emitted('changed')).toHaveLength(1)
    expect(vm.drafts[11]).toEqual([5])
    expect(wrapper.find('[data-testid="reapply-12"]').exists()).toBe(false)

    // 停用账号禁用重新应用
    usersApiMock.datasourceAccess.mockResolvedValueOnce(access({ enabled: false }))
    const disabledWrapper = await mountDrawer({
      id: 2,
      username: 'zhangming',
      nickname: '张明',
      enabled: false,
    })
    expect(disabledWrapper.find('[data-testid="reapply-12"]').attributes('disabled')).toBeDefined()
  })

  it('回收全部逐源执行，失败源不影响其他源并列出失败原因', async () => {
    const wrapper = await mountDrawer()
    permissionsApiMock.removeMember
      .mockRejectedValueOnce(new Error('锁超时'))
      .mockResolvedValueOnce({})
    await wrapper.vm.revokeAll()
    await flushPromises()
    expect(permissionsApiMock.removeMember).toHaveBeenCalledWith(10, 'USER', '2', { errorNotification: 'silent' })
    expect(permissionsApiMock.removeMember).toHaveBeenCalledWith(12, 'USER', '2', { errorNotification: 'silent' })
    expect(permissionsApiMock.removeMember).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).toContain('MySQL A：锁超时')
  })
})
