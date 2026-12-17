import request from '@/utils/request'
import { getActiveSpaceId } from '@/utils/spaceScope'

// Studio uses one clientQueryId per editor tab and invalidates superseded runs.
const runs = new Map()
const scoped = (config, spaceId) => ({ ...config, params: { ...config.params, spaceId } })

export const dataQueryApi = {
  analyze(data, config = {}) {
    const spaceId = getActiveSpaceId()
    runs.set(data.clientQueryId, spaceId)
    return request.post('/v1/data-query/analyze', data, {
      timeout: 30000, errorNotification: 'silent', ...scoped(config, spaceId)
    })
  },

  async execute(data, config = {}) {
    const spaceId = runs.get(data.clientQueryId) ?? getActiveSpaceId()
    const result = await request.post('/v1/data-query/execute', data, {
      timeout: 300000, errorNotification: 'silent', ...scoped(config, spaceId)
    })
    for (const set of result.resultSets || []) set.executedSpaceId = spaceId
    return result
  },

  stop(data, config = {}) {
    return request.post('/v1/data-query/stop', data, {
      timeout: 10000, errorNotification: 'silent', ...scoped(config, runs.get(data.clientQueryId))
    })
  },

  releaseTab(id) {
    runs.delete(String(id))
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
