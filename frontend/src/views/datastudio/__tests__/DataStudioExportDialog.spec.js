import { defineComponent, h, nextTick } from 'vue'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const { exportFileMock, messageSuccess, messageWarning, messageError } = vi.hoisted(() => ({
  exportFileMock: vi.fn(),
  messageSuccess: vi.fn(),
  messageWarning: vi.fn(),
  messageError: vi.fn()
}))

vi.mock('@/api/query', () => ({ dataQueryApi: { exportFile: exportFileMock } }))

vi.mock('element-plus', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    ElMessage: { success: messageSuccess, warning: messageWarning, error: messageError, info: vi.fn() }
  }
})

import DataStudioExportDialog from '../components/DataStudioExportDialog.vue'
import request from '@/utils/request'

// 内联渲染 el-dialog，触发 open 事件以执行表单初始化
const ElDialogStub = defineComponent({
  name: 'ElDialog',
  props: { modelValue: Boolean },
  emits: ['open', 'update:modelValue'],
  mounted() {
    if (this.modelValue) this.$emit('open')
  },
  render() {
    return this.modelValue ? h('div', { class: 'dialog-stub' }, [this.$slots.default?.(), this.$slots.footer?.()]) : null
  }
})

const resultSet = {
  executedSpaceId: '2',
  statementIndex: 1,
  columns: ['id', 'note'],
  columnMeta: [
    { key: 'id', label: 'id', typeName: 'BIGINT' },
    { key: 'note', label: 'note', typeName: 'VARCHAR' }
  ],
  rows: [{ id: 1, note: 'a' }, { id: 2, note: 'b' }, { id: 3, note: 'c' }],
  truncatedCells: [{ row: 0, key: 'note', bytes: 70000 }],
  hasMore: false
}

const mountDialog = (props = {}) =>
  mount(DataStudioExportDialog, {
    props: {
      modelValue: true,
      resultSet,
      selectionRange: null,
      context: { clusterId: '3', database: 'odw', executedSql: 'select * from orders', sourceTable: null },
      ...props
    },
    global: { plugins: [ElementPlus], stubs: { ElDialog: ElDialogStub } }
  })

const clickSubmit = async (wrapper) => {
  await wrapper.find('[data-test="export-submit"]').trigger('click')
  await flushPromises()
}

