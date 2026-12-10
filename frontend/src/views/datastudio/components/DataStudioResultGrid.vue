<template>
  <div
    ref="gridRef"
    class="result-grid"
    :class="{ 'is-dragging': isDragging }"
    tabindex="0"
    @keydown="handleKeydown"
    @mouseover="handleGridPointerOver"
    @mousemove="handleGridPointerOver"
  >
    <div v-if="!gridColumns.length || !gridRows.length" class="result-grid__empty">
      {{ emptyText }}
    </div>
    <el-auto-resizer v-else>
      <template #default="{ height, width }">
        <el-table-v2
          v-if="safeHeight(height) > 0 && safeWidth(width) > 0"
          ref="tableRef"
          :columns="resolveColumns(safeWidth(width))"
          :data="gridRows"
          :width="safeWidth(width)"
          :height="safeHeight(height)"
          :row-height="ROW_HEIGHT"
          :header-height="HEADER_HEIGHT"
          :row-key="RESULT_GRID_ROW_KEY"
          :scrollbar-always-on="true"
          :fixed="true"
          class="result-grid__table"
        />
      </template>
    </el-auto-resizer>

    <Teleport to="body">
      <div
        v-if="contextMenu.visible"
        class="result-grid__menu-backdrop"
        @mousedown="closeContextMenu"
        @contextmenu.prevent="closeContextMenu"
      />
      <div
        v-if="contextMenu.visible"
        ref="contextMenuRef"
        class="result-grid__context-menu"
        role="menu"
        tabindex="-1"
        :style="contextMenuStyle"
        @keydown.esc.stop.prevent="closeContextMenu"
        @contextmenu.prevent
      >
        <button
          type="button"
          class="result-grid__menu-item"
          role="menuitem"
          @click="handleMenuView('cell')"
        >
          <span>查看完整值</span>
          <span class="result-grid__menu-shortcut">Shift+Enter</span>
        </button>
        <button
          type="button"
          class="result-grid__menu-item"
          role="menuitem"
          @click="handleMenuView('row')"
        >
          <span>查看整行</span>
        </button>

        <div class="result-grid__menu-divider" role="separator" />

        <button
          type="button"
          class="result-grid__menu-item"
          role="menuitem"
          @click="handleMenuCopyTsv(false)"
        >
          <span>复制</span>
          <span class="result-grid__menu-shortcut">{{ copyShortcutLabel }}</span>
        </button>
        <button
          type="button"
          class="result-grid__menu-item"
          role="menuitem"
          @click="handleMenuCopyTsv(true)"
        >
          <span>复制（含表头）</span>
          <span class="result-grid__menu-shortcut">{{ copyWithHeaderShortcutLabel }}</span>
        </button>

        <div class="result-grid__menu-divider" role="separator" />

        <div
          class="result-grid__menu-sub-wrap"
          @mouseenter="submenuOpen = true"
          @mouseleave="submenuOpen = false"
        >
          <button
            type="button"
            class="result-grid__menu-item"
            :class="{ 'is-open': submenuOpen }"
            role="menuitem"
            aria-haspopup="menu"
            :aria-expanded="submenuOpen"
            @click="submenuOpen = !submenuOpen"
          >
            <span>复制为</span>
            <span class="result-grid__menu-arrow" aria-hidden="true">▸</span>
          </button>
          <div
            v-if="submenuOpen"
            class="result-grid__submenu"
            :class="{ 'is-left': contextMenu.flipSubmenu }"
            role="menu"
          >
            <button
              type="button"
              class="result-grid__menu-item"
              role="menuitem"
              @click="handleMenuCopyAs('insert')"
            >
              <span>SQL INSERT</span>
            </button>
            <button
              type="button"
              class="result-grid__menu-item"
              role="menuitem"
              @click="handleMenuCopyAs('in')"
            >
              <span>IN 列表</span>
              <span
                v-if="firstSelectedColumnLabel"
                class="result-grid__menu-hint"
                :title="firstSelectedColumnLabel"
              >{{ firstSelectedColumnLabel }}</span>
            </button>
            <button
              type="button"
              class="result-grid__menu-item"
              role="menuitem"
              @click="handleMenuCopyAs('csv')"
            >
              <span>CSV</span>
            </button>
            <button
              type="button"
              class="result-grid__menu-item"
              role="menuitem"
              @click="handleMenuCopyAs('json')"
            >
              <span>JSON</span>
            </button>
            <button
              type="button"
              class="result-grid__menu-item"
              role="menuitem"
              @click="handleMenuCopyAs('markdown')"
            >
              <span>Markdown 表格</span>
            </button>
          </div>
        </div>

        <div class="result-grid__menu-divider" role="separator" />

        <button
          type="button"
          class="result-grid__menu-item"
          role="menuitem"
          @click="handleMenuExport"
        >
          <span>导出…</span>
        </button>
      </div>
    </Teleport>
  </div>
</template>

