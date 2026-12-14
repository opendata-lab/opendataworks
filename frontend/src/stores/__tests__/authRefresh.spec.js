import { ref } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const authApiMock = vi.hoisted(() => ({ me: vi.fn(), login: vi.fn(), logout: vi.fn() }))
vi.mock('@/api/auth', () => ({ authApi: authApiMock }))

import { useAuthStore } from '@/stores/auth'
import { createAuthGuard } from '@/router'
import {
  attachWindowReturnAuthRefresh,
  createIdentityRefresh,
  setUnauthorizedHandler
} from '@/utils/authRedirect'

describe('live auth identity refresh', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    setActivePinia(createPinia())
    setUnauthorizedHandler(null)
  })

  it('refreshes role changes, deduplicates concurrent calls, and handles 401/500/logout races', async () => {
    const authStore = useAuthStore()
    authStore.initialized = true
    authStore.currentUser = { userId: '2', username: 'analyst', role: 'user' }

    let resolveMe
    authApiMock.me.mockImplementationOnce(() => new Promise((r) => { resolveMe = r }))
    const pending = Promise.all([authStore.refreshMe(), authStore.refreshMe()])
    expect(authApiMock.me).toHaveBeenCalledTimes(1)
    resolveMe({ userId: '2', username: 'analyst', role: 'admin' })
    await pending
    expect(authStore.isAdmin).toBe(true)

    authApiMock.me.mockRejectedValueOnce({ response: { status: 500 } })
    await authStore.refreshMe()
    expect(authStore.isAdmin).toBe(true)

    authApiMock.me.mockRejectedValueOnce({ response: { status: 401 } })
    await authStore.refreshMe()
    expect(authStore.isLoggedIn).toBe(false)

    // 登出后才返回的旧 /auth/me 响应不覆盖空登录态
    authStore.currentUser = { userId: '2', username: 'analyst', role: 'user' }
    authApiMock.me.mockImplementationOnce(() => new Promise((r) => { resolveMe = r }))
    authApiMock.logout.mockResolvedValueOnce(null)
    const inflight = authStore.refreshMe()
    await authStore.logout()
    resolveMe({ userId: '2', username: 'analyst', role: 'admin' })
    await inflight
    expect(authStore.currentUser).toBeNull()
  })

  it('refreshes auth store in router guard when entering admin/management views', async () => {
    const authStore = useAuthStore()
    const guard = createAuthGuard(() => authStore)
    authStore.initialized = true
    authStore.currentUser = { userId: '2', username: 'analyst', role: 'user' }

    expect(await guard({ path: '/datastudio', fullPath: '/datastudio', meta: {} })).toBe(true)
    expect(authApiMock.me).not.toHaveBeenCalled()

    authApiMock.me.mockResolvedValueOnce({ userId: '2', username: 'analyst', role: 'admin' })
    expect(await guard({ path: '/settings', fullPath: '/settings?tab=users', meta: { refreshAuth: true } })).toBe(true)
    expect(authStore.isAdmin).toBe(true)

    authApiMock.me.mockResolvedValueOnce({ userId: '2', username: 'analyst', role: 'user' })
    expect(await guard({ path: '/metadata-sync', fullPath: '/metadata-sync', meta: { admin: true } })).toBe('/lineage')
    expect(authStore.isAdmin).toBe(false)
  })

  it('refreshes once after window hidden -> visible/focus and enforces demotion or 401', async () => {
    const authStore = useAuthStore()
    authStore.initialized = true
    authStore.currentUser = { userId: '2', username: 'analyst', role: 'admin' }

    const router = {
      currentRoute: ref({ path: '/metadata-sync', fullPath: '/metadata-sync', meta: { admin: true } }),
      replace: vi.fn().mockResolvedValue(undefined)
    }
    const unauthorized = vi.fn()
    setUnauthorizedHandler(unauthorized)

    const listeners = { doc: new Map(), win: new Map() }
    const fakeDoc = {
      visibilityState: 'visible',
      addEventListener: (ev, fn) => listeners.doc.set(ev, fn),
      removeEventListener: (ev) => listeners.doc.delete(ev)
    }
    const fakeWin = {
      addEventListener: (ev, fn) => listeners.win.set(ev, fn),
      removeEventListener: (ev) => listeners.win.delete(ev)
    }
    const detach = attachWindowReturnAuthRefresh(createIdentityRefresh({ router, authStore }), {
      targetWindow: fakeWin,
      targetDocument: fakeDoc
    })

    listeners.win.get('focus')()
    expect(authApiMock.me).not.toHaveBeenCalled()

    authApiMock.me.mockResolvedValueOnce({ userId: '2', username: 'analyst', role: 'user' })
    fakeDoc.visibilityState = 'hidden'
    listeners.doc.get('visibilitychange')()
    fakeDoc.visibilityState = 'visible'
    listeners.doc.get('visibilitychange')()
    listeners.win.get('focus')()
    await vi.waitFor(() => expect(router.replace).toHaveBeenCalledWith('/lineage'))
    expect(authApiMock.me).toHaveBeenCalledTimes(1)

    authApiMock.me.mockRejectedValueOnce({ response: { status: 401 } })
    fakeDoc.visibilityState = 'hidden'
    listeners.doc.get('visibilitychange')()
    fakeDoc.visibilityState = 'visible'
    listeners.win.get('focus')()
    await vi.waitFor(() => expect(unauthorized).toHaveBeenCalledTimes(1))

    detach()
    expect(listeners.doc.size + listeners.win.size).toBe(0)
  })
})
