import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount } from '@vue/test-utils'
import { defineComponent, h, nextTick, reactive } from 'vue'

const { copyTextMock, successMock } = vi.hoisted(() => ({
  copyTextMock: vi.fn(() => Promise.resolve()),
  successMock: vi.fn()
}))

vi.mock('@/utils/clipboard', () => ({ copyText: copyTextMock }))
vi.mock('element-plus', async (importOriginal) => {
  const actual = await importOriginal()
  return { ...actual, ElMessage: { ...actual.ElMessage, success: successMock } }
})

import DataStudioValueViewer from '../components/DataStudioValueViewer.vue'
import DataStudioResultPanel from '../components/DataStudioResultPanel.vue'

const longJson = JSON.stringify({ a: 1, nested: { list: [1, 2, 3] } })

const columnMeta = [
  { key: 'id', label: 'id', typeName: 'BIGINT' },
  { key: 'payload', label: 'payload', typeName: 'JSON' },
  { key: 'note', label: 'note', typeName: 'STRING' },
  { key: 'id_2', label: 'id', typeName: 'INT' }
]

const rows = [
  { id: 1, payload: longJson, note: null, id_2: 11 },
  { id: 2, payload: '{not json', note: '', id_2: 12 },
  { id: 3, payload: [1, 2], note: 'x'.repeat(1284), id_2: 13 }
]

const truncatedCells = [{ row: 2, key: 'note', bytes: 187802 }]

// Wraps the viewer with v-model style bindings so emitted updates feed back.
const mountViewer = (initial = {}) => {
  const state = reactive({ rowIndex: 0, columnKey: 'payload', mode: 'cell', closed: 0, ...initial })
  const Host = defineComponent({
    setup: () => () => h(DataStudioValueViewer, {
      columnMeta,
      rows,
      truncatedCells,
      rowIndex: state.rowIndex,
      columnKey: state.columnKey,
      mode: state.mode,
      'onUpdate:rowIndex': (v) => { state.rowIndex = v },
      'onUpdate:columnKey': (v) => { state.columnKey = v },
      'onUpdate:mode': (v) => { state.mode = v },
      onClose: () => { state.closed += 1 }
    })
  })
  return { wrapper: mount(Host), state }
}

const q = (wrapper, name) => wrapper.find(`[data-test="${name}"]`)

