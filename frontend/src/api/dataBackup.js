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
