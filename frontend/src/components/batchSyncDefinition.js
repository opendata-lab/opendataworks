import { isMap, isPair, isSeq, parseDocument, stringify } from 'yaml'

export const BATCH_SYNC_NODE_TYPE = 'SEATUNNEL'
export const DEFAULT_PARALLELISM = 1
export const DEFAULT_BATCH_SIZE = 1000
export const WRITE_MODES = ['append', 'upsert', 'overwrite']

const TOP_LEVEL_KEYS = new Set(['source', 'target', 'columns', 'settings'])
const SOURCE_KEYS = new Set(['datasource', 'table', 'where'])
const TARGET_KEYS = new Set(['datasource', 'table', 'writeMode', 'partitionColumn', 'primaryKeys'])
const COLUMN_KEYS = new Set(['source', 'target'])
const SETTINGS_KEYS = new Set(['parallelism', 'batchSize'])

const isPlainObject = (value) => {
  if (value === null || typeof value !== 'object') return false
  const proto = Object.getPrototypeOf(value)
  return proto === Object.prototype || proto === null
}

const normalizeTrimmedString = (value) => {
  if (typeof value !== 'string') return ''
  return value.trim()
}

const normalizeEngineType = (type) => normalizeTrimmedString(type).toUpperCase()

export const createEmptyBatchSyncFormState = () => ({
  source: {
    datasource: '',
    table: '',
    where: ''
  },
  target: {
    datasource: '',
    table: '',
    writeMode: 'append',
    partitionColumn: '',
    primaryKeys: []
  },
  columns: [],
  settings: {
    parallelism: DEFAULT_PARALLELISM,
    batchSize: DEFAULT_BATCH_SIZE
  }
})

export const isBatchSyncSupportedDatasource = (cluster) => {
  if (!cluster || typeof cluster !== 'object') return false
  const supported = cluster.typeDefinition?.capabilities?.batchSync?.supported === true
  if (!supported) return false
  const syncUsername = cluster.connectionOptions?.syncUsername
  return typeof syncUsername === 'string' && syncUsername.trim().length > 0
}

export const isAllowedSyncDirection = (sourceType, targetType) => {
  const src = normalizeEngineType(sourceType)
  const tgt = normalizeEngineType(targetType)
  if (!src || !tgt) return false
  const toDoris = (src === 'MYSQL' || src === 'POSTGRESQL') && tgt === 'DORIS'
  const fromDoris = src === 'DORIS' && (tgt === 'MYSQL' || tgt === 'POSTGRESQL')
  return toDoris || fromDoris
}

export const getAllowedTargetTypes = (sourceType) => {
  const src = normalizeEngineType(sourceType)
  if (src === 'DORIS') return ['MYSQL', 'POSTGRESQL']
  if (src === 'MYSQL' || src === 'POSTGRESQL') return ['DORIS']
  return ['DORIS', 'MYSQL', 'POSTGRESQL']
}

const ESCAPED_BACKTICK_RE = /\\+`/g

const unwrapSingleBacktickIdentifier = (rawToken) => {
  const token = normalizeTrimmedString(rawToken)
  if (!token) return ''
  if (token.startsWith('`') && token.endsWith('`') && token.length >= 2) {
    const inner = token.slice(1, -1)
    for (let i = 0; i < inner.length; i += 1) {
      if (inner[i] === '`') {
        if (i + 1 < inner.length && inner[i + 1] === '`') {
          i += 1
        } else {
          return ''
        }
      }
    }
    return inner.replace(/``/g, '`').trim()
  }
  if (token.includes('`') || /\s/.test(token)) {
    return ''
  }
  return token
}

export const parseDorisKeyColumns = (rawKeyColumns) => {
  const trimmed = normalizeTrimmedString(rawKeyColumns)
  if (!trimmed) return []
  const normalized = trimmed.replace(ESCAPED_BACKTICK_RE, '`')
  const seen = new Set()
  const result = []
  for (const part of normalized.split(',')) {
    const col = unwrapSingleBacktickIdentifier(part)
    if (col) {
      const lower = col.toLowerCase()
      if (!seen.has(lower)) {
        seen.add(lower)
        result.push(col)
      }
    }
  }
  return result
}

