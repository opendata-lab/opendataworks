import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import {
  MAX_COPY_ROWS,
  PLACEHOLDER_COMMENT,
  PLACEHOLDER_TABLE,
  findDuplicateLabels,
  formatCsv,
  formatCsvCell,
  GRID_CELL_DISPLAY_MAX_CHARS,
  formatGridCellText,
  formatInList,
  formatJson,
  formatMarkdown,
  formatRawValue,
  formatSqlInsert,
  formatSqlLiteral,
  formatTsv,
  isBinaryType,
  isNumericType,
  normalizeColumns,
  quoteIdentifier,
  quoteQualifiedTable
} from '../components/resultCopy'

// 复用后端 task 2 的共享字面量与 CSV 测试样例，确保前后端转义规则严格一致。
// 对于超过 Number.MAX_SAFE_INTEGER 的 JSON 整数，保留原始字符串/BigInt 以避免 JS Number 精度丢失。
const sharedFixturePath = resolve(
  __dirname,
  '../../../../../backend/core/src/test/resources/export-literal-cases.json'
)
const rawFixture = readFileSync(sharedFixturePath, 'utf-8')
const sharedCases = JSON.parse(
  rawFixture.replace(/"value":\s*(-?\d{16,})/g, '"value": "$1"')
)

describe('resultCopy shared literal & CSV vectors', () => {
  it.each(sharedCases.sqlLiteralCases)(
    'SQL literal case: $name',
    ({ value, typeName, mysql, postgresql }) => {
      expect(formatSqlLiteral(value, typeName, 'MYSQL')).toBe(mysql)
      expect(formatSqlLiteral(value, typeName, 'DORIS')).toBe(mysql)
      expect(formatSqlLiteral(value, typeName, 'POSTGRESQL')).toBe(postgresql)
    }
  )

  it.each(sharedCases.csvCellCases)(
    'CSV cell case: $name',
    ({ value, typeName, expected }) => {
      expect(formatCsvCell(value, typeName)).toBe(expected)
    }
  )
})

describe('resultCopy helpers', () => {
  it('detects numeric and binary types including modifiers and precision', () => {
    expect(isNumericType('INT')).toBe(true)
    expect(isNumericType('BIGINT UNSIGNED')).toBe(true)
    expect(isNumericType('DECIMAL(18, 2)')).toBe(true)
    expect(isNumericType('int4')).toBe(true)
    expect(isNumericType('DOUBLE PRECISION')).toBe(true)
    expect(isNumericType('VARCHAR(64)')).toBe(false)
    expect(isNumericType('_int4')).toBe(false)
    expect(isNumericType('INT[]')).toBe(false)

    expect(isBinaryType('BLOB')).toBe(true)
    expect(isBinaryType('bytea')).toBe(true)
    expect(isBinaryType('VARBINARY(16)')).toBe(true)
    expect(isBinaryType('TEXT')).toBe(false)
  })

  it('quotes identifiers and qualified tables by dialect', () => {
    expect(quoteIdentifier('order_id', 'MYSQL')).toBe('`order_id`')
    expect(quoteIdentifier('order`id', 'DORIS')).toBe('`order``id`')
    expect(quoteIdentifier('order_id', 'POSTGRESQL')).toBe('"order_id"')
    expect(quoteIdentifier('order"id', 'POSTGRESQL')).toBe('"order""id"')

    expect(quoteQualifiedTable({ dbName: 'sales', tableName: 'orders' }, 'MYSQL')).toBe(
      '`sales`.`orders`'
    )
    expect(quoteQualifiedTable({ dbName: 'public', tableName: 'orders' }, 'POSTGRESQL')).toBe(
      '"public"."orders"'
    )
    expect(quoteQualifiedTable('sales.orders', 'DORIS')).toBe('`sales`.`orders`')
    expect(quoteQualifiedTable('public.orders', 'POSTGRESQL')).toBe('"public"."orders"')
    expect(quoteQualifiedTable(null, 'MYSQL')).toBe('')
  })

  it('formats display text, raw values, objects/arrays, and grid newline markers', () => {
    expect(formatRawValue(null)).toBe('')
    expect(formatRawValue(undefined)).toBe('')
    expect(formatRawValue('')).toBe('')
    expect(formatRawValue({ a: 1, b: 'x' })).toBe('{"a":1,"b":"x"}')
    expect(formatRawValue([1, 2])).toBe('[1,2]')
    expect(formatRawValue('line1\nline2')).toBe('line1\nline2')

    expect(formatGridCellText(null)).toBe('')
    expect(formatGridCellText('')).toBe('')
    expect(formatGridCellText('a\nb\r\nc\rd')).toBe('a↵b↵c↵d')
    expect(formatGridCellText({ k: 'v' })).toBe('{"k":"v"}')
  })

  it('normalizes columns with fallback when columnMeta is missing', () => {
    const cols = normalizeColumns(
      ['id', 'id_2', 'name'],
      [
        { key: 'id', label: 'id', typeName: 'BIGINT' },
        { key: 'id_2', label: 'id', typeName: 'BIGINT' }
      ]
    )
    expect(cols).toEqual([
      { key: 'id', label: 'id', typeName: 'BIGINT' },
      { key: 'id_2', label: 'id', typeName: 'BIGINT' },
      { key: 'name', label: 'name', typeName: '' }
    ])
    expect(findDuplicateLabels(cols)).toEqual(['id'])
  })
})

