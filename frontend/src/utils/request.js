import axios from 'axios'
import { demoAdapter } from '@/demo/mockServer'
import { isDemoMode } from '@/demo/runtime'
import { handleForbidden, handleUnauthorized } from '@/utils/authRedirect'
import { notifyError, suppressErrorNotification } from '@/utils/errorNotification'
import { attachSpaceIdParam } from '@/utils/spaceScope'

const request = axios.create({
  baseURL: isDemoMode ? '' : '/api',
  timeout: 60000,  // 增加到60秒，支持较长时间的操作（如工作流执行）
  withCredentials: true  // 携带 odw_session 会话 Cookie
})

if (isDemoMode) {
  request.defaults.adapter = demoAdapter
}

const isRequestCanceled = (error) => {
  return (
    axios.isCancel(error) ||
    error?.code === 'ERR_CANCELED' ||
    error?.name === 'CanceledError' ||
    error?.name === 'AbortError'
  )
}

const handleFailureNotification = (error, config, fallback) => {
  const mode = config?.errorNotification
  if (mode === 'silent') {
    suppressErrorNotification(error)
    return
  }
  if (mode === 'caller') {
    return
  }
  notifyError(error, { fallback })
}

// 请求拦截器
request.interceptors.request.use(
  config => {
    return attachSpaceIdParam(config)
  },
  error => {
    return Promise.reject(error)
  }
)

// 响应拦截器
request.interceptors.response.use(
  response => {
    // 文件下载等需要原始响应（含响应头）的请求
    if (response.config?.rawResponse) {
      return response
    }
    const res = response.data
    // 后端统一返回格式 {code, data, message}
    if (res?.code !== 200) {
      const message =
        typeof res?.message === 'string' && res.message.trim()
          ? res.message.trim()
          : '请求失败'
      const error = new Error(message)
      error.response = response
      error.config = response.config
      handleFailureNotification(error, response.config, '请求失败')
      return Promise.reject(error)
    }
    return res.data
  },
  error => {
    const config = error?.config

    if (isRequestCanceled(error)) {
      suppressErrorNotification(error)
      return Promise.reject(error)
    }

    // 未登录或会话过期：统一跳转登录页，不再弹错误提示，并禁止后续 catch 补弹
    if (error?.response?.status === 401 && !config?.skipAuthRedirect && !isDemoMode) {
      suppressErrorNotification(error)
      handleUnauthorized()
      return Promise.reject(error)
    }

    // 403 可能是角色降级导致，异步刷新当前身份使门户导航和视图即时同步
    if (error?.response?.status === 403 && !config?.skipAuthRefresh && !isDemoMode) {
      handleForbidden()
    }

    const responseMessage =
      typeof error?.response?.data?.message === 'string' && error.response.data.message.trim()
        ? error.response.data.message.trim()
        : ''

    if (responseMessage) {
      error.message = responseMessage
    }

    handleFailureNotification(error, config, '网络错误')
    return Promise.reject(error)
  }
)

export default request
