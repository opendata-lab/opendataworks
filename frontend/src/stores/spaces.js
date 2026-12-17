import { computed, ref, watch } from 'vue'
import { defineStore } from 'pinia'
import request from '@/utils/request'
import { useAuthStore } from './auth'

export const spaceRoles = { VIEWER: '只读', DEVELOPER: '开发', ADMIN: '空间管理员' }
export const canWriteSpace = space => space.role === 'DEVELOPER' || space.role === 'ADMIN'

export const useSpaceStore = defineStore('spaces', () => {
  const auth = useAuthStore()
  const user = computed(() => auth.currentUser?.userId)
  const items = ref([])
  const lastId = ref('')
  const failed = ref(false)
  const draft = ref(null)
  const canDevelop = computed(() => items.value.some(canWriteSpace))
  const canWriteTables = computed(() => canDevelop.value)
  const find = id => items.value.find(item => String(item.id) === String(id))
  const key = () => 'odw.space.' + user.value
  let generation = 0

  watch(user, () => {
    generation++
    items.value = []
    lastId.value = ''
    draft.value = null
    failed.value = false
  }, { flush: 'sync' })

  function remember(id) {
    lastId.value = id ? String(id) : ''
    if (id) localStorage.setItem(key(), lastId.value)
    else localStorage.removeItem(key())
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
      failed.value = false
      remember(find(localStorage.getItem(key()))?.id)
    } catch {
      if (seq !== generation) return false
      items.value = []
      failed.value = true
    }
    return true
  }

  // Keep SQL and table selections in memory for one trip from Studio or lineage.
  function createTask(router, initialData) {
    draft.value = initialData
    router.push({ path: '/spaces', query: { createTask: '1' } })
  }

  return { items, lastId, failed, draft, canDevelop, canWriteTables, find, remember, refresh, manageable, createTask }
})

export function destination(space, query) {
  const spaceId = String(space.id)
  if (query.createTask) return { path: '/workflows', query: { spaceId, tab: 'tasks', createTask: '1' } }
  if (query.integration) return { path: '/integration', query: { spaceId } }
  return { path: '/workflows', query: { spaceId } }
}

export async function checkSpaces(to, from) {
  const spaces = useSpaceStore()
  if (!to.query.createTask) spaces.draft = null
  if (!to.meta.space && !['Spaces', 'DataStudio', 'Lineage', 'TableDetail'].includes(to.name)) return
  if (!to.meta.space && to.name !== 'Spaces' && from.path === to.path) return
  if (!await spaces.refresh()) return false
  if (to.name === 'Spaces') {
    const [only] = spaces.items
    if (!to.query.switch && !useAuthStore().isAdmin && spaces.items.length === 1 && (!to.query.createTask || spaces.canDevelop))
      return destination(only, to.query)
  }
  if (!to.meta.space) return
  const id = to.query.spaceId ?? (spaces.lastId || (spaces.items.length === 1 && spaces.items[0].id))
  if (!spaces.find(id)) return { path: '/spaces', query: to.name === 'Integration' ? { integration: '1' } : {} }
  if (!to.query.spaceId) return { path: to.path, query: { ...to.query, spaceId: String(id) } }
}
