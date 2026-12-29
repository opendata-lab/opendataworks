import request from '@/utils/request'

const withCluster = (clusterId) =>
  clusterId === null || clusterId === undefined ? {} : { params: { clusterId } }
const METADATA_SYNC_TIMEOUT = 10 * 60 * 1000

export const tableApi = {
  refresh(clusterId, database, tableName) {
    return request.post('/v1/tables/refresh', null, { params: { clusterId, database, tableName } })
  },

  globalSearch(keyword, signal, spaceId) {
    return request.get('/v1/tables/search', { params: { keyword, spaceId }, signal })
  },

  // 获取表列表
  list(params) {
    return request.get('/v1/tables', { params })
  },

  // 获取所有表


  // 获取所有数据库列表
  listDatabases(clusterId = null) {
    return request.get('/v1/tables/databases', {
      params: clusterId === null || clusterId === undefined ? {} : { clusterId }
    })
  },

  // 根据数据库获取表列表
  listByDatabase(database, sortField, sortOrder, clusterId = null) {
    return request.get('/v1/tables/by-database', {
      params: {
        database,
        sortField,
        sortOrder,
        ...(clusterId === null || clusterId === undefined ? {} : { clusterId })
      }
    })
  },

  // 获取表详情
  getById(id) {
    return request.get(`/v1/tables/${id}`)
  },

  getDetail(id) {
    return request.get(`/v1/tables/${id}/detail`, { errorNotification: 'silent' })
  },

  // 获取表字段
  getFields(id) {
    return request.get(`/v1/tables/${id}/fields`)
  },

  // 创建字段
  createField(tableId, data, clusterId = null) {
    return request.post(`/v1/tables/${tableId}/fields`, data, withCluster(clusterId))
  },

  // 更新字段
  updateField(tableId, fieldId, data, clusterId = null) {
    return request.put(`/v1/tables/${tableId}/fields/${fieldId}`, data, withCluster(clusterId))
  },

  // 删除字段
  deleteField(tableId, fieldId, clusterId = null) {
    return request.delete(`/v1/tables/${tableId}/fields/${fieldId}`, withCluster(clusterId))
  },

  // 获取表关联任务
  getTasks(id) {
    return request.get(`/v1/tables/${id}/tasks`)
  },

  // 获取表的上下游
  getLineage(id) {
    return request.get(`/v1/tables/${id}/lineage`)
  },

  // 搜索表下拉选项
  searchOptions(params) {
    return request.get('/v1/tables/options', { params })
  },

  // 获取表统计信息
  getStatistics(id, clusterId = null, forceRefresh = false) {
    return request.get(`/v1/tables/${id}/statistics`, {
      params: { clusterId, forceRefresh }
    })
  },

  // 获取表访问统计（Doris 层面）
  getAccessStats(id, params = {}) {
    return request.get(`/v1/tables/${id}/access-stats`, { params })
  },

  // 获取数据库所有表的统计信息


  // 获取表统计历史记录
  getStatisticsHistory(id, limit = 30) {
    return request.get(`/v1/tables/${id}/statistics/history`, {
      params: { limit }
    })
  },

  // 获取最近7天统计历史


  // 获取最近30天统计历史


  // 获取表的DDL（建表语句）
  getTableDdl(id, clusterId = null) {
    return request.get(`/v1/tables/${id}/ddl`, {
      params: { clusterId }
    })
  },

  // 根据表名获取表的DDL（建表语句）
  getTableDdlByName(clusterId, database, tableName) {
    return request.get('/v1/tables/ddl/by-name', {
      params: { clusterId, database, tableName }
    })
  },

  // 统计疑似枚举列的实测取值分布（智能元数据用于校验枚举）
  profileColumnValues(id, clusterId = null) {
    return request.get(`/v1/tables/${id}/column-values`, {
      params: { clusterId },
      timeout: 120000,
      errorNotification: 'silent'
    })
  },

  // 字段剖析：只用当前空间的只读账号现查，结果不保存
  profileOptions(id) {
    return request.get(`/v1/tables/${id}/profile/options`, { errorNotification: 'silent' })
  },

  profilePreview(id, body) {
    return request.post(`/v1/tables/${id}/profile/preview`, body, { errorNotification: 'silent' })
  },

  profileRun(id, body, signal) {
    return request.post(`/v1/tables/${id}/profile/run`, body, { signal, timeout: 60000, errorNotification: 'silent' })
  },

  profileCancel(id, queryId) {
    return request.post(`/v1/tables/${id}/profile/cancel`, { queryId }, { errorNotification: 'silent' })
  },

  // 预览表数据
  previewTableData(id, clusterId = null, limit = 100) {
    return request.get(`/v1/tables/${id}/preview`, {
      params: { clusterId, limit }
    })
  },

  // 创建表


  // 更新表
  update(id, data, clusterId = null) {
    return request.put(`/v1/tables/${id}`, data, withCluster(clusterId))
  },

  // 删除表
  delete(id, confirmTableName) {
    return request.delete(`/v1/tables/${id}`, {
      params: { confirmTableName }
    })
  },

  // 获取表分区列表（分区名、范围、分桶、副本、大小、行数）
  listPartitions(id, clusterId = null, options = {}) {
    return request.get(`/v1/tables/${id}/partitions`, {
      ...options,
      params: clusterId === null || clusterId === undefined ? {} : { clusterId }
    })
  },

  // 查询表的生效新鲜度契约与最近一次结果
  getFreshness(id) {
    return request.get(`/v1/tables/${id}/freshness`)
  },

  // 保存（upsert）表级新鲜度契约
  saveFreshness(id, data) {
    return request.put(`/v1/tables/${id}/freshness`, data)
  },

  // 删除表级新鲜度契约
  deleteFreshness(id) {
    return request.delete(`/v1/tables/${id}/freshness`)
  },

  // 新鲜度检查结果历史
  freshnessHistory(id, limit = 20) {
    return request.get(`/v1/tables/${id}/freshness/history`, { params: { limit } })
  },

  // 修改表注释（同时更新Doris）
  updateComment(id, comment, clusterId = null) {
    return request.put(`/v1/tables/${id}/comment`, { comment }, {
      params: { clusterId }
    })
  },

  // 软删除表（重命名为 deprecated）
  softDelete(id, clusterId = null, confirmTableName) {
    return request.post(`/v1/tables/${id}/soft-delete`, null, {
      params: {
        ...(clusterId === null || clusterId === undefined ? {} : { clusterId }),
        confirmTableName
      }
    })
  },

  // 待删除表列表
  listPendingDeletion(clusterId = null) {
    return request.get('/v1/tables/pending-deletion', {
      params: clusterId === null || clusterId === undefined ? {} : { clusterId }
    })
  },

  // 恢复废弃表
  retentionDays() {
    return request.get('/v1/settings/recycle-bin')
  },

  saveRetentionDays(days) {
    return request.put('/v1/settings/recycle-bin', null, { params: { days } })
  },

  restore(id, clusterId = null, newName) {
    return request.post(`/v1/tables/${id}/restore`, null, {
      errorNotification: 'caller',
      params: { clusterId, newName }
    })
  },

  // 立即清理废弃表
  purgeNow(id, clusterId = null, confirmTableName) {
    return request.post(`/v1/tables/${id}/purge-now`, null, {
      params: {
        ...(clusterId === null || clusterId === undefined ? {} : { clusterId }),
        confirmTableName
      }
    })
  },

  // 稽核/比对 Doris 元数据（只检查差异，不同步）
  auditMetadata(clusterId = null) {
    return request.post('/v1/tables/audit-metadata', null, {
      params: { clusterId },
      timeout: METADATA_SYNC_TIMEOUT
    })
  },

  // 同步 Doris 元数据（全量同步）
  syncMetadata(clusterId = null) {
    return request.post('/v1/tables/sync-metadata', null, {
      params: { clusterId },
      timeout: METADATA_SYNC_TIMEOUT
    })
  },

  // 同步指定数据库的元数据
  syncDatabaseMetadata(database, clusterId = null) {
    return request.post(`/v1/tables/sync-metadata/database/${encodeURIComponent(database)}`, null, {
      params: { clusterId },
      timeout: METADATA_SYNC_TIMEOUT
    })
  },

  // 同步指定表的元数据
  syncTableMetadata(id, clusterId = null) {
    return request.post(`/v1/tables/${id}/sync-metadata`, null, {
      params: { clusterId },
      timeout: METADATA_SYNC_TIMEOUT
    })
  },

  // 按库表名同步指定表的元数据（用于平台尚未存在 tableId 的 Doris 表）
  syncTableMetadataByName(database, tableName, clusterId = null) {
    return request.post(
      `/v1/tables/sync-metadata/database/${encodeURIComponent(database)}/table/${encodeURIComponent(tableName)}`,
      null,
      {
        params: { clusterId },
        timeout: METADATA_SYNC_TIMEOUT
      }
    )
  },

  // 分页查询表元数据版本历史
  listVersions(id, params = {}) {
    return request.get(`/v1/tables/${id}/versions`, { params })
  },

  // 获取单个版本详情（含快照 JSON）
  getVersion(id, versionId) {
    return request.get(`/v1/tables/${id}/versions/${versionId}`)
  },

  // 对比两个元数据版本
  compareTableVersions(id, payload) {
    return request.post(`/v1/tables/${id}/versions/compare`, payload)
  }
}
