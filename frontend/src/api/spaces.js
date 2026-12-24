import request from '@/utils/request'

/** 空间改名、删除（14 天回收期）和恢复 */
export const spaceLifecycleApi = {
  rename: (id, name) => request.put(`/v1/spaces/${id}`, { name }),
  deletionPreview: id => request.get(`/v1/spaces/${id}/deletion-preview`),
  remove: (id, confirmName) => request.delete(`/v1/spaces/${id}`, { data: { confirmName } }),
  deleted: () => request.get('/v1/spaces/deleted'),
  restore: id => request.post(`/v1/spaces/${id}/restore`)
}
