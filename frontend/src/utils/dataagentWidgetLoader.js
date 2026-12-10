import { settingsApi } from '@/api/settings'
import { useAuthStore } from '@/stores/auth'

const SCRIPT_URL = import.meta.env.VITE_DATAAGENT_WIDGET_JS_URL || '/dataagent/widget/dataagent-widget.bundle.js'
const SCRIPT_ATTR = 'data-odw-dataagent-widget-script'

export function loadDataAgentWidgetScript() {
  if (typeof window === 'undefined' || typeof document === 'undefined') {
    return Promise.reject(new Error('DataAgent widget script can only be loaded in a browser'))
  }
  if (window.DataAgentWidget?.installWidget) {
    return Promise.resolve(window.DataAgentWidget)
  }
  if (window.__ODW_DATAAGENT_WIDGET_SCRIPT_PROMISE__) {
    return window.__ODW_DATAAGENT_WIDGET_SCRIPT_PROMISE__
  }

  const existingScript = document.querySelector(`script[${SCRIPT_ATTR}]`)
  window.__ODW_DATAAGENT_WIDGET_SCRIPT_PROMISE__ = new Promise((resolve, reject) => {
    const script = existingScript || document.createElement('script')
    const handleLoad = () => {
      if (window.DataAgentWidget?.installWidget) {
        resolve(window.DataAgentWidget)
      } else {
        reject(new Error('DataAgent widget global API is not available after script load'))
      }
    }
    const handleError = () => reject(new Error(`Failed to load DataAgent widget script: ${SCRIPT_URL}`))

    script.addEventListener('load', handleLoad, { once: true })
    script.addEventListener('error', handleError, { once: true })

    if (!existingScript) {
      script.setAttribute(SCRIPT_ATTR, '')
      script.src = SCRIPT_URL
      script.async = true
      document.head.appendChild(script)
    }
  }).catch((error) => {
    document.querySelector(`script[${SCRIPT_ATTR}]`)?.remove()
    delete window.__ODW_DATAAGENT_WIDGET_SCRIPT_PROMISE__
    throw error
  })

  return window.__ODW_DATAAGENT_WIDGET_SCRIPT_PROMISE__
}

export const QUERY_AGENT_MISSING_MESSAGE = '尚未配置智能问数助手，请在「管理中心 → 智能助手」中填写助手 ID'
export const WIDGET_SITE_ID_MISSING_MESSAGE = '尚未配置 DataAgent Widget 站点标识，请检查后端 ODW_DATAAGENT_WEBSITE_ID 配置'

// 助手由管理员在「智能助手」设置中填写，站点标识来自后端 ODW_DATAAGENT_WEBSITE_ID。
export async function loadPortalWidgetConfig() {
  const settings = await settingsApi.getAgentSettings()
  const agentId = String(settings?.queryAgentId || '').trim()
  if (!agentId) throw new Error(QUERY_AGENT_MISSING_MESSAGE)
  const websiteId = String(settings?.widgetSiteId || '').trim()
  if (!websiteId) throw new Error(WIDGET_SITE_ID_MISSING_MESSAGE)
  return { agentId, websiteId }
}

// 门户内嵌时使用后端下发的站点标识，并直接上报 /auth/me 的 username（OAuth 用户名与 DataAgent 同规则，见 OAuth 登录设计 OA-08），
// DataAgent 对已登记站点且来源在白名单内的请求，把它对应到同名账号（无站点访问密钥，仅限可信内网）；
// ODW 的 MCP 只按服务账号令牌授权，不据此收窄数据权限。
export function portalWidgetIdentity(websiteId) {
  const username = String(useAuthStore().currentUser?.username || '').trim()
  return username ? { websiteId, userId: username } : { websiteId }
}
