import request from '@/utils/request'

export const usersApi = {
  list(params = {}, config = {}) {
    const query = {}
    if (params.keyword !== undefined && params.keyword !== null && params.keyword !== '') {
      query.keyword = params.keyword
    }
    if (params.enabled !== undefined && params.enabled !== null && params.enabled !== '') {
      query.enabled = params.enabled
    }
    if (params.accountType) query.accountType = params.accountType
    if (params.spaceId !== undefined && params.spaceId !== null && params.spaceId !== '') {
      query.spaceId = params.spaceId
    }
    return request.get('/v1/users', { ...config, params: query })
  },

  create(data, config = {}) {
    return request.post('/v1/users', data, config)
  },

  update(id, data, config = {}) {
    return request.patch(`/v1/users/${id}`, data, config)
  },

  resetPassword(id, data, config = {}) {
    const payload = typeof data === 'string' ? { password: data } : data
    return request.post(`/v1/users/${id}/reset-password`, payload, config)
  },

  spaces(id, config = {}) {
    return request.get(`/v1/users/${id}/spaces`, config)
  },

  mySpaces(config = {}) {
    return request.get('/v1/me/spaces', config)
  },

  listTokens(id) { return request.get(`/v1/users/${id}/tokens`) },
  createToken(id, data) { return request.post(`/v1/users/${id}/tokens`, data) },
  revokeToken(id, tokenId) { return request.delete(`/v1/users/${id}/tokens/${tokenId}`) },
  mcpToolCatalog() { return request.get('/v1/users/mcp-tools') },
  getMcpTools(id) { return request.get(`/v1/users/${id}/mcp-tools`) },
  saveMcpTools(id, data) { return request.put(`/v1/users/${id}/mcp-tools`, data) },

  remove(id, config = {}) {
    return request.delete(`/v1/users/${id}`, config)
  }
}

export default usersApi
