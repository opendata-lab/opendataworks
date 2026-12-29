import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const { apiMock, copyTextMock, msgSuccess, msgError } = vi.hoisted(() => ({
  apiMock: {
    listPlatform: vi.fn(),
    detailPlatform: vi.fn(),
    exportPlatform: vi.fn(),
    listSpace: vi.fn(),
    detailSpace: vi.fn()
  },
  copyTextMock: vi.fn(),
  msgSuccess: vi.fn(),
  msgError: vi.fn()
}))

vi.mock('@/api/operationAudit', () => ({ operationAuditApi: apiMock }))
vi.mock('@/utils/clipboard', () => ({ copyText: copyTextMock }))
vi.mock('element-plus', async (importOriginal) => ({
  ...(await importOriginal()),
  ElMessage: { success: msgSuccess, error: msgError, warning: vi.fn(), info: vi.fn() }
}))

import { useSpaceStore } from '@/stores/spaces'
import OperationAudit from '../OperationAudit.vue'

const stubs = {
  'el-select': {
    props: ['modelValue'],
    emits: ['update:modelValue', 'change'],
    template: '<select :value="modelValue" @change="$emit(\'update:modelValue\', $event.target.value); $emit(\'change\', $event.target.value)"><slot /></select>'
  },
  'el-option': { props: ['label', 'value'], template: '<option :value="value">{{ label }}</option>' },
  'el-input': {
    props: ['modelValue'],
    emits: ['update:modelValue', 'clear'],
    template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />'
  },
  'el-date-picker': { props: ['modelValue'], template: '<div data-testid="date-picker-stub" />' },
  'el-button': {
    props: ['disabled', 'loading'],
    emits: ['click'],
    template: '<button :disabled="disabled" @click="$emit(\'click\', $event)"><slot /></button>'
  },
  'el-tag': { template: '<span class="el-tag"><slot /></span>' },
  'el-alert': { props: ['title'], template: '<div class="el-alert">{{ title }}<slot /></div>' },
  'el-pagination': { props: ['total', 'currentPage'], template: '<div class="el-pagination">{{ total }}</div>' },
  'el-descriptions': { template: '<div class="el-descriptions"><slot /></div>' },
  'el-descriptions-item': { props: ['label'], template: '<div class="desc-item"><span>{{ label }}</span><div><slot /></div></div>' },
  'el-table': {
    props: ['data'],
    emits: ['row-click'],
    template: `
      <div class="el-table">
        <div v-for="(row, idx) in data" :key="row.id || idx" class="table-row" :data-row-id="row.id" @click="$emit('row-click', row)">
          <slot />
        </div>
      </div>`
  },
  'el-table-column': { props: ['label'], template: '<span class="col-stub" :data-col="label" />' },
  'el-drawer': {
    props: ['modelValue', 'title'],
    template: '<div v-if="modelValue" class="el-drawer" data-testid="audit-detail-drawer"><h3>{{ title }}</h3><slot /></div>'
  },
  'el-dialog': {
    props: ['modelValue', 'title'],
    template: '<div v-if="modelValue" class="el-dialog" data-testid="audit-export-dialog"><h3>{{ title }}</h3><slot /><div class="dialog-footer"><slot name="footer" /></div></div>'
  }
}

const sampleItem = {
  id: '88',
  requestId: 'req-88',
  occurredAt: '2026-12-28 10:42:13',
  actorType: 'SERVICE',
  actorName: 'svc-agent',
  onBehalfName: '王芳',
  source: 'MCP',
  toolName: 'odw_publish_workflow',
  spaceId: 1,
  spaceName: '交易',
  category: 'WORKFLOW',
  action: 'WORKFLOW_PUBLISH',
  objectType: 'WORKFLOW',
  objectId: '13',
  objectName: 'dws_trade_daily',
  result: 'DENIED',
  reasonCode: 'FORBIDDEN'
}

const sampleDetail = {
  ...sampleItem,
  ip: '10.0.9.5',
  changes: [{ field: 'role', before: 'DEVELOPER', after: 'VIEWER' }],
  summary: { format: 'CSV', rowCount: 3 }
}

function mountAudit(props = {}) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const spaceStore = useSpaceStore()
  vi.spyOn(spaceStore, 'manageable').mockResolvedValue([{ id: 1, name: '交易' }, { id: 2, name: '用户' }])
  return mount(OperationAudit, {
    props,
    global: {
      plugins: [pinia],
      directives: { loading: () => {} },
      stubs
    }
  })
}