<script setup>
import { computed, h, nextTick, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { copyText } from '@/utils/clipboard'
import { notifyError } from '@/utils/errorNotification'
import {
  formatCsv,
  formatGridCellText,
  formatInList,
  formatJson,
  formatMarkdown,
  formatRawValue,
  formatSqlInsert,
  formatTsv,
  isNullValue
} from './resultCopy'
import {
  MIN_COLUMN_WIDTH,
  RESULT_GRID_ROW_KEY,
  buildResultGridColumns,
  buildTruncatedCellMap,
  distributeColumnWidths,
  ensureResultGridRows,
  formatSelectionSummary,
  isCellInRange,
  isColInRange,
  isRowInRange,
  moveSelectionByKey,
  normalizeSelectionRange,
  selectAllRange,
  selectCellRange,
  selectColumnRange,
  selectRowRange
} from './resultGridModel'

const ROW_HEIGHT = 28
const HEADER_HEIGHT = 32
const MENU_ESTIMATED_WIDTH = 216
const MENU_ESTIMATED_HEIGHT = 240
const SUBMENU_ESTIMATED_WIDTH = 200

const props = defineProps({
  columns: {
    type: Array,
    default: () => []
  },
  columnMeta: {
    type: Array,
    default: () => []
  },
  rows: {
    type: Array,
    default: () => []
  },
  truncatedCells: {
    type: Array,
    default: () => []
  },
  sourceType: {
    type: String,
    default: ''
  },
  targetTable: {
    type: [Object, String],
    default: null
  },
  rowKeyPrefix: {
    type: String,
    default: 'result'
  },
  emptyText: {
    type: String,
    default: '暂无数据'
  }
})

const emit = defineEmits(['selection-change', 'open-viewer', 'open-export'])

const isMac =
  typeof navigator !== 'undefined' && /Mac|iPhone|iPad|iPod/i.test(navigator.platform || '')
const copyShortcutLabel = isMac ? '⌘C' : 'Ctrl+C'
const copyWithHeaderShortcutLabel = isMac ? '⇧⌘C' : 'Ctrl+Shift+C'

const gridRef = ref(null)
const contextMenuRef = ref(null)
const selection = ref(null)
const submenuOpen = ref(false)
const contextMenu = reactive({
  visible: false,
  x: 0,
  y: 0,
  flipSubmenu: false
})

const gridRows = computed(() => ensureResultGridRows(props.rows, props.rowKeyPrefix))
const gridColumns = computed(() =>
  buildResultGridColumns(props.columns, gridRows.value, props.columnMeta)
)
const truncatedCellMap = computed(() => buildTruncatedCellMap(props.truncatedCells))

const normalizedRange = computed(() =>
  normalizeSelectionRange(selection.value, gridRows.value.length, gridColumns.value.length)
)

const firstSelectedColumnLabel = computed(() => {
  const range = normalizedRange.value
  if (!range) return ''
  return gridColumns.value[range.startCol]?.label || ''
})

const contextMenuStyle = computed(() => ({
  left: `${contextMenu.x}px`,
  top: `${contextMenu.y}px`
}))

// Widths the user set by dragging a column border. Reset whenever the result
// set changes so a new query starts from content-based auto sizing again.
const widthOverrides = ref({})
watch(gridColumns, () => {
  widthOverrides.value = {}
})

const closeContextMenu = () => {
  contextMenu.visible = false
  submenuOpen.value = false
}

const buildCellPayload = (tab, rowIndex, colIndex) => {
  const row = gridRows.value[rowIndex]
  const col = gridColumns.value[colIndex]
  if (!row || !col) return null
  const truncatedBytes = truncatedCellMap.value.get(`${rowIndex}::${col.key}`) || 0
  return {
    tab,
    rowIndex,
    colIndex,
    columnKey: col.key,
    columnLabel: col.label,
    typeName: col.typeName,
    value: row[col.key],
    row,
    truncatedBytes
  }
}

const emitSelectionChange = () => {
  const range = normalizedRange.value
  if (!range) {
    emit('selection-change', {
      range: null,
      summary: '',
      selectedRowCount: 0,
      selectedColCount: 0,
      activeCell: null
    })
    return
  }
  emit('selection-change', {
    range,
    summary: formatSelectionSummary(range),
    selectedRowCount: range.rowCount,
    selectedColCount: range.colCount,
    activeCell: buildCellPayload('cell', range.activeRow, range.activeCol)
  })
}

watch(normalizedRange, () => {
  emitSelectionChange()
})

watch(
  [() => props.rows, () => props.columns],
  () => {
    stopDrag({ resetSuppressClick: true })
    selection.value = null
    closeContextMenu()
    emitSelectionChange()
  }
)

const focusGrid = () => {
  gridRef.value?.focus?.({ preventScroll: true })
}

const applySelection = (mode, rowIndex, colIndex, shiftKey) => {
  const opts = { shiftKey, rowCount: gridRows.value.length, colCount: gridColumns.value.length }
  const next =
    mode === 'row'
      ? selectRowRange(selection.value, rowIndex, opts)
      : mode === 'col'
        ? selectColumnRange(selection.value, colIndex, opts)
        : selectCellRange(selection.value, rowIndex, colIndex, opts)
  const prev = selection.value
  if (
    prev === next ||
    (prev &&
      next &&
      prev.anchorRow === next.anchorRow &&
      prev.anchorCol === next.anchorCol &&
      prev.focusRow === next.focusRow &&
      prev.focusCol === next.focusCol &&
      prev.mode === next.mode)
  ) {
    return
  }
  selection.value = next
}

const isDragging = ref(false)
let dragState = null
let suppressDragClick = false
let suppressDragClickTimer = null

const handleDragMouseUp = () => stopDrag()

const stopDrag = ({ resetSuppressClick = false } = {}) => {
  const active = dragState
  dragState = null
  isDragging.value = false
  if (typeof document !== 'undefined') document.removeEventListener('mouseup', handleDragMouseUp)
  if (suppressDragClickTimer !== null) {
    clearTimeout(suppressDragClickTimer)
    suppressDragClickTimer = null
  }
  suppressDragClick = false
  if (!resetSuppressClick && active && (active.moved || active.startedWithShift)) {
    suppressDragClick = true
    suppressDragClickTimer = setTimeout(() => {
      suppressDragClick = false
      suppressDragClickTimer = null
    }, 0)
  }
}

const beginSelectionDrag = (event, mode, rowIndex, colIndex) => {
  event.preventDefault()
  closeContextMenu()
  stopDrag({ resetSuppressClick: true })
  applySelection(mode, rowIndex, colIndex, event.shiftKey)
  dragState = { mode, lastRow: rowIndex, lastCol: colIndex, moved: false, startedWithShift: !!event.shiftKey }
  isDragging.value = true
  if (typeof document !== 'undefined') document.addEventListener('mouseup', handleDragMouseUp)
  focusGrid()
}

const extendDrag = (rowIndex, colIndex) => {
  if (!dragState) return
  const { mode } = dragState
  if (mode === 'cell') {
    if (rowIndex < 0 || colIndex < 0 || (dragState.lastRow === rowIndex && dragState.lastCol === colIndex)) return
    dragState.lastRow = rowIndex
    dragState.lastCol = colIndex
  } else if (mode === 'row') {
    if (rowIndex < 0 || dragState.lastRow === rowIndex) return
    dragState.lastRow = rowIndex
  } else if (mode === 'col') {
    if (colIndex < 0 || dragState.lastCol === colIndex) return
    dragState.lastCol = colIndex
  } else {
    return
  }
  dragState.moved = true
  applySelection(mode, rowIndex, colIndex, true)
}

const readIndex = (el, attr) => {
  const raw = el?.getAttribute?.(attr)
  return raw !== null && raw !== undefined && raw !== '' && /^\d+$/.test(raw) ? Number(raw) : -1
}

const handleGridPointerOver = (event) => {
  if (!dragState || typeof event.target?.closest !== 'function') return
  if (dragState.mode === 'cell') {
    const cell = event.target.closest('.result-grid__cell[data-row-index][data-col-index]')
    extendDrag(readIndex(cell, 'data-row-index'), readIndex(cell, 'data-col-index'))
  } else if (dragState.mode === 'row') {
    extendDrag(readIndex(event.target.closest('[data-row-index]'), 'data-row-index'), -1)
  } else if (dragState.mode === 'col') {
    extendDrag(-1, readIndex(event.target.closest('[data-col-index]'), 'data-col-index'))
  }
}

let activeResizeCleanup = null
let suppressHeaderClick = false
let suppressHeaderTimer = null

const clearResizeState = () => {
  if (activeResizeCleanup) {
    activeResizeCleanup()
    activeResizeCleanup = null
  }
  if (suppressHeaderTimer !== null) {
    clearTimeout(suppressHeaderTimer)
    suppressHeaderTimer = null
  }
  suppressHeaderClick = false
}

onBeforeUnmount(() => {
  stopDrag({ resetSuppressClick: true })
  clearResizeState()
})

// el-table-v2 has no built-in column resizing, so render a drag handle in the
// header cell and update the column width live while the pointer moves.
const startColumnResize = (event, column) => {
  event.preventDefault()
  event.stopPropagation()
  stopDrag({ resetSuppressClick: true })
  clearResizeState()
  suppressHeaderClick = true
  const startX = event.clientX
  const startWidth = Number(column.width) || MIN_COLUMN_WIDTH
  const onMove = (moveEvent) => {
    const nextWidth = Math.max(
      MIN_COLUMN_WIDTH,
      Math.round(startWidth + (moveEvent.clientX - startX))
    )
    widthOverrides.value = { ...widthOverrides.value, [column.key]: nextWidth }
  }
  const cleanup = () => {
    document.removeEventListener('mousemove', onMove)
    document.removeEventListener('mouseup', onUp)
    document.body.classList.remove('result-grid--resizing')
  }
  const onUp = () => {
    cleanup()
    activeResizeCleanup = null
    suppressHeaderTimer = setTimeout(() => {
      suppressHeaderClick = false
      suppressHeaderTimer = null
    }, 0)
  }
  activeResizeCleanup = cleanup
  document.addEventListener('mousemove', onMove)
  document.addEventListener('mouseup', onUp)
  document.body.classList.add('result-grid--resizing')
}

const getSelectedSlice = () => {
  const range = normalizedRange.value
  if (!range) return null
  const selectedColumns = gridColumns.value.slice(range.startCol, range.endCol + 1)
  const selectedRows = gridRows.value.slice(range.startRow, range.endRow + 1)
  return { range, selectedColumns, selectedRows }
}

// 被后端截断（>64 KiB）的值只有前 64 KiB，复制时必须让用户知道。
const countTruncatedInSlice = (slice) => {
  if (!slice || !truncatedCellMap.value.size) return 0
  let count = 0
  for (let r = slice.range.startRow; r <= slice.range.endRow; r += 1) {
    for (const col of slice.selectedColumns) {
      if (truncatedCellMap.value.get(`${r}::${col.key}`)) count += 1
    }
  }
  return count
}

const notifyCopied = (truncatedCount) => {
  if (truncatedCount > 0) {
    ElMessage.warning(`已复制，其中 ${truncatedCount} 个值超过 64 KB 已截断，要完整值请导出`)
  } else {
    ElMessage.success('已复制')
  }
}

const runCopyResult = async (result, truncatedCount = 0) => {
  if (!result) return
  if (!result.ok) {
    ElMessage.warning(result.message || '无法复制所选内容')
    return
  }
  try {
    await copyText(result.text)
    notifyCopied(truncatedCount)
  } catch (error) {
    notifyError(error, { message: '复制失败，请检查剪贴板权限' })
  }
}

const copySingleCell = async (rowIndex, colIndex) => {
  const row = gridRows.value[rowIndex]
  const col = gridColumns.value[colIndex]
  if (!row || !col) return
  try {
    await copyText(formatRawValue(row[col.key]))
    notifyCopied(truncatedCellMap.value.get(`${rowIndex}::${col.key}`) ? 1 : 0)
  } catch (error) {
    notifyError(error, { message: '复制失败，请检查剪贴板权限' })
  }
}

const copySelectionAsTsv = async (includeHeader) => {
  const slice = getSelectedSlice()
  if (!slice) return
  const result = formatTsv(slice.selectedColumns, slice.selectedRows, { includeHeader })
  await runCopyResult(result, countTruncatedInSlice(slice))
}

const copySelectionAs = async (format) => {
  const slice = getSelectedSlice()
  if (!slice) return
  let result = null
  if (format === 'insert') {
    result = formatSqlInsert(slice.selectedColumns, slice.selectedRows, {
      sourceType: props.sourceType,
      targetTable: props.targetTable
    })
  } else if (format === 'in') {
    result = formatInList(slice.selectedColumns, slice.selectedRows, {
      sourceType: props.sourceType
    })
  } else if (format === 'csv') {
    result = formatCsv(slice.selectedColumns, slice.selectedRows, { includeHeader: true })
  } else if (format === 'json') {
    result = formatJson(slice.selectedColumns, slice.selectedRows)
  } else if (format === 'markdown') {
    result = formatMarkdown(slice.selectedColumns, slice.selectedRows)
  }
  await runCopyResult(result, countTruncatedInSlice(slice))
}

const emitOpenViewer = (tab, rowIndex, colIndex) => {
  const payload = buildCellPayload(tab, rowIndex, colIndex)
  if (payload) {
    emit('open-viewer', payload)
  }
}

const openContextMenuAt = (event) => {
  event.preventDefault()
  event.stopPropagation()
  const viewportW = typeof window !== 'undefined' ? window.innerWidth : 1280
  const viewportH = typeof window !== 'undefined' ? window.innerHeight : 720
  const rawX = Number(event.clientX) || 0
  const rawY = Number(event.clientY) || 0
  const clampedX = Math.max(8, Math.min(rawX, Math.max(8, viewportW - MENU_ESTIMATED_WIDTH - 8)))
  const clampedY = Math.max(8, Math.min(rawY, Math.max(8, viewportH - MENU_ESTIMATED_HEIGHT - 8)))
  contextMenu.x = clampedX
  contextMenu.y = clampedY
  contextMenu.flipSubmenu = clampedX + MENU_ESTIMATED_WIDTH + SUBMENU_ESTIMATED_WIDTH > viewportW - 8
  contextMenu.visible = true
  submenuOpen.value = false
}

const handleCellMouseDown = (event, rowIndex, colIndex) => {
  if (event.button !== 0 || event.target?.closest?.('.result-grid__cell-action')) return
  beginSelectionDrag(event, 'cell', rowIndex, colIndex)
}

const handleCellClick = (event, rowIndex, colIndex) => {
  if (event.button !== 0 || suppressDragClick) return
  closeContextMenu()
  applySelection('cell', rowIndex, colIndex, event.shiftKey)
  focusGrid()
}

const handleCellDblClick = (rowIndex, colIndex) => {
  closeContextMenu()
  applySelection('cell', rowIndex, colIndex, false)
  emitOpenViewer('cell', rowIndex, colIndex)
}

const handleCellContextMenu = (event, rowIndex, colIndex) => {
  if (!isCellInRange(normalizedRange.value, rowIndex, colIndex)) {
    selection.value = selectCellRange(null, rowIndex, colIndex, {
      shiftKey: false,
      rowCount: gridRows.value.length,
      colCount: gridColumns.value.length
    })
  }
  focusGrid()
  openContextMenuAt(event)
}

const handleRowIndexMouseDown = (event, rowIndex) => {
  if (event.button !== 0) return
  beginSelectionDrag(event, 'row', rowIndex, -1)
}

const handleRowIndexClick = (event, rowIndex) => {
  if (event.button !== 0 || suppressDragClick) return
  closeContextMenu()
  applySelection('row', rowIndex, -1, event.shiftKey)
  focusGrid()
}

const handleRowIndexContextMenu = (event, rowIndex) => {
  const range = normalizedRange.value
  const colCount = gridColumns.value.length
  const coversFullRow =
    range &&
    range.startCol === 0 &&
    range.endCol === colCount - 1 &&
    rowIndex >= range.startRow &&
    rowIndex <= range.endRow
  if (!coversFullRow) {
    selection.value = selectRowRange(null, rowIndex, {
      shiftKey: false,
      rowCount: gridRows.value.length,
      colCount
    })
  }
  focusGrid()
  openContextMenuAt(event)
}

const handleHeaderMouseDown = (event, colIndex) => {
  if (event.button !== 0 || suppressHeaderClick || activeResizeCleanup) return
  if (event.target?.closest?.('.result-grid__resizer')) return
  beginSelectionDrag(event, 'col', -1, colIndex)
}

const handleHeaderClick = (event, colIndex) => {
  if (event.button !== 0 || suppressHeaderClick || suppressDragClick) return
  closeContextMenu()
  applySelection('col', -1, colIndex, event.shiftKey)
  focusGrid()
}

const handleHeaderContextMenu = (event, colIndex) => {
  const range = normalizedRange.value
  const rowCount = gridRows.value.length
  const coversFullCol =
    range &&
    range.startRow === 0 &&
    range.endRow === rowCount - 1 &&
    colIndex >= range.startCol &&
    colIndex <= range.endCol
  if (!coversFullCol) {
    selection.value = selectColumnRange(null, colIndex, {
      shiftKey: false,
      rowCount,
      colCount: gridColumns.value.length
    })
  }
  focusGrid()
  openContextMenuAt(event)
}

const handleSelectAllClick = () => {
  closeContextMenu()
  selection.value = selectAllRange(gridRows.value.length, gridColumns.value.length)
  focusGrid()
}

const handleMenuView = (tab) => {
  const range = normalizedRange.value
  closeContextMenu()
  if (!range) return
  emitOpenViewer(tab, range.activeRow, range.activeCol)
}

const handleMenuCopyTsv = async (includeHeader) => {
  closeContextMenu()
  await copySelectionAsTsv(includeHeader)
}

const handleMenuCopyAs = async (format) => {
  closeContextMenu()
  await copySelectionAs(format)
}

const handleMenuExport = () => {
  const slice = getSelectedSlice()
  closeContextMenu()
  emit('open-export', slice || { range: null, selectedColumns: [], selectedRows: [] })
}

const handleKeydown = (event) => {
  if (!gridRows.value.length || !gridColumns.value.length) return
  if (event.key === 'Escape') {
    if (contextMenu.visible) {
      event.preventDefault()
      event.stopPropagation()
      closeContextMenu()
    }
    return
  }

  const keyLower = String(event.key || '').toLowerCase()
  const isMod = event.ctrlKey || event.metaKey

  if (isMod && !event.altKey && keyLower === 'c') {
    if (!normalizedRange.value) return
    event.preventDefault()
    void copySelectionAsTsv(!!event.shiftKey)
    return
  }

  if (isMod && !event.altKey && !event.shiftKey && keyLower === 'a') {
    event.preventDefault()
    selection.value = selectAllRange(gridRows.value.length, gridColumns.value.length)
    return
  }

  if (event.key === 'Enter' && event.shiftKey && !isMod && !event.altKey) {
    const range = normalizedRange.value
    if (!range) return
    event.preventDefault()
    closeContextMenu()
    emitOpenViewer('cell', range.activeRow, range.activeCol)
    return
  }

  if (
    !isMod &&
    !event.altKey &&
    (event.key === 'ArrowUp' ||
      event.key === 'ArrowDown' ||
      event.key === 'ArrowLeft' ||
      event.key === 'ArrowRight')
  ) {
    event.preventDefault()
    closeContextMenu()
    selection.value = moveSelectionByKey(selection.value, event.key, {
      shiftKey: event.shiftKey,
      rowCount: gridRows.value.length,
      colCount: gridColumns.value.length
    })
    scrollActiveCellIntoView()
  }
}

const tableRef = ref(null)

// 键盘移动选区后，让虚拟表格滚动到活动单元格，避免选区跑到视口外。
const scrollActiveCellIntoView = () => {
  const range = normalizedRange.value
  const table = tableRef.value
  if (!range || !table) return
  nextTick(() => {
    table.scrollToRow?.(range.activeRow, 'auto')
    const col = gridColumns.value[range.activeCol]
    if (col && typeof table.scrollToColumn === 'function') table.scrollToColumn(col.key, 'auto')
  })
}

const formatTruncatedTitle = (bytes) => {
  if (!bytes) return '内容超过 64 KB 已截断'
  const kb = (bytes / 1024).toFixed(1)
  return `内容超过 64 KB 已截断（原始约 ${kb} KB）`
}

const renderHeaderCell = ({ column }) => {
  const colIndex = column.columnIndex
  const range = normalizedRange.value
  const colSelected = isColInRange(range, colIndex)
  return h(
    'div',
    {
      class: ['result-grid__header', { 'is-selected': colSelected }],
      'data-col-index': colIndex,
      onMousedown: (event) => handleHeaderMouseDown(event, colIndex),
      onMouseenter: () => extendDrag(-1, colIndex),
      onClick: (event) => handleHeaderClick(event, colIndex),
      onContextmenu: (event) => handleHeaderContextMenu(event, colIndex)
    },
    [
      h('span', { class: 'result-grid__header-title', title: column.title }, column.title),
      h('span', {
        class: 'result-grid__resizer',
        onMousedown: (event) => startColumnResize(event, column),
        onClick: (event) => event.stopPropagation()
      })
    ]
  )
}

const renderCopyIcon = () =>
  h(
    'svg',
    {
      class: 'result-grid__action-icon',
      viewBox: '0 0 16 16',
      fill: 'none',
      stroke: 'currentColor',
      'stroke-width': '1.4',
      'stroke-linecap': 'round',
      'stroke-linejoin': 'round',
      'aria-hidden': 'true'
    },
    [
      h('rect', { x: '5.5', y: '5.5', width: '8', height: '8', rx: '1.2' }),
      h('path', { d: 'M10.5 5.5V3.7A1.2 1.2 0 0 0 9.3 2.5H3.7A1.2 1.2 0 0 0 2.5 3.7v5.6a1.2 1.2 0 0 0 1.2 1.2h1.8' })
    ]
  )

const renderExpandIcon = () =>
  h(
    'svg',
    {
      class: 'result-grid__action-icon',
      viewBox: '0 0 16 16',
      fill: 'none',
      stroke: 'currentColor',
      'stroke-width': '1.4',
      'stroke-linecap': 'round',
      'stroke-linejoin': 'round',
      'aria-hidden': 'true'
    },
    [
      h('path', { d: 'M9.5 2.5h4v4' }),
      h('path', { d: 'M13.5 2.5L8.75 7.25' }),
      h('path', { d: 'M6.5 13.5h-4v-4' }),
      h('path', { d: 'M2.5 13.5l4.75-4.75' })
    ]
  )

const renderCell = ({ cellData, column, rowIndex }) => {
  const colIndex = column.columnIndex
  const range = normalizedRange.value
  const selected = isCellInRange(range, rowIndex, colIndex)
  const active = !!range && range.activeRow === rowIndex && range.activeCol === colIndex
  const isNull = isNullValue(cellData)
  const displayText = isNull ? '' : formatGridCellText(cellData)
  const truncatedBytes = truncatedCellMap.value.get(`${rowIndex}::${column.key}`) || 0

  const children = [
    isNull
      ? h('span', { class: 'result-grid__null' }, 'NULL')
      : h('span', { class: 'result-grid__cell-text' }, displayText)
  ]

  if (truncatedBytes > 0) {
    children.push(
      h(
        'span',
        {
          class: 'result-grid__truncated-tag',
          title: formatTruncatedTitle(truncatedBytes)
        },
        '截断'
      )
    )
  }

  children.push(
    h(
      'div',
      {
        class: 'result-grid__cell-actions'
      },
      [
        h(
          'button',
          {
            type: 'button',
            class: 'result-grid__cell-action',
            title: '复制',
            'aria-label': '复制',
            onMousedown: (event) => event.stopPropagation(),
            onDblclick: (event) => event.stopPropagation(),
            onContextmenu: (event) => event.stopPropagation(),
            onClick: (event) => {
              event.stopPropagation()
              copySingleCell(rowIndex, colIndex)
            }
          },
          [renderCopyIcon()]
        ),
        h(
          'button',
          {
            type: 'button',
            class: 'result-grid__cell-action',
            title: '展开',
            'aria-label': '展开',
            onMousedown: (event) => event.stopPropagation(),
            onDblclick: (event) => event.stopPropagation(),
            onContextmenu: (event) => event.stopPropagation(),
            onClick: (event) => {
              event.stopPropagation()
              if (!isCellInRange(normalizedRange.value, rowIndex, colIndex)) {
                selection.value = selectCellRange(null, rowIndex, colIndex, {
                  shiftKey: false,
                  rowCount: gridRows.value.length,
                  colCount: gridColumns.value.length
                })
              }
              emitOpenViewer('cell', rowIndex, colIndex)
            }
          },
          [renderExpandIcon()]
        )
      ]
    )
  )

  return h(
    'div',
    {
      class: [
        'result-grid__cell',
        {
          'is-selected': selected,
          'is-active': active
        }
      ],
      'data-row-index': rowIndex,
      'data-col-index': colIndex,
      onMousedown: (event) => handleCellMouseDown(event, rowIndex, colIndex),
      onMouseenter: () => extendDrag(rowIndex, colIndex),
      onClick: (event) => handleCellClick(event, rowIndex, colIndex),
      onDblclick: () => handleCellDblClick(rowIndex, colIndex),
      onContextmenu: (event) => handleCellContextMenu(event, rowIndex, colIndex)
    },
    children
  )
}

const renderCornerHeader = () =>
  h(
    'div',
    {
      class: 'result-grid__row-index result-grid__corner',
      title: '全选',
      onClick: handleSelectAllClick
    },
    '#'
  )

const renderRowIndexCell = ({ rowIndex }) => {
  const rowSelected = isRowInRange(normalizedRange.value, rowIndex)
  return h(
    'div',
    {
      class: ['result-grid__row-index', { 'is-selected': rowSelected }],
      'data-row-index': rowIndex,
      onMousedown: (event) => handleRowIndexMouseDown(event, rowIndex),
      onMouseenter: () => extendDrag(rowIndex, -1),
      onClick: (event) => handleRowIndexClick(event, rowIndex),
      onContextmenu: (event) => handleRowIndexContextMenu(event, rowIndex)
    },
    rowIndex + 1
  )
}

const dataGetter = ({ rowData, column }) => (rowData ? rowData[column.key] : undefined)

const resolveColumns = (availableWidth) => {
  const columns = gridColumns.value.map((column) => ({
    ...column,
    width: widthOverrides.value[column.key] ?? column.width,
    dataGetter,
    headerCellRenderer: renderHeaderCell,
    cellRenderer: renderCell
  }))
  // Respect manual sizing once the user has dragged a border; otherwise stretch
  // columns to fill the grid so a couple of short columns are not left narrow.
  const indexColumn = {
    key: '__odw_row_number__',
    title: '#',
    width: 44,
    minWidth: 44,
    maxWidth: 44,
    fixed: true,
    headerCellRenderer: renderCornerHeader,
    cellRenderer: renderRowIndexCell
  }
  const sizedColumns = Object.keys(widthOverrides.value).length
    ? columns
    : distributeColumnWidths(columns, Math.max(0, availableWidth - 44))
  return [indexColumn, ...sizedColumns]
}

const safeWidth = (value) => Math.max(0, Math.floor(Number(value) || 0))
const safeHeight = (value) => Math.max(0, Math.floor(Number(value) || 0))

defineExpose({
  doLayout: () => {},
  getSelectionRange: () => normalizedRange.value,
  clearSelection: () => {
    stopDrag({ resetSuppressClick: true })
    selection.value = null
    closeContextMenu()
  }
})
</script>

<style scoped>
.result-grid {
  width: 100%;
  height: 100%;
  min-height: 0;
  background: #fff;
  outline: none;
}

.result-grid__table {
  font-size: var(--studio-font-reading);
}

.result-grid__empty {
  height: 100%;
  min-height: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #94a3b8;
  font-size: 13px;
}

.result-grid :deep(.el-table-v2__header-cell) {
  padding: 0;
  background: #f5f7fa;
  border-right: 1px solid #e5e9ef;
  color: #526174;
  font-size: var(--studio-font-ui);
}

.result-grid :deep(.el-table-v2__row-cell) {
  padding: 0;
  border-right: 1px solid #eef1f5;
  font-size: var(--studio-font-ui);
}

.result-grid :deep(.el-table-v2__row) {
  border-bottom: 1px solid #eef1f5;
}

.result-grid :deep(.result-grid__header) {
  position: relative;
  display: flex;
  align-items: center;
  width: 100%;
  height: 100%;
  padding: 0 8px;
  box-sizing: border-box;
  font-weight: 600;
  cursor: pointer;
  user-select: none;
}

.result-grid :deep(.result-grid__header.is-selected) {
  background: #e8f1fb;
  color: #2f5b8f;
}

.result-grid :deep(.result-grid__header-title) {
  flex: 1 1 auto;
  min-width: 0;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.result-grid :deep(.result-grid__resizer) {
  position: absolute;
  top: 0;
  right: 0;
  width: 6px;
  height: 100%;
  cursor: col-resize;
  user-select: none;
}

.result-grid :deep(.result-grid__resizer:hover),
.result-grid :deep(.result-grid__resizer:active) {
  background: var(--el-color-primary, #409eff);
  opacity: 0.5;
}

/* el-table-v2 draws its own thin overlay scrollbars; make them easier to
   notice and grab, especially the horizontal one under wide result sets. */
.result-grid :deep(.el-vl__horizontal) {
  height: 10px !important;
  bottom: 0 !important;
}

.result-grid :deep(.el-virtual-scrollbar .el-scrollbar__thumb) {
  opacity: 0.45;
}

.result-grid :deep(.el-virtual-scrollbar .el-scrollbar__thumb:hover) {
  opacity: 0.75;
}

.result-grid :deep(.result-grid__cell) {
  position: relative;
  display: flex;
  align-items: center;
  gap: 4px;
  width: 100%;
  height: 100%;
  padding: 0 8px;
  box-sizing: border-box;
  user-select: none;
  cursor: cell;
}

.result-grid :deep(.result-grid__cell.is-selected) {
  background: #edf4fc;
}

.result-grid :deep(.result-grid__cell.is-active) {
  box-shadow: inset 0 0 0 1.5px #3f6fa7;
}

.result-grid :deep(.result-grid__cell-text) {
  flex: 1 1 auto;
  min-width: 0;
  color: #334155;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.result-grid :deep(.result-grid__null) {
  flex: 1 1 auto;
  min-width: 0;
  color: #94a3b8;
  font-style: italic;
  user-select: none;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.result-grid :deep(.result-grid__truncated-tag) {
  flex: 0 0 auto;
  padding: 0 4px;
  border-radius: 3px;
  background: #fef3c7;
  color: #b45309;
  font-size: 10px;
  line-height: 16px;
}

.result-grid :deep(.result-grid__cell-actions) {
  position: absolute;
  right: 2px;
  top: 50%;
  transform: translateY(-50%);
  display: none;
  align-items: center;
  gap: 2px;
  padding-left: 6px;
  pointer-events: none;
  background: linear-gradient(90deg, rgba(255, 255, 255, 0) 0%, #fff 24%);
}

.result-grid :deep(.result-grid__cell.is-selected .result-grid__cell-actions) {
  background: linear-gradient(90deg, rgba(237, 244, 252, 0) 0%, #edf4fc 24%);
}

.result-grid :deep(.result-grid__cell:hover .result-grid__cell-actions) {
  display: inline-flex;
}

.result-grid.is-dragging :deep(.result-grid__cell-actions) {
  display: none;
}

.result-grid :deep(.result-grid__cell-action) {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  padding: 0;
  border: 1px solid #d7dee7;
  border-radius: 3px;
  background: #fff;
  color: #475569;
  cursor: pointer;
  pointer-events: auto;
}

.result-grid :deep(.result-grid__action-icon) {
  width: 11px;
  height: 11px;
  display: block;
}

.result-grid :deep(.result-grid__cell-action:hover) {
  border-color: #3f6fa7;
  color: #3f6fa7;
  background: #f5f9ff;
}

.result-grid :deep(.result-grid__row-index) {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 100%;
  color: #94a3b8;
  font-size: var(--studio-font-detail);
  cursor: pointer;
  user-select: none;
}

.result-grid :deep(.result-grid__row-index.is-selected) {
  background: #e8f1fb;
  color: #2f5b8f;
  font-weight: 500;
}

.result-grid :deep(.result-grid__corner:hover) {
  background: #eaeff5;
  color: #475569;
}
</style>

<style>
/* Applied to document.body while a column border is being dragged. */
body.result-grid--resizing,
body.result-grid--resizing * {
  cursor: col-resize !important;
  user-select: none !important;
}

.result-grid__menu-backdrop {
  position: fixed;
  inset: 0;
  z-index: 2999;
}

.result-grid__context-menu,
.result-grid__submenu {
  min-width: 196px;
  padding: 4px 0;
  background: #fff;
  border: 1px solid #dce2e9;
  border-radius: 6px;
  box-shadow: 0 6px 18px rgba(15, 23, 42, 0.12);
  font-size: 12px;
  color: #334155;
  user-select: none;
}

.result-grid__context-menu {
  position: fixed;
  z-index: 3000;
  outline: none;
}

.result-grid__menu-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  width: 100%;
  padding: 6px 12px;
  border: 0;
  background: transparent;
  color: inherit;
  font-size: inherit;
  text-align: left;
  cursor: pointer;
}

.result-grid__menu-item:hover,
.result-grid__menu-item.is-open {
  background: #edf4fc;
  color: #2f5b8f;
}

.result-grid__menu-shortcut,
.result-grid__menu-hint {
  color: #94a3b8;
  font-size: 11px;
  max-width: 96px;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.result-grid__menu-arrow {
  color: #94a3b8;
  font-size: 11px;
}

.result-grid__menu-divider {
  height: 1px;
  margin: 4px 0;
  background: #eef1f5;
}

.result-grid__menu-sub-wrap {
  position: relative;
}

.result-grid__submenu {
  position: absolute;
  top: -5px;
  left: calc(100% - 2px);
  z-index: 3001;
}

.result-grid__submenu.is-left {
  left: auto;
  right: calc(100% - 2px);
}
</style>