describe('DataStudioValueViewer', () => {
  beforeEach(() => {
    copyTextMock.mockClear()
    successMock.mockClear()
  })

  it('pretty-prints JSON by default and toggles to the raw text', async () => {
    const { wrapper } = mountViewer()
    expect(q(wrapper, 'cell-value').text()).toBe(JSON.stringify(JSON.parse(longJson), null, 2))
    await q(wrapper, 'toggle-json').trigger('click')
    expect(q(wrapper, 'cell-value').text()).toBe(longJson)
    expect(q(wrapper, 'toggle-json').attributes('aria-pressed')).toBe('false')
  })

  it('shows invalid JSON as raw text without the format toggle', () => {
    const { wrapper } = mountViewer({ rowIndex: 1 })
    expect(q(wrapper, 'toggle-json').exists()).toBe(false)
    expect(q(wrapper, 'cell-value').text()).toBe('{not json')
  })

  it('formats array values and the wrap toggle defaults on', async () => {
    const { wrapper } = mountViewer({ rowIndex: 2 })
    expect(q(wrapper, 'cell-value').text()).toBe('[\n  1,\n  2\n]')
    expect(q(wrapper, 'cell-value').classes()).toContain('is-wrap')
    await q(wrapper, 'toggle-wrap').trigger('click')
    expect(q(wrapper, 'cell-value').classes()).not.toContain('is-wrap')
  })

  it('tells NULL apart from an empty string', () => {
    const nullView = mountViewer({ rowIndex: 0, columnKey: 'note' }).wrapper
    expect(q(nullView, 'cell-null').text()).toBe('NULL')
    expect(q(nullView, 'cell-empty').exists()).toBe(false)
    expect(q(nullView, 'copy').attributes('disabled')).toBeDefined()

    const emptyView = mountViewer({ rowIndex: 1, columnKey: 'note' }).wrapper
    expect(q(emptyView, 'cell-empty').text()).toBe('（空字符串）')
    expect(q(emptyView, 'cell-null').exists()).toBe(false)
    expect(q(emptyView, 'length').text()).toBe('0 字符')
  })

  it('shows the original size and an export hint for a truncated cell', () => {
    const { wrapper } = mountViewer({ rowIndex: 2, columnKey: 'note' })
    expect(q(wrapper, 'length').text()).toBe('原始 183.4 KB，已截断')
    expect(q(wrapper, 'truncated-notice').text()).toContain('值大小 183.4 KB，超过 64 KB，这里只显示前 64 KB。完整内容请导出。')
  })

  it('shows the character count for a normal cell', () => {
    const { wrapper } = mountViewer({ rowIndex: 0, columnKey: 'payload' })
    expect(q(wrapper, 'length').text()).toBe(`${longJson.length} 字符`)
    expect(q(wrapper, 'truncated-notice').exists()).toBe(false)
  })

  it('copies the full raw value, not the formatted one', async () => {
    const { wrapper } = mountViewer()
    await q(wrapper, 'copy').trigger('click')
    await nextTick()
    expect(copyTextMock).toHaveBeenCalledWith(longJson)
    expect(successMock).toHaveBeenCalledWith('已复制')
  })

  it('switches between cell and row tabs; a row field opens its cell', async () => {
    const { wrapper, state } = mountViewer({ rowIndex: 0, columnKey: 'payload' })
    await q(wrapper, 'tab-row').trigger('click')
    expect(state.mode).toBe('row')
    const fields = wrapper.findAll('[data-test="row-field"]')
    expect(fields).toHaveLength(4)
    expect(fields[2].text()).toContain('NULL')
    // duplicate column keys keep their own label and value
    expect(fields[3].text()).toContain('id')
    expect(fields[3].text()).toContain('11')
    await fields[3].trigger('click')
    expect(state.mode).toBe('cell')
    expect(state.columnKey).toBe('id_2')
    expect(q(wrapper, 'cell-value').text()).toBe('11')
    await q(wrapper, 'tab-cell').trigger('click')
    expect(state.mode).toBe('cell')
  })

  it('moves rows with the buttons and keys and stops at both ends', async () => {
    const { wrapper, state } = mountViewer({ rowIndex: 0 })
    expect(q(wrapper, 'position').text()).toBe('第 1 / 3 行')
    expect(q(wrapper, 'prev-row').attributes('disabled')).toBeDefined()
    await q(wrapper, 'next-row').trigger('click')
    expect(state.rowIndex).toBe(1)
    await wrapper.find('.value-viewer').trigger('keydown', { key: 'ArrowDown' })
    expect(state.rowIndex).toBe(2)
    expect(q(wrapper, 'next-row').attributes('disabled')).toBeDefined()
    await wrapper.find('.value-viewer').trigger('keydown', { key: 'ArrowDown' })
    expect(state.rowIndex).toBe(2)
    await wrapper.find('.value-viewer').trigger('keydown', { key: 'ArrowUp' })
    expect(state.rowIndex).toBe(1)
    await wrapper.find('.value-viewer').trigger('keydown', { key: 'Escape' })
    expect(state.closed).toBe(1)
    await q(wrapper, 'close').trigger('click')
    expect(state.closed).toBe(2)
  })

  it('falls back to columns when columnMeta is missing', () => {
    const wrapper = mount(DataStudioValueViewer, {
      props: { columns: ['k'], rows: [{ k: 'v' }], rowIndex: 0, columnKey: 'k' }
    })
    expect(wrapper.find('.value-viewer__label').text()).toBe('k')
    expect(q(wrapper, 'cell-value').text()).toBe('v')
  })
})