describe('DataStudioExportDialog', () => {
  let createUrl
  let revokeUrl
  beforeEach(() => {
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    exportFileMock.mockReset()
    messageSuccess.mockReset()
    messageWarning.mockReset()
    messageError.mockReset()
    createUrl = URL.createObjectURL
    revokeUrl = URL.revokeObjectURL
    URL.createObjectURL = vi.fn(() => 'blob:x')
    URL.revokeObjectURL = vi.fn()
  })
  afterEach(() => {
    vi.restoreAllMocks()
    URL.createObjectURL = createUrl
    URL.revokeObjectURL = revokeUrl
  })

  it('disables the selected range without a selection and warns about truncated values', async () => {
    const wrapper = mountDialog()
    await nextTick()
    const radios = wrapper.findAll('[data-test="export-range"] input[type="radio"]')
    expect(radios[1].attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain('选中区域（未选择）')
    expect(wrapper.text()).toContain('有 1 个值超过 64 KB 已截断')
  })

  it('defaults to the selected range when several rows are selected', async () => {
    const wrapper = mountDialog({ selectionRange: { startRow: 1, endRow: 2, startCol: 0, endCol: 1 } })
    await nextTick()
    expect(wrapper.text()).toContain('选中区域（2 行 × 2 列）')
    expect(wrapper.text()).not.toContain('已截断')
    exportFileMock.mockResolvedValue({ data: new Blob(['x']), headers: {} })
    await clickSubmit(wrapper)
    const body = exportFileMock.mock.calls[0][0]
    expect(body.mode).toBe('ROWS')
    expect(body.rows).toEqual([{ id: 2, note: 'b' }, { id: 3, note: 'c' }])
    expect(messageSuccess).toHaveBeenCalledWith('导出完成')
  })

  it('blocks SQL export without a target table and prefills it for table tabs', async () => {
    const wrapper = mountDialog()
    await nextTick()
    wrapper.vm.$.setupState.form.format = 'SQL'
    await nextTick()
    await clickSubmit(wrapper)
    expect(exportFileMock).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('请填写目标表名')

    const tableTab = mountDialog({ context: { clusterId: '3', database: 'odw', executedSql: 'select * from orders', sourceTable: { dbName: 'odw', tableName: 'orders' } } })
    await nextTick()
    tableTab.vm.$.setupState.form.format = 'SQL'
    await nextTick()
    expect(tableTab.find('input[data-test="export-target-table"]').element.value).toBe('odw.orders')
  })

  it('sends RERUN and reports the 10000 row cap from the response header', async () => {
    const wrapper = mountDialog()
    await nextTick()
    expect(wrapper.find('[data-test="export-rerun-hint"]').text()).toBe(
      '按当前 SQL 重新执行，SQL 里的 LIMIT 仍然生效'
    )
    wrapper.vm.$.setupState.form.range = 'rerun'
    await nextTick()
    exportFileMock.mockResolvedValue({ data: new Blob(['x']), headers: { 'x-odw-export-truncated': 'true' } })
    await clickSubmit(wrapper)
    expect(exportFileMock.mock.calls[0][0]).toMatchObject({ mode: 'RERUN', limit: 10000, sql: 'select * from orders', clusterId: 3 })
    expect(exportFileMock.mock.calls[0][1].params.spaceId).toBe('2')
    expect(messageWarning).toHaveBeenCalledWith('已达 10,000 行上限，只导出了前 10,000 行')
  })

  it('sends whole-table SELECT for unmodified table-tab RERUN and hides the LIMIT hint', async () => {
    const wrapper = mountDialog({
      context: {
        clusterId: '3',
        database: 'odw',
        executedSql: 'SELECT *\nFROM `odw`.`orders`\nLIMIT 200;',
        sourceTable: { dbName: 'odw', tableName: 'orders' },
        sourceType: 'DORIS'
      }
    })
    await nextTick()
    expect(wrapper.find('[data-test="export-rerun-hint"]').exists()).toBe(false)
    wrapper.vm.$.setupState.form.range = 'rerun'
    await nextTick()
    exportFileMock.mockResolvedValue({ data: new Blob(['x']), headers: {} })
    await clickSubmit(wrapper)
    expect(exportFileMock.mock.calls[0][0]).toMatchObject({
      mode: 'RERUN',
      limit: 10000,
      sql: 'SELECT * FROM `odw`.`orders`',
      clusterId: 3
    })
  })

  it('shows one combined warning when both row cap and cell cap headers are returned', async () => {
    const wrapper = mountDialog()
    await nextTick()
    wrapper.vm.$.setupState.form.range = 'rerun'
    await nextTick()
    exportFileMock.mockResolvedValue({
      data: new Blob(['x']),
      headers: {
        'x-odw-export-truncated': 'true',
        'x-odw-export-cell-truncated': '2'
      }
    })
    await clickSubmit(wrapper)
    expect(messageWarning).toHaveBeenCalledTimes(1)
    expect(messageWarning).toHaveBeenCalledWith(
      '已达 10,000 行上限，只导出了前 10,000 行；另有 2 个单元格超过 Excel 单格上限，已截断'
    )
  })

  it('updates the binary column note based on the selected format', async () => {
    const wrapper = mountDialog()
    await nextTick()
    expect(wrapper.find('[data-test="export-note"]').text()).toContain('二进制列按 Base64 文本导出')

    wrapper.vm.$.setupState.form.format = 'XLSX'
    await nextTick()
    expect(wrapper.find('[data-test="export-note"]').text()).toContain('二进制列按 Base64 文本导出')

    wrapper.vm.$.setupState.form.format = 'SQL'
    await nextTick()
    expect(wrapper.find('[data-test="export-note"]').text()).toContain('二进制列导出为 NULL')
  })

  it('shows the backend message from a Blob error body and a readable fallback for nginx HTML 413', async () => {
    const wrapper = mountDialog()
    await nextTick()
    const blob = new Blob([JSON.stringify({ code: 400, message: '导出文件超过 256 MiB 上限，请缩小查询范围' })])
    exportFileMock.mockRejectedValueOnce({ response: { status: 400, data: blob } })
    await clickSubmit(wrapper)
    await vi.waitFor(() => expect(messageError).toHaveBeenCalledWith('导出文件超过 256 MiB 上限，请缩小查询范围'))

    const html413 = new Blob(['<html><head><title>413 Request Entity Too Large</title></head></html>'], {
      type: 'text/html'
    })
    exportFileMock.mockRejectedValueOnce({
      response: { status: 413, data: html413 },
      message: 'Request failed with status code 413'
    })
    await clickSubmit(wrapper)
    await vi.waitFor(() => expect(messageError).toHaveBeenCalledWith('导出请求体超过上限，请改用重新查询全量'))
  })

  it('shows exactly one toast across request interceptor and dialog for real Blob 400 and 413 responses', async () => {
    const actualQueryModule = await vi.importActual('@/api/query')
    const originalAdapter = request.defaults.adapter
    const wrapper = mountDialog()
    await nextTick()
    try {
      exportFileMock.mockImplementationOnce((...args) => actualQueryModule.dataQueryApi.exportFile(...args))
      request.defaults.adapter = (config) => {
        const blob = new Blob([JSON.stringify({ code: 400, message: '导出文件超过 256 MiB 上限，请缩小查询范围' })], {
          type: 'application/json'
        })
        const err = new Error('Request failed with status code 400')
        err.config = config
        err.response = { status: 400, data: blob, config }
        return Promise.reject(err)
      }
      await clickSubmit(wrapper)
      await vi.waitFor(() => expect(messageError).toHaveBeenCalledTimes(1))
      expect(messageError).toHaveBeenCalledWith('导出文件超过 256 MiB 上限，请缩小查询范围')

      messageError.mockClear()
      exportFileMock.mockImplementationOnce((...args) => actualQueryModule.dataQueryApi.exportFile(...args))
      request.defaults.adapter = (config) => {
        const html413 = new Blob(['<html><head><title>413 Request Entity Too Large</title></head></html>'], {
          type: 'text/html'
        })
        const err = new Error('Request failed with status code 413')
        err.config = config
        err.response = { status: 413, data: html413, config }
        return Promise.reject(err)
      }
      await clickSubmit(wrapper)
      await vi.waitFor(() => expect(messageError).toHaveBeenCalledTimes(1))
      expect(messageError).toHaveBeenCalledWith('导出请求体超过上限，请改用重新查询全量')
    } finally {
      request.defaults.adapter = originalAdapter
      wrapper.unmount()
    }
  })
})
