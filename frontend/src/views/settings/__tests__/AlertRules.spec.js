import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const { apiMock, confirmMock } = vi.hoisted(() => ({
  apiMock: {
    listSpaceChannels: vi.fn(), listSpaceRules: vi.fn(), createSpaceRule: vi.fn(), updateSpaceRule: vi.fn(),
    deleteSpaceRule: vi.fn(), testSpaceRule: vi.fn(), listDeliveries: vi.fn(), detailDelivery: vi.fn(), resendDelivery: vi.fn(),
    listSpaceWorkflows: vi.fn(), listSpaceTables: vi.fn(), listSpaceDatasources: vi.fn(), listSpaceOwners: vi.fn()
  },
  confirmMock: vi.fn()
}))

vi.mock('@/api/alerts', async (orig) => ({ ...(await orig()), alertsApi: apiMock }))
vi.mock('vue-router', async (orig) => ({ ...(await orig()), useRouter: () => ({ push: vi.fn() }) }))
vi.mock('element-plus', async (orig) => ({
  ...(await orig()),
  ElMessage: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  ElMessageBox: { confirm: confirmMock }
}))

import AlertRules from '../AlertRules.vue'
import AlertDeliveryList from '../AlertDeliveryList.vue'

const stubs = {
  'el-select': { props: ['modelValue', 'disabled'], emits: ['update:modelValue', 'change'], template: '<select :value="modelValue" :disabled="disabled" @change="$emit(\'update:modelValue\', $event.target.value); $emit(\'change\', $event.target.value)"><slot /></select>' },
  'el-option': { props: ['label', 'value'], template: '<option :value="value">{{ label }}</option>' },
  'el-input': { props: ['modelValue'], emits: ['update:modelValue'], template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />' },
  'el-switch': { props: ['modelValue'], template: '<input type="checkbox" :checked="modelValue" />' },
  'el-checkbox-group': { props: ['modelValue'], template: '<div><slot /></div>' },
  'el-checkbox': { props: ['modelValue', 'disabled'], template: '<input type="checkbox" :checked="modelValue" :disabled="disabled" />' },
  'el-button': { props: ['disabled'], emits: ['click'], template: '<button :disabled="disabled" @click="$emit(\'click\', $event)"><slot /></button>' },
  'el-tag': { template: '<span><slot /></span>' }, 'el-alert': { props: ['title'], template: '<div>{{ title }}<slot /></div>' },
  'el-form': { template: '<form><slot /></form>' }, 'el-form-item': { props: ['label'], template: '<div><label>{{ label }}</label><slot /></div>' },
  'el-descriptions': { template: '<div><slot /></div>' }, 'el-descriptions-item': { template: '<div><slot /></div>' },
  'el-pagination': { template: '<div />' }, 'el-table': { props: ['data'], template: '<div><slot /></div>' }, 'el-table-column': { template: '<div />' },
  'el-drawer': { props: ['modelValue', 'title'], template: '<div v-if="modelValue"><h3>{{ title }}</h3><slot /><slot name="footer" /></div>' }
}
const defRule = { id: 1, scopeId: 1, defaultKey: 'RUN_FAILED', name: '工作流运行失败', categories: ['RUN_FAILED'], rangeType: 'ALL', severity: 'ALL', intervalType: 'EVERY', channelIds: [10], enabled: true }
const customRule = { ...defRule, id: 2, defaultKey: null, name: '日报告警' }

describe('AlertRules & AlertDeliveryList', () => {
  beforeEach(() => { vi.clearAllMocks(); confirmMock.mockResolvedValue() })

  it('默认规则不可删、表单联动、试发反馈、切空间清空记录且禁止越权重发', async () => {
    apiMock.listSpaceChannels.mockResolvedValue([])
    apiMock.listSpaceRules.mockResolvedValue([defRule, customRule])
    apiMock.testSpaceRule.mockRejectedValueOnce(new Error('没有符合规则且可查看的历史事件'))

    const w = mount(AlertRules, { props: { spaceId: 1, spaceName: '交易' }, global: { directives: { loading: () => {} }, stubs } })
    await flushPromises()
    expect(w.find('[data-testid="no-channels-alert"]').exists()).toBe(true)
    await w.vm.removeRule(defRule); expect(apiMock.deleteSpaceRule).not.toHaveBeenCalled()
    await w.vm.removeRule(customRule); expect(apiMock.deleteSpaceRule).toHaveBeenCalledWith(1, '2')

    w.vm.openRuleDrawer(null); await flushPromises()
    await w.get('[data-testid="rule-category"]').setValue('QUALITY')
    expect(w.get('[data-testid="rule-severity"]').attributes('disabled')).toBeUndefined()
    await w.get('[data-testid="rule-range"]').setValue('OWNER')
    await w.get('[data-testid="rule-category"]').setValue('SCHEMA_CHANGED')
    expect(w.vm.form.rangeType).toBe('ALL')
    expect(w.get('[data-testid="rule-severity"]').attributes('disabled')).toBeDefined()
    expect(w.get('[data-testid="rule-downstream"]').element.checked).toBe(true)
    await w.get('[data-testid="rule-category"]').setValue('METADATA')
    w.vm.form.intervalType = 'FIRST'
    await w.get('[data-testid="rule-category"]').setValue('RUN_FAILED')
    expect(w.vm.form.intervalType).toBe('EVERY')

    w.vm.form.channelIds = [10]
    await w.vm.testRule(); await flushPromises()
    expect(w.get('[data-testid="rule-test-result"]').text()).toContain('没有符合规则且可查看的历史事件')

    apiMock.listSpaceRules.mockResolvedValueOnce([])
    await w.setProps({ spaceId: 2 })
    expect(w.vm.rules).toEqual([]); expect(w.find('[data-testid="rule-drawer"]').exists()).toBe(false)
    w.unmount()

    apiMock.listDeliveries
      .mockResolvedValueOnce({ items: [{ id: 9, scopeId: 2, status: 'FAILED' }], total: 1 })
      .mockResolvedValueOnce({ items: [], total: 0 })
    const dw = mount(AlertDeliveryList, { props: { mode: 'space', spaceId: 1 }, global: { directives: { loading: () => {} }, stubs } })
    await flushPromises()
    expect(dw.vm.canResend({ id: 9, scopeId: 2, status: 'FAILED' })).toBe(false)
    await dw.vm.resend({ id: 9, scopeId: 2, status: 'FAILED' })
    expect(apiMock.resendDelivery).not.toHaveBeenCalled()
    apiMock.resendDelivery.mockResolvedValueOnce({ id: 11 })
    await dw.vm.resend({ id: 8, scopeId: 1, status: 'FAILED' })
    expect(apiMock.resendDelivery).toHaveBeenCalledWith(1, 8)
    await dw.setProps({ spaceId: 2 })
    expect(dw.vm.items).toEqual([])
    await flushPromises()
    expect(apiMock.listDeliveries).toHaveBeenLastCalledWith(2, expect.objectContaining({ days: 7, page: 1 }))
    dw.unmount()
  })
})