export const extractSingleDorisPartitionColumn = (rawPartitionColumn) => {
  const trimmed = normalizeTrimmedString(rawPartitionColumn)
  if (!trimmed) {
    return { partitioned: false, singleColumn: '', raw: '' }
  }
  const normalized = trimmed.replace(ESCAPED_BACKTICK_RE, '`')
  if (normalized.includes(',') || normalized.includes('(') || normalized.includes(')')) {
    return { partitioned: true, singleColumn: '', raw: trimmed }
  }
  const singleColumn = unwrapSingleBacktickIdentifier(normalized)
  return { partitioned: true, singleColumn, raw: trimmed }
}

/**
 * 当前可用写入模式。
 * Doris 目标：
 * - 元数据尚未加载时，返回 append 与 overwrite（待表元数据加载后再按模型收窄）；
 * - 元数据已加载但 tableModel 为空/未知时，返回空数组（需重新采集元数据）；
 * - UNIQUE 表支持 append 与 overwrite，DUPLICATE 表仅支持 overwrite，其他模型（如 AGGREGATE）不支持；均不支持 upsert。
 * MySQL / PostgreSQL 目标：支持 append、upsert、overwrite。
 */
export const getAvailableWriteModes = (targetType, targetTableModel = '', options = {}) => {
  const tgt = normalizeEngineType(targetType)
  if (tgt === 'DORIS') {
    const model = normalizeEngineType(targetTableModel)
    if (!model) {
      return options?.targetMetaLoaded ? [] : ['append', 'overwrite']
    }
    if (model === 'DUPLICATE') {
      return ['overwrite']
    }
    if (model !== 'UNIQUE') {
      return []
    }
    return ['append', 'overwrite']
  }
  return ['append', 'upsert', 'overwrite']
}

export const formatTwoPartTableName = (table) => {
  if (!table || typeof table !== 'object') return ''
  const dbName = normalizeTrimmedString(table.dbName)
  const rawTableName = normalizeTrimmedString(table.tableName)
  if (dbName && rawTableName) {
    const dotIndex = rawTableName.indexOf('.')
    const actualTable = dotIndex >= 0 ? rawTableName.slice(dotIndex + 1).trim() : rawTableName
    return actualTable ? `${dbName}.${actualTable}` : dbName
  }
  const qualified = normalizeTrimmedString(table.qualifiedName)
  return qualified || rawTableName
}

export const splitTwoPartTableName = (value) => {
  const trimmed = normalizeTrimmedString(value)
  if (!trimmed) return { dbName: '', tableName: '' }
  const dotIndex = trimmed.indexOf('.')
  if (dotIndex < 0) return { dbName: '', tableName: trimmed }
  return {
    dbName: trimmed.slice(0, dotIndex).trim(),
    tableName: trimmed.slice(dotIndex + 1).trim()
  }
}

export const buildTableSearchParams = (clusterId, rawQuery, limit = 30) => {
  const query = normalizeTrimmedString(rawQuery)
  if (!clusterId || !query) return null
  const dotIndex = query.indexOf('.')
  if (dotIndex > 0) {
    const dbName = query.slice(0, dotIndex).trim()
    const tableKeyword = query.slice(dotIndex + 1).trim()
    if (dbName && tableKeyword) {
      return { clusterId, dbName, keyword: tableKeyword, limit }
    }
  }
  return { clusterId, keyword: query, limit }
}

const findNodePosition = (doc, path = []) => {
  if (!doc || !doc.contents) return { line: 1, col: 1 }
  let current = doc.contents
  for (const segment of path) {
    if (!current || typeof current !== 'object') break
    if (Array.isArray(current.items)) {
      if (typeof segment === 'number') {
        current = current.items[segment]
      } else {
        const pair = current.items.find((item) => item?.key?.value === segment)
        if (!pair) break
        current = pair.value || pair.key
      }
    } else {
      break
    }
  }
  const range = current?.range
  if (!Array.isArray(range) || typeof range[0] !== 'number') {
    return { line: 1, col: 1 }
  }
  return offsetToLineCol(doc.sourceText || '', range[0])
}

