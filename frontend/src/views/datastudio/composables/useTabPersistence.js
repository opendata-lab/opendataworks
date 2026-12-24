import { computed, ref, unref, watch } from 'vue'

export const LEGACY_WORKSPACE_TABS_STORAGE_KEY = 'odw:datastudio:workspace-tabs:v1'
export const DEMO_WORKSPACE_TABS_STORAGE_KEY = 'odw:datastudio:workspace-tabs:demo-v1'
export const WORKSPACE_TABS_STORAGE_KEY_PREFIX = `${LEGACY_WORKSPACE_TABS_STORAGE_KEY}:user:`

export const resolvePlatformUserId = (user) => {
  const raw = user?.userId ?? user?.id
  if (raw === null || raw === undefined) return ''
  return String(raw).trim()
}

/**
 * 工作区 Tab 按「用户 + 空间」各存一份：切换空间时保存当前空间的 Tab、打开目标空间自己的 Tab，
 * 切回来时恢复，不会把上一个空间的表带到新空间里（那些表在新空间多半没有权限）。
 */
export const buildWorkspaceTabsStorageKey = ({ user, spaceId = '', isDemoMode = false } = {}) => {
  if (isDemoMode) {
    return DEMO_WORKSPACE_TABS_STORAGE_KEY
  }
  const userId = resolvePlatformUserId(user)
  const space = spaceId === null || spaceId === undefined ? '' : String(spaceId).trim()
  if (!userId) {
    return null
  }
  const userKey = `${WORKSPACE_TABS_STORAGE_KEY_PREFIX}${encodeURIComponent(userId)}`
  // 还没有选中空间时沿用按用户的键（和旧版一致）
  return space ? `${userKey}:space:${encodeURIComponent(space)}` : userKey
}

