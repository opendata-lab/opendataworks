import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const { handleForbidden, handleUnauthorized, messageError } = vi.hoisted(() => ({
  handleForbidden: vi.fn(),
  handleUnauthorized: vi.fn(),
  messageError: vi.fn()
}))

vi.mock('@/utils/authRedirect', () => ({ handleForbidden, handleUnauthorized }))
vi.mock('@/demo/runtime', () => ({ isDemoMode: false }))
vi.mock('@/demo/mockServer', () => ({ demoAdapter: vi.fn() }))
vi.mock('element-plus', () => ({ ElMessage: { error: messageError } }))

import { createPinia, setActivePinia } from 'pinia'
import { notifyError } from '@/utils/errorNotification'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import { registerSpaceIdGetter } from '@/utils/spaceScope'
import request from '../request'

const originalAdapter = request.defaults.adapter

const createHttpError = (config, status, data = {}, extra = {}) => {
  const error = new Error(extra.message ?? `Request failed with status code ${status}`)
  error.config = config
  error.response = { status, data, config }
  Object.assign(error, extra)
  return error
}

const catchRequestError = async (promise) => {
  try {
    await promise
  } catch (error) {
    return error
  }
  throw new Error('Expected request to reject')
}

describe('request interceptor and errorNotification contract', () => {
  beforeEach(() => {
    handleForbidden.mockClear()
    handleUnauthorized.mockClear()
    messageError.mockClear()
  })

  afterEach(() => {
    request.defaults.adapter = originalAdapter
  })

  it('unwraps response.data when envelope code is 200', async () => {
    request.defaults.adapter = async (config) => ({
      status: 200,
      config,
      headers: {},
      data: { code: 200, data: { id: 7, name: 'wf_demo' }, message: 'ok' }
    })

    const data = await request.get('/v1/workflows/7')
    expect(data).toEqual({ id: 7, name: 'wf_demo' })
    expect(messageError).not.toHaveBeenCalled()
  })

  it('returns the full response object when rawResponse is true', async () => {
    const blob = new Blob(['a,b\n1,2'], { type: 'text/csv' })
    request.defaults.adapter = async (config) => ({
      status: 200,
      config,
      headers: { 'content-disposition': 'attachment; filename="orders.csv"' },
      data: blob
    })

    const response = await request.post('/v1/data-query/export', {}, {
      responseType: 'blob',
      rawResponse: true,
      errorNotification: 'caller'
    })
    expect(response.data).toBe(blob)
    expect(response.headers['content-disposition']).toContain('orders.csv')
    expect(messageError).not.toHaveBeenCalled()
  })

  describe.each([
    ['default', undefined, 1, false],
    ['caller', 'caller', 0, true],
    ['silent', 'silent', 0, false]
  ])('HTTP 400 with envelope code 500 (%s mode)', (_label, mode, expectedInterceptorToasts, callerCanNotify) => {
    it('handles notification, preserves original error identity, and rewrites message', async () => {
      let emittedError = null
      request.defaults.adapter = (config) => {
        emittedError = createHttpError(
          config,
          400,
          { code: 500, message: '工作流名称已存在' },
          { code: 'ERR_BAD_REQUEST' }
        )
        return Promise.reject(emittedError)
      }

      const config = mode ? { errorNotification: mode } : {}
      const caught = await catchRequestError(request.post('/v1/workflows', {}, config))

      expect(caught).toBe(emittedError)
      expect(caught.code).toBe('ERR_BAD_REQUEST')
      expect(caught.response.status).toBe(400)
      expect(caught.response.data).toEqual({ code: 500, message: '工作流名称已存在' })
      expect(caught.config.url).toBe('/v1/workflows')
      expect(caught.message).toBe('工作流名称已存在')
      expect(messageError).toHaveBeenCalledTimes(expectedInterceptorToasts)
      if (expectedInterceptorToasts === 1) {
        expect(messageError).toHaveBeenCalledWith('工作流名称已存在')
      }

      const notifiedByCaller = notifyError(caught, { fallback: '保存失败' })
      expect(notifiedByCaller).toBe(callerCanNotify)
      expect(messageError).toHaveBeenCalledTimes(expectedInterceptorToasts + (callerCanNotify ? 1 : 0))
    })
  })

  describe.each([
    ['default', undefined, 1, false],
    ['caller', 'caller', 0, true],
    ['silent', 'silent', 0, false]
  ])('HTTP 200 with non-200 envelope (%s mode)', (_label, mode, expectedInterceptorToasts, callerCanNotify) => {
    it('shares one Error object between interceptor notification and rejection', async () => {
      request.defaults.adapter = async (config) => ({
        status: 200,
        config,
        headers: {},
        data: { code: 500, data: null, message: '数据源连接池已满' }
      })

      const config = mode ? { errorNotification: mode } : {}
      const caught = await catchRequestError(request.get('/v1/workflows/1/freshness', config))

      expect(caught).toBeInstanceOf(Error)
      expect(caught.message).toBe('数据源连接池已满')
      expect(caught.response.status).toBe(200)
      expect(caught.response.data.code).toBe(500)
      expect(caught.config.url).toBe('/v1/workflows/1/freshness')
      expect(messageError).toHaveBeenCalledTimes(expectedInterceptorToasts)
      if (expectedInterceptorToasts === 1) {
        expect(messageError).toHaveBeenCalledWith('数据源连接池已满')
      }

      const notifiedByCaller = notifyError(caught)
      expect(notifiedByCaller).toBe(callerCanNotify)
      expect(messageError).toHaveBeenCalledTimes(expectedInterceptorToasts + (callerCanNotify ? 1 : 0))
    })
  })

  it('notifies network errors without response and preserves original object', async () => {
    let emittedError = null
    request.defaults.adapter = (config) => {
      emittedError = Object.assign(new Error('Network Error'), { config, code: 'ERR_NETWORK' })
      return Promise.reject(emittedError)
    }

    const caught = await catchRequestError(request.get('/v1/tables'))
    expect(caught).toBe(emittedError)
    expect(messageError).toHaveBeenCalledTimes(1)
    expect(messageError).toHaveBeenCalledWith('Network Error')
    expect(notifyError(caught)).toBe(false)
  })

  it('notifies request timeouts normally', async () => {
    let emittedError = null
    request.defaults.adapter = (config) => {
      emittedError = Object.assign(new Error('timeout of 60000ms exceeded'), {
        config,
        code: 'ECONNABORTED'
      })
      return Promise.reject(emittedError)
    }

    const caught = await catchRequestError(request.get('/v1/workflows'))
    expect(caught).toBe(emittedError)
    expect(caught.code).toBe('ECONNABORTED')
    expect(messageError).toHaveBeenCalledTimes(1)
    expect(messageError).toHaveBeenCalledWith('timeout of 60000ms exceeded')
  })

  it('suppresses toast for canceled requests and prevents caller follow-up toast', async () => {
    let emittedError = null
    request.defaults.adapter = (config) => {
      emittedError = Object.assign(new Error('canceled'), {
        config,
        code: 'ERR_CANCELED',
        name: 'CanceledError'
      })
      return Promise.reject(emittedError)
    }

    const caught = await catchRequestError(request.post('/v1/data-query/execute', {}, { errorNotification: 'caller' }))
    expect(caught).toBe(emittedError)
    expect(messageError).not.toHaveBeenCalled()
    expect(notifyError(caught, { message: '取消不应提示' })).toBe(false)
    expect(messageError).not.toHaveBeenCalled()
  })

  it('hands protected 401 to session-expired redirect, suppresses toast, and blocks catch re-toast', async () => {
    let emittedError = null
    request.defaults.adapter = (config) => {
      emittedError = createHttpError(config, 401, { message: '未登录' })
      return Promise.reject(emittedError)
    }

    const caught = await catchRequestError(
      request.get('/v1/tables', { errorNotification: 'caller' })
    )
    expect(caught).toBe(emittedError)
    expect(handleUnauthorized).toHaveBeenCalledTimes(1)
    expect(messageError).not.toHaveBeenCalled()
    expect(notifyError(caught, { message: '会话过期不应弹错' })).toBe(false)
    expect(messageError).not.toHaveBeenCalled()
  })

  it('skips redirect and toast for silent 401 probes', async () => {
    let emittedError = null
    request.defaults.adapter = (config) => {
      emittedError = createHttpError(config, 401, { message: '未登录' })
      return Promise.reject(emittedError)
    }

    const caught = await catchRequestError(
      request.get('/auth/me', { skipAuthRedirect: true, errorNotification: 'silent' })
    )
    expect(caught).toBe(emittedError)
    expect(handleUnauthorized).not.toHaveBeenCalled()
    expect(messageError).not.toHaveBeenCalled()
    expect(notifyError(caught)).toBe(false)
  })

  it('triggers identity refresh on HTTP 403 while still notifying and rejecting', async () => {
    let emittedError = null
    request.defaults.adapter = (config) => {
      emittedError = createHttpError(config, 403, { message: '需要管理员权限' })
      return Promise.reject(emittedError)
    }

    const caught = await catchRequestError(request.get('/v1/users'))
    expect(caught).toBe(emittedError)
    expect(caught.message).toBe('需要管理员权限')
    expect(handleForbidden).toHaveBeenCalledTimes(1)
    expect(messageError).toHaveBeenCalledWith('需要管理员权限')

    handleForbidden.mockClear()
    await catchRequestError(request.get('/auth/me', { skipAuthRefresh: true, errorNotification: 'silent' }))
    expect(handleForbidden).not.toHaveBeenCalled()
  })

  it('preserves Blob error response for caller-handled exports', async () => {
    const blob = new Blob([JSON.stringify({ code: 400, message: '导出超过上限' })], {
      type: 'application/json'
    })
    let emittedError = null
    request.defaults.adapter = (config) => {
      emittedError = createHttpError(config, 400, blob)
      return Promise.reject(emittedError)
    }

    const caught = await catchRequestError(
      request.post('/v1/data-query/export', {}, {
        responseType: 'blob',
        rawResponse: true,
        errorNotification: 'caller'
      })
    )
    expect(caught).toBe(emittedError)
    expect(caught.response.status).toBe(400)
    expect(caught.response.data).toBe(blob)
    expect(messageError).not.toHaveBeenCalled()
    expect(notifyError(caught, { message: '导出超过上限' })).toBe(true)
    expect(messageError).toHaveBeenCalledTimes(1)
    expect(messageError).toHaveBeenCalledWith('导出超过上限')
  })

  describe('spaceId query param interceptor', () => {
    beforeEach(() => {
      const pinia = createPinia()
      setActivePinia(pinia)
      useAuthStore().currentUser = { userId: '10', role: 'user' }
      const spaces = useSpaceStore()
      spaces.items = [
        { id: 7, name: '销售分析', role: 'DEVELOPER' },
        { id: 9, name: '财务报表', role: 'VIEWER' }
      ]
      spaces.remember(9)
      registerSpaceIdGetter(() => spaces.find('7')?.id)
    })

    afterEach(() => {
      registerSpaceIdGetter(null)
      setActivePinia(undefined)
    })

    it.each([
      ['get', '/v1/query/run'],
      ['post', '/v1/data-query/execute'],
      ['post', '/v1/data-query/analyze'],
      ['post', '/v1/data-query/export'],
      ['get', '/v1/tables'],
      ['put', '/v1/tables/12/comment'],
      ['delete', '/v1/tables/12'],
      ['post', '/v1/table-designer'],
      ['post', '/v1/table-create'],
      ['get', '/v1/lineage'],
      ['get', '/v1/doris-clusters'],
      ['get', '/v1/doris-clusters/3/databases'],
      ['post', '/v1/data-export'],
      ['post', '/v1/inspections/run'],
      ['get', '/v1/inspection/records']
    ])('appends spaceId to %s %s', async (method, url) => {
      const seen = []
      request.defaults.adapter = async (config) => {
        seen.push(config)
        return { status: 200, config, headers: {}, data: { code: 200, data: {} } }
      }

      if (method === 'get' || method === 'delete') {
        await request[method](url, { params: { keyword: 'orders' } })
      } else {
        await request[method](url, { sql: 'SELECT 1' })
      }

      expect(seen).toHaveLength(1)
      expect(seen[0].params.spaceId).toBe('7')
    })

    it.each([
      ['get', '/v1/spaces'],
      ['get', '/v1/spaces/manageable'],
      ['post', '/v1/spaces/7/members'],
      ['get', '/v1/spaces/7/datasources'],
      ['get', '/v1/users'],
      ['get', '/v1/users/5/spaces'],
      ['get', '/v1/auth/me'],
      ['get', '/auth/me'],
      ['get', '/v1/settings/agent'],
      ['get', '/v1/me/spaces'],
      ['get', '/v1/dashboard/statistics']
    ])('never appends spaceId to %s %s', async (method, url) => {
      const seen = []
      request.defaults.adapter = async (config) => {
        seen.push(config)
        return { status: 200, config, headers: {}, data: { code: 200, data: {} } }
      }

      if (method === 'get') {
        await request.get(url)
      } else {
        await request.post(url, {})
      }

      expect(seen).toHaveLength(1)
      expect(seen[0].params?.spaceId).toBeUndefined()
    })

    it('preserves an explicit spaceId passed by the caller', async () => {
      const seen = []
      request.defaults.adapter = async (config) => {
        seen.push(config)
        return { status: 200, config, headers: {}, data: { code: 200, data: {} } }
      }

      await request.get('/v1/tables', { params: { spaceId: 9 } })
      expect(seen[0].params.spaceId).toBe(9)
    })
  })
})
