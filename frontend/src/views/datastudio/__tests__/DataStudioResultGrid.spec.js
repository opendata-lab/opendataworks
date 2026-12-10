import { defineComponent, h, nextTick } from 'vue'
import { mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const { copyTextMock, messageSuccess, messageWarning, messageError } = vi.hoisted(() => ({
  copyTextMock: vi.fn(() => Promise.resolve()),
  messageSuccess: vi.fn(),
  messageWarning: vi.fn(),
  messageError: vi.fn()
}))

vi.mock('@/utils/clipboard', () => ({
  copyText: copyTextMock
}))

vi.mock('element-plus', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    ElMessage: {
      success: messageSuccess,
      warning: messageWarning,
      error: messageError
    }
  }
})

import DataStudioResultGrid from '../components/DataStudioResultGrid.vue'

// 模拟 el-auto-resizer 与 el-table-v2，在 jsdom 中直接执行组件真实的 headerCellRenderer / cellRenderer / dataGetter
const ElAutoResizerStub = defineComponent({
  name: 'ElAutoResizer',
  setup(_, { slots }) {
    return () => h('div', { class: 'stub-auto-resizer' }, slots.default?.({ width: 900, height: 360 }))
  }
})

const ElTableV2Stub = defineComponent({
  name: 'ElTableV2',
  props: {
    columns: { type: Array, default: () => [] },
    data: { type: Array, default: () => [] }
  },
  setup(props) {
    return () =>
      h('div', { class: 'stub-table-v2' }, [
        h(
          'div',
          { class: 'el-table-v2__header-row' },
          props.columns.map((column, columnIndex) =>
            h(
              'div',
              { class: 'el-table-v2__header-cell', key: column.key },
              column.headerCellRenderer ? [column.headerCellRenderer({ column, columnIndex })] : [column.title]
            )
          )
        ),
        ...props.data.map((rowData, rowIndex) =>
          h(
            'div',
            { class: 'el-table-v2__row', key: rowIndex },
            props.columns.map((column, columnIndex) => {
              const cellData = column.dataGetter
                ? column.dataGetter({ rowData, column, columnIndex, rowIndex })
                : rowData?.[column.dataKey]
              return h(
                'div',
                { class: 'el-table-v2__row-cell', key: column.key },
                column.cellRenderer
                  ? [column.cellRenderer({ cellData, column, columnIndex, rowData, rowIndex })]
                  : [cellData]
              )
            })
          )
        )
      ])
  }
})

const defaultProps = () => ({
  columns: ['id', 'note', 'payload', 'empty_col'],
  columnMeta: [
    { key: 'id', label: 'order_id', typeName: 'BIGINT' },
    { key: 'note', label: 'note', typeName: 'VARCHAR' },
    { key: 'payload', label: 'payload', typeName: 'JSON' },
    { key: 'empty_col', label: 'empty_col', typeName: 'VARCHAR' }
  ],
  rows: [
    { id: 101, note: 'line1\nline2', payload: { a: 1 }, empty_col: '' },
    { id: 102, note: null, payload: [1, 2], empty_col: 'ok' },
    { id: 103, note: "O'Brien\\x", payload: { b: 2 }, empty_col: null }
  ],
  truncatedCells: [{ row: 0, key: 'payload', bytes: 70000 }],
  sourceType: 'DORIS',
  targetTable: { dbName: 'sales', tableName: 'orders' }
})

const mountGrid = (propOverrides = {}) =>
  mount(DataStudioResultGrid, {
    attachTo: document.body,
    props: {
      ...defaultProps(),
      ...propOverrides
    },
    global: {
      stubs: {
        'el-auto-resizer': ElAutoResizerStub,
        'el-table-v2': ElTableV2Stub
      }
    }
  })

