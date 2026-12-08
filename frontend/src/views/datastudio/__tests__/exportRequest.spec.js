import { describe, expect, it } from 'vitest'
import {
  EXPORT_RANGE_RERUN,
  EXPORT_RANGE_RETURNED,
  EXPORT_RANGE_SELECTED,
  buildExportRequest,
  countTruncatedInScope,
  parseContentDispositionFileName,
  readBlobErrorMessage,
  readExportResponseMeta,
  resolveResultColumns,
  resolveStatementSql,
  sliceSelection
} from '../components/exportRequest'

const resultSet = {
  statementIndex: 1,
  columns: ['id', 'id_2', 'name'],
  columnMeta: [
    { key: 'id', label: 'id', typeName: 'BIGINT' },
    { key: 'id_2', label: 'id', typeName: 'INT' },
    { key: 'name', label: 'name', typeName: 'VARCHAR' }
  ],
  rows: [
    { id: 1, id_2: 10, name: 'a', __odwResultGridRowKey: 'k0' },
    { id: 2, id_2: 20, name: null, __odwResultGridRowKey: 'k1' },
    { id: 3, id_2: 30, name: 'c', __odwResultGridRowKey: 'k2' }
  ],
  truncatedCells: [{ row: 2, key: 'name', bytes: 70000 }]
}

const context = { clusterId: '7', database: 'odw', executedSql: 'select * from t' }
const baseForm = { format: 'CSV', range: EXPORT_RANGE_RETURNED, includeHeader: true, bom: true, fileName: 'out' }

describe('exportRequest', () => {
  it('resolves columns from columnMeta with fallback to keys', () => {
    expect(resolveResultColumns(resultSet)[1]).toEqual({ key: 'id_2', label: 'id', typeName: 'INT' })
    expect(resolveResultColumns({ columns: ['a'] })).toEqual([{ key: 'a', label: 'a', typeName: null }])
  })

  it('builds a ROWS body for returned rows without internal row keys', () => {
    const built = buildExportRequest({ form: baseForm, resultSet, context })
    expect(built.ok).toBe(true)
    expect(built.body).toMatchObject({
      mode: 'ROWS', format: 'CSV', clusterId: 7, database: 'odw', sql: 'select * from t',
      includeHeader: true, bom: true, fileName: 'out', columns: ['id', 'id_2', 'name']
    })
    expect(built.body.rows[1]).toEqual({ id: 2, id_2: 20, name: null })
    expect(built.body.targetTable).toBeUndefined()
  })

  it('slices the selected region for the selected range', () => {
    const range = { startRow: 1, endRow: 2, startCol: 1, endCol: 2 }
    const built = buildExportRequest({ form: { ...baseForm, range: EXPORT_RANGE_SELECTED }, resultSet, selectionRange: range, context })
    expect(built.body.columns).toEqual(['id_2', 'name'])
    expect(built.body.rows).toEqual([{ id_2: 20, name: null }, { id_2: 30, name: 'c' }])
    expect(buildExportRequest({ form: { ...baseForm, range: EXPORT_RANGE_SELECTED }, resultSet, selectionRange: null, context }).ok).toBe(false)
  })

  it('builds a RERUN body with the 10000 row limit and the statement SQL', () => {
    const built = buildExportRequest({
      form: { ...baseForm, range: EXPORT_RANGE_RERUN },
      resultSet: { ...resultSet, statementIndex: 2 },
      context: { ...context, executedSql: 'select 1; select * from orders where x = \';\'' }
    })
    expect(built.body).toMatchObject({ mode: 'RERUN', limit: 10000, sql: 'select * from orders where x = \';\'' })
    expect(built.body.rows).toBeUndefined()
  })

  it('requires a target table for SQL format and drops CSV options for other formats', () => {
    expect(buildExportRequest({ form: { ...baseForm, format: 'SQL', targetTable: ' ' }, resultSet, context }))
      .toEqual({ ok: false, message: '请填写目标表名' })
    const built = buildExportRequest({ form: { ...baseForm, format: 'SQL', targetTable: ' odw.t ' }, resultSet, context })
    expect(built.body.targetTable).toBe('odw.t')
    expect(built.body.includeHeader).toBeUndefined()
    expect(built.body.bom).toBeUndefined()
  })

  it('rejects more than 5000 rows in ROWS mode', () => {
    const rows = Array.from({ length: 5001 }, (_, i) => ({ id: i }))
    const built = buildExportRequest({ form: baseForm, resultSet: { columns: ['id'], rows }, context })
    expect(built.ok).toBe(false)
    expect(built.message).toContain('5000')
  })

  it('counts truncated cells only inside the export scope', () => {
    expect(countTruncatedInScope(resultSet, sliceSelection(resultSet, { startRow: 0, endRow: 1, startCol: 0, endCol: 2 }))).toBe(0)
    expect(countTruncatedInScope(resultSet, sliceSelection(resultSet, { startRow: 2, endRow: 2, startCol: 2, endCol: 2 }))).toBe(1)
  })

  it('maps result statementIndex to the executed statement', () => {
    expect(resolveStatementSql('select 1', 3)).toBe('select 1')
    expect(resolveStatementSql('select 1;\nselect 2;', 2)).toBe('select 2')
    expect(resolveStatementSql('select 1; select 2', 5)).toBe('')
    expect(resolveStatementSql('', 1)).toBe('')
  })

  it('parses download metadata from headers', () => {
    expect(parseContentDispositionFileName('attachment; filename="a.csv"; filename*=UTF-8\'\'%E8%AE%A2%E5%8D%95.csv')).toBe('订单.csv')
    expect(parseContentDispositionFileName('attachment; filename="plain.sql"')).toBe('plain.sql')
    expect(readExportResponseMeta({ 'x-odw-export-truncated': 'true', 'x-odw-export-cell-truncated': '3' }))
      .toEqual({ fileName: '', rowsTruncated: true, cellsTruncated: 3 })
  })

  it('reads the JSON error message from a Blob error body', async () => {
    const blob = new Blob([JSON.stringify({ code: 400, message: '仅支持只读 SQL' })], { type: 'application/json' })
    expect(await readBlobErrorMessage({ response: { data: blob } })).toBe('仅支持只读 SQL')
    expect(await readBlobErrorMessage({ message: 'Network Error' })).toBe('Network Error')
  })
})
