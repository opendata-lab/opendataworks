import request from '@/utils/request'

const listeners = new Set()
export const onFavoriteChanged = (fn) => { listeners.add(fn); return () => listeners.delete(fn) }
export const emitFavoriteChanged = (payload) => listeners.forEach((fn) => { try { fn(payload) } catch {} })

export const personalObjectsApi = {
  list: (kind = 'recent', limit = 10, signal) =>
    request.get('/v1/portal/me/objects', { params: { kind, limit }, signal, errorNotification: 'silent' }),
  getState: (ref, signal) =>
    request.get('/v1/portal/me/objects/state', { params: { type: ref.type, id: ref.id, spaceId: ref.spaceId }, signal, errorNotification: 'silent' }),
  recordVisit: (ref) =>
    request.post('/v1/portal/me/visits', ref, { errorNotification: 'silent' }),
  async setFavorite(ref, enabled) {
    const res = await request.put('/v1/portal/me/favorite',
      { type: ref.type, id: ref.id, spaceId: ref.spaceId, enabled: Boolean(enabled) },
      { errorNotification: 'silent' })
    emitFavoriteChanged({ ref: res?.ref || ref, favorite: Boolean(res?.favorite ?? enabled) })
    return res
  },
  recoverQuery: (id, spaceId, signal) =>
    request.get(`/v1/portal/me/queries/${encodeURIComponent(id)}`, { params: { spaceId }, signal, errorNotification: 'silent' })
}
