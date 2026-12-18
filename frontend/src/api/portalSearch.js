import request from '@/utils/request'

const cleanParams = (params = {}) =>
  Object.fromEntries(Object.entries(params).filter(([, v]) => v !== undefined && v !== null && v !== ''))

export const portalSearchApi = {
  search: (params = {}, signal) =>
    request.get('/v1/portal/search', { params: cleanParams(params), signal, errorNotification: 'silent' }),
  catalogTree: (params = {}, signal) =>
    request.get('/v1/portal/catalog/tree', { params: cleanParams(params), signal, errorNotification: 'silent' }),
  catalogTables: (params = {}, signal) =>
    request.get('/v1/portal/catalog/tables', { params: cleanParams(params), signal, errorNotification: 'silent' })
}
