import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useAuthStore } from '@/stores/auth'

const inspectionApi = vi.hoisted(() => ({
  runInspection: vi.fn(),
  getInspectionRecords: vi.fn(),
  getInspectionOverview: vi.fn(),
  getInspectionRules: vi.fn(),
  getInspectionIssues: vi.fn(),
  getIssueFixPlan: vi.fn(),
  fixInspectionIssue: vi.fn(),
  updateRule: vi.fn(),
  updateRuleEnabled: vi.fn(),
  updateIssueStatus: vi.fn()
}))
const messages = vi.hoisted(() => ({ success: vi.fn(), warning: vi.fn(), info: vi.fn() }))

vi.mock('@/api/inspection', () => inspectionApi)
vi.mock('@/api/doris', () => ({ dorisClusterApi: { list: vi.fn().mockResolvedValue([]) } }))
vi.mock('@/api/table', () => ({ tableApi: { listDatabases: vi.fn(), listByDatabase: vi.fn() } }))
vi.mock('element-plus', async (importOriginal) => ({
  ...(await importOriginal()),
  ElMessage: messages,
  ElMessageBox: { confirm: vi.fn().mockResolvedValue('confirm') }
}))

import InspectionView from '../InspectionView.vue'

const sampleRule = {
  id: 11,
  ruleName: '无分区大表检查',
  ruleType: 'unpartitioned_large_table',
  severity: 'high',
  description: '检查超过阈值大小且未配置分区的表',
  ruleConfig: '{"maxSizeGb": 50}',
  enabled: false
}

let pinia

const mountView = () => shallowMount(InspectionView, {
  global: {
    plugins: [pinia],
    stubs: {
      'el-tabs': { template: '<div><slot /></div>' },
      'el-tab-pane': { props: ['label', 'name'], template: '<div class="tab-pane"><slot /></div>' },
      'el-table': { template: '<div><slot /></div>' },
      'el-table-column': { props: ['label', 'prop'], template: '<div class="table-col" :data-label="label"><slot :row="sampleRow" /></div>', data: () => ({ sampleRow: sampleRule }) },
      'el-dialog': { props: ['modelValue', 'title'], template: '<div v-if="modelValue" class="dialog-stub"><slot /><slot name="footer" /></div>' },
      'el-form': { template: '<form><slot /></form>' },
      'el-form-item': { props: ['label', 'error'], template: '<div class="form-item"><span v-if="error" class="form-error">{{ error }}</span><slot /></div>' },
      'el-select': { template: '<div><slot /></div>' },
      'el-button': { template: '<button @click="$emit(\'click\')"><slot /></button>' }
    }
  }
})

describe('InspectionView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    pinia = createPinia()
    setActivePinia(pinia)
    inspectionApi.getInspectionOverview.mockResolvedValue({ totalOpenIssues: 2, severityDistribution: {} })
    inspectionApi.getInspectionRecords.mockResolvedValue([{ id: 1, status: 'completed' }])
    inspectionApi.getInspectionRules.mockResolvedValue([{ ...sampleRule }])
    inspectionApi.updateRule.mockResolvedValue({ success: true })
  })

  afterEach(() => {
    setActivePinia(undefined)
  })

  it('hides run, toggle, edit, and auto-fix controls for non-admins while showing rules tab first', async () => {
    useAuthStore().currentUser = { id: 2, username: 'alice', role: 'user' }
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.vm.activeTab).toBe('rules')
    expect(wrapper.findAll('button').some(btn => btn.text().includes('执行巡检'))).toBe(false)
    expect(wrapper.findComponent({ name: 'ElSwitch' }).exists()).toBe(false)
    expect(wrapper.findAll('.table-col').filter(c => c.attributes('data-label') === '操作')).toHaveLength(1) // records tab only
    expect(wrapper.vm.canAutoFix({ id: 9, status: 'open', issueType: 'replica_count' })).toBe(false)
    wrapper.unmount()
  })

  it('blocks invalid JSON and submits valid ruleConfig and severity for admins', async () => {
    useAuthStore().currentUser = { id: 1, username: 'admin', role: 'admin' }
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.findAll('button').some(btn => btn.text().includes('执行巡检'))).toBe(true)
    expect(wrapper.vm.canAutoFix({ id: 9, status: 'open', issueType: 'replica_count' })).toBe(true)

    const editButton = wrapper.findAll('button').find(btn => btn.text().trim() === '编辑')
    expect(editButton).toBeTruthy()
    await editButton.trigger('click')
    await flushPromises()
    expect(wrapper.vm.editRuleDialogVisible).toBe(true)
    expect(wrapper.vm.editRuleForm.severity).toBe('high')
    expect(JSON.parse(wrapper.vm.editRuleForm.ruleConfig)).toEqual({ maxSizeGb: 50 })

    const saveButton = () => wrapper.findAll('button').find(btn => btn.text().trim() === '保存')

    // Malformed JSON is blocked
    wrapper.vm.editRuleForm.ruleConfig = '{invalid'
    await saveButton().trigger('click')
    await flushPromises()
    expect(inspectionApi.updateRule).not.toHaveBeenCalled()
    expect(wrapper.find('.form-error').text()).toContain('JSON')

    // Non-object JSON (array) is blocked
    wrapper.vm.editRuleForm.ruleConfig = '[1, 2]'
    await saveButton().trigger('click')
    await flushPromises()
    expect(inspectionApi.updateRule).not.toHaveBeenCalled()
    expect(wrapper.find('.form-error').text()).toContain('JSON 对象')

    // Valid JSON + severity submits updateRule and reloads rules
    wrapper.vm.editRuleForm.severity = 'critical'
    wrapper.vm.editRuleForm.ruleConfig = '{\n  "maxSizeGb": 100\n}'
    await saveButton().trigger('click')
    await flushPromises()

    expect(inspectionApi.updateRule).toHaveBeenCalledWith(11, {
      severity: 'critical',
      ruleConfig: '{"maxSizeGb":100}'
    })
    expect(wrapper.vm.editRuleDialogVisible).toBe(false)
    expect(messages.success).toHaveBeenCalledWith('规则更新成功')
    expect(inspectionApi.getInspectionRules).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })
})
