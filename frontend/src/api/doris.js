import request from '@/utils/request'

export function spaceDatasourceApi(spaceId) {
  const base = `/v1/spaces/${spaceId}/datasources`
  return {
    list: () => request.get(base),
    getById: id => request.get(`${base}/${id}`),
    create: data => request.post(base, data),
    update: (id, data) => request.put(`${base}/${id}`, data),
    remove: id => request.delete(`${base}/${id}`),
    setDefault: id => request.post(`${base}/${id}/default`),
    accountSql: () => request.post(`${base}/account-sql`, null, { params: { sourceType: 'DORIS' } })
  }
}

export const dorisClusterApi = {

  types() { return request.get('/v1/datasource-types') },
  defaultQuery(id, database, tableName) {
    return request.get(`/v1/doris-clusters/${id}/default-query`, { params: { database, tableName } })
  },
  list() {
    return request.get('/v1/doris-clusters')
  },
  permissionSummary() {
    return request.get('/v1/doris-clusters/permission-summary')
  },

  getById(id) {
    return request.get(`/v1/doris-clusters/${id}`)
  },

  create(data) {
    return request.post('/v1/doris-clusters', data)
  },

  update(id, data) {
    return request.put(`/v1/doris-clusters/${id}`, data)
  },

  remove(id) {
    return request.delete(`/v1/doris-clusters/${id}`)
  },

  setDefault(id) {
    return request.post(`/v1/doris-clusters/${id}/default`)
  },

  testConnection(id) {
    return request.post(`/v1/doris-clusters/${id}/test`)
  },

  metadataScope(id, database) {
    return request.get(`/v1/doris-clusters/${id}/metadata-scope`, {
      params: database ? { database } : {}, errorNotification: 'silent'
    })
  },

  saveMetadataSyncConfig(id, data) {
    return request.put(`/v1/doris-clusters/${id}/metadata-sync-config`, data)
  },

  getDatabases(id) {
    return request.get(`/v1/doris-clusters/${id}/databases`)
  },

  getTables(id, dbName, params = {}) {
    return request.get(`/v1/doris-clusters/${id}/databases/${dbName}/tables`, { params })
  },

  searchSchemaObjects(id, params = {}) {
    return request.get(`/v1/doris-clusters/${id}/schema-objects`, { params })
  },

  getColumns(id, dbName, tableName) {
    return request.get(
      `/v1/doris-clusters/${id}/databases/${encodeURIComponent(dbName)}/tables/${encodeURIComponent(tableName)}/columns`
    )
  },

  getSchemaObjectCounts(id, params = {}) {
    return request.get(`/v1/doris-clusters/${id}/schema-object-counts`, { params })
  },

  getSyncHistory(id, params = {}) {
    return request.get(`/v1/doris-clusters/${id}/sync-history`, { params })
  },

  getSyncHistoryDetail(id, runId) {
    return request.get(`/v1/doris-clusters/${id}/sync-history/${runId}`)
  },

  listSchemaBackups(id) {
    return request.get(`/v1/doris-clusters/${id}/schema-backups`)
  },

  getSchemaBackup(id, schema) {
    return request.get(`/v1/doris-clusters/${id}/schema-backups/${encodeURIComponent(schema)}`)
  },

  saveSchemaBackup(id, schema, data) {
    return request.put(`/v1/doris-clusters/${id}/schema-backups/${encodeURIComponent(schema)}`, data)
  },

  triggerSchemaBackup(id, schema) {
    return request.post(`/v1/doris-clusters/${id}/schema-backups/${encodeURIComponent(schema)}/backup`)
  },

  listSchemaSnapshots(id, schema) {
    return request.get(`/v1/doris-clusters/${id}/schema-backups/${encodeURIComponent(schema)}/snapshots`)
  },

  restoreSchemaSnapshot(id, schema, data) {
    return request.post(`/v1/doris-clusters/${id}/schema-backups/${encodeURIComponent(schema)}/restore`, data)
  }
}
