import { beforeEach, describe, expect, it, vi } from 'vitest'

const requestMock = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  put: vi.fn(),
  patch: vi.fn(),
  delete: vi.fn()
}))

vi.mock('@/utils/request', () => ({
  default: requestMock
}))

import { usersApi } from '../users'

describe('usersApi 契约测试', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('服务账号筛选与 Token 生命周期使用账号 API', async () => {
    await usersApi.list({ accountType: 'SERVICE', enabled: true })
    expect(requestMock.get).toHaveBeenLastCalledWith('/v1/users', { params: { accountType: 'SERVICE', enabled: true } })
    await usersApi.listTokens(7)
    expect(requestMock.get).toHaveBeenLastCalledWith('/v1/users/7/tokens')
    await usersApi.createToken(7, { name: '问数', expiresInDays: 90 })
    expect(requestMock.post).toHaveBeenLastCalledWith('/v1/users/7/tokens', { name: '问数', expiresInDays: 90 })
    await usersApi.revokeToken(7, 19)
    expect(requestMock.delete).toHaveBeenLastCalledWith('/v1/users/7/tokens/19')
  })

  it('usersApi 支持按空间筛选与用户空间接口', async () => {
    await usersApi.list({ keyword: 'alice', enabled: true, spaceId: '3' })
    expect(requestMock.get).toHaveBeenCalledWith('/v1/users', {
      params: { keyword: 'alice', enabled: true, spaceId: '3' }
    })

    await usersApi.list({ spaceId: 'none' })
    expect(requestMock.get).toHaveBeenLastCalledWith('/v1/users', {
      params: { spaceId: 'none' }
    })

    await usersApi.list({ keyword: '', enabled: '', spaceId: '' })
    expect(requestMock.get).toHaveBeenLastCalledWith('/v1/users', {
      params: {}
    })

    await usersApi.create({
      username: 'alice',
      nickname: 'Alice',
      email: 'alice@example.com',
      password: 'password123',
      role: 'user',
      enabled: true
    })
    expect(requestMock.post).toHaveBeenCalledWith(
      '/v1/users',
      {
        username: 'alice',
        nickname: 'Alice',
        email: 'alice@example.com',
        password: 'password123',
        role: 'user',
        enabled: true
      },
      {}
    )

    await usersApi.update(12, { nickname: 'Alice2', email: '', role: 'admin', enabled: false })
    expect(requestMock.patch).toHaveBeenCalledWith(
      '/v1/users/12',
      { nickname: 'Alice2', email: '', role: 'admin', enabled: false },
      {}
    )

    await usersApi.resetPassword(12, { password: 'newpassword123' })
    expect(requestMock.post).toHaveBeenCalledWith(
      '/v1/users/12/reset-password',
      { password: 'newpassword123' },
      {}
    )

    await usersApi.remove(12)
    expect(requestMock.delete).toHaveBeenCalledWith('/v1/users/12', {})

    await usersApi.spaces(12)
    expect(requestMock.get).toHaveBeenLastCalledWith('/v1/users/12/spaces', {})

    await usersApi.mySpaces()
    expect(requestMock.get).toHaveBeenLastCalledWith('/v1/me/spaces', {})
  })
})
