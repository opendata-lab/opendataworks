import { beforeEach, describe, expect, it, vi } from 'vitest'

const { messageError } = vi.hoisted(() => ({
  messageError: vi.fn()
}))

vi.mock('element-plus', () => ({
  ElMessage: {
    error: messageError
  }
}))

import {
  DEFAULT_ERROR_MESSAGE,
  getErrorMessage,
  notifyError,
  suppressErrorNotification
} from '../errorNotification'

describe('errorNotification', () => {
  beforeEach(() => {
    messageError.mockClear()
  })

  it('extracts trimmed backend message, error message, or fallback without triggering a toast', () => {
    expect(
      getErrorMessage({
        response: { data: { message: '  后端业务错误  ' } },
        message: 'Request failed with status code 400'
      })
    ).toBe('后端业务错误')

    expect(
      getErrorMessage({
        response: { data: { message: '   ' } },
        message: 'Network Error'
      })
    ).toBe('Network Error')

    expect(getErrorMessage({}, '自定义兜底')).toBe('自定义兜底')
    expect(getErrorMessage(null)).toBe(DEFAULT_ERROR_MESSAGE)
    expect(getErrorMessage('直接文案')).toBe('直接文案')
    expect(messageError).not.toHaveBeenCalled()
  })

  it('deduplicates the same error object across inner and outer layers', () => {
    const sharedError = new Error('保存失败：字段缺失')

    expect(notifyError(sharedError)).toBe(true)
    expect(notifyError(sharedError)).toBe(false)
    expect(notifyError(sharedError, { message: '外层补弹不应触发' })).toBe(false)

    expect(messageError).toHaveBeenCalledTimes(1)
    expect(messageError).toHaveBeenCalledWith('保存失败：字段缺失')
  })

  it('notifies two distinct error instances even when they share the same message', () => {
    const first = new Error('数据库连接超时')
    const second = new Error('数据库连接超时')

    expect(notifyError(first)).toBe(true)
    expect(notifyError(second)).toBe(true)

    expect(messageError).toHaveBeenCalledTimes(2)
    expect(messageError).toHaveBeenNthCalledWith(1, '数据库连接超时')
    expect(messageError).toHaveBeenNthCalledWith(2, '数据库连接超时')
  })

  it('prevents subsequent toasts for suppressed errors', () => {
    const suppressed = new Error('session expired')
    expect(suppressErrorNotification(suppressed)).toBe(suppressed)

    expect(notifyError(suppressed)).toBe(false)
    expect(notifyError(suppressed, { message: '强制文案仍被抑制' })).toBe(false)
    expect(messageError).not.toHaveBeenCalled()
  })

  it('notifies non-request errors, plain strings, and Element Plus options', () => {
    expect(notifyError('请填写必填字段')).toBe(true)
    expect(messageError).toHaveBeenNthCalledWith(1, '请填写必填字段')

    const localError = new TypeError('clipboard denied')
    expect(
      notifyError(localError, {
        message: '复制失败，请检查剪贴板权限',
        duration: 6000,
        showClose: true
      })
    ).toBe(true)
    expect(messageError).toHaveBeenNthCalledWith(2, {
      message: '复制失败，请检查剪贴板权限',
      duration: 6000,
      showClose: true
    })
  })
})
