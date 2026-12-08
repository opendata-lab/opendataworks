export const MAX_COPY_ROWS = 2000
export const PLACEHOLDER_TABLE = 'target_table'
export const PLACEHOLDER_COMMENT = '-- 请把 target_table 换成实际表名'

const NUMERIC_LITERAL_PATTERN = /^[+-]?(?:\d+(?:\.\d+)?|\.\d+)(?:[eE][+-]?[0-9]+)?$/

const NUMERIC_TYPES = new Set([
  'INT',
  'INTEGER',
  'BIGINT',
  'SMALLINT',
  'TINYINT',
  'MEDIUMINT',
  'LARGEINT',
  'INT2',
  'INT4',
  'INT8',
  'SERIAL',
  'SMALLSERIAL',
  'BIGSERIAL',
  'SERIAL2',
  'SERIAL4',
  'SERIAL8',
  'DECIMAL',
  'NUMERIC',
  'DEC',
  'FIXED',
  'FLOAT',
  'DOUBLE',
  'DOUBLE PRECISION',
  'REAL',
  'FLOAT4',
  'FLOAT8',
  'YEAR'
])

const BINARY_TYPES = new Set([
  'BINARY',
  'VARBINARY',
  'BLOB',
  'TINYBLOB',
  'MEDIUMBLOB',
  'LONGBLOB',
  'BYTEA',
  'BITMAP',
  'HLL',
  'QUANTILE_STATE'
])

export const isNullValue = (value) => value === null || value === undefined

export const normalizeSourceType = (sourceType) => {
  const normalized = String(sourceType || '').trim().toUpperCase()
  if (normalized === 'PG' || normalized === 'POSTGRES' || normalized === 'POSTGRESQL') {
    return 'POSTGRESQL'
  }
  return normalized
}

export const escapesBackslash = (sourceType) => normalizeSourceType(sourceType) !== 'POSTGRESQL'

const normalizeTypeName = (typeName) => {
  if (typeName === null || typeName === undefined) return null
  let trimmed = String(typeName).trim().toUpperCase()
  if (!trimmed) return null
  const paren = trimmed.indexOf('(')
  if (paren >= 0) {
    let suffix = ''
    const close = trimmed.indexOf(')', paren)
    if (close >= 0 && close + 1 < trimmed.length) {
      suffix = trimmed.substring(close + 1)
    }
    trimmed = `${trimmed.substring(0, paren)}${suffix}`.trim()
  }
  return trimmed.replace(/\s+/g, ' ')
}

const stripNumericModifiers = (normalized) => {
  let current = normalized
  let changed = true
  while (changed) {
    changed = false
    if (current.endsWith(' UNSIGNED')) {
      current = current.slice(0, -' UNSIGNED'.length).trim()
      changed = true
    } else if (current.endsWith(' SIGNED')) {
      current = current.slice(0, -' SIGNED'.length).trim()
      changed = true
    } else if (current.endsWith(' ZEROFILL')) {
      current = current.slice(0, -' ZEROFILL'.length).trim()
      changed = true
    }
  }
  return current
}

export const isNumericType = (typeName) => {
  const normalized = normalizeTypeName(typeName)
  if (!normalized || normalized.startsWith('_') || normalized.endsWith('[]')) return false
  return NUMERIC_TYPES.has(stripNumericModifiers(normalized))
}

export const isBinaryType = (typeName) => {
  const normalized = normalizeTypeName(typeName)
  if (!normalized || normalized.startsWith('_') || normalized.endsWith('[]')) return false
  return BINARY_TYPES.has(normalized)
}

export const formatDisplayText = (value) => {
  if (isNullValue(value)) return null
  if (typeof value === 'string') return value
  if (typeof value === 'number' || typeof value === 'boolean' || typeof value === 'bigint') {
    return String(value)
  }
  if (typeof value === 'object') {
    try {
      return JSON.stringify(value)
    } catch {
      return String(value)
    }
  }
  return String(value)
}

export const formatRawValue = (value) => {
  const text = formatDisplayText(value)
  return text === null ? '' : text
}

// 网格单行只显示得下开头一小段；长值先截取再替换换行，避免每次重绘处理整段文本。
export const GRID_CELL_DISPLAY_MAX_CHARS = 500
const objectDisplayCache = new WeakMap()

