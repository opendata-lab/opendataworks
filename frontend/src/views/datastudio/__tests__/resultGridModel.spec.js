import { describe, expect, it } from 'vitest'
import {
  RESULT_GRID_ROW_KEY,
  buildResultGridColumns,
  buildResultGridRows,
  buildTruncatedCellMap,
  distributeColumnWidths,
  formatSelectionSummary,
  isCellInRange,
  moveSelectionByKey,
  normalizeSelectionRange,
  selectAllRange,
  selectCellRange,
  selectColumnRange,
  selectRowRange
} from '../components/resultGridModel'
import { buildCsvContent } from '../csvExport'

describe('resultGridModel', () => {
  it('builds no virtual table columns when the result set has no fields', () => {
    expect(buildResultGridColumns([])).toEqual([])
  })

  it('builds bounded virtual columns for normal and long field names', () => {
    const columns = buildResultGridColumns([
      'id',
      'customer_name',
      'this_is_a_very_long_column_name_that_should_not_expand_the_grid_forever'
    ])

    expect(columns).toHaveLength(3)
    expect(columns[0]).toMatchObject({
      key: 'id',
      dataKey: 'id',
      title: 'id',
      width: 120
    })
    expect(columns[1].width).toBeGreaterThan(120)
    expect(columns[2].width).toBe(360)
  })

  it('marks every column resizable so widths can be dragged', () => {
    const columns = buildResultGridColumns(['id', 'name'])

    expect(columns.every((column) => column.resizable === true)).toBe(true)
    expect(columns.every((column) => column.minWidth === 120)).toBe(true)
  })

  it('widens columns to fit cell content, not just the header', () => {
    const rows = [{ id: 1, note: 'short' }, { id: 2, note: 'x'.repeat(40) }]
    const [, noteColumn] = buildResultGridColumns(['id', 'note'], rows)

    expect(noteColumn.width).toBeGreaterThan(120)
  })

  it('stretches columns to fill the available width when space is left over', () => {
    const columns = buildResultGridColumns(['a', 'b'])
    const stretched = distributeColumnWidths(columns, 1000)

    const total = stretched.reduce((sum, column) => sum + column.width, 0)
    expect(total).toBe(1000)
    expect(stretched[0].width).toBeGreaterThan(120)
  })

  it('keeps column widths untouched when they already exceed the available width', () => {
    const columns = buildResultGridColumns(['a', 'b'])
    const result = distributeColumnWidths(columns, 100)

    expect(result).toBe(columns)
  })

  it('adds stable row keys even when rows contain duplicate values and nulls', () => {
    const rows = buildResultGridRows(
      [
        { id: 1, name: 'same', memo: null },
        { id: 1, name: 'same', memo: null },
        { id: null, name: '', memo: undefined }
      ],
      'tab-a::0'
    )

    expect(rows.map((row) => row[RESULT_GRID_ROW_KEY])).toEqual([
      'tab-a::0::0',
      'tab-a::0::1',
      'tab-a::0::2'
    ])
    expect(rows[0].name).toBe('same')
    expect(rows[2].memo).toBeUndefined()
  })

  it('keeps the internal row key out of CSV exports', () => {
    const rows = buildResultGridRows([{ id: 1, name: 'Alice' }], 'tab-a::0')
    const csv = buildCsvContent(['id', 'name'], rows)

    expect(csv).toBe('\uFEFFid,name\r\n1,Alice\r\n')
    expect(csv).not.toContain(RESULT_GRID_ROW_KEY)
  })

  it('uses columnMeta labels and typeNames with fallback to column keys', () => {
    const cols = buildResultGridColumns(
      ['id', 'id_2', 'extra'],
      [{ id: 1, id_2: 2, extra: { k: 'v' } }],
      [
        { key: 'id', label: 'id', typeName: 'BIGINT' },
        { key: 'id_2', label: 'id', typeName: 'BIGINT' }
      ]
    )

    expect(cols.map((c) => ({ key: c.key, title: c.title, typeName: c.typeName, columnIndex: c.columnIndex }))).toEqual([
      { key: 'id', title: 'id', typeName: 'BIGINT', columnIndex: 0 },
      { key: 'id_2', title: 'id', typeName: 'BIGINT', columnIndex: 1 },
      { key: 'extra', title: 'extra', typeName: '', columnIndex: 2 }
    ])
  })

  it('computes cell, shift-rectangle, row, column, and keyboard selection ranges', () => {
    const c1 = selectCellRange(null, 1, 2, { rowCount: 5, colCount: 4 })
    const r1 = normalizeSelectionRange(c1, 5, 4)
    expect(r1).toMatchObject({ startRow: 1, endRow: 1, startCol: 2, endCol: 2, rowCount: 1, colCount: 1 })
    expect(formatSelectionSummary(r1)).toBe('已选 1 个单元格')

    // Shift-click to (3, 0) expands into rectangle 1..3 × 0..2
    const c2 = selectCellRange(c1, 3, 0, { shiftKey: true, rowCount: 5, colCount: 4 })
    const r2 = normalizeSelectionRange(c2, 5, 4)
    expect(r2).toMatchObject({ startRow: 1, endRow: 3, startCol: 0, endCol: 2, rowCount: 3, colCount: 3 })
    expect(isCellInRange(r2, 2, 1)).toBe(true)
    expect(isCellInRange(r2, 0, 1)).toBe(false)
    expect(formatSelectionSummary(r2)).toBe('已选 3 行 × 3 列')

    // Row select + shift extend
    const row1 = selectRowRange(null, 2, { rowCount: 5, colCount: 4 })
    const row2 = selectRowRange(row1, 0, { shiftKey: true, rowCount: 5, colCount: 4 })
    expect(normalizeSelectionRange(row2, 5, 4)).toMatchObject({
      startRow: 0,
      endRow: 2,
      startCol: 0,
      endCol: 3,
      rowCount: 3,
      colCount: 4
    })

    // Column select + shift extend
    const col1 = selectColumnRange(null, 1, { rowCount: 5, colCount: 4 })
    const col2 = selectColumnRange(col1, 3, { shiftKey: true, rowCount: 5, colCount: 4 })
    expect(normalizeSelectionRange(col2, 5, 4)).toMatchObject({
      startRow: 0,
      endRow: 4,
      startCol: 1,
      endCol: 3,
      rowCount: 5,
      colCount: 3
    })

    // Select all & keyboard move
    expect(normalizeSelectionRange(selectAllRange(5, 4), 5, 4)).toMatchObject({
      rowCount: 5,
      colCount: 4
    })
    const moved = moveSelectionByKey(c1, 'ArrowDown', { shiftKey: true, rowCount: 5, colCount: 4 })
    expect(normalizeSelectionRange(moved, 5, 4)).toMatchObject({
      startRow: 1,
      endRow: 2,
      startCol: 2,
      endCol: 2
    })
  })

  it('builds O(1) lookup map for truncated cells', () => {
    const map = buildTruncatedCellMap([
      { row: 0, key: 'payload', bytes: 70000 },
      { row: -1, key: 'invalid', bytes: 100 }
    ])
    expect(map.get('0::payload')).toBe(70000)
    expect(map.size).toBe(1)
  })
})
