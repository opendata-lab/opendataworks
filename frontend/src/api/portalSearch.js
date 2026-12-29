import request from '@/utils/request'

export const CATALOG_SORT_OPTIONS = [
  { value: 'default', label: '默认排序' },
  { value: 'hot_desc', label: '近 30 天访问：从高到低' },
  { value: 'hot_asc', label: '近 30 天访问：从低到高' },
  { value: 'updated_desc', label: '最近更新优先' },
  { value: 'name', label: '表名 A → Z' }
]

const cleanParams = (params = {}) =>
  Object.fromEntries(Object.entries(params).filter(([, v]) => v !== undefined && v !== null && v !== ''))

export const portalSearchApi = {
  search: (params = {}, signal) =>
    request.get('/v1/portal/search', { params: cleanParams(params), signal, errorNotification: 'silent' }),
  catalogTree: (params = {}, signal) =>
    request.get('/v1/portal/catalog/tree', { params: cleanParams(params), signal, errorNotification: 'silent' }),
  catalogTables: (params = {}, signal) => {
    const query = cleanParams({
      ...params,
      favoriteOnly: params.favoriteOnly ? true : undefined,
      sort: params.sort && params.sort !== 'default' ? params.sort : undefined
    })
    return request.get('/v1/portal/catalog/tables', { params: query, signal, errorNotification: 'silent' })
  }
}
