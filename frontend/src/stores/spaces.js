import { computed, ref, watch } from 'vue'
import { defineStore } from 'pinia'
import request from '@/utils/request'
import { useAuthStore } from './auth'

export const spaceRoles = { VIEWER: '只读', DEVELOPER: '开发', ADMIN: '空间管理员' }
export const spaceShortRoles = { VIEWER: '只读', DEVELOPER: '开发', ADMIN: '管理员' }
export const canWriteSpace = space => space.role === 'DEVELOPER' || space.role === 'ADMIN'
export const isSpaceAdmin = space => space?.role === 'ADMIN'

export const useSpaceStore = defineStore('spaces', () => {
  const auth = useAuthStore()
  const user = computed(() => auth.currentUser?.userId)
  const items = ref([])
  const lastId = ref('')
  const loaded = ref(false)
  const failed = ref(false)
  const draft = ref(null)
  // Published by the admin center's space settings for the top-bar selector; null elsewhere.
  const adminSpaces = ref(null)
  const adminSelected = ref(null)
  const find = id => items.value.find(item => String(item.id) === String(id))
  const currentSpaceId = computed(() => {
    if (lastId.value && find(lastId.value)) return String(lastId.value)
    if (items.value.length) return String(items.value[0].id)
    return ''
  })
  const current = computed(() => find(currentSpaceId.value) || null)
  // Business actions follow the role in the current space; canAdmin (any space) only decides
  // whether the admin center is shown.
  const canDevelop = computed(() => !!current.value && canWriteSpace(current.value))
  const canWriteTables = computed(() => current.value?.role === 'ADMIN')
  const canAdmin = computed(() => items.value.some(space => space.role === 'ADMIN'))
  const key = () => 'odw.space.' + user.value
  let generation = 0

  watch(user, () => {
    generation++
    items.value = []
    lastId.value = ''
    loaded.value = false
    draft.value = null
    failed.value = false
    adminSpaces.value = null
    adminSelected.value = null
  }, { flush: 'sync' })

  function remember(id) {
    lastId.value = id ? String(id) : ''
    if (id && user.value) localStorage.setItem(key(), lastId.value)
    else if (user.value) localStorage.removeItem(key())
  }

  async function manageable() {
    const owner = user.value
    if (!owner) return []
    const rows = await request.get('/v1/spaces/manageable', { skipAuthRefresh: true })
    return owner === user.value ? rows : []
  }

  async function refresh() {
    if (!user.value) return false
    const seq = ++generation
    try {
      const rows = await request.get('/v1/spaces', { skipAuthRefresh: true })
      if (seq !== generation) return false
      items.value = rows
      // A different browser tab may have changed the saved preference.
      if (!loaded.value) lastId.value = String(find(localStorage.getItem(key()))?.id ?? '')
      loaded.value = true
      failed.value = false
    } catch {
      if (seq !== generation) return false
      items.value = []
      loaded.value = true
      failed.value = true
    }
    return true
  }

  // Keep SQL and table selections in memory for one trip from Studio or lineage.
  function createTask(router, initialData) {
    draft.value = initialData
    const target = current.value
    const query = target
      ? { spaceId: String(target.id), createTask: '1' }
      : { createTask: '1' }
    router.push({ path: '/tasks', query })
  }

  return {
    items, lastId, loaded, failed, draft, adminSpaces, adminSelected,
    currentSpaceId, current,
    canDevelop, canAdmin, canWriteTables,
    find, remember, refresh, manageable, createTask
  }
})

export function destination(space, query = {}) {
  const spaceId = String(space.id)
  if (query.createTask) return { path: '/tasks', query: { spaceId, createTask: '1' } }
  if (query.integration) return { path: '/integration', query: { spaceId } }
  if (typeof query.redirect === 'string' && query.redirect.startsWith('/') && !query.redirect.startsWith('//')) {
    try {
      const url = new URL(query.redirect, 'http://local')
      const params = Object.fromEntries(url.searchParams.entries())
      return { path: url.pathname, query: { ...params, spaceId } }
    } catch {
      // Fall back to default destination if redirect URL is malformed.
    }
  }
  return { path: '/datastudio', query: { spaceId } }
}

export async function checkSpaces(to, from) {
  const spaces = useSpaceStore()
  if (!to.query.createTask) spaces.draft = null
  if (!to.meta.space) {
    if (!spaces.loaded) await spaces.refresh()
    return
  }
  if (!await spaces.refresh()) return false
  const requested = to.query.spaceId
  if (requested) {
    if (typeof requested === 'string' && spaces.find(requested)) spaces.remember(requested)
    return
  }
  const id = (spaces.lastId && spaces.find(spaces.lastId) ? spaces.lastId : spaces.items[0]?.id)
  if (!id) return
  spaces.remember(id)
  return { path: to.path, query: { ...to.query, spaceId: String(id) } }
}