const offsetToLineCol = (text, offset) => {
  const safeOffset = Math.max(0, Math.min(offset, text.length))
  let line = 1
  let col = 1
  for (let i = 0; i < safeOffset; i += 1) {
    if (text[i] === '\n') {
      line += 1
      col = 1
    } else {
      col += 1
    }
  }
  return { line, col }
}

const makeError = (message, line = 1, col = 1) => ({
  ok: false,
  error: {
    message,
    line,
    col
  }
})

const checkAllowedKeys = (obj, allowedSet, prefix, doc, path) => {
  for (const key of Object.keys(obj)) {
    if (!allowedSet.has(key)) {
      const pos = findNodePosition(doc, [...path, key])
      return makeError(`未知字段 ${prefix ? `${prefix}.${key}` : key}`, pos.line, pos.col)
    }
  }
  return null
}

const ensureOptionalString = (value, fieldPath, doc, path) => {
  if (value === null || value === undefined) return { ok: true, value: '' }
  if (typeof value !== 'string') {
    const pos = findNodePosition(doc, path)
    return makeError(`${fieldPath} 必须为字符串`, pos.line, pos.col)
  }
  return { ok: true, value: value.trim() }
}

const ensurePositiveInt = (value, fieldPath, doc, path) => {
  if (value === null || value === undefined) return { ok: true, value: null }
  if (typeof value !== 'number' || !Number.isInteger(value) || value <= 0) {
    const pos = findNodePosition(doc, path)
    return makeError(`${fieldPath} 必须为正整数`, pos.line, pos.col)
  }
  return { ok: true, value }
}

const findTagStartOffset = (rawText, node) => {
  const startOffset = Array.isArray(node.range) && typeof node.range[0] === 'number' ? node.range[0] : 0
  if (typeof rawText !== 'string' || !rawText) return startOffset
  const tagIdx = rawText.lastIndexOf('!', startOffset)
  if (tagIdx < 0) return startOffset
  let cursor = tagIdx
  while (cursor > 0 && rawText[cursor - 1] === '!') {
    cursor -= 1
  }
  return cursor
}

const findUnsupportedTag = (node, rawText) => {
  if (!node || typeof node !== 'object') return null
  if (node.tag) {
    const pos = offsetToLineCol(rawText, findTagStartOffset(rawText, node))
    return makeError(`不支持的 YAML 标签 ${node.tag}，请使用普通对象、数组或标量`, pos.line, pos.col)
  }
  if (isPair(node)) {
    return findUnsupportedTag(node.key, rawText) || findUnsupportedTag(node.value, rawText)
  }
  if (isMap(node) || isSeq(node)) {
    for (const item of node.items || []) {
      const found = findUnsupportedTag(item, rawText)
      if (found) return found
    }
  }
  return null
}

/**
 * 解析 YAML 或 JSON 格式的批同步定义。
 * 拒绝语法错误、重复键、多文档、显式/自定义标签及非法结构，并给出 1-based 行列位置。
 */