describe('DataStudioResultGrid', () => {
  let wrapper

  beforeEach(() => {
    vi.clearAllMocks()
  })

  afterEach(() => {
    if (wrapper) {
      wrapper.unmount()
      wrapper = null
    }
    document.body.innerHTML = ''
  })

  it('renders columnMeta labels, NULL italic, blank empty string, newline ↵, compact JSON, and truncated badge', () => {
    wrapper = mountGrid()

    const headerTitles = wrapper.findAll('.result-grid__header-title').map((el) => el.text())
    expect(headerTitles).toEqual(['order_id', 'note', 'payload', 'empty_col'])

    // Row 0: newline rendered as ↵, object rendered as compact JSON, truncated tag visible, empty string blank
    const row0Note = wrapper.find('[data-row-index="0"][data-col-index="1"]')
    expect(row0Note.find('.result-grid__cell-text').text()).toBe('line1↵line2')

    const row0Payload = wrapper.find('[data-row-index="0"][data-col-index="2"]')
    expect(row0Payload.find('.result-grid__cell-text').text()).toBe('{"a":1}')
    expect(row0Payload.find('.result-grid__truncated-tag').text()).toBe('截断')

    const row0Empty = wrapper.find('[data-row-index="0"][data-col-index="3"]')
    expect(row0Empty.find('.result-grid__null').exists()).toBe(false)
    expect(row0Empty.find('.result-grid__cell-text').text()).toBe('')

    // Row 1: NULL cell rendered with .result-grid__null, array rendered as compact JSON
    const row1Note = wrapper.find('[data-row-index="1"][data-col-index="1"]')
    expect(row1Note.find('.result-grid__null').text()).toBe('NULL')

    const row1Payload = wrapper.find('[data-row-index="1"][data-col-index="2"]')
    expect(row1Payload.find('.result-grid__cell-text').text()).toBe('[1,2]')
    expect(row1Payload.find('.result-grid__truncated-tag').exists()).toBe(false)
  })

  it('supports cell click, shift rectangle, row click with shift, header click, and keeps column resize separate from selection', async () => {
    wrapper = mountGrid()

    // Single cell click
    await wrapper.find('[data-row-index="0"][data-col-index="1"]').trigger('click', { button: 0 })
    expect(wrapper.vm.getSelectionRange()).toMatchObject({
      startRow: 0,
      endRow: 0,
      startCol: 1,
      endCol: 1
    })
    let emitted = wrapper.emitted('selection-change')
    expect(emitted[emitted.length - 1][0].summary).toBe('已选 1 个单元格')

    // Shift+click rectangle
    await wrapper
      .find('[data-row-index="2"][data-col-index="2"]')
      .trigger('click', { button: 0, shiftKey: true })
    expect(wrapper.vm.getSelectionRange()).toMatchObject({
      startRow: 0,
      endRow: 2,
      startCol: 1,
      endCol: 2,
      rowCount: 3,
      colCount: 2
    })
    emitted = wrapper.emitted('selection-change')
    expect(emitted[emitted.length - 1][0].summary).toBe('已选 3 行 × 2 列')

    // Click row index 1 -> whole row, then shift-click row index 2 -> rows 1..2
    const rowIndices = wrapper.findAll('.result-grid__row-index[data-row-index]')
    await rowIndices[1].trigger('click', { button: 0 })
    expect(wrapper.vm.getSelectionRange()).toMatchObject({
      startRow: 1,
      endRow: 1,
      startCol: 0,
      endCol: 3
    })
    await rowIndices[2].trigger('click', { button: 0, shiftKey: true })
    expect(wrapper.vm.getSelectionRange()).toMatchObject({
      startRow: 1,
      endRow: 2,
      startCol: 0,
      endCol: 3
    })

    // Clear selection, then drag the column resizer — must NOT select the column!
    wrapper.vm.clearSelection()
    await nextTick()
    const firstHeader = wrapper.find('.result-grid__header[data-col-index="0"]')
    const resizer = firstHeader.find('.result-grid__resizer')
    await resizer.trigger('mousedown', { clientX: 100 })
    document.dispatchEvent(new MouseEvent('mousemove', { clientX: 160 }))
    document.dispatchEvent(new MouseEvent('mouseup', { clientX: 160 }))
    await firstHeader.trigger('click', { button: 0 })
    expect(wrapper.vm.getSelectionRange()).toBeNull()

    // After resize finishes on next tick, normal header click selects the entire column
    await new Promise((r) => setTimeout(r, 10))
    await firstHeader.trigger('click', { button: 0 })
    expect(wrapper.vm.getSelectionRange()).toMatchObject({
      startRow: 0,
      endRow: 2,
      startCol: 0,
      endCol: 0
    })
  })

  it('supports cell hover 复制 (raw value with real newline) and 展开 (open-viewer)', async () => {
    wrapper = mountGrid()

    const row0Note = wrapper.find('[data-row-index="0"][data-col-index="1"]')
    const buttons = row0Note.findAll('.result-grid__cell-action')
    expect(buttons.map((b) => b.attributes('aria-label'))).toEqual(['复制', '展开'])

    await buttons[0].trigger('click')
    expect(copyTextMock).toHaveBeenCalledWith('line1\nline2')
    expect(messageSuccess).toHaveBeenCalledWith('已复制')

    await buttons[1].trigger('click')
    const viewerEvents = wrapper.emitted('open-viewer')
    expect(viewerEvents).toHaveLength(1)
    expect(viewerEvents[0][0]).toMatchObject({
      tab: 'cell',
      rowIndex: 0,
      colIndex: 1,
      columnKey: 'note',
      columnLabel: 'note',
      value: 'line1\nline2'
    })
  })

  it('warns instead of plain success when the copied value was truncated by the backend', async () => {
    wrapper = mountGrid()
    const truncatedCell = wrapper.find('[data-row-index="0"][data-col-index="2"]')
    await truncatedCell.findAll('.result-grid__cell-action')[0].trigger('click')
    expect(messageWarning).toHaveBeenCalledWith('已复制，其中 1 个值超过 64 KB 已截断，要完整值请导出')
    expect(messageSuccess).not.toHaveBeenCalled()
  })

  it('opens context menu with expected items, selects clicked cell if outside selection, and executes Copy As INSERT', async () => {
    wrapper = mountGrid()

    // Select (0, 0)..(1, 1)
    await wrapper.find('[data-row-index="0"][data-col-index="0"]').trigger('click', { button: 0 })
    await wrapper
      .find('[data-row-index="1"][data-col-index="1"]')
      .trigger('click', { button: 0, shiftKey: true })

    // Right-click INSIDE selection keeps 2x2 selection
    await wrapper
      .find('[data-row-index="1"][data-col-index="1"]')
      .trigger('contextmenu', { clientX: 200, clientY: 180 })
    expect(wrapper.vm.getSelectionRange()).toMatchObject({ rowCount: 2, colCount: 2 })

    const menu = document.body.querySelector('.result-grid__context-menu')
    expect(menu).not.toBeNull()
    const topItems = Array.from(menu.querySelectorAll(':scope > .result-grid__menu-item, :scope > .result-grid__menu-sub-wrap > .result-grid__menu-item')).map(
      (el) => el.querySelector('span')?.textContent
    )
    expect(topItems).toEqual(['查看完整值', '查看整行', '复制', '复制（含表头）', '复制为', '导出…'])

    // Open 复制为 submenu
    const copyAsBtn = Array.from(menu.querySelectorAll('.result-grid__menu-item')).find((el) =>
      el.textContent.includes('复制为')
    )
    copyAsBtn.click()
    await nextTick()

    const submenu = document.body.querySelector('.result-grid__submenu')
    expect(submenu).not.toBeNull()
    const subItems = Array.from(submenu.querySelectorAll('.result-grid__menu-item'))
    expect(subItems.map((el) => el.querySelector('span')?.textContent)).toEqual([
      'SQL INSERT',
      'IN 列表',
      'CSV',
      'JSON',
      'Markdown 表格'
    ])
    // SQL INSERT must NOT have a table-name hint; IN 列表 shows the first selected column label
    expect(subItems[0].querySelector('.result-grid__menu-hint')).toBeNull()
    expect(subItems[1].querySelector('.result-grid__menu-hint')?.textContent).toBe('order_id')

    // Click SQL INSERT -> uses real target table `sales`.`orders` with DORIS backticks
    subItems[0].click()
    await nextTick()
    expect(copyTextMock).toHaveBeenCalledWith(
      "INSERT INTO `sales`.`orders` (`order_id`, `note`) VALUES (101, 'line1\nline2');\n" +
        'INSERT INTO `sales`.`orders` (`order_id`, `note`) VALUES (102, NULL);'
    )
    expect(messageSuccess).toHaveBeenCalledWith('已复制')

    // Right-click OUTSIDE selection (row 2, col 2) selects that single cell first
    await wrapper
      .find('[data-row-index="2"][data-col-index="2"]')
      .trigger('contextmenu', { clientX: 250, clientY: 220 })
    expect(wrapper.vm.getSelectionRange()).toMatchObject({
      startRow: 2,
      endRow: 2,
      startCol: 2,
      endCol: 2
    })

    // Click 查看整行 emits open-viewer with tab: 'row'
    const viewRowBtn = Array.from(
      document.body.querySelectorAll('.result-grid__context-menu .result-grid__menu-item')
    ).find((el) => el.textContent.includes('查看整行'))
    viewRowBtn.click()
    await nextTick()
    expect(wrapper.emitted('open-viewer')?.[0]?.[0]).toMatchObject({
      tab: 'row',
      rowIndex: 2,
      colIndex: 2
    })

    // Right-click and click 导出… emits open-export
    await wrapper
      .find('[data-row-index="2"][data-col-index="2"]')
      .trigger('contextmenu', { clientX: 250, clientY: 220 })
    const exportBtn = Array.from(
      document.body.querySelectorAll('.result-grid__context-menu .result-grid__menu-item')
    ).find((el) => el.textContent.includes('导出…'))
    exportBtn.click()
    await nextTick()
    expect(wrapper.emitted('open-export')).toHaveLength(1)
  })

  it('uses target_table placeholder comment for custom queries and rejects duplicate column labels', async () => {
    wrapper = mountGrid({
      columns: ['id', 'id_2'],
      columnMeta: [
        { key: 'id', label: 'id', typeName: 'int4' },
        { key: 'id_2', label: 'id', typeName: 'int4' }
      ],
      rows: [{ id: 1, id_2: 2 }],
      sourceType: 'POSTGRESQL',
      targetTable: null
    })

    // Select both duplicate columns -> SQL INSERT warns and does not copy
    await wrapper.find('[data-row-index="0"][data-col-index="0"]').trigger('click', { button: 0 })
    await wrapper
      .find('[data-row-index="0"][data-col-index="1"]')
      .trigger('click', { button: 0, shiftKey: true })
    await wrapper
      .find('[data-row-index="0"][data-col-index="0"]')
      .trigger('contextmenu', { clientX: 100, clientY: 100 })
    const copyAsBtn = Array.from(document.body.querySelectorAll('.result-grid__menu-item')).find(
      (el) => el.textContent.includes('复制为')
    )
    copyAsBtn.click()
    await nextTick()
    const insertBtn = Array.from(
      document.body.querySelectorAll('.result-grid__submenu .result-grid__menu-item')
    )[0]
    insertBtn.click()
    await nextTick()
    expect(copyTextMock).not.toHaveBeenCalled()
    expect(messageWarning).toHaveBeenCalledWith('列名重复（id），请在 SQL 里加别名后再复制')

    // Select single column -> PG double quotes + placeholder comment
    await wrapper.find('[data-row-index="0"][data-col-index="0"]').trigger('click', { button: 0 })
    await wrapper
      .find('[data-row-index="0"][data-col-index="0"]')
      .trigger('contextmenu', { clientX: 100, clientY: 100 })
    Array.from(document.body.querySelectorAll('.result-grid__menu-item'))
      .find((el) => el.textContent.includes('复制为'))
      .click()
    await nextTick()
    document.body.querySelectorAll('.result-grid__submenu .result-grid__menu-item')[0].click()
    await nextTick()
    expect(copyTextMock).toHaveBeenCalledWith(
      '-- 请把 target_table 换成实际表名\nINSERT INTO target_table ("id") VALUES (1);'
    )
  })

  it('handles keyboard shortcuts on grid container only (Ctrl+C, Ctrl+Shift+C, Shift+Enter, Esc) with no global listeners', async () => {
    const windowAddSpy = vi.spyOn(window, 'addEventListener')
    const docAddSpy = vi.spyOn(document, 'addEventListener')

    wrapper = mountGrid()

    // Ensure no global keydown listeners were registered on mount
    expect(windowAddSpy.mock.calls.some(([type]) => type === 'keydown')).toBe(false)
    expect(docAddSpy.mock.calls.some(([type]) => type === 'keydown')).toBe(false)

    const gridEl = wrapper.find('.result-grid')
    expect(gridEl.attributes('tabindex')).toBe('0')

    // Select (0, 0)..(0, 1)
    await wrapper.find('[data-row-index="0"][data-col-index="0"]').trigger('click', { button: 0 })
    await wrapper
      .find('[data-row-index="0"][data-col-index="1"]')
      .trigger('click', { button: 0, shiftKey: true })

    // Ctrl+C copies TSV without header
    await gridEl.trigger('keydown', { key: 'c', ctrlKey: true })
    expect(copyTextMock).toHaveBeenLastCalledWith('101\t"line1\nline2"')

    // Ctrl+Shift+C copies TSV with header
    await gridEl.trigger('keydown', { key: 'C', ctrlKey: true, shiftKey: true })
    expect(copyTextMock).toHaveBeenLastCalledWith('order_id\tnote\n101\t"line1\nline2"')

    // Shift+Enter emits open-viewer
    await gridEl.trigger('keydown', { key: 'Enter', shiftKey: true })
    expect(wrapper.emitted('open-viewer')?.[0]?.[0]).toMatchObject({
      tab: 'cell',
      rowIndex: 0,
      colIndex: 1
    })

    // Esc closes context menu
    await wrapper
      .find('[data-row-index="0"][data-col-index="0"]')
      .trigger('contextmenu', { clientX: 100, clientY: 100 })
    expect(document.body.querySelector('.result-grid__context-menu')).not.toBeNull()
    await gridEl.trigger('keydown', { key: 'Escape' })
    expect(document.body.querySelector('.result-grid__context-menu')).toBeNull()

    windowAddSpy.mockRestore()
    docAddSpy.mockRestore()
  })

  it('supports mouse drag rectangle selection across cells, keeps range on mouseup/click, and copies as TSV', async () => {
    wrapper = mountGrid()

    const startCell = wrapper.find('[data-row-index="0"][data-col-index="0"]')
    const endCell = wrapper.find('[data-row-index="2"][data-col-index="1"]')
    const outsideCell = wrapper.find('[data-row-index="2"][data-col-index="3"]')

    await startCell.trigger('mousedown', { button: 0 })
    await endCell.trigger('mouseenter')
    await endCell.trigger('mousemove')
    document.dispatchEvent(new MouseEvent('mouseup'))
    await nextTick()

    // Click immediately following mouseup must not collapse the dragged rectangle
    await endCell.trigger('click', { button: 0 })

    expect(wrapper.vm.getSelectionRange()).toMatchObject({
      startRow: 0,
      endRow: 2,
      startCol: 0,
      endCol: 1,
      rowCount: 3,
      colCount: 2
    })
    const emitted = wrapper.emitted('selection-change')
    expect(emitted[emitted.length - 1][0]).toMatchObject({
      selectedRowCount: 3,
      selectedColCount: 2,
      summary: '已选 3 行 × 2 列'
    })

    // Moving over another cell after mouseup does not extend selection
    await outsideCell.trigger('mouseenter')
    await outsideCell.trigger('mousemove')
    expect(wrapper.vm.getSelectionRange()).toMatchObject({
      startRow: 0,
      endRow: 2,
      startCol: 0,
      endCol: 1
    })

    // Ctrl+C copies the dragged 3x2 rectangle as TSV
    await wrapper.find('.result-grid').trigger('keydown', { key: 'c', ctrlKey: true })
    expect(copyTextMock).toHaveBeenLastCalledWith(
      '101\t"line1\nline2"\n102\t\n103\tO\'Brien\\x'
    )
  })

  it('supports mouse drag on row-index cells (1->3) and headers while keeping resizer and hover actions separate', async () => {
    const base = defaultProps()
    wrapper = mountGrid({
      rows: [
        ...base.rows,
        { id: 104, note: 'row4', payload: { c: 3 }, empty_col: 'done' }
      ]
    })

    // Row-index drag 1 -> 3 selects whole rows 1..3
    const rowIndices = wrapper.findAll('.result-grid__row-index[data-row-index]')
    await rowIndices[1].trigger('mousedown', { button: 0 })
    await rowIndices[3].trigger('mouseenter')
    document.dispatchEvent(new MouseEvent('mouseup'))
    await nextTick()
    expect(wrapper.vm.getSelectionRange()).toMatchObject({
      startRow: 1,
      endRow: 3,
      startCol: 0,
      endCol: 3,
      rowCount: 3,
      colCount: 4
    })

    // Header drag 1 -> 3 selects whole columns 1..3
    const headers = wrapper.findAll('.result-grid__header[data-col-index]')
    await headers[1].trigger('mousedown', { button: 0 })
    await headers[3].trigger('mouseenter')
    document.dispatchEvent(new MouseEvent('mouseup'))
    await nextTick()
    expect(wrapper.vm.getSelectionRange()).toMatchObject({
      startRow: 0,
      endRow: 3,
      startCol: 1,
      endCol: 3,
      rowCount: 4,
      colCount: 3
    })

    // Mousedown on column resizer does not start header drag selection
    wrapper.vm.clearSelection()
    await nextTick()
    await headers[0].find('.result-grid__resizer').trigger('mousedown', { button: 0, clientX: 100 })
    await headers[2].trigger('mouseenter')
    document.dispatchEvent(new MouseEvent('mouseup', { clientX: 140 }))
    expect(wrapper.vm.getSelectionRange()).toBeNull()

    // Mousedown on hover action button does not start cell drag selection
    const copyAction = wrapper
      .find('[data-row-index="0"][data-col-index="1"]')
      .findAll('.result-grid__cell-action')[0]
    await copyAction.trigger('mousedown', { button: 0 })
    await wrapper.find('[data-row-index="2"][data-col-index="2"]').trigger('mouseenter')
    document.dispatchEvent(new MouseEvent('mouseup'))
    expect(wrapper.vm.getSelectionRange()).toBeNull()
  })
})
