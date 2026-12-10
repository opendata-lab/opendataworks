import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useAuthStore } from '@/stores/auth'

const getAgentSettings = vi.hoisted(() => vi.fn())
vi.mock('@/api/settings', () => ({ settingsApi: { getAgentSettings } }))

import {
  QUERY_AGENT_MISSING_MESSAGE,
  WIDGET_SITE_ID_MISSING_MESSAGE,
  loadDataAgentWidgetScript,
  loadPortalWidgetConfig,
  portalWidgetIdentity
} from '../dataagentWidgetLoader'

beforeEach(() => {
  setActivePinia(createPinia())
  getAgentSettings.mockReset()
})

afterEach(() => {
  document.querySelectorAll('[data-odw-dataagent-widget-script]').forEach(el => el.remove())
  delete window.DataAgentWidget
  delete window.__ODW_DATAAGENT_WIDGET_SCRIPT_PROMISE__
})

it('uses the backend widgetSiteId and sends the signed-in username unchanged as widget userId', () => {
  const authStore = useAuthStore()
  expect(portalWidgetIdentity('custom-portal')).toEqual({ websiteId: 'custom-portal' })

  authStore.currentUser = { username: 'alice', authSource: 'local' }
  expect(portalWidgetIdentity('custom-portal')).toEqual({
    websiteId: 'custom-portal',
    userId: 'alice'
  })

  authStore.currentUser = { username: 'sso:u-42', authSource: 'sso' }
  expect(portalWidgetIdentity('tenant-portal')).toEqual({
    websiteId: 'tenant-portal',
    userId: 'sso:u-42'
  })
})

it('loads queryAgentId and widgetSiteId from backend settings and errors when either is missing', async () => {
  getAgentSettings.mockResolvedValueOnce({
    queryAgentId: '  agent_query  ',
    widgetSiteId: '  custom-portal  '
  })
  await expect(loadPortalWidgetConfig()).resolves.toEqual({
    agentId: 'agent_query',
    websiteId: 'custom-portal'
  })

  getAgentSettings.mockResolvedValueOnce({ queryAgentId: '  ', widgetSiteId: 'custom-portal' })
  await expect(loadPortalWidgetConfig()).rejects.toThrow(QUERY_AGENT_MISSING_MESSAGE)

  getAgentSettings.mockResolvedValueOnce({ queryAgentId: 'agent_query', widgetSiteId: '   ' })
  await expect(loadPortalWidgetConfig()).rejects.toThrow(WIDGET_SITE_ID_MISSING_MESSAGE)

  getAgentSettings.mockResolvedValueOnce({ queryAgentId: 'agent_query' })
  await expect(loadPortalWidgetConfig()).rejects.toThrow(WIDGET_SITE_ID_MISSING_MESSAGE)
})

it('shares concurrent loads and allows a new user attempt after an error', async () => {
  const first = loadDataAgentWidgetScript()
  expect(loadDataAgentWidgetScript()).toBe(first)
  const script = document.querySelector('[data-odw-dataagent-widget-script]')
  script.dispatchEvent(new Event('error'))
  await expect(first).rejects.toThrow('Failed to load')
  expect(script.isConnected).toBe(false)
  const retry = loadDataAgentWidgetScript()
  window.DataAgentWidget = { installWidget: vi.fn() }
  document.querySelector('[data-odw-dataagent-widget-script]').dispatchEvent(new Event('load'))
  await expect(retry).resolves.toBe(window.DataAgentWidget)
})