export const parseBatchSyncDefinition = (rawText) => {
  if (typeof rawText !== 'string' || !rawText.trim()) {
    return makeError('同步定义不能为空', 1, 1)
  }

  const doc = parseDocument(rawText, {
    uniqueKeys: true,
    strict: true
  })
  doc.sourceText = rawText

  if (doc.errors && doc.errors.length > 0) {
    const first = doc.errors[0]
    const pos = first.linePos?.[0] || { line: 1, col: 1 }
    const headline = String(first.message || 'YAML/JSON 语法错误').split('\n')[0]
    const message = first.code === 'DUPLICATE_KEY'
      ? `存在重复键：${headline}`
      : headline
    return makeError(message, pos.line || 1, pos.col || 1)
  }

  const tagErr = findUnsupportedTag(doc.contents, rawText)
  if (tagErr) return tagErr

  if (doc.warnings && doc.warnings.length > 0) {
    const firstWarning = doc.warnings[0]
    const pos = firstWarning.linePos?.[0] || { line: 1, col: 1 }
    const headline = String(firstWarning.message || '不支持的 YAML 语法').split('\n')[0]
    return makeError(headline, pos.line || 1, pos.col || 1)
  }

  let raw
  try {
    raw = doc.toJS()
  } catch (error) {
    return makeError(error?.message || '同步定义解析失败', 1, 1)
  }

  if (!isPlainObject(raw)) {
    return makeError('同步定义根节点必须为对象（mapping）', 1, 1)
  }

  const topKeyErr = checkAllowedKeys(raw, TOP_LEVEL_KEYS, '', doc, [])
  if (topKeyErr) return topKeyErr

  const normalized = {}

  if (raw.source !== undefined && raw.source !== null) {
    if (!isPlainObject(raw.source)) {
      const pos = findNodePosition(doc, ['source'])
      return makeError('source 必须为对象', pos.line, pos.col)
    }
    const sourceKeyErr = checkAllowedKeys(raw.source, SOURCE_KEYS, 'source', doc, ['source'])
    if (sourceKeyErr) return sourceKeyErr

    const ds = ensureOptionalString(raw.source.datasource, 'source.datasource', doc, ['source', 'datasource'])
    if (!ds.ok) return ds
    const table = ensureOptionalString(raw.source.table, 'source.table', doc, ['source', 'table'])
    if (!table.ok) return table
    const where = ensureOptionalString(raw.source.where, 'source.where', doc, ['source', 'where'])
    if (!where.ok) return where

    const sourceObj = {}
    if (ds.value) sourceObj.datasource = ds.value
    if (table.value) sourceObj.table = table.value
    if (where.value) sourceObj.where = where.value
    normalized.source = sourceObj
  }

  if (raw.target !== undefined && raw.target !== null) {
    if (!isPlainObject(raw.target)) {
      const pos = findNodePosition(doc, ['target'])
      return makeError('target 必须为对象', pos.line, pos.col)
    }
    const targetKeyErr = checkAllowedKeys(raw.target, TARGET_KEYS, 'target', doc, ['target'])
    if (targetKeyErr) return targetKeyErr

    const ds = ensureOptionalString(raw.target.datasource, 'target.datasource', doc, ['target', 'datasource'])
    if (!ds.ok) return ds
    const table = ensureOptionalString(raw.target.table, 'target.table', doc, ['target', 'table'])
    if (!table.ok) return table
    const writeMode = ensureOptionalString(raw.target.writeMode, 'target.writeMode', doc, ['target', 'writeMode'])
    if (!writeMode.ok) return writeMode
    const lowerWriteMode = writeMode.value ? writeMode.value.toLowerCase() : ''
    if (lowerWriteMode && !WRITE_MODES.includes(lowerWriteMode)) {
      const pos = findNodePosition(doc, ['target', 'writeMode'])
      return makeError(`不支持的 writeMode: ${writeMode.value}，仅支持 append、upsert、overwrite`, pos.line, pos.col)
    }

    const partitionColumn = ensureOptionalString(
      raw.target.partitionColumn,
      'target.partitionColumn',
      doc,
      ['target', 'partitionColumn']
    )
    if (!partitionColumn.ok) return partitionColumn

    let primaryKeys = null
    if (raw.target.primaryKeys !== undefined && raw.target.primaryKeys !== null) {
      if (!Array.isArray(raw.target.primaryKeys)) {
        const pos = findNodePosition(doc, ['target', 'primaryKeys'])
        return makeError('target.primaryKeys 必须为字符串数组', pos.line, pos.col)
      }
      primaryKeys = []
      for (let i = 0; i < raw.target.primaryKeys.length; i += 1) {
        const item = raw.target.primaryKeys[i]
        if (typeof item !== 'string' || !item.trim()) {
          const pos = findNodePosition(doc, ['target', 'primaryKeys', i])
          return makeError('target.primaryKeys 每项必须为非空字符串', pos.line, pos.col)
        }
        primaryKeys.push(item.trim())
      }
    }

    const targetObj = {}
    if (ds.value) targetObj.datasource = ds.value
    if (table.value) targetObj.table = table.value
    if (lowerWriteMode) targetObj.writeMode = lowerWriteMode
    if (partitionColumn.value) targetObj.partitionColumn = partitionColumn.value
    if (primaryKeys && primaryKeys.length > 0) targetObj.primaryKeys = primaryKeys
    normalized.target = targetObj
  }

  if (raw.columns !== undefined && raw.columns !== null) {
    if (!Array.isArray(raw.columns)) {
      const pos = findNodePosition(doc, ['columns'])
      return makeError('columns 必须为数组', pos.line, pos.col)
    }
    const normalizedColumns = []
    for (let i = 0; i < raw.columns.length; i += 1) {
      const item = raw.columns[i]
      if (!isPlainObject(item)) {
        const pos = findNodePosition(doc, ['columns', i])
        return makeError(`columns[${i}] 必须为对象（含 source 与 target）`, pos.line, pos.col)
      }
      const colKeyErr = checkAllowedKeys(item, COLUMN_KEYS, `columns[${i}]`, doc, ['columns', i])
      if (colKeyErr) return colKeyErr

      const srcCol = ensureOptionalString(item.source, `columns[${i}].source`, doc, ['columns', i, 'source'])
      if (!srcCol.ok) return srcCol
      const tgtCol = ensureOptionalString(item.target, `columns[${i}].target`, doc, ['columns', i, 'target'])
      if (!tgtCol.ok) return tgtCol
      if (!srcCol.value || !tgtCol.value) {
        const pos = findNodePosition(doc, ['columns', i])
        return makeError(`columns[${i}] 的 source 与 target 均不能为空`, pos.line, pos.col)
      }
      normalizedColumns.push({ source: srcCol.value, target: tgtCol.value })
    }
    if (normalizedColumns.length > 0) {
      normalized.columns = normalizedColumns
    }
  }

  if (raw.settings !== undefined && raw.settings !== null) {
    if (!isPlainObject(raw.settings)) {
      const pos = findNodePosition(doc, ['settings'])
      return makeError('settings 必须为对象', pos.line, pos.col)
    }
    const settingsKeyErr = checkAllowedKeys(raw.settings, SETTINGS_KEYS, 'settings', doc, ['settings'])
    if (settingsKeyErr) return settingsKeyErr

    const parallelism = ensurePositiveInt(
      raw.settings.parallelism,
      'settings.parallelism',
      doc,
      ['settings', 'parallelism']
    )
    if (!parallelism.ok) return parallelism
    const batchSize = ensurePositiveInt(
      raw.settings.batchSize,
      'settings.batchSize',
      doc,
      ['settings', 'batchSize']
    )
    if (!batchSize.ok) return batchSize

    const settingsObj = {}
    if (parallelism.value !== null) settingsObj.parallelism = parallelism.value
    if (batchSize.value !== null) settingsObj.batchSize = batchSize.value
    if (Object.keys(settingsObj).length > 0) {
      normalized.settings = settingsObj
    }
  }

  return { ok: true, value: normalized }
}

