import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'

const api = vi.hoisted(() => ({ deletionPreview: vi.fn(), remove: vi.fn() }))
vi.mock('@/api/spaces', () => ({ spaceLifecycleApi: api }))
import SpaceDeleteDialog from '../SpaceDeleteDialog.vue'

describe('SpaceDeleteDialog', () => {
  beforeEach(() => {
    Object.values(api).forEach(f => f.mockReset())
    api.deletionPreview.mockResolvedValue({ name: '试点空间', workflows: 3, onlineSchedules: 1, tasks: 12, members: 8, datasources: 2,
      dropLoginSql: "DROP USER 'pilot_ro'@'%';",
      downstreamWorkflows: [{ spaceName: '财务空间', workflowName: 'wf_finance_report' }] })
    api.remove.mockResolvedValue({ offlinedSchedules: 1, failedSchedules: [] })
  })

  it('lists what happens now, after 14 days and what is kept; warns on downstream workflows without blocking delete', async () => {
    const wrapper = mount(SpaceDeleteDialog, { props: { space: { id: 5, name: '试点空间' } }, global: { plugins: [ElementPlus] }, attachTo: document.body })
    await flushPromises()
    const text = document.body.textContent
    expect(text).toContain('上线中的定时调度 1 个会被下线')
    expect(text).toContain('工作流 3 个、任务 12 个')
    expect(text).toContain('运行记录、查询历史')
    const warning = document.body.querySelector('[data-testid="space-delete-downstream-warning"]')
    expect(warning).toBeTruthy()
    expect(warning.textContent).toContain('财务空间 / wf_finance_report')
    expect((document.body.querySelector('textarea[data-testid="space-delete-sql"]') || document.body.querySelector('[data-testid="space-delete-sql"] textarea')).value).toContain('pilot_ro')
    const submit = () => document.body.querySelector('[data-testid="space-delete-submit"]')
    expect(submit().disabled).toBe(true)
    wrapper.vm.confirmName = '试点'
    await flushPromises()
    expect(submit().disabled).toBe(true)
    wrapper.vm.confirmName = '试点空间'
    await flushPromises()
    expect(submit().disabled).toBe(false)
    await wrapper.vm.submit()
    expect(api.remove).toHaveBeenCalledWith(5, '试点空间')
    expect(wrapper.emitted('deleted')).toBeTruthy()
    wrapper.unmount()
  })
})
