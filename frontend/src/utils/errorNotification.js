import { ElMessage } from 'element-plus'

export const DEFAULT_ERROR_MESSAGE = '操作失败，请稍后重试'

// 记录已经提示过或明确禁止提示（401 跳转、主动取消、silent 模式）的错误对象。
// 请求失败沿用原对象向外传播，WeakSet 即可阻止外层 catch 重复提示，且不影响对象回收。
const handledErrors = new WeakSet()

const isTrackableError = (error) => error !== null && typeof error === 'object'

const pickNonEmptyMessage = (...candidates) => {
  for (const candidate of candidates) {
    if (typeof candidate === 'string' && candidate.trim()) {
      return candidate.trim()
    }
  }
  return ''
}

export const getErrorMessage = (error, fallback = DEFAULT_ERROR_MESSAGE) => {
  if (typeof error === 'string') {
    return pickNonEmptyMessage(error, fallback) || DEFAULT_ERROR_MESSAGE
  }
  return (
    pickNonEmptyMessage(
      error?.response?.data?.message,
      error?.message,
      fallback
    ) || DEFAULT_ERROR_MESSAGE
  )
}

export const suppressErrorNotification = (error) => {
  if (isTrackableError(error)) {
    handledErrors.add(error)
  }
  return error
}

export const notifyError = (error, options = {}) => {
  if (isTrackableError(error)) {
    if (handledErrors.has(error)) {
      return false
    }
    handledErrors.add(error)
  }

  const normalizedOptions =
    typeof options === 'string' ? { fallback: options } : (options || {})
  const { message, fallback, ...elOptions } = normalizedOptions
  const resolvedMessage =
    pickNonEmptyMessage(message) || getErrorMessage(error, fallback)

  if (Object.keys(elOptions).length > 0) {
    ElMessage.error({
      ...elOptions,
      message: resolvedMessage
    })
  } else {
    ElMessage.error(resolvedMessage)
  }

  return true
}
