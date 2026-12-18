import request from '@/utils/request'

export function spaceDatasourceApi(spaceId) {
  const base = `/v1/spaces/${spaceId}/datasources`
  return {
    list: () => request.get(base),
    options: () => request.get(`${base}/options`),
    getById: id => request.get(`${base}/${id}`),
    create: data => request.post(base, data),
    update: (id, data) => request.put(`${base}/${id}`, data),
    remove: id => request.delete(`${base}/${id}`),
    setDefault: id => request.post(`${base}/${id}/default`),
    accountSql: () => request.post(`${base}/account-sql`, null, { params: { sourceType: 'DORIS' } }),
    collection: () => request.get(`${base}/collection`),
    collect: id => request.post(`${base}/${id}/collect`)
  }
}

export const computeSourceApi = {
  spaceDatasources: () => request.get('/v1/compute-sources/space-datasources'),
  options: () => request.get('/v1/compute-sources/options'),
  list: () => request.get('/v1/compute-sources'),
  getById: id => request.get(`/v1/compute-sources/${id}`),
  create: data => request.post('/v1/compute-sources', data),
  update: (id, data) => request.put(`/v1/compute-sources/${id}`, data),
  remove: id => request.delete(`/v1/compute-sources/${id}`),
  setDefault: id => request.post(`/v1/compute-sources/${id}/default`),
  testConnection: id => request.post(`/v1/compute-sources/${id}/test`),
  metadataScope: (id, database) => request.get(`/v1/compute-sources/${id}/metadata-scope`, {
    params: database ? { database } : {}, errorNotification: 'silent'
  }),
  saveMetadataSyncConfig: (id, data) => request.put(`/v1/compute-sources/${id}/metadata-sync-config`, data),
  getSyncHistory: (id, params = {}) => request.get(`/v1/compute-sources/${id}/sync-history`, { params }),
  getSyncHistoryDetail: (id, runId) => request.get(`/v1/compute-sources/${id}/sync-history/${runId}`),
  auditMetadata: id => request.post(`/v1/compute-sources/${id}/audit-metadata`),
  syncMetadata: id => request.post(`/v1/compute-sources/${id}/sync-metadata`),
  syncDatabaseMetadata: (id, db) => request.post(`/v1/compute-sources/${id}/sync-metadata/database/${encodeURIComponent(db)}`),
  syncTableMetadataByName: (id, db, table) => request.post(
    `/v1/compute-sources/${id}/sync-metadata/database/${encodeURIComponent(db)}/table/${encodeURIComponent(table)}`
  ),
  listSchemaBackups: id => request.get(`/v1/compute-sources/${id}/schema-backups`),
  getSchemaBackup: (id, schema) => request.get(`/v1/compute-sources/${id}/schema-backups/${encodeURIComponent(schema)}`),
  saveSchemaBackup: (id, schema, data) => request.put(`/v1/compute-sources/${id}/schema-backups/${encodeURIComponent(schema)}`, data),
  triggerSchemaBackup: (id, schema) => request.post(`/v1/compute-sources/${id}/schema-backups/${encodeURIComponent(schema)}/backup`),
  listSchemaSnapshots: (id, schema) => request.get(`/v1/compute-sources/${id}/schema-backups/${encodeURIComponent(schema)}/snapshots`),
  restoreSchemaSnapshot: (id, schema, data) => request.post(`/v1/compute-sources/${id}/schema-backups/${encodeURIComponent(schema)}/restore`, data)
}

export const dorisClusterApi = {

  types() { return request.get('/v1/datasource-types') },
  defaultQuery(id, database, tableName) {
    return request.get(`/v1/doris-clusters/${id}/default-query`, { params: { database, tableName } })
  },
  list() {
    return request.get('/v1/doris-clusters')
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