export const formatGridCellText = (value) => {
  if (isNullValue(value)) return ''
  let raw
  if (value !== null && typeof value === 'object') {
    raw = objectDisplayCache.get(value)
    if (raw === undefined) {
      raw = formatRawValue(value).slice(0, GRID_CELL_DISPLAY_MAX_CHARS)
      objectDisplayCache.set(value, raw)
    }
  } else {
    raw = formatRawValue(value)
    if (raw.length > GRID_CELL_DISPLAY_MAX_CHARS) raw = raw.slice(0, GRID_CELL_DISPLAY_MAX_CHARS)
  }
  if (!raw) return ''
  return raw.replace(/\r\n|\r|\n/g, '↵')
}

export const quoteIdentifier = (identifier, sourceType) => {
  const raw = String(identifier ?? '')
  if (normalizeSourceType(sourceType) === 'POSTGRESQL') {
    return `"${raw.replace(/"/g, '""')}"`
  }
  return `\`${raw.replace(/`/g, '``')}\``
}

const splitQualifiedIdentifier = (raw) => {
  const text = String(raw || '').trim()
  const segments = []
  let i = 0
  const len = text.length
  while (i < len) {
    while (i < len && /\s/.test(text[i])) i += 1
    if (i >= len) break
    const ch = text[i]
    let segment = ''
    if (ch === '`' || ch === '"') {
      const quote = ch
      i += 1
      let closed = false
      while (i < len) {
        const c = text[i]
        if (c === quote) {
          if (i + 1 < len && text[i + 1] === quote) {
            segment += quote
            i += 2
            continue
          }
          closed = true
          i += 1
          break
        }
        segment += c
        i += 1
      }
      if (!closed) return []
      while (i < len && /\s/.test(text[i])) i += 1
      if (i < len) {
        if (text[i] !== '.') return []
        i += 1
        if (i >= len) return []
      }
    } else {
      const dot = text.indexOf('.', i)
      if (dot < 0) {
        segment = text.slice(i).trim()
        i = len
      } else {
        segment = text.slice(i, dot).trim()
        i = dot + 1
        if (i >= len) return []
      }
      if (segment.includes('`') || segment.includes('"')) return []
    }
    if (!segment) return []
    segments.push(segment)
  }
  return segments
}

export const quoteQualifiedTable = (targetTable, sourceType) => {
  if (!targetTable) return ''
  if (typeof targetTable === 'object') {
    const parts = [targetTable.catalogName, targetTable.dbName, targetTable.tableName]
      .map((part) => String(part || '').trim())
      .filter(Boolean)
    if (!parts.length) return ''
    return parts.map((part) => quoteIdentifier(part, sourceType)).join('.')
  }
  const parts = splitQualifiedIdentifier(targetTable)
  if (!parts.length) return ''
  return parts.map((part) => quoteIdentifier(part, sourceType)).join('.')
}

const tryFormatNumericLiteral = (value) => {
  if (typeof value === 'number') {
    return Number.isFinite(value) ? String(value) : null
  }
  if (typeof value === 'bigint') {
    return String(value)
  }
  if (typeof value === 'string') {
    const trimmed = value.trim()
    if (NUMERIC_LITERAL_PATTERN.test(trimmed)) {
      return trimmed
    }
  }
  return null
}

