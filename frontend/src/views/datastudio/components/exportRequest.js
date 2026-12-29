import { splitSqlStatements } from '../sqlStatements'
import { quoteQualifiedTable } from './resultCopy'

// 导出对话框的纯函数：组装 POST /v1/data-query/export 请求体、解析响应头。
// 接口契约见 docs/design/2026-12-07-datastudio-result-grid-actions-design.md §4.2。

export const EXPORT_FORMATS = [
  { value: 'CSV', label: 'CSV', ext: '.csv' },
  { value: 'XLSX', label: 'Excel', ext: '.xlsx' },
  { value: 'SQL', label: 'SQL INSERT', ext: '.sql' }
]

export const EXPORT_RANGE_RETURNED = 'returned'
export const EXPORT_RANGE_SELECTED = 'selected'
export const EXPORT_RANGE_RERUN = 'rerun'

export const ROWS_MODE_MAX_ROWS = 5000
export const RERUN_MAX_ROWS = 10000

export const getFormatExtension = (format) =>
  EXPORT_FORMATS.find((item) => item.value === format)?.ext || ''

// 结果集列：优先 columnMeta（唯一键 + 原始列名 + 类型），旧数据退回 columns。
export const resolveResultColumns = (resultSet) => {
  const columns = Array.isArray(resultSet?.columns) ? resultSet.columns : []
  const meta = Array.isArray(resultSet?.columnMeta) ? resultSet.columnMeta : []
  const metaByKey = new Map(meta.filter((item) => item && item.key != null).map((item) => [String(item.key), item]))
  return columns.map((column) => {
    const key = String(column ?? '')
    const item = metaByKey.get(key)
    return { key, label: String(item?.label ?? key), typeName: item?.typeName ?? null }
  })
}

const pickRow = (row, columns) => {
  const out = {}
  for (const column of columns) {
    out[column.key] = row?.[column.key] ?? null
  }
  return out
}

// selection：网格 selection-change 给出的 range（startRow/endRow/startCol/endCol）。
export const sliceSelection = (resultSet, range) => {
  const columns = resolveResultColumns(resultSet)
  const rows = Array.isArray(resultSet?.rows) ? resultSet.rows : []
  if (!range || !columns.length || !rows.length) return null
  const selectedColumns = columns.slice(range.startCol, range.endCol + 1)
  const selectedRows = rows.slice(range.startRow, range.endRow + 1)
  if (!selectedColumns.length || !selectedRows.length) return null
  return {
    columns: selectedColumns,
    rows: selectedRows,
    rowOffset: range.startRow
  }
}

// 被后端截断（>64 KiB）的单元格是否落在要导出的行列里。
export const countTruncatedInScope = (resultSet, scope) => {
  const cells = Array.isArray(resultSet?.truncatedCells) ? resultSet.truncatedCells : []
  if (!cells.length || !scope) return 0
  const keys = new Set(scope.columns.map((column) => column.key))
  const first = scope.rowOffset
  const last = scope.rowOffset + scope.rows.length - 1
  return cells.filter((cell) => keys.has(String(cell?.key)) && cell.row >= first && cell.row <= last).length
}

// 多语句执行时，结果集按 statementIndex 对应到原 SQL 里的那一条。
export const resolveStatementSql = (executedSql, statementIndex) => {
  const text = String(executedSql || '')
  if (!text.trim()) return ''
  const statements = splitSqlStatements(text)
  if (statements.length <= 1) return statements[0] || text.trim()
  const idx = Number(statementIndex || 1) - 1
  return statements[idx] || ''
}

export const formatSourceTableName = (sourceTable) =>
  sourceTable?.dbName && sourceTable?.tableName ? `${sourceTable.dbName}.${sourceTable.tableName}` : ''

// 未改动的表标签默认查询（带有 sourceTable）重新查询全量时，忽略默认 LIMIT 200，按数据源方言导出整表（后端受 10,000 行上限保护）。
// 其他查询（含改过 SQL 的表标签、自定义 SQL）原样重跑当前语句。
export const resolveRerunSql = (context, resultSet) => {
  if (context?.sourceTable?.dbName && context?.sourceTable?.tableName) {
    const quotedTable = quoteQualifiedTable(context.sourceTable, context?.sourceType || 'MYSQL')
    if (quotedTable) {
      return `SELECT * FROM ${quotedTable}`
    }
  }
  return resolveStatementSql(context?.executedSql, resultSet?.statementIndex)
}

/**
 * 组装导出请求体。返回 { ok: true, body } 或 { ok: false, message }。
 * form: { format, range, targetTable, includeHeader, bom, fileName }
 * context: { clusterId, database, executedSql, sourceTable, sourceType }
 */