/**
 * 将外部 BatchSyncConfig 模型转为表单可编辑状态。
 * 严格保留原始语义：不静默补写缺失的 writeMode，也不丢弃与模式不匹配的字段。
 */
export const toBatchSyncFormState = (config) => {
  const base = createEmptyBatchSyncFormState()
  if (!isPlainObject(config)) return base

  if (isPlainObject(config.source)) {
    base.source.datasource = normalizeTrimmedString(config.source.datasource)
    base.source.table = normalizeTrimmedString(config.source.table)
    base.source.where = normalizeTrimmedString(config.source.where)
  }

  if (isPlainObject(config.target)) {
    base.target.datasource = normalizeTrimmedString(config.target.datasource)
    base.target.table = normalizeTrimmedString(config.target.table)
    const writeMode = normalizeTrimmedString(config.target.writeMode).toLowerCase()
    base.target.writeMode = writeMode
    base.target.partitionColumn = normalizeTrimmedString(config.target.partitionColumn)
    base.target.primaryKeys = Array.isArray(config.target.primaryKeys)
      ? config.target.primaryKeys.map((item) => normalizeTrimmedString(item)).filter(Boolean)
      : []
  } else {
    base.target.writeMode = ''
  }

  if (Array.isArray(config.columns)) {
    base.columns = config.columns
      .filter((item) => isPlainObject(item))
      .map((item) => ({
        source: normalizeTrimmedString(item.source),
        target: normalizeTrimmedString(item.target)
      }))
  }

  if (isPlainObject(config.settings)) {
    const parallelism = Number(config.settings.parallelism)
    const batchSize = Number(config.settings.batchSize)
    base.settings.parallelism = Number.isInteger(parallelism) && parallelism > 0
      ? parallelism
      : DEFAULT_PARALLELISM
    base.settings.batchSize = Number.isInteger(batchSize) && batchSize > 0
      ? batchSize
      : DEFAULT_BATCH_SIZE
  }

  return base
}

