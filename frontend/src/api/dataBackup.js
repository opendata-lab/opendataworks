import request from '@/utils/request'

export const dataBackupApi = {
  getSettings: () => request.get('/v1/data-backup/settings'),
  updateSettings: data => request.put('/v1/data-backup/settings', data),
  listScopes: (params = {}) => request.get('/v1/data-backup/scopes', { params }),
  saveScope: data => request.put('/v1/data-backup/scopes', data),
  removeScope: id => request.delete(`/v1/data-backup/scopes/${id}`),
  listRuns: (params = {}) => request.get('/v1/data-backup/runs', { params }),
  getRunDetail: id => request.get(`/v1/data-backup/runs/${id}`),
  retryRun: id => request.post(`/v1/data-backup/runs/${id}/retry`),
  runNow: scopeId => request.post(`/v1/data-backup/scopes/${scopeId}/run`),
  // 需要人工处理的恢复：平台管理员核实后解除保护
  resolveRestore: id => request.post(`/v1/data-backup/runs/${id}/resolve`)
}

// 空间管理员的备份记录（只读，只含当前空间能看到的库）和表详情的备份状态
export const spaceBackupApi = {
  summary: spaceId => request.get(`/v1/spaces/${spaceId}/data-backup/summary`),
  listRuns: (spaceId, params = {}) => request.get(`/v1/spaces/${spaceId}/data-backup/runs`, { params }),
  getRunDetail: (spaceId, id) => request.get(`/v1/spaces/${spaceId}/data-backup/runs/${id}`),
  tableStatus: tableId => request.get(`/v1/tables/${tableId}/backup-status`),
  // 恢复（空间管理员）
  restoreTables: spaceId => request.get(`/v1/spaces/${spaceId}/data-backup/restore-tables`),
  restorePoints: (spaceId, params, config = {}) => request.get(`/v1/spaces/${spaceId}/data-backup/restore-points`, { params, ...config }),
  restorePreview: (spaceId, body) => request.post(`/v1/spaces/${spaceId}/data-backup/restore-preview`, body),
  manualSql: (spaceId, body, targetDb) => request.post(`/v1/spaces/${spaceId}/data-backup/manual-sql`, body, { params: { targetDb } }),
  restore: (spaceId, body) => request.post(`/v1/spaces/${spaceId}/data-backup/restores`, body)
}
