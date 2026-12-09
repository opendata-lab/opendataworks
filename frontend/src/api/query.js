import request from '@/utils/request'

export const dataQueryApi = {
  analyze(data, config = {}) {
    return request.post('/v1/data-query/analyze', data, { timeout: 30000, errorNotification: 'silent', ...config })
  },

  execute(data, config = {}) {
    return request.post('/v1/data-query/execute', data, { timeout: 300000, errorNotification: 'silent', ...config })
  },

  stop(data, config = {}) {
    return request.post('/v1/data-query/stop', data, { timeout: 10000, errorNotification: 'silent', ...config })
  },

  // 返回原始 axios 响应（data 为 Blob），以便读取文件名与截断响应头
  exportFile(data, config = {}) {
    return request.post('/v1/data-query/export', data, {
      timeout: 335000,
      responseType: 'blob',
      rawResponse: true,
      errorNotification: 'caller',
      ...config
    })
  },

  history(params) {
    return request.get('/v1/data-query/history', { params })
  }
}