/**
 * 从表单状态构造规范的外部 BatchSyncConfig 对象（仅名称，无内部 ID）。
 * 不静默补写缺失的 writeMode，也不静默丢弃 partitionColumn / primaryKeys。
 */
export const buildBatchSyncConfigFromForm = (state) => {
  const source = {
    datasource: normalizeTrimmedString(state?.source?.datasource),
    table: normalizeTrimmedString(state?.source?.table)
  }
  const where = normalizeTrimmedString(state?.source?.where)
  if (where) source.where = where

  const writeMode = normalizeTrimmedString(state?.target?.writeMode).toLowerCase()
  const target = {
    datasource: normalizeTrimmedString(state?.target?.datasource),
    table: normalizeTrimmedString(state?.target?.table)
  }
  if (writeMode) {
    target.writeMode = writeMode
  }
  const partitionColumn = normalizeTrimmedString(state?.target?.partitionColumn)
  if (partitionColumn) {
    target.partitionColumn = partitionColumn
  }
  const primaryKeys = Array.isArray(state?.target?.primaryKeys)
    ? state.target.primaryKeys.map((k) => normalizeTrimmedString(k)).filter(Boolean)
    : []
  if (primaryKeys.length > 0) {
    target.primaryKeys = primaryKeys
  }

  const config = { source, target }

  const columns = Array.isArray(state?.columns)
    ? state.columns
      .map((item) => ({
        source: normalizeTrimmedString(item?.source),
        target: normalizeTrimmedString(item?.target)
      }))
      .filter((item) => item.source || item.target)
    : []
  if (columns.length > 0) {
    config.columns = columns
  }

  const settings = {}
  const parallelism = Number(state?.settings?.parallelism)
  const batchSize = Number(state?.settings?.batchSize)
  settings.parallelism = Number.isInteger(parallelism) && parallelism > 0
    ? parallelism
    : DEFAULT_PARALLELISM
  settings.batchSize = Number.isInteger(batchSize) && batchSize > 0
    ? batchSize
    : DEFAULT_BATCH_SIZE
  config.settings = settings

  return config
}

export const formatBatchSyncYaml = (config) => {
  const clean = isPlainObject(config) ? config : buildBatchSyncConfigFromForm(createEmptyBatchSyncFormState())
  return stringify(clean, {
    indent: 2,
    lineWidth: 0
  }).trimEnd()
}

