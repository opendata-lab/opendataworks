import { flushPromises, mount } from '@vue/test-utils'
import { reactive } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useAuthStore } from '@/stores/auth'

import IntelligentQueryRemoteEmbed from '../IntelligentQueryRemoteEmbed.vue'

const routeState = reactive({ query: {} })
vi.mock('vue-router', () => ({ useRoute: () => routeState }))
const getAgentSettings = vi.hoisted(() => vi.fn())
vi.mock('@/api/settings', () => ({ settingsApi: { getAgentSettings } }))


describe('IntelligentQueryRemoteEmbed', () => {
  beforeEach(() => {
    document.head.innerHTML = ''
    document.body.innerHTML = ''
    delete window.DataAgentWidget
    delete window.__ODW_DATAAGENT_WIDGET_SCRIPT_PROMISE__
    routeState.query = {}
    getAgentSettings.mockReset().mockResolvedValue({
      queryAgentId: 'agent_query',
      widgetSiteId: 'custom-portal'
    })
    setActivePinia(createPinia())
    useAuthStore().currentUser = { username: 'alice', authSource: 'local' }
  })

  it('loads the remote DataAgent widget script and installs inline mode into the page container', async () => {
    const destroy = vi.fn()
    const installWidget = vi.fn(() => ({ destroy }))
    const wrapper = mount(IntelligentQueryRemoteEmbed)

    const container = wrapper.find('#odw-dataagent-inline-widget')
    expect(container.exists()).toBe(true)

    await flushPromises()
    const script = document.querySelector('script[data-odw-dataagent-widget-script]')
    expect(script).toBeTruthy()
    expect(script.src).toBe('http://localhost:3000/dataagent/widget/dataagent-widget.bundle.js')

    window.DataAgentWidget = { installWidget }
    script.dispatchEvent(new Event('load'))
    await new Promise((resolve) => setTimeout(resolve, 0))

    expect(installWidget).toHaveBeenCalledWith(expect.objectContaining({
      displayMode: 'inline',
      containerId: 'odw-dataagent-inline-widget',
      agentId: 'agent_query',
      websiteId: 'custom-portal',
      userId: 'alice',
      apiBaseUrl: ''
    }))

    wrapper.unmount()
    expect(destroy).toHaveBeenCalledTimes(1)
  })

  it('passes OAuth username directly as widget userId', async () => {
    useAuthStore().currentUser = { username: 'sso:u-42', authSource: 'sso' }
    const destroy = vi.fn()
    const installWidget = vi.fn(() => ({ destroy }))
    window.DataAgentWidget = { installWidget }
    const wrapper = mount(IntelligentQueryRemoteEmbed)
    await flushPromises()

    expect(installWidget).toHaveBeenCalledWith(expect.objectContaining({
      websiteId: 'custom-portal',
      userId: 'sso:u-42'
    }))

    wrapper.unmount()
  })

  it('opens the transferred topic and follows changes to the menu route', async () => {
    routeState.query = { topicId: 'topic-current' }
    const selectConversation = vi.fn(), newConversation = vi.fn(), destroy = vi.fn()
    window.DataAgentWidget = { installWidget: vi.fn(() => ({ selectConversation, newConversation, destroy })) }
    const wrapper = mount(IntelligentQueryRemoteEmbed)
    await flushPromises()
    expect(selectConversation).toHaveBeenLastCalledWith('topic-current')
    routeState.query = { topicId: 'topic-other' }
    await flushPromises()
    expect(selectConversation).toHaveBeenLastCalledWith('topic-other')
    routeState.query = {}
    await flushPromises()
    expect(newConversation).toHaveBeenCalledTimes(1)
    wrapper.unmount()
    expect(destroy).toHaveBeenCalledTimes(1)
  })

  it('uses the latest route if it changes while the remote bundle is loading', async () => {
    routeState.query = { topicId: 'topic-old' }
    const selectConversation = vi.fn(), destroy = vi.fn()
    const wrapper = mount(IntelligentQueryRemoteEmbed)
    await flushPromises()
    routeState.query = { topicId: 'topic-latest' }
    window.DataAgentWidget = { installWidget: vi.fn(() => ({ selectConversation, destroy })) }
    document.querySelector('script[data-odw-dataagent-widget-script]').dispatchEvent(new Event('load'))
    await flushPromises()
    expect(selectConversation).toHaveBeenCalledTimes(1)
    expect(selectConversation).toHaveBeenCalledWith('topic-latest')
    wrapper.unmount()
  })

  it('asks for the query assistant to be configured instead of guessing one', async () => {
    getAgentSettings.mockResolvedValue({ queryAgentId: '', widgetSiteId: 'custom-portal' })
    const installWidget = vi.fn()
    window.DataAgentWidget = { installWidget }
    const wrapper = mount(IntelligentQueryRemoteEmbed)
    await flushPromises()
    expect(installWidget).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('尚未配置智能问数助手')
    wrapper.unmount()
  })

  it('shows a not-configured error when backend widgetSiteId is blank', async () => {
    getAgentSettings.mockResolvedValue({ queryAgentId: 'agent_query', widgetSiteId: '   ' })
    const wrapper = mount(IntelligentQueryRemoteEmbed)
    await flushPromises()
    expect(wrapper.find('.dataagent-embed-error').text()).toContain('尚未配置 DataAgent Widget 站点标识')
    wrapper.unmount()
  })

  it('shows a demo notice without loading remote widget assets in demo mode', async () => {
    vi.resetModules()
    vi.doMock('@/demo/runtime', () => ({ isDemoMode: true }))
    const { default: DemoEmbed } = await import('../IntelligentQueryRemoteEmbed.vue')
    const wrapper = mount(DemoEmbed)
    await flushPromises()

    expect(document.querySelector('[data-odw-dataagent-widget-script]')).toBeNull()
    expect(getAgentSettings).not.toHaveBeenCalled()
    expect(wrapper.find('.dataagent-embed-demo').text()).toContain('演示环境暂未接入智能问数助手')
    expect(wrapper.find('.dataagent-embed-error').exists()).toBe(false)
    wrapper.unmount()
    vi.doUnmock('@/demo/runtime')
    vi.resetModules()
  })
})
