import { describe, expect, it } from 'vitest'
import {
  EXPORT_RANGE_RERUN,
  EXPORT_RANGE_RETURNED,
  EXPORT_RANGE_SELECTED,
  buildExportRequest,
  buildExportSuccessNotice,
  countTruncatedInScope,
  parseContentDispositionFileName,
  readBlobErrorMessage,
  readExportResponseMeta,
  resolveRerunSql,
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

  it('declares the ROWS source separately from the INSERT destination or picks the executed statement', () => {
    const form = { ...baseForm, format: 'SQL', targetTable: 'copy.out' }
    const table = { ...context, sourceTable: { dbName: 'sales', tableName: 'orders' } }
    const { body } = buildExportRequest({ form, resultSet, context: table })
    expect(body).toMatchObject({ sourceTable: 'sales.orders', targetTable: 'copy.out', sql: undefined })
    const selected = buildExportRequest({
      form: { ...baseForm, range: EXPORT_RANGE_SELECTED }, resultSet: { ...resultSet, statementIndex: 2 },
      selectionRange: { startRow: 0, endRow: 2, startCol: 0, endCol: 0 },
      context: { ...context, executedSql: 'select 1; select id from sales.orders' }
    })
    expect(selected.body).toMatchObject({ sql: 'select id from sales.orders', sourceTable: undefined })
    expect(selected.body.rows).toHaveLength(3)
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

  it('uses whole-table SELECT for unmodified table-tab RERUN quoted per sourceType', () => {
    const dorisBuilt = buildExportRequest({
      form: { ...baseForm, range: EXPORT_RANGE_RERUN },
      resultSet,
      context: {
        ...context,
        executedSql: 'SELECT *\nFROM `ds_db`.`orders`\nLIMIT 200;',
        sourceTable: { dbName: 'ds_db', tableName: 'orders' },
        sourceType: 'DORIS'
      }
    })
    expect(dorisBuilt.ok).toBe(true)
    expect(dorisBuilt.body).toMatchObject({
      mode: 'RERUN',
      limit: 10000,
      sql: 'SELECT * FROM `ds_db`.`orders`'
    })

    const pgBuilt = buildExportRequest({
      form: { ...baseForm, range: EXPORT_RANGE_RERUN },
      resultSet,
      context: {
        ...context,
        executedSql: 'SELECT *\nFROM "public"."my""orders"\nLIMIT 200;',
        sourceTable: { dbName: 'public', tableName: 'my"orders' },
        sourceType: 'POSTGRESQL'
      }
    })
    expect(pgBuilt.ok).toBe(true)
    expect(pgBuilt.body.sql).toBe('SELECT * FROM "public"."my""orders"')

    // Non-table-tab SQL (or edited SQL where sourceTable is null) keeps LIMIT verbatim
    expect(
      resolveRerunSql(
        { executedSql: 'SELECT * FROM ds_db.orders LIMIT 50;', sourceTable: null, sourceType: 'DORIS' },
        resultSet
      )
    ).toBe('SELECT * FROM ds_db.orders LIMIT 50')
  })

  it('builds combined warning when both row cap and cell cap headers are present', () => {
    expect(buildExportSuccessNotice({ rowsTruncated: false, cellsTruncated: 0 })).toEqual({
      type: 'success',
      message: '导出完成'
    })
    expect(buildExportSuccessNotice({ rowsTruncated: true, cellsTruncated: 0 })).toEqual({
      type: 'warning',
      message: '已达 10,000 行上限，只导出了前 10,000 行'
    })
    expect(buildExportSuccessNotice({ rowsTruncated: false, cellsTruncated: 2 })).toEqual({
      type: 'warning',
      message: '有 2 个单元格超过 Excel 单格上限，已截断'
    })
    expect(buildExportSuccessNotice({ rowsTruncated: true, cellsTruncated: 3 })).toEqual({
      type: 'warning',
      message: '已达 10,000 行上限，只导出了前 10,000 行；另有 3 个单元格超过 Excel 单格上限，已截断'
    })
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
    expect(await readBlobErrorMessage({ response: { status: 400, data: blob } })).toBe('仅支持只读 SQL')
    expect(await readBlobErrorMessage({ message: 'Network Error' })).toBe('Network Error')
  })

  it('shows a readable message for non-JSON 413 responses while keeping backend JSON 413 messages', async () => {
    const backend413 = new Blob(
      [JSON.stringify({ code: 413, message: '导出请求体超过 32 MiB 上限，请改用重新查询全量' })],
      { type: 'application/json' }
    )
    expect(
      await readBlobErrorMessage({
        response: { status: 413, data: backend413 },
        message: 'Request failed with status code 413'
      })
    ).toBe('导出请求体超过 32 MiB 上限，请改用重新查询全量')

    const nginxHtml413 = new Blob(['<html><head><title>413 Request Entity Too Large</title></head></html>'], {
      type: 'text/html'
    })
    expect(
      await readBlobErrorMessage({
        response: { status: 413, data: nginxHtml413 },
        message: 'Request failed with status code 413'
      })
    ).toBe('导出请求体超过上限，请改用重新查询全量')

    expect(
      await readBlobErrorMessage({
        response: { status: 413, data: '<html>413</html>' },
        message: 'Request failed with status code 413'
      })
    ).toBe('导出请求体超过上限，请改用重新查询全量')
  })
})