export const validateBatchSyncConfigForSubmit = (config, options = {}) => {
  if (!isPlainObject(config)) return '请配置 SeaTunnel 同步定义'
  const source = config.source || {}
  const target = config.target || {}
  if (!normalizeTrimmedString(source.datasource)) return '请选择源数据源'
  if (!normalizeTrimmedString(source.table)) return '请选择源表'
  if (!normalizeTrimmedString(target.datasource)) return '请选择目标数据源'
  if (!normalizeTrimmedString(target.table)) return '请选择目标表'

  if (options.sourceIsSynced !== undefined && options.sourceIsSynced !== null && Number(options.sourceIsSynced) !== 1) {
    return '源表尚未采集物理元数据，不可用于 SeaTunnel 同步'
  }
  if (options.targetIsSynced !== undefined && options.targetIsSynced !== null && Number(options.targetIsSynced) !== 1) {
    return '目标表尚未采集物理元数据，不可用于 SeaTunnel 同步'
  }

  const writeMode = normalizeTrimmedString(target.writeMode).toLowerCase()
  if (!WRITE_MODES.includes(writeMode)) {
    return '请选择有效的写入模式（append / upsert / overwrite）'
  }

  if (options.sourceType && options.targetType && !isAllowedSyncDirection(options.sourceType, options.targetType)) {
    return '仅支持 MySQL/PostgreSQL → Doris 与 Doris → MySQL/PostgreSQL 同步方向'
  }

  const partitionColumn = normalizeTrimmedString(target.partitionColumn)
  if (normalizeEngineType(options.targetType) === 'DORIS') {
    if (writeMode === 'upsert') {
      return 'Doris 目标不支持 upsert 写入模式，请使用 Unique Key 表配合 append 模式'
    }
    const targetTableModel = normalizeEngineType(options.targetTableModel)
    if (options.targetMetaLoaded && !targetTableModel) {
      return `当前 Doris 目标表 ${target.table} 缺少表模型元数据（tableModel），请重新采集该表元数据后再保存`
    }
    if (writeMode === 'append') {
      if (targetTableModel && targetTableModel !== 'UNIQUE') {
        return targetTableModel === 'DUPLICATE'
          ? 'Doris 目标使用 append 模式时仅支持 UNIQUE 模型表，当前 DUPLICATE 模型表仅支持 overwrite 模式'
          : `Doris 目标使用 append 模式时仅支持 UNIQUE 模型表，当前表模型为 ${targetTableModel}`
      }
    } else if (writeMode === 'overwrite') {
      if (targetTableModel && targetTableModel !== 'UNIQUE' && targetTableModel !== 'DUPLICATE') {
        return `Doris 目标使用 overwrite 模式时仅支持 UNIQUE 或 DUPLICATE 模型表，当前表模型为 ${targetTableModel}`
      }
    }
  }

  if (writeMode === 'overwrite' && !partitionColumn) {
    return 'overwrite 模式必须指定切片列（partitionColumn）'
  }
  if (writeMode === 'upsert' && (!Array.isArray(target.primaryKeys) || target.primaryKeys.length === 0)) {
    return 'upsert 模式必须指定至少一个主键列（primaryKeys）'
  }
  if (writeMode !== 'overwrite' && partitionColumn) {
    return 'partitionColumn 仅用于 overwrite 写入模式'
  }
  if (writeMode !== 'upsert' && Array.isArray(target.primaryKeys) && target.primaryKeys.length > 0) {
    return 'primaryKeys 仅用于 upsert 写入模式'
  }

  if (normalizeEngineType(options.targetType) === 'DORIS' && writeMode === 'overwrite' && options.targetMetaLoaded) {
    const targetTableModel = normalizeEngineType(options.targetTableModel)
    if (targetTableModel === 'UNIQUE') {
      const keyCols = parseDorisKeyColumns(options.targetKeyColumns)
      if (keyCols.length === 0) {
        return `Doris UNIQUE 模型目标表 ${target.table} 缺少 Unique Key 列元数据（keyColumns），请重新采集该表元数据后再保存`
      }
      if (!keyCols.some((col) => col.toLowerCase() === partitionColumn.toLowerCase())) {
        return `Doris UNIQUE 模型目标表 ${target.table} 使用 overwrite 模式时，切片列 ${partitionColumn} 必须是该表 Unique Key 列之一（当前 Unique Key 列：${keyCols.join(', ')}）`
      }
    }
    const partInfo = extractSingleDorisPartitionColumn(options.targetPartitionColumn)
    if (partInfo.partitioned) {
      if (!partInfo.singleColumn) {
        return `Doris 分区目标表 ${target.table} 的分区定义为多列或表达式（${partInfo.raw}），不支持通过单切片列 overwrite 自动删除分区数据`
      }
      if (partInfo.singleColumn.toLowerCase() !== partitionColumn.toLowerCase()) {
        return `Doris 分区目标表 ${target.table} 使用 overwrite 模式时，切片列 ${partitionColumn} 必须与表的分区列一致（当前分区列：${partInfo.singleColumn}）`
      }
    }
  }

  if (Array.isArray(config.columns)) {
    for (const item of config.columns) {
      if (!normalizeTrimmedString(item?.source) || !normalizeTrimmedString(item?.target)) {
        return '列映射中的源列和目标列均不能为空'
      }
    }
  }

  return ''
}
