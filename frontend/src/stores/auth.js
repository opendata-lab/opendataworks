import { defineStore } from 'pinia'
import { authApi } from '@/api/auth'

const inFlightByStore = new WeakMap()
const versionByStore = new WeakMap()

const bumpVersion = (store) => {
  versionByStore.set(store, (versionByStore.get(store) || 0) + 1)
  inFlightByStore.delete(store)
}

const loadIdentity = (store, { preserveOnTransientError }) => {
  const existing = inFlightByStore.get(store)
  if (existing) return existing
  const version = versionByStore.get(store) || 0
  const pending = (async () => {
    try {
      const user = await authApi.me()
      if (version === (versionByStore.get(store) || 0)) store.currentUser = user
    } catch (error) {
      if (version === (versionByStore.get(store) || 0)) {
        if (!preserveOnTransientError || !store.initialized || error?.response?.status === 401) {
          store.currentUser = null
        }
      }
    } finally {
      if (version === (versionByStore.get(store) || 0)) store.initialized = true
      if (inFlightByStore.get(store) === pending) inFlightByStore.delete(store)
    }
    return store.currentUser
  })()
  inFlightByStore.set(store, pending)
  return pending
}

export const useAuthStore = defineStore('auth', {
  state: () => ({
    currentUser: null,
    // 是否已尝试过恢复会话（避免路由守卫重复请求 /auth/me）
    initialized: false
  }),

  getters: {
    isLoggedIn: (state) => !!state.currentUser,
    isAdmin: (state) => state.currentUser?.role === 'admin'
  },

  actions: {
    fetchMe() {
      return loadIdentity(this, { preserveOnTransientError: false })
    },

    // 刷新当前身份：401 清空登录态，临时网络/服务异常保留现有身份
    refreshMe() {
      return loadIdentity(this, { preserveOnTransientError: true })
    },

    async login(username, password) {
      bumpVersion(this)
      this.currentUser = await authApi.login({ username, password })
      this.initialized = true
      return this.currentUser
    },

    // 会话过期（401）：已确定未登录，initialized 保持 true 避免再探一次 /auth/me
    markSessionExpired() {
      bumpVersion(this)
      this.currentUser = null
      this.initialized = true
    },

    async logout() {
      bumpVersion(this)
      await authApi.logout()
      this.currentUser = null
    }
  }
})
