import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const { apiMock, msgSuccess, msgError, confirmMock } = vi.hoisted(() => ({
  apiMock: {
    listChannels: vi.fn(), createChannel: vi.fn(), updateChannel: vi.fn(), channelReferences: vi.fn(),
    deleteChannel: vi.fn(), testChannel: vi.fn(), previewMessage: vi.fn(), listPlatformRules: vi.fn(), updatePlatformRule: vi.fn()
  },
  msgSuccess: vi.fn(), msgError: vi.fn(), confirmMock: vi.fn()
}))

vi.mock('@/api/alerts', async (orig) => ({ ...(await orig()), alertsApi: apiMock }))
vi.mock('vue-router', async (orig) => ({ ...(await orig()), useRouter: () => ({ push: vi.fn() }) }))
vi.mock('element-plus', async (orig) => ({
  ...(await orig()),
  ElMessage: { success: msgSuccess, error: msgError, warning: vi.fn(), info: vi.fn() },
  ElMessageBox: { confirm: confirmMock }
}))

import { useSpaceStore } from '@/stores/spaces'
import AlertChannels from '../AlertChannels.vue'

const stubs = {
  'el-select': { props: ['modelValue'], emits: ['update:modelValue', 'change'], template: '<select :value="modelValue" @change="$emit(\'update:modelValue\', $event.target.value); $emit(\'change\', $event.target.value)"><slot /></select>' },
  'el-option': { props: ['label', 'value'], template: '<option :value="value">{{ label }}</option>' },
  'el-input': { props: ['modelValue'], emits: ['update:modelValue'], template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />' },
  'el-switch': { props: ['modelValue'], template: '<input type="checkbox" :checked="modelValue" />' },
  'el-button': { props: ['disabled'], emits: ['click'], template: '<button :disabled="disabled" @click="$emit(\'click\', $event)"><slot /></button>' },
  'el-tag': { template: '<span><slot /></span>' }, 'el-alert': { props: ['title'], template: '<div>{{ title }}<slot /></div>' },
  'el-form': { template: '<form><slot /></form>' }, 'el-form-item': { props: ['label'], template: '<div><label>{{ label }}</label><slot /></div>' },
  'el-table': { props: ['data'], template: '<div><slot /></div>' }, 'el-table-column': { template: '<div />' },
  'el-drawer': { props: ['modelValue', 'title'], template: '<div v-if="modelValue"><h3>{{ title }}</h3><slot /><slot name="footer" /></div>' },
  'el-dialog': { props: ['modelValue', 'title'], template: '<div v-if="modelValue"><h3>{{ title }}</h3><slot /><slot name="footer" /></div>' },
  AlertDeliveryList: { template: '<div data-testid="delivery-stub" />' }
}
const row = { id: 10, name: '值班群', type: 'FEISHU', enabled: true, allSpaces: true, spaceIds: [], urlConfigured: true, secretConfigured: true, headersConfigured: false, referenceCount: 2, sent7d: 5, failed7d: 1 }

describe('AlertChannels', () => {
  beforeEach(() => { vi.clearAllMocks(); confirmMock.mockResolvedValue() })

  it('编辑不回填凭据、飞书无 @ 提醒、显示试发回执与消息预览，被引用通道阻止删除', async () => {
    apiMock.listChannels.mockResolvedValue([row])
    apiMock.testChannel.mockResolvedValue({ success: true, businessCode: 0, elapsedMs: 182, reason: '' })
    apiMock.updateChannel.mockResolvedValue(row)
    apiMock.previewMessage.mockResolvedValue({ event: { event: 'QUALITY_FAILED' }, card: { header: { title: { content: '数据质量异常 · 强规则' } }, elements: [{ tag: 'div', text: { content: '交易 · dws_trade_daily' } }] } })
    apiMock.channelReferences.mockResolvedValue([{ scopeId: 1, spaceName: '交易', ruleId: 3, ruleName: '工作流运行失败' }])
    apiMock.listPlatformRules.mockResolvedValue([{ defaultKey: 'COMPUTE', name: '计算源元数据采集失败', intervalType: 'FIRST', channelIds: [], enabled: true }])
    apiMock.updatePlatformRule.mockResolvedValue({ defaultKey: 'COMPUTE', channelIds: [10], enabled: true })

    const pinia = createPinia(); setActivePinia(pinia)
    vi.spyOn(useSpaceStore(), 'manageable').mockResolvedValue([{ id: 1, name: '交易' }])
    const w = mount(AlertChannels, { global: { plugins: [pinia], directives: { loading: () => {} }, stubs } })
    await flushPromises()

    w.vm.openChannelDrawer(row); await flushPromises()
    const drawer = w.get('[data-testid="channel-drawer"]')
    expect(drawer.text()).not.toContain('@ 提醒')
    expect(drawer.get('[data-testid="ch-url"]').element.value).toBe('')
    expect(drawer.get('[data-testid="ch-secret"]').element.value).toBe('')
    await drawer.get('[data-testid="drawer-test-btn"]').trigger('click'); await flushPromises()
    expect(drawer.get('[data-testid="drawer-test-result"]').text()).toContain('code 0')
    expect(drawer.get('[data-testid="drawer-test-result"]').text()).toContain('182 毫秒')
    await drawer.get('[data-testid="save-channel-btn"]').trigger('click'); await flushPromises()
    expect(apiMock.updateChannel.mock.calls[0][1].url).toBeUndefined()
    expect(apiMock.updateChannel.mock.calls[0][1].secret).toBeUndefined()

    await w.get('[data-testid="open-preview-btn"]').trigger('click'); await flushPromises()
    expect(w.get('[data-testid="preview-card"]').text()).toContain('数据质量异常 · 强规则')
    expect(w.get('[data-testid="preview-json"]').text()).toContain('QUALITY_FAILED')

    await w.vm.removeChannel(row); await flushPromises()
    expect(apiMock.deleteChannel).not.toHaveBeenCalled()
    expect(w.get('[data-testid="refs-dialog"]').text()).toContain('交易 · 工作流运行失败')
    apiMock.deleteChannel.mockRejectedValueOnce({ response: { status: 409, data: { data: [{ scopeId: 0, spaceName: '平台', ruleId: 9, ruleName: '备份失败' }] } } })
    await w.vm.removeChannel({ ...row, referenceCount: 0 }); await flushPromises()
    expect(w.get('[data-testid="refs-dialog"]').text()).toContain('平台 · 备份失败')

    await w.get('[data-testid="subtab-platform"]').trigger('click'); await flushPromises()
    await w.vm.updatePlatformRule(w.vm.platformRules[0], { channelIds: [10], enabled: true })
    expect(apiMock.updatePlatformRule).toHaveBeenCalledWith('COMPUTE', { channelIds: [10], enabled: true })
    w.unmount()
  })
})