describe('DataStudioResultPanel value viewer wiring', () => {
  const GridStub = defineComponent({
    name: 'DataStudioResultGrid',
    props: ['columns', 'rows', 'rowKeyPrefix'],
    emits: ['selection-change', 'open-viewer', 'open-export'],
    setup: () => () => h('div', { class: 'grid-stub' })
  })

  const mountPanel = ({ statementInfos = [], resultTab = 'result-0' } = {}) => {
    const resultSet = { resultType: 'RESULT_SET', columns: columnMeta.map((c) => c.key), columnMeta, rows, truncatedCells }
    const tabStates = reactive({
      t1: {
        resultTab,
        resultViewTabs: { 0: 'table' },
        charts: { 0: { type: 'bar', xAxis: '', yAxis: [] } },
        queryLoading: false,
        queryCancelable: false,
        queryResult: { executedAt: '2026-12-08T10:00:00', resultSets: [resultSet], statementInfos }
      }
    })
    const ctx = {
      tabStates,
      getLiveDurationMs: () => 0,
      getStatementStatusTagType: () => 'success',
      getDisplayResultSets: () => [resultSet],
      isResultSetType: (set) => set?.resultType === 'RESULT_SET',
      getResultSetCountText: () => '3 行',
      getResultSetAlertType: () => 'success',
      exportResult: vi.fn(),
      getResultRowKeyPrefix: () => 'p',
      applyHistory: vi.fn(),
      historyData: [],
      historyPager: reactive({ pageNum: 1, pageSize: 10, total: 0 }),
      historyLoading: false,
      getNumericColumns: () => [],
      setChartRef: () => {},
      canRenderChart: () => false
    }
    return mount(DataStudioResultPanel, {
      props: { tab: { id: 't1' } },
      global: {
        provide: { dataStudioQueryCtx: ctx },
        stubs: { DataStudioResultGrid: GridStub }
      }
    })
  }

  it('opens on cell double-click, follows clicks, toggles and closes', async () => {
    const wrapper = mountPanel()
    expect(wrapper.findComponent(DataStudioValueViewer).exists()).toBe(false)

    const grid = wrapper.findComponent(GridStub)
    // a click alone never opens the viewer
    grid.vm.$emit('selection-change', { summary: '已选 1 个单元格', activeCell: { rowIndex: 1, columnKey: 'id' } })
    await nextTick()
    expect(wrapper.findComponent(DataStudioValueViewer).exists()).toBe(false)

    grid.vm.$emit('open-viewer', { tab: 'cell', rowIndex: 2, columnKey: 'note' })
    await nextTick()
    let viewer = wrapper.findComponent(DataStudioValueViewer)
    expect(viewer.props()).toMatchObject({ rowIndex: 2, columnKey: 'note', mode: 'cell' })
    expect(viewer.find('[data-test="truncated-notice"]').exists()).toBe(true)

    grid.vm.$emit('selection-change', { summary: '已选 1 个单元格', activeCell: { rowIndex: 0, columnKey: 'payload' } })
    await nextTick()
    viewer = wrapper.findComponent(DataStudioValueViewer)
    expect(viewer.props()).toMatchObject({ rowIndex: 0, columnKey: 'payload' })

    await viewer.find('[data-test="next-row"]').trigger('click')
    expect(wrapper.findComponent(DataStudioValueViewer).props('rowIndex')).toBe(1)

    await viewer.find('[data-test="close"]').trigger('click')
    expect(wrapper.findComponent(DataStudioValueViewer).exists()).toBe(false)

    const toggle = wrapper.find('.value-viewer-toggle')
    expect(toggle.text()).toBe('值查看器')
    await toggle.trigger('click')
    expect(wrapper.findComponent(DataStudioValueViewer).exists()).toBe(true)
    expect(toggle.attributes('aria-pressed')).toBe('true')
    await toggle.trigger('click')
    expect(wrapper.findComponent(DataStudioValueViewer).exists()).toBe(false)
  })

  it('shows the full error text in the statement info column and keeps other rows on one line', async () => {
    const denied = "没有权限：SELECT command denied to user 'odw_u_1'@'10.0.0.8' for table 'orders'（请联系数据源管理员授权）"
    const wrapper = mountPanel({
      resultTab: 'info',
      statementInfos: [
        { statementIndex: 1, status: 'SUCCESS', durationMs: 5, sqlSnippet: 'SELECT 1', resultInfo: '返回 1 行' },
        { statementIndex: 2, status: 'ERROR', durationMs: 3, sqlSnippet: 'SELECT * FROM orders', resultInfo: denied }
      ]
    })
    for (let i = 0; i < 5; i += 1) await new Promise((resolve) => setTimeout(resolve, 0))
    const cells = wrapper.findAll('.statement-result-info')
    expect(cells).toHaveLength(2)
    expect(cells[0].classes()).not.toContain('is-error')
    expect(cells[0].attributes('title')).toBe('返回 1 行')
    expect(cells[1].classes()).toContain('is-error')
    expect(cells[1].attributes('title')).toBeUndefined()
    expect(cells[1].text()).toBe(denied)
  })
})