export const buildExportRequest = ({ form, resultSet, selectionRange, context }) => {
  const format = form?.format
  if (!EXPORT_FORMATS.some((item) => item.value === format)) {
    return { ok: false, message: '请选择导出格式' }
  }
  const targetTable = String(form?.targetTable || '').trim()
  if (format === 'SQL' && !targetTable) {
    return { ok: false, message: '请填写目标表名' }
  }
  const statementSql = resolveStatementSql(context?.executedSql, resultSet?.statementIndex)
  const body = {
    clusterId: context?.clusterId ? Number(context.clusterId) : undefined,
    database: context?.database || undefined,
    format,
    targetTable: format === 'SQL' ? targetTable : undefined,
    includeHeader: format === 'CSV' ? form?.includeHeader !== false : undefined,
    bom: format === 'CSV' ? form?.bom !== false : undefined,
    fileName: String(form?.fileName || '').trim() || undefined
  }

  if (form?.range === EXPORT_RANGE_RERUN) {
    const rerunSql = resolveRerunSql(context, resultSet)
    if (!rerunSql) return { ok: false, message: '找不到这个结果对应的 SQL，无法重新查询' }
    if (!body.clusterId) return { ok: false, message: '缺少数据源，无法重新查询' }
    return { ok: true, body: { ...body, sql: rerunSql, mode: 'RERUN', limit: RERUN_MAX_ROWS } }
  }

  const sourceTable = formatSourceTableName(context?.sourceTable)
  let scope
  if (form?.range === EXPORT_RANGE_SELECTED) {
    scope = sliceSelection(resultSet, selectionRange)
    if (!scope) return { ok: false, message: '请先在结果中选择要导出的单元格' }
  } else {
    const columns = resolveResultColumns(resultSet)
    const rows = Array.isArray(resultSet?.rows) ? resultSet.rows : []
    if (!columns.length || !rows.length) return { ok: false, message: '没有可导出的数据' }
    scope = { columns, rows, rowOffset: 0 }
  }
  if (scope.rows.length > ROWS_MODE_MAX_ROWS) {
    return { ok: false, message: `直接导出最多 ${ROWS_MODE_MAX_ROWS} 行，请改用重新查询全量` }
  }
  return {
    ok: true,
    body: {
      ...body,
      mode: 'ROWS',
      sourceTable: sourceTable || undefined,
      sql: sourceTable ? undefined : statementSql || undefined,
      columns: scope.columns.map((column) => column.key),
      columnMeta: scope.columns,
      rows: scope.rows.map((row) => pickRow(row, scope.columns))
    }
  }
}

// Content-Disposition: attachment; filename="x.csv"; filename*=UTF-8''%E4%B8%AD.csv
export const parseContentDispositionFileName = (header) => {
  const text = String(header || '')
  const star = /filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)/.exec(text)
  if (star) {
    try {
      return decodeURIComponent(star[1].trim().replace(/^"|"$/g, ''))
    } catch {
      // fall through to plain filename
    }
  }
  const plain = /filename\s*=\s*"?([^";]+)"?/.exec(text)
  return plain ? plain[1].trim() : ''
}

const readHeader = (headers, name) => {
  if (!headers) return undefined
  if (typeof headers.get === 'function') {
    const value = headers.get(name)
    if (value != null) return value
  }
  return headers[name] ?? headers[name.toLowerCase()]
}

export const readExportResponseMeta = (headers) => ({
  fileName: parseContentDispositionFileName(readHeader(headers, 'content-disposition')),
  rowsTruncated: String(readHeader(headers, 'x-odw-export-truncated') || '').toLowerCase() === 'true',
  cellsTruncated: Number(readHeader(headers, 'x-odw-export-cell-truncated') || 0) || 0
})

export const buildExportSuccessNotice = (meta) => {
  const rowsTruncated = !!meta?.rowsTruncated
  const cellsTruncated = Number(meta?.cellsTruncated || 0) || 0
  if (rowsTruncated && cellsTruncated > 0) {
    return {
      type: 'warning',
      message: `已达 10,000 行上限，只导出了前 10,000 行；另有 ${cellsTruncated} 个单元格超过 Excel 单格上限，已截断`
    }
  }
  if (rowsTruncated) {
    return { type: 'warning', message: '已达 10,000 行上限，只导出了前 10,000 行' }
  }
  if (cellsTruncated > 0) {
    return { type: 'warning', message: `有 ${cellsTruncated} 个单元格超过 Excel 单格上限，已截断` }
  }
  return { type: 'success', message: '导出完成' }
}

const readBlobText = (blob) => {
  if (typeof blob.text === 'function') return blob.text()
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(String(reader.result || ''))
    reader.onerror = () => reject(reader.error)
    reader.readAsText(blob)
  })
}

const PAYLOAD_TOO_LARGE_MESSAGE = '导出请求体超过上限，请改用重新查询全量'

// 错误时响应体是 Blob 形式的 JSON {code, message}；若被反向代理直接返回非 JSON 的 413（如 nginx HTML），给出可读提示。
export const readBlobErrorMessage = async (error) => {
  const data = error?.response?.data
  if (typeof Blob !== 'undefined' && data instanceof Blob) {
    try {
      const parsed = JSON.parse(await readBlobText(data))
      if (parsed?.message) return parsed.message
    } catch {
      // not JSON
    }
  }
  if (error?.response?.data?.message) {
    return error.response.data.message
  }
  if (error?.response?.status === 413) {
    return PAYLOAD_TOO_LARGE_MESSAGE
  }
  return error?.message || '导出失败'
}