describe('resultCopy formatters', () => {
  const cols = [
    { key: 'id', label: 'id', typeName: 'BIGINT' },
    { key: 'name', label: 'name', typeName: 'VARCHAR' },
    { key: 'payload', label: 'payload', typeName: 'JSON' }
  ]
  const rows = [
    { id: 1, name: "O'Brien", payload: { role: 'admin' } },
    { id: 2, name: null, payload: ['a', 'b'] }
  ]

  it('formats TSV with and without header, preserving raw single-cell newlines', () => {
    const singleCell = formatTsv(
      [{ key: 'note', label: 'note', typeName: 'TEXT' }],
      [{ note: 'first\nsecond' }],
      { includeHeader: false }
    )
    expect(singleCell).toEqual({ ok: true, text: 'first\nsecond' })

    const plain = formatTsv(cols, rows, { includeHeader: false })
    expect(plain).toEqual({
      ok: true,
      text: '1\tO\'Brien\t{"role":"admin"}\n2\t\t["a","b"]'
    })

    const withHeader = formatTsv(cols, rows, { includeHeader: true })
    expect(withHeader).toEqual({
      ok: true,
      text: 'id\tname\tpayload\n1\tO\'Brien\t{"role":"admin"}\n2\t\t["a","b"]'
    })
  })

  it('formats CSV with RFC 4180 escaping and formula protection', () => {
    const res = formatCsv(
      [
        { key: 'id', label: 'id', typeName: 'INT' },
        { key: 'note', label: 'note', typeName: 'VARCHAR' }
      ],
      [
        { id: -5, note: '=SUM(A1,B1)' },
        { id: 2, note: null }
      ]
    )
    expect(res).toEqual({
      ok: true,
      text: 'id,note\r\n-5,"\'=SUM(A1,B1)"\r\n2,'
    })
  })

  it('formats JSON as array of objects keyed by label', () => {
    const res = formatJson(
      [
        { key: 'col_a', label: 'order_id', typeName: 'BIGINT' },
        { key: 'col_b', label: 'tags', typeName: 'JSON' }
      ],
      [
        { col_a: 10, col_b: ['vip'] },
        { col_a: 11, col_b: null }
      ]
    )
    expect(res.ok).toBe(true)
    expect(JSON.parse(res.text)).toEqual([
      { order_id: 10, tags: ['vip'] },
      { order_id: 11, tags: null }
    ])
  })

  it('formats Markdown table escaping pipes and newlines', () => {
    const res = formatMarkdown(
      [
        { key: 'id', label: 'id', typeName: 'INT' },
        { key: 'desc', label: 'desc', typeName: 'VARCHAR' }
      ],
      [
        { id: 1, desc: 'a|b\nc' },
        { id: 2, desc: null }
      ]
    )
    expect(res).toEqual({
      ok: true,
      text: '| id | desc |\n| --- | --- |\n| 1 | a\\|b<br>c |\n| 2 | NULL |'
    })
  })

  it('formats SQL INSERT with real target table vs placeholder comment and dialect differences', () => {
    const mysqlReal = formatSqlInsert(
      [
        { key: 'id', label: 'id', typeName: 'BIGINT' },
        { key: 'path', label: 'path', typeName: 'VARCHAR' }
      ],
      [{ id: 1, path: "C:\\a'b" }],
      { sourceType: 'MYSQL', targetTable: { dbName: 'sales', tableName: 'orders' } }
    )
    expect(mysqlReal).toEqual({
      ok: true,
      text: "INSERT INTO `sales`.`orders` (`id`, `path`) VALUES (1, 'C:\\\\a''b');"
    })

    const pgPlaceholder = formatSqlInsert(
      [
        { key: 'id', label: 'id', typeName: 'int4' },
        { key: 'path', label: 'path', typeName: 'VARCHAR' }
      ],
      [{ id: 1, path: "C:\\a'b" }],
      { sourceType: 'POSTGRESQL', targetTable: null }
    )
    expect(pgPlaceholder).toEqual({
      ok: true,
      text: `${PLACEHOLDER_COMMENT}\nINSERT INTO ${PLACEHOLDER_TABLE} ("id", "path") VALUES (1, 'C:\\a''b');`
    })

    // Precision-preserved string BIGINT (> 2^53-1) and high-precision NUMERIC remain unquoted
    const precisionInsert = formatSqlInsert(
      [
        { key: 'big_id', label: 'big_id', typeName: 'BIGINT' },
        { key: 'pg_big', label: 'pg_big', typeName: 'int8' },
        { key: 'amount', label: 'amount', typeName: 'NUMERIC(38, 10)' }
      ],
      [
        {
          big_id: '9223372036854775807',
          pg_big: '-9007199254740995',
          amount: '12345678901234567890.1234567890'
        }
      ],
      { sourceType: 'POSTGRESQL', targetTable: { dbName: 'public', tableName: 'ledger' } }
    )
    expect(precisionInsert).toEqual({
      ok: true,
      text: 'INSERT INTO "public"."ledger" ("big_id", "pg_big", "amount") VALUES (9223372036854775807, -9007199254740995, 12345678901234567890.1234567890);'
    })

    const precisionIn = formatInList(
      [{ key: 'big_id', label: 'big_id', typeName: 'BIGINT' }],
      [{ big_id: '9007199254740993' }, { big_id: '9223372036854775807' }, { big_id: '-9007199254740995' }],
      { sourceType: 'DORIS' }
    )
    expect(precisionIn).toEqual({
      ok: true,
      text: '(9007199254740993, 9223372036854775807, -9007199254740995)'
    })
  })

  it('formats IN list from the first selected column, distinct, skipping NULL', () => {
    const numericIn = formatInList(
      [
        { key: 'id', label: 'id', typeName: 'BIGINT' },
        { key: 'name', label: 'name', typeName: 'VARCHAR' }
      ],
      [
        { id: 10, name: 'a' },
        { id: null, name: 'b' },
        { id: 20, name: 'c' },
        { id: 10, name: 'd' }
      ],
      { sourceType: 'DORIS' }
    )
    expect(numericIn).toEqual({ ok: true, text: '(10, 20)' })

    const stringIn = formatInList(
      [{ key: 'code', label: 'code', typeName: 'VARCHAR' }],
      [{ code: "a'b" }, { code: null }, { code: 'c\\d' }, { code: "a'b" }],
      { sourceType: 'POSTGRESQL' }
    )
    expect(stringIn).toEqual({ ok: true, text: "('a''b', 'c\\d')" })

    const allNull = formatInList(
      [{ key: 'code', label: 'code', typeName: 'VARCHAR' }],
      [{ code: null }, { code: undefined }],
      { sourceType: 'MYSQL' }
    )
    expect(allNull.ok).toBe(false)
    expect(allNull.code).toBe('EMPTY_IN_LIST')
  })

  it('rejects duplicate labels in SQL INSERT and JSON with exact warning text', () => {
    const dupCols = [
      { key: 'id', label: 'id', typeName: 'BIGINT' },
      { key: 'id_2', label: 'id', typeName: 'BIGINT' }
    ]
    const dupRows = [{ id: 1, id_2: 2 }]

    const insertRes = formatSqlInsert(dupCols, dupRows, { sourceType: 'MYSQL' })
    expect(insertRes).toEqual({
      ok: false,
      code: 'DUPLICATE_LABELS',
      duplicates: ['id'],
      message: '列名重复（id），请在 SQL 里加别名后再复制'
    })

    const jsonRes = formatJson(dupCols, dupRows)
    expect(jsonRes).toEqual({
      ok: false,
      code: 'DUPLICATE_LABELS',
      duplicates: ['id'],
      message: '列名重复（id），请在 SQL 里加别名后再复制'
    })

    // Tabular formats allow duplicate labels
    expect(formatTsv(dupCols, dupRows, { includeHeader: true }).ok).toBe(true)
    expect(formatCsv(dupCols, dupRows).ok).toBe(true)
    expect(formatMarkdown(dupCols, dupRows).ok).toBe(true)
  })

  it('rejects copying more than 2000 rows across all formats', () => {
    const oneCol = [{ key: 'id', label: 'id', typeName: 'INT' }]
    const atLimit = Array.from({ length: MAX_COPY_ROWS }, (_, i) => ({ id: i }))
    const overLimit = Array.from({ length: MAX_COPY_ROWS + 1 }, (_, i) => ({ id: i }))

    expect(formatTsv(oneCol, atLimit).ok).toBe(true)
    expect(formatSqlInsert(oneCol, atLimit).ok).toBe(true)

    for (const res of [
      formatTsv(oneCol, overLimit),
      formatCsv(oneCol, overLimit),
      formatJson(oneCol, overLimit),
      formatMarkdown(oneCol, overLimit),
      formatSqlInsert(oneCol, overLimit),
      formatInList(oneCol, overLimit)
    ]) {
      expect(res.ok).toBe(false)
      expect(res.code).toBe('ROW_LIMIT_EXCEEDED')
      expect(res.message).toContain('导出')
    }
  })

  it('keeps a column literally named __proto__ in JSON output', () => {
    const result = formatJson([{ key: '__proto__', label: '__proto__', typeName: 'INT' }], [{ __proto__: null, ['__proto__']: 7 }].map(() => Object.defineProperty({}, '__proto__', { value: 7, enumerable: true })))
    expect(result.ok).toBe(true)
    expect(JSON.parse(result.text)[0]).toHaveProperty('__proto__')
    expect(result.text).toContain('"__proto__": 7')
  })

  it('caps grid display text length before replacing newlines', () => {
    const long = 'a\n'.repeat(GRID_CELL_DISPLAY_MAX_CHARS)
    const text = formatGridCellText(long)
    expect(text.length).toBe(GRID_CELL_DISPLAY_MAX_CHARS)
    expect(text.startsWith('a↵a↵')).toBe(true)
  })
})
