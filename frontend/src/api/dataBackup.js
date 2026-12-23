import request from '@/utils/request'

export const dataBackupApi = {
  getSettings() {
    return request.get('/v1/data-backup/settings')
  },
  updateSettings(data) {
    return request.put('/v1/data-backup/settings', data)
  },
  estimate(data) {
    return request.post('/v1/data-backup/estimate', data || {})
  },
  listScopes(params = {}) {
    return request.get('/v1/data-backup/scopes', { params })
  },
  saveScope(data) {
    return request.put('/v1/data-backup/scopes', data)
  },
  removeScope(id) {
    return request.delete(`/v1/data-backup/scopes/${id}`)
  },
  listRuns(params = {}) {
    return request.get('/v1/data-backup/runs', { params })
  },
  getRunDetail(id) {
    return request.get(`/v1/data-backup/runs/${id}`)
  },
  retryRun(id) {
    return request.post(`/v1/data-backup/runs/${id}/retry`)
  }
}
