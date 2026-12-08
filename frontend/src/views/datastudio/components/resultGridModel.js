import { formatGridCellText, isNullValue } from './resultCopy'

export const RESULT_GRID_ROW_KEY = '__odwResultGridRowKey'

export const MIN_COLUMN_WIDTH = 120
const MAX_COLUMN_WIDTH = 360
const HEADER_PADDING_WIDTH = 48
const CELL_PADDING_WIDTH = 24
const AVERAGE_CHARACTER_WIDTH = 9
const WIDTH_SAMPLE_ROW_LIMIT = 50

const clampColumnWidth = (width) =>
  Math.max(MIN_COLUMN_WIDTH, Math.min(MAX_COLUMN_WIDTH, Math.round(width)))

const measureTextWidth = (value) => String(value ?? '').length * AVERAGE_CHARACTER_WIDTH

const estimateColumnWidth = (key, title, rows) => {
  let widest = measureTextWidth(title || key) + HEADER_PADDING_WIDTH
  if (Array.isArray(rows)) {
    const sample = rows.slice(0, WIDTH_SAMPLE_ROW_LIMIT)
    for (const row of sample) {
      if (!row || typeof row !== 'object') continue
      const raw = row[key]
      const display = isNullValue(raw) ? 'NULL' : formatGridCellText(raw)
      const cellWidth = measureTextWidth(display) + CELL_PADDING_WIDTH
      if (cellWidth > widest) widest = cellWidth
    }
  }
  return clampColumnWidth(widest)
}

export const buildResultGridColumns = (columns = [], rows = [], columnMeta = []) => {
  if (!Array.isArray(columns)) return []
  const metaMap = new Map()
  if (Array.isArray(columnMeta)) {
    for (const item of columnMeta) {
      if (item && item.key !== undefined && item.key !== null) {
        metaMap.set(String(item.key), item)
      }
    }
  }
  return columns.map((column, columnIndex) => {
    const key = String(column ?? '')
    const meta = metaMap.get(key)
    const label = String(meta?.label || key)
    const typeName = String(meta?.typeName || '')
    return {
      key,
      dataKey: key,
      title: label,
      label,
      typeName,
      columnIndex,
      width: estimateColumnWidth(key, label, rows),
      minWidth: MIN_COLUMN_WIDTH,
      resizable: true
    }
  })
}

// Stretch columns to fill the available width when the natural content widths
// leave empty space (e.g. only two short columns in a wide grid). Extra space
// is distributed proportionally so the table never leaves an awkward gap.
export const distributeColumnWidths = (columns = [], availableWidth = 0) => {
  if (!Array.isArray(columns) || !columns.length) return Array.isArray(columns) ? columns : []
  const total = columns.reduce((sum, column) => sum + (Number(column.width) || 0), 0)
  if (!(availableWidth > 0) || total <= 0 || total >= availableWidth) return columns
  const extra = availableWidth - total
  let allocated = 0
  return columns.map((column, index) => {
    const base = Number(column.width) || 0
    const add =
      index === columns.length - 1 ? extra - allocated : Math.floor((base / total) * extra)
    allocated += add
    return { ...column, width: base + add }
  })
}

const hasOwn = (value, key) => Object.prototype.hasOwnProperty.call(value, key)

export const buildResultGridRows = (rows = [], rowKeyPrefix = 'result') => {
  if (!Array.isArray(rows)) return []
  return rows.map((row, index) => {
    const source = row && typeof row === 'object' ? row : { value: row }
    const existingKey = hasOwn(source, RESULT_GRID_ROW_KEY) ? source[RESULT_GRID_ROW_KEY] : null
    return {
      ...source,
      [RESULT_GRID_ROW_KEY]: existingKey || `${rowKeyPrefix}::${index}`
    }
  })
}

export const ensureResultGridRows = (rows = [], rowKeyPrefix = 'result') => {
  if (!Array.isArray(rows)) return []
  const hasKeys = rows.every(
    (row) => row && typeof row === 'object' && hasOwn(row, RESULT_GRID_ROW_KEY)
  )
  return hasKeys ? rows : buildResultGridRows(rows, rowKeyPrefix)
}

export const buildTruncatedCellMap = (truncatedCells = []) => {
  const map = new Map()
  if (!Array.isArray(truncatedCells)) return map
  for (const item of truncatedCells) {
    if (!item || item.row === undefined || item.row === null || !item.key) continue
    const rowIndex = Number(item.row)
    if (!Number.isInteger(rowIndex) || rowIndex < 0) continue
    map.set(`${rowIndex}::${String(item.key)}`, Number(item.bytes) || 0)
  }
  return map
}

const clampIndex = (index, max) => Math.max(0, Math.min(max, Math.trunc(Number(index) || 0)))

