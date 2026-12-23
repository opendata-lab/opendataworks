export const DEFAULT_DOLPHIN_FLAG = 'YES'

export const normalizeDolphinFlag = (value) => {
  const normalized = typeof value === 'string' ? value.trim().toUpperCase() : ''
  return normalized === 'NO' ? 'NO' : 'YES'
}

const normalizeOptionalText = (value) => {
  if (typeof value !== 'string') return value ?? null
  const trimmed = value.trim()
  return trimmed ? trimmed : null
}

const normalizeWorkflowId = (value) => {
  if (value === undefined || value === null || value === '') return null
  return value
}

const normalizeOptionalId = (value) => {
  if (value === undefined || value === null || value === '') return null
  const num = Number(value)
  return Number.isFinite(num) && num > 0 ? num : null
}

export const createDefaultTaskModel = () => ({
  id: null,
  taskName: '',
  taskDesc: '',
  taskCode: '',
  taskType: 'batch',
  engine: 'dolphin',
  dolphinNodeType: 'SQL',
  dolphinFlag: DEFAULT_DOLPHIN_FLAG,
  spaceDatasourceId: null,
  datasourceName: '',
  datasourceType: null,
  taskSql: '',
  lineageManual: 0,
  scheduleCron: '',
  priority: 5,
  owner: '',
  clusterId: null,
  database: '',
  workflowId: null,
  syncConfig: null
})

export const findDatasourceOption = (options, datasourceName) => {
  const normalizedName = normalizeOptionalText(datasourceName)
  if (!normalizedName || !Array.isArray(options)) return null

  return options.find((item) => normalizeOptionalText(item?.name) === normalizedName) || null
}

export const syncTaskDatasourceType = (task, options = []) => {
  if (!task || typeof task !== 'object') return null

  const normalizedName = normalizeOptionalText(task.datasourceName)
  task.datasourceName = normalizedName || ''
  if (!normalizedName) {
    task.datasourceType = null
    return null
  }

  const option = findDatasourceOption(options, normalizedName)
  if (option?.type != null) {
    task.datasourceType = normalizeOptionalText(option.type)
  } else {
    task.datasourceType = normalizeOptionalText(task.datasourceType)
  }
  return option
}

export const buildTaskPayload = (task) => {
  const {
    taskGroupName: _taskGroupName,
    warnings: _warnings,
    targetDatasourceName: _targetDatasourceName,
    sourceTable: _sourceTable,
    targetTable: _targetTable,
    columnMapping: _columnMapping,
    ...rawTaskPayload
  } = task || {}
  const normalizedNodeType = String(rawTaskPayload.dolphinNodeType || '').trim().toUpperCase()
  const isBatchSync = normalizedNodeType === 'SEATUNNEL'
  const isSql = normalizedNodeType === 'SQL'
  const payload = {
    ...rawTaskPayload,
    workflowId: normalizeWorkflowId(rawTaskPayload.workflowId),
    dolphinFlag: normalizeDolphinFlag(rawTaskPayload.dolphinFlag),
    spaceDatasourceId: isSql ? normalizeOptionalId(rawTaskPayload.spaceDatasourceId) : null,
    datasourceName: isSql ? normalizeOptionalText(rawTaskPayload.datasourceName) : null,
    datasourceType: isSql ? normalizeOptionalText(rawTaskPayload.datasourceType) : null,
    syncConfig: isBatchSync ? (rawTaskPayload.syncConfig || null) : null
  }
  if (isBatchSync) {
    payload.taskSql = null
  }
  if (!payload.datasourceName) {
    payload.datasourceType = null
  }
  return payload
}

export const resolveTaskWorkflowId = (savedTask, payload, draftTask) => {
  const candidates = [
    savedTask?.workflowId,
    savedTask?.task?.workflowId,
    payload?.task?.workflowId,
    draftTask?.workflowId
  ]
  for (const value of candidates) {
    const id = Number(value)
    if (Number.isFinite(id) && id > 0) return id
  }
  return null
}

export const shouldPromptUnboundWorkflowGuidance = (workflowId, options = {}) => {
  return !workflowId && options.fromRelatedTask === true
}

export const buildTaskSaveSuccessMessage = (isEdit, workflowId, options = {}) => {
  const action = isEdit ? '更新' : '创建'
  if (workflowId) {
    return `${action}成功，工作流有变化`
  }
  if (shouldPromptUnboundWorkflowGuidance(workflowId, options)) {
    return `${action}成功，请绑定工作流后发布上线`
  }
  return `${action}成功`
}