export const formatSqlLiteral = (value, typeName, sourceType) => {
  if (isNullValue(value) || isBinaryType(typeName)) {
    return 'NULL'
  }
  if (isNumericType(typeName)) {
    const numeric = tryFormatNumericLiteral(value)
    if (numeric !== null) {
      return numeric
    }
  }
  const text = formatDisplayText(value)
  if (text === null) {
    return 'NULL'
  }
  const escaped = escapesBackslash(sourceType)
    ? text.replace(/\\/g, '\\\\').replace(/'/g, "''")
    : text.replace(/'/g, "''")
  return `'${escaped}'`
}

const isNumericCsvValue = (value, typeName) => {
  if (typeof value === 'number' || typeof value === 'bigint') {
    return true
  }
  if (typeof value === 'string' && isNumericType(typeName)) {
    return NUMERIC_LITERAL_PATTERN.test(value.trim())
  }
  return false
}

export const startsWithSpreadsheetFormulaPrefix = (value) => {
  if (typeof value !== 'string' || !value.length) return false
  const first = value[0]
  return (
    first === '=' ||
    first === '+' ||
    first === '-' ||
    first === '@' ||
    first === '\t' ||
    first === '\r'
  )
}

export const formatCsvCell = (value, typeName = null) => {
  if (isNullValue(value)) return ''
  let str = formatDisplayText(value)
  if (!str) return ''
  if (!isNumericCsvValue(value, typeName) && startsWithSpreadsheetFormulaPrefix(str)) {
    str = `'${str}`
  }
  if (str.includes(',') || str.includes('"') || str.includes('\n') || str.includes('\r')) {
    return `"${str.replace(/"/g, '""')}"`
  }
  return str
}

export const normalizeColumns = (columns = [], columnMeta = []) => {
  const metaMap = new Map()
  if (Array.isArray(columnMeta)) {
    for (const item of columnMeta) {
      if (item && item.key !== undefined && item.key !== null) {
        metaMap.set(String(item.key), item)
      }
    }
  }
  if (!Array.isArray(columns)) return []
  return columns.map((col) => {
    if (col && typeof col === 'object') {
      const key = String(col.key ?? '')
      const meta = metaMap.get(key)
      return {
        key,
        label: String(col.label || meta?.label || key),
        typeName: String(col.typeName || meta?.typeName || '')
      }
    }
    const key = String(col ?? '')
    const meta = metaMap.get(key)
    return {
      key,
      label: String(meta?.label || key),
      typeName: String(meta?.typeName || '')
    }
  })
}

export const findDuplicateLabels = (columns = []) => {
  const seen = new Set()
  const duplicates = []
  const added = new Set()
  for (const col of columns) {
    const label = String(col?.label ?? col?.key ?? '')
    if (seen.has(label)) {
      if (!added.has(label)) {
        duplicates.push(label)
        added.add(label)
      }
    } else {
      seen.add(label)
    }
  }
  return duplicates
}

export const buildDuplicateLabelsWarning = (duplicates = []) =>
  `列名重复（${duplicates.join('、')}），请在 SQL 里加别名后再复制`

export const buildRowLimitWarning = (maxRows = MAX_COPY_ROWS) =>
  `单次最多复制 ${maxRows} 行，请改用导出功能`

const checkRowLimit = (rows, maxRows = MAX_COPY_ROWS) => {
  if (Array.isArray(rows) && rows.length > maxRows) {
    return {
      ok: false,
      code: 'ROW_LIMIT_EXCEEDED',
      message: buildRowLimitWarning(maxRows)
    }
  }
  return null
}

const escapeTsvCell = (text) => {
  if (text.includes('\t') || text.includes('\n') || text.includes('\r')) {
    return `"${text.replace(/"/g, '""')}"`
  }
  return text
}

export const formatTsv = (columns = [], rows = [], { includeHeader = false, maxRows = MAX_COPY_ROWS } = {}) => {
  const limitError = checkRowLimit(rows, maxRows)
  if (limitError) return limitError
  const normalizedCols = normalizeColumns(columns)
  const safeRows = Array.isArray(rows) ? rows : []
  if (!normalizedCols.length || !safeRows.length) {
    return { ok: true, text: '' }
  }
  if (!includeHeader && normalizedCols.length === 1 && safeRows.length === 1) {
    return { ok: true, text: formatRawValue(safeRows[0]?.[normalizedCols[0].key]) }
  }
  const lines = []
  if (includeHeader) {
    lines.push(normalizedCols.map((col) => escapeTsvCell(col.label)).join('\t'))
  }
  for (const row of safeRows) {
    lines.push(
      normalizedCols
        .map((col) => escapeTsvCell(formatRawValue(row?.[col.key])))
        .join('\t')
    )
  }
  return { ok: true, text: lines.join('\n') }
}

export const formatCsv = (columns = [], rows = [], { includeHeader = true, maxRows = MAX_COPY_ROWS } = {}) => {
  const limitError = checkRowLimit(rows, maxRows)
  if (limitError) return limitError
  const normalizedCols = normalizeColumns(columns)
  const safeRows = Array.isArray(rows) ? rows : []
  if (!normalizedCols.length || !safeRows.length) {
    return { ok: true, text: '' }
  }
  const lines = []
  if (includeHeader) {
    lines.push(normalizedCols.map((col) => formatCsvCell(col.label, null)).join(','))
  }
  for (const row of safeRows) {
    lines.push(
      normalizedCols
        .map((col) => formatCsvCell(row?.[col.key], col.typeName))
        .join(',')
    )
  }
  return { ok: true, text: lines.join('\r\n') }
}

export const formatJson = (columns = [], rows = [], { maxRows = MAX_COPY_ROWS } = {}) => {
  const limitError = checkRowLimit(rows, maxRows)
  if (limitError) return limitError
  const normalizedCols = normalizeColumns(columns)
  const duplicates = findDuplicateLabels(normalizedCols)
  if (duplicates.length) {
    return {
      ok: false,
      code: 'DUPLICATE_LABELS',
      duplicates,
      message: buildDuplicateLabelsWarning(duplicates)
    }
  }
  const safeRows = Array.isArray(rows) ? rows : []
  const items = safeRows.map((row) => {
    const obj = {}
    for (const col of normalizedCols) {
      const value = row?.[col.key]
      // defineProperty 保证 __proto__ 等特殊列名也成为自有属性
      Object.defineProperty(obj, col.label, {
        value: value === undefined ? null : value,
        enumerable: true,
        writable: true,
        configurable: true
      })
    }
    return obj
  })
  return { ok: true, text: JSON.stringify(items, null, 2) }
}

const escapeMarkdownCell = (value) => {
  const text = value === null || value === undefined ? 'NULL' : formatRawValue(value)
  return text.replace(/\|/g, '\\|').replace(/\r\n|\r|\n/g, '<br>')
}

export const formatMarkdown = (columns = [], rows = [], { maxRows = MAX_COPY_ROWS } = {}) => {
  const limitError = checkRowLimit(rows, maxRows)
  if (limitError) return limitError
  const normalizedCols = normalizeColumns(columns)
  const safeRows = Array.isArray(rows) ? rows : []
  if (!normalizedCols.length || !safeRows.length) {
    return { ok: true, text: '' }
  }
  const header = `| ${normalizedCols.map((col) => escapeMarkdownCell(col.label)).join(' | ')} |`
  const separator = `| ${normalizedCols.map(() => '---').join(' | ')} |`
  const body = safeRows.map(
    (row) => `| ${normalizedCols.map((col) => escapeMarkdownCell(row?.[col.key])).join(' | ')} |`
  )
  return { ok: true, text: [header, separator, ...body].join('\n') }
}

export const formatSqlInsert = (
  columns = [],
  rows = [],
  { sourceType = 'MYSQL', targetTable = null, maxRows = MAX_COPY_ROWS } = {}
) => {
  const limitError = checkRowLimit(rows, maxRows)
  if (limitError) return limitError
  const normalizedCols = normalizeColumns(columns)
  const duplicates = findDuplicateLabels(normalizedCols)
  if (duplicates.length) {
    return {
      ok: false,
      code: 'DUPLICATE_LABELS',
      duplicates,
      message: buildDuplicateLabelsWarning(duplicates)
    }
  }
  const safeRows = Array.isArray(rows) ? rows : []
  if (!normalizedCols.length || !safeRows.length) {
    return { ok: true, text: '' }
  }

  const quotedTarget = quoteQualifiedTable(targetTable, sourceType)
  const usePlaceholder = !quotedTarget
  const tableSql = usePlaceholder ? PLACEHOLDER_TABLE : quotedTarget
  const colList = normalizedCols.map((col) => quoteIdentifier(col.label, sourceType)).join(', ')
  const statements = safeRows.map((row) => {
    const values = normalizedCols
      .map((col) => formatSqlLiteral(row?.[col.key], col.typeName, sourceType))
      .join(', ')
    return `INSERT INTO ${tableSql} (${colList}) VALUES (${values});`
  })
  const text = usePlaceholder
    ? `${PLACEHOLDER_COMMENT}\n${statements.join('\n')}`
    : statements.join('\n')
  return { ok: true, text }
}

export const formatInList = (
  columns = [],
  rows = [],
  { sourceType = 'MYSQL', maxRows = MAX_COPY_ROWS } = {}
) => {
  const limitError = checkRowLimit(rows, maxRows)
  if (limitError) return limitError
  const normalizedCols = normalizeColumns(columns)
  const safeRows = Array.isArray(rows) ? rows : []
  if (!normalizedCols.length || !safeRows.length) {
    return { ok: true, text: '' }
  }
  const firstCol = normalizedCols[0]
  const seen = new Set()
  const literals = []
  for (const row of safeRows) {
    const value = row?.[firstCol.key]
    if (isNullValue(value) || isBinaryType(firstCol.typeName)) {
      continue
    }
    const literal = formatSqlLiteral(value, firstCol.typeName, sourceType)
    if (literal === 'NULL') continue
    if (!seen.has(literal)) {
      seen.add(literal)
      literals.push(literal)
    }
  }
  if (!literals.length) {
    return {
      ok: false,
      code: 'EMPTY_IN_LIST',
      message: '所选列没有非 NULL 值，无法生成 IN 列表'
    }
  }
  return { ok: true, text: `(${literals.join(', ')})` }
}