// Data Studio 工作区 Tab 状态的本地持久化（P2-2 F4）。
// - 按平台用户隔离 localStorage 键，未登录时不读写本地存储；
// - 首次加载清理旧版未隔离键，不迁移他人草稿；
// - 监听快照变化，去抖（250ms）写入 localStorage；
// - 恢复时按版本校验，重建 tabStates / openTabs / activeTab / queryTabCounter。
// 通过参数注入共享响应式状态与 createTabState，保持与组件同一引用，响应式不变。
export function useTabPersistence({
  openTabs,
  activeTab,
  tabStates,
  queryTabCounter,
  createTabState,
  storageKey,
  legacyStorageKeys = [],
}) {
  const isRestoringTabs = ref(false)
  let persistTabsTimer = null

  const resolveStorageKey = () => {
    const raw = typeof storageKey === 'function' ? storageKey() : unref(storageKey)
    const normalized = typeof raw === 'string' ? raw.trim() : ''
    return normalized || null
  }

  const dropLegacyKeys = () => {
    const activeKey = resolveStorageKey()
    const keys = Array.isArray(legacyStorageKeys) ? legacyStorageKeys : []
    keys.forEach((key) => {
      if (!key || key === activeKey) return
      try {
        localStorage.removeItem(key)
      } catch (error) {
        console.warn('清理旧版工作区 Tab 状态失败', error)
      }
    })
  }

  const cancelPendingPersist = () => {
    if (persistTabsTimer) {
      clearTimeout(persistTabsTimer)
      persistTabsTimer = null
    }
  }

  const tabsPersistSnapshot = computed(() => {
    const tabs = (Array.isArray(openTabs.value) ? openTabs.value : []).map((tab) => {
      const id = String(tab?.id ?? '')
      const state = id ? tabStates[id] : null
      return {
        id,
        kind: tab?.kind === 'query' ? 'query' : 'table',
        tableName: tab?.tableName || '',
        dbName: tab?.dbName || state?.table?.dbName || '',
        sourceId: tab?.sourceId || state?.table?.sourceId || '',
        sourceType: state?.table?.sourceType || '',
        tableId: state?.table?.id || null,
        sql: state?.query?.sql ?? '',
        querySourceId: state?.query?.sourceId,
        queryDatabase: state?.query?.dbName,
        limit: Number(state?.query?.limit ?? 200)
      }
    })
    return {
      version: 1,
      activeTab: String(activeTab.value || ''),
      tabs
    }
  })

  const persistTabsNow = (snapshot, targetKey = resolveStorageKey()) => {
    if (!targetKey) return
    try {
      const tabs = snapshot?.tabs || []
      if (!Array.isArray(tabs) || tabs.length === 0) {
        localStorage.removeItem(targetKey)
        return
      }
      localStorage.setItem(targetKey, JSON.stringify(snapshot))
    } catch (error) {
      console.warn('保存工作区 Tab 状态失败', error)
    }
  }

  const schedulePersistTabs = (snapshot) => {
    cancelPendingPersist()
    const targetKey = resolveStorageKey()
    if (!targetKey) return
    persistTabsTimer = setTimeout(() => {
      persistTabsTimer = null
      if (resolveStorageKey() !== targetKey) return
      persistTabsNow(snapshot, targetKey)
    }, 250)
  }

  const flushPersistTabs = (targetKey = resolveStorageKey()) => {
    cancelPendingPersist()
    if (!targetKey) return
    persistTabsNow(tabsPersistSnapshot.value, targetKey)
  }

  const restoreTabsFromStorage = () => {
    cancelPendingPersist()
    dropLegacyKeys()
    const targetKey = resolveStorageKey()
    if (!targetKey) return false

    let parsed = null
    try {
      const raw = localStorage.getItem(targetKey)
      if (!raw) return false
      parsed = JSON.parse(raw)
    } catch (error) {
      console.warn('读取工作区 Tab 状态失败', error)
      return false
    }

    if (!parsed || parsed.version !== 1 || !Array.isArray(parsed.tabs)) return false

    isRestoringTabs.value = true
    try {
      const nextTabs = []
      const existingKeys = Object.keys(tabStates)
      existingKeys.forEach((key) => delete tabStates[key])

      parsed.tabs.forEach((item) => {
        const id = String(item?.id ?? '')
        if (!id) return
        const kind = item?.kind === 'query' ? 'query' : 'table'
        const tabItem = {
          id,
          kind,
          tableName: String(item?.tableName ?? ''),
          dbName: String(item?.dbName ?? ''),
          sourceId: String(item?.sourceId ?? ''),
          sourceType: String(item?.sourceType ?? '')
        }

        const tablePayload =
          kind === 'query'
            ? { tableName: '', dbName: tabItem.dbName, sourceId: tabItem.sourceId, sourceType: tabItem.sourceType }
            : { id: item?.tableId || undefined, tableName: tabItem.tableName, dbName: tabItem.dbName, sourceId: tabItem.sourceId, sourceType: tabItem.sourceType }

        tabStates[id] = createTabState(tablePayload)
        if (typeof item?.sql === 'string') {
          tabStates[id].query.sql = item.sql
        }
        if (typeof item?.querySourceId === 'string') {
          tabStates[id].query.sourceId = item.querySourceId
        }
        if (typeof item?.queryDatabase === 'string') {
          tabStates[id].query.dbName = item.queryDatabase
        }
        if (Number.isFinite(Number(item?.limit))) {
          tabStates[id].query.limit = Number(item.limit)
        }

        nextTabs.push(tabItem)
      })

      openTabs.value = nextTabs

      const active = String(parsed?.activeTab ?? '')
      const activeExists = active && nextTabs.some((tab) => String(tab.id) === active)
      activeTab.value = activeExists ? active : (nextTabs[0] ? String(nextTabs[0].id) : '')

      const maxQueryIndex = nextTabs
        .filter((tab) => tab.kind === 'query')
        .map((tab) => {
          const match = String(tab.tableName || '').match(/(\d+)$/)
          return match ? Number(match[1]) : 0
        })
        .reduce((max, val) => (Number.isFinite(val) ? Math.max(max, val) : max), 0)
      queryTabCounter.value = maxQueryIndex ? maxQueryIndex + 1 : 1

      return true
    } finally {
      isRestoringTabs.value = false
    }
  }

  watch(
    tabsPersistSnapshot,
    (snapshot) => {
      if (isRestoringTabs.value) return
      schedulePersistTabs(snapshot)
    },
    { deep: true, flush: 'sync' }
  )

  return {
    isRestoringTabs,
    tabsPersistSnapshot,
    flushPersistTabs,
    cancelPendingPersist,
    restoreTabsFromStorage,
  }
}
