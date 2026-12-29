import request from '@/utils/request'

const cleanParams = (params = {}) => Object.fromEntries(
  Object.entries(params).filter(([, value]) => value !== undefined && value !== null && value !== '')
)

export const operationAuditApi = {
  listPlatform(params = {}) {
    return request.get('/v1/operation-audits', { params: cleanParams(params) })
  },

  detailPlatform(id) {
    return request.get(`/v1/operation-audits/${id}`)
  },

  exportPlatform(data = {}) {
    return request.post('/v1/operation-audits/export', cleanParams(data), {
      timeout: 180000,
      responseType: 'blob',
      rawResponse: true,
      errorNotification: 'caller'
    })
  },

  listSpace(spaceId, params = {}) {
    return request.get(`/v1/spaces/${spaceId}/operation-audits`, { params: cleanParams(params) })
  },

  detailSpace(spaceId, id) {
    return request.get(`/v1/spaces/${spaceId}/operation-audits/${id}`)
  }
}