export const normalizeSelectionRange = (selection, rowCount, colCount) => {
  if (!selection || !(rowCount > 0) || !(colCount > 0)) return null
  const maxRow = rowCount - 1
  const maxCol = colCount - 1
  const anchorRow = clampIndex(selection.anchorRow, maxRow)
  const anchorCol = clampIndex(selection.anchorCol, maxCol)
  const focusRow = clampIndex(selection.focusRow, maxRow)
  const focusCol = clampIndex(selection.focusCol, maxCol)
  const startRow = Math.min(anchorRow, focusRow)
  const endRow = Math.max(anchorRow, focusRow)
  const startCol = Math.min(anchorCol, focusCol)
  const endCol = Math.max(anchorCol, focusCol)
  return {
    startRow,
    endRow,
    startCol,
    endCol,
    rowCount: endRow - startRow + 1,
    colCount: endCol - startCol + 1,
    activeRow: focusRow,
    activeCol: focusCol,
    mode: selection.mode || 'cell'
  }
}

export const selectCellRange = (
  prevSelection,
  rowIndex,
  colIndex,
  { shiftKey = false, rowCount = 0, colCount = 0 } = {}
) => {
  if (!(rowCount > 0) || !(colCount > 0)) return null
  const r = clampIndex(rowIndex, rowCount - 1)
  const c = clampIndex(colIndex, colCount - 1)
  if (shiftKey && prevSelection) {
    return {
      anchorRow: clampIndex(prevSelection.anchorRow, rowCount - 1),
      anchorCol: clampIndex(prevSelection.anchorCol, colCount - 1),
      focusRow: r,
      focusCol: c,
      mode: 'cell'
    }
  }
  return {
    anchorRow: r,
    anchorCol: c,
    focusRow: r,
    focusCol: c,
    mode: 'cell'
  }
}

export const selectRowRange = (
  prevSelection,
  rowIndex,
  { shiftKey = false, rowCount = 0, colCount = 0 } = {}
) => {
  if (!(rowCount > 0) || !(colCount > 0)) return null
  const r = clampIndex(rowIndex, rowCount - 1)
  const anchorRow =
    shiftKey && prevSelection ? clampIndex(prevSelection.anchorRow, rowCount - 1) : r
  return {
    anchorRow,
    anchorCol: 0,
    focusRow: r,
    focusCol: colCount - 1,
    mode: 'row'
  }
}

export const selectColumnRange = (
  prevSelection,
  colIndex,
  { shiftKey = false, rowCount = 0, colCount = 0 } = {}
) => {
  if (!(rowCount > 0) || !(colCount > 0)) return null
  const c = clampIndex(colIndex, colCount - 1)
  const anchorCol =
    shiftKey && prevSelection ? clampIndex(prevSelection.anchorCol, colCount - 1) : c
  return {
    anchorRow: 0,
    anchorCol,
    focusRow: rowCount - 1,
    focusCol: c,
    mode: 'col'
  }
}

export const selectAllRange = (rowCount = 0, colCount = 0) => {
  if (!(rowCount > 0) || !(colCount > 0)) return null
  return {
    anchorRow: 0,
    anchorCol: 0,
    focusRow: rowCount - 1,
    focusCol: colCount - 1,
    mode: 'all'
  }
}

export const moveSelectionByKey = (
  prevSelection,
  key,
  { shiftKey = false, rowCount = 0, colCount = 0 } = {}
) => {
  if (!(rowCount > 0) || !(colCount > 0)) return null
  const baseRow = prevSelection ? clampIndex(prevSelection.focusRow, rowCount - 1) : 0
  const baseCol = prevSelection ? clampIndex(prevSelection.focusCol, colCount - 1) : 0
  let nextRow = baseRow
  let nextCol = baseCol
  if (key === 'ArrowUp') nextRow = Math.max(0, baseRow - 1)
  else if (key === 'ArrowDown') nextRow = Math.min(rowCount - 1, baseRow + 1)
  else if (key === 'ArrowLeft') nextCol = Math.max(0, baseCol - 1)
  else if (key === 'ArrowRight') nextCol = Math.min(colCount - 1, baseCol + 1)
  else return prevSelection
  return selectCellRange(prevSelection, nextRow, nextCol, { shiftKey, rowCount, colCount })
}

export const isCellInRange = (range, rowIndex, colIndex) => {
  if (!range) return false
  return (
    rowIndex >= range.startRow &&
    rowIndex <= range.endRow &&
    colIndex >= range.startCol &&
    colIndex <= range.endCol
  )
}

export const isRowInRange = (range, rowIndex) => {
  if (!range) return false
  return rowIndex >= range.startRow && rowIndex <= range.endRow
}

export const isColInRange = (range, colIndex) => {
  if (!range) return false
  return colIndex >= range.startCol && colIndex <= range.endCol
}

export const formatSelectionSummary = (range) => {
  if (!range || !(range.rowCount > 0) || !(range.colCount > 0)) return ''
  if (range.rowCount === 1 && range.colCount === 1) {
    return '已选 1 个单元格'
  }
  return `已选 ${range.rowCount} 行 × ${range.colCount} 列`
}