describe('OperationAudit', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    copyTextMock.mockResolvedValue()
    global.URL.createObjectURL = vi.fn(() => 'blob:mock')
    global.URL.revokeObjectURL = vi.fn()
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
  })

  it('空间视图隐藏空间筛选与导出，切空间立即清空已打开的详情抽屉并重新查询', async () => {
    apiMock.listSpace.mockResolvedValue({ items: [sampleItem], total: 1, counts: { all: 5, bad: 2, mine: 1 } })
    apiMock.detailSpace.mockResolvedValue(sampleDetail)

    const wrapper = mountAudit({ mode: 'space', spaceId: 1, spaceName: '交易' })
    await flushPromises()

    expect(wrapper.find('[data-testid="audit-space"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="audit-export-btn"]').exists()).toBe(false)
    expect(wrapper.get('[data-testid="quick-all"]').text()).toContain('全部 5')
    expect(wrapper.get('[data-testid="quick-bad"]').text()).toContain('失败与被拒绝 2')
    expect(wrapper.get('[data-testid="quick-mine"]').text()).toContain('我的操作 1')

    // 点行打开详情、复制事件 ID、展开原始 JSON
    await wrapper.get('[data-row-id="88"]').trigger('click')
    await flushPromises()
    expect(apiMock.detailSpace).toHaveBeenCalledWith(1, '88')
    const drawer = wrapper.get('[data-testid="audit-detail-drawer"]')
    expect(drawer.text()).toContain('10.0.9.5')
    expect(drawer.text()).toContain('req-88')
    expect(drawer.get('[data-testid="audit-detail-reason"]').text()).toContain('拒绝原因')

    await drawer.get('[data-testid="copy-event-id"]').trigger('click')
    await flushPromises()
    expect(copyTextMock).toHaveBeenCalledWith('88')
    expect(msgSuccess).toHaveBeenCalledWith('已复制事件 ID')

    expect(drawer.find('[data-testid="audit-raw-json"]').exists()).toBe(false)
    await drawer.get('[data-testid="toggle-raw-json"]').trigger('click')
    expect(drawer.get('[data-testid="audit-raw-json"]').text()).toContain('"requestId": "req-88"')

    // 切换空间后立即关闭并清空详情抽屉，并按新空间重查
    await wrapper.setProps({ spaceId: 2, spaceName: '用户' })
    await flushPromises()
    expect(wrapper.find('[data-testid="audit-detail-drawer"]').exists()).toBe(false)
    expect(apiMock.listSpace).toHaveBeenLastCalledWith(2, expect.objectContaining({ quick: 'all', page: 1 }))
    wrapper.unmount()
  })

  it('快捷筛选保持计数，平台导出确认框校验 50,000 上限并在导出后刷新列表', async () => {
    apiMock.listPlatform.mockResolvedValue({ items: [sampleItem], total: 50001, counts: { all: 50001, bad: 12, mine: 3 } })
    const wrapper = mountAudit({ mode: 'platform' })
    await flushPromises()

    expect(wrapper.find('[data-testid="audit-space"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="audit-export-btn"]').exists()).toBe(true)

    // 超出 50,000 上限时确认框提示缩小范围并禁用导出按钮
    await wrapper.get('[data-testid="audit-export-btn"]').trigger('click')
    const overDialog = wrapper.get('[data-testid="audit-export-dialog"]')
    expect(overDialog.get('[data-testid="export-scope-text"]').text()).toContain('50,001')
    expect(overDialog.find('[data-testid="export-over-limit"]').exists()).toBe(true)
    expect(overDialog.get('[data-testid="confirm-export-btn"]').attributes('disabled')).toBeDefined()

    // 切到「失败与被拒绝」快捷筛选（12 条），保留计数并允许切换 JSON 导出
    apiMock.listPlatform.mockResolvedValue({ items: [sampleItem], total: 12, counts: { all: 50001, bad: 12, mine: 3 } })
    await wrapper.get('[data-testid="quick-bad"]').trigger('click')
    await flushPromises()
    expect(apiMock.listPlatform).toHaveBeenLastCalledWith(expect.objectContaining({ quick: 'bad', page: 1 }))
    expect(wrapper.get('[data-testid="quick-all"]').text()).toContain('全部 50001')

    await wrapper.get('[data-testid="audit-export-btn"]').trigger('click')
    const dialog = wrapper.get('[data-testid="audit-export-dialog"]')
    expect(dialog.find('[data-testid="export-over-limit"]').exists()).toBe(false)
    await dialog.get('[data-testid="export-format-select"]').setValue('JSON')

    apiMock.exportPlatform.mockResolvedValue({
      data: new Blob(['[]'], { type: 'application/json' }),
      headers: { 'content-disposition': 'attachment; filename="operation_audits_20261228.json"' }
    })
    const callsBeforeExport = apiMock.listPlatform.mock.calls.length
    await dialog.get('[data-testid="confirm-export-btn"]').trigger('click')
    await flushPromises()

    expect(apiMock.exportPlatform).toHaveBeenCalledWith(expect.objectContaining({ quick: 'bad', format: 'JSON' }))
    expect(wrapper.find('[data-testid="audit-export-dialog"]').exists()).toBe(false)
    expect(apiMock.listPlatform.mock.calls.length).toBe(callsBeforeExport + 1)
    wrapper.unmount()
  })
})
