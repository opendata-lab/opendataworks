import request from '@/utils/request'

export const dataBackupApi = {
  getSettings: () => request.get('/v1/data-backup/settings'),
  updateSettings: data => request.put('/v1/data-backup/settings', data),
  listScopes: (params = {}) => request.get('/v1/data-backup/scopes', { params }),
  saveScope: data => request.put('/v1/data-backup/scopes', data),
  removeScope: id => request.delete(`/v1/data-backup/scopes/${id}`),
  listRuns: (params = {}) => request.get('/v1/data-backup/runs', { params }),
  getRunDetail: id => request.get(`/v1/data-backup/runs/${id}`),
  retryRun: id => request.post(`/v1/data-backup/runs/${id}/retry`)
}

// 空间管理员的备份记录（只读，只含当前空间能看到的库）和表详情的备份状态
export const spaceBackupApi = {
  summary: spaceId => request.get(`/v1/spaces/${spaceId}/data-backup/summary`),
  listRuns: (spaceId, params = {}) => request.get(`/v1/spaces/${spaceId}/data-backup/runs`, { params }),
  getRunDetail: (spaceId, id) => request.get(`/v1/spaces/${spaceId}/data-backup/runs/${id}`),
  tableStatus: tableId => request.get(`/v1/tables/${tableId}/backup-status`)
}
