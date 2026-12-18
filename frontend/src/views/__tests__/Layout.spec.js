import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ElMessage } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import request from '@/utils/request'

const routeState = vi.hoisted(() => ({
  path: '/intelligent-query'
}))
const preloadRouteComponents = vi.hoisted(() => vi.fn())
const scheduleRouteWarmup = vi.hoisted(() => vi.fn())
const routerPush = vi.hoisted(() => vi.fn())
const routerReplace = vi.hoisted(() => vi.fn())

vi.mock('vue-router', async (importOriginal) => ({
  ...await importOriginal(),
  useRoute: () => routeState,
  useRouter: () => ({ push: routerPush, replace: routerReplace })
}))

const getAgentSettings = vi.hoisted(() => vi.fn())
vi.mock('@/api/settings', () => ({ settingsApi: { getAgentSettings } }))

vi.mock('@/demo/runtime', () => ({
  isDemoMode: false
}))

vi.mock('@/router/routeWarmup', () => ({
  preloadRouteComponents,
  scheduleRouteWarmup
}))

import Layout from '../Layout.vue'
import AiAssistantTrigger from '@/components/AiAssistantTrigger.vue'

const stubs = {
  'el-container': { template: '<div><slot /></div>' },
  'el-header': { template: '<header><slot /></header>' },
  'el-main': { template: '<main><slot /></main>' },
  'el-menu': {
    props: ['defaultActive'],
    template: '<nav class="el-menu-stub" :data-active="defaultActive"><slot /></nav>'
  },
  'el-menu-item': {
    props: ['index'],
    template: '<button class="el-menu-item-stub" :data-index="index"><slot /></button>'
  },
  'el-sub-menu': {
    props: ['index'],
    template: '<div class="el-sub-menu-stub" :data-index="index"><slot name="title" /><slot /></div>'
  },
  'el-button': { template: '<button><slot /></button>' },
  'el-icon': { template: '<span><slot /></span>' },
  'el-tag': { template: '<span><slot /></span>' },
  GlobalSearch: true,
  NotificationBell: true,
  RouterView: { template: '<div />' }
}

const originalAdapter = request.defaults.adapter

describe('Layout', () => {
  beforeEach(() => {
    routeState.path = '/intelligent-query'
    routeState.query = {}
    document.head.innerHTML = ''
    document.body.innerHTML = ''
    delete window.DataAgentWidget
    delete window.__ODW_DATAAGENT_WIDGET_SCRIPT_PROMISE__
    scheduleRouteWarmup.mockClear()
    preloadRouteComponents.mockClear()
    routerPush.mockReset().mockResolvedValue(undefined)
    routerReplace.mockReset().mockResolvedValue(undefined)
    getAgentSettings.mockReset().mockResolvedValue({
      queryAgentId: 'agent_query',
      widgetSiteId: 'custom-portal'
    })
  })

  afterEach(() => {
    request.defaults.adapter = originalAdapter
    vi.restoreAllMocks()
  })

  it('renames the intelligent query menu entry to 智能问数', () => {
    const wrapper = mount(Layout, {
      global: { plugins: [createPinia()], stubs }
    })

    const intelligentQueryItem = wrapper.find('[data-index="query"]')
    expect(intelligentQueryItem.exists()).toBe(true)
    expect(intelligentQueryItem.text()).toContain('智能问数')
    expect(intelligentQueryItem.text()).not.toContain('Agent问答')
    expect(wrapper.find('[data-index="development"]').text()).toContain('数据开发')
    expect(wrapper.find('[data-index="governance"]').text()).toContain('数据治理')
  })

  it('loads the remote DataAgent widget script and installs the floating widget', async () => {
    const close = vi.fn()
    const handlers = {}
    const installWidget = vi.fn(() => ({ destroy: vi.fn(), close, on: (name, handler) => { handlers[name] = handler }, getPanelLayout: () => ({ side: null, reservedWidth: 0 }) }))
    const wrapper = mount(Layout, {
      global: { plugins: [createPinia()], stubs }
    })

    await flushPromises()
    const script = document.querySelector('script[data-odw-dataagent-widget-script]')
    expect(script).toBeTruthy()
    expect(script.src).toBe('http://localhost:3000/dataagent/widget/dataagent-widget.bundle.js')

    window.DataAgentWidget = { installWidget }
    script.dispatchEvent(new Event('load'))
    await new Promise((resolve) => setTimeout(resolve, 0))

    expect(installWidget).toHaveBeenCalledWith(expect.objectContaining({
      displayMode: 'floating',
      position: 'bottom-right',
      agentId: 'agent_query',
      websiteId: 'custom-portal',
      apiBaseUrl: ''
    }))

    handlers['panel-layout']({ side: 'left', reservedWidth: 440 })
    await wrapper.vm.$nextTick()
    expect(wrapper.attributes('style')).toContain('margin-left: 440px')
    expect(wrapper.attributes('style')).toContain('width: calc(100% - 440px)')
    handlers['panel-layout']({ side: 'right', reservedWidth: 440 })
    await wrapper.vm.$nextTick()
    expect(wrapper.attributes('style')).toContain('margin-right: 440px')
    handlers['panel-layout']({ side: 'right', reservedWidth: 0 })
    await wrapper.vm.$nextTick()
    expect(wrapper.attributes('style') || '').not.toContain('440px')

    const { onFullscreen } = installWidget.mock.calls[0][0]
    await onFullscreen({ topicId: 'topic-current' })
    expect(routerPush).toHaveBeenLastCalledWith({ path: '/intelligent-query', query: { topicId: 'topic-current' } })
    expect(close).toHaveBeenCalledTimes(1)
    await onFullscreen({ topicId: null })
    expect(routerPush).toHaveBeenLastCalledWith({ path: '/intelligent-query', query: {} })
    expect(close).toHaveBeenCalledTimes(2)
    routerPush.mockResolvedValueOnce({ type: 4 })
    await onFullscreen({ topicId: 'blocked-topic' })
    expect(close).toHaveBeenCalledTimes(2)

    wrapper.unmount()
    expect(installWidget.mock.results[0].value.destroy).toHaveBeenCalled()
  })

  it('shares the initial installation with a header click and opens its own instance', async () => {
    const open = vi.fn()
    const installWidget = vi.fn(() => ({ destroy: vi.fn(), on: vi.fn(), open, getPanelLayout: () => ({ side: null, reservedWidth: 0 }) }))
    const globalOpen = vi.fn()
    const wrapper = mount(Layout, {
      global: {
        plugins: [createPinia()],
        stubs: { ...stubs, RouterView: { components: { AiAssistantTrigger }, template: '<AiAssistantTrigger :prompts="[\'当前页提示\']" />' } }
      }
    })
    await wrapper.find('.portal-page-content .ai-assistant-trigger').trigger('click')
    await flushPromises()
    window.DataAgentWidget = { installWidget, open: globalOpen }
    document.querySelector('script[data-odw-dataagent-widget-script]').dispatchEvent(new Event('load'))
    await new Promise(resolve => setTimeout(resolve, 0))
    expect(installWidget).toHaveBeenCalledTimes(1)
    expect(open).toHaveBeenCalledWith({ draft: '当前页提示' })
    expect(globalOpen).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it.each([
    ['/datastudio', {}, '帮我编写数据查询 SQL'],
    ['/workflows', {}, '帮我查看工作流发布趋势'],
    ['/tasks', {}, '帮我查询任务执行情况'],
    ['/runs', {}, '帮我分析工作流执行失败原因'],
    ['/ops-overview', {}, '帮我分析近期失败最多的工作流'],
    ['/data-overview', {}, '帮我汇总可见数据资产概况'],
    ['/lineage', {}, '帮我分析表的上下游依赖'],
    ['/home', {}, '帮我汇总平台数据资产概况'],
    ['/catalog', {}, '帮我查找核心业务域的数据表'],
    ['/inspection', {}, '帮我分析数据质量问题'],
    ['/integration', {}, '帮我梳理数据同步任务配置'],
    ['/settings', {}, '帮我了解平台配置项']
  ])('omits portal-page-header and places scoped assistant in topbar for %s', (path, query, prompt) => {
    routeState.path = path
    routeState.query = query
    const wrapper = mount(Layout, { global: { plugins: [createPinia()], stubs } })
    expect(wrapper.find('.portal-page-header').exists()).toBe(false)
    const assistant = wrapper.find('.topbar-assistant .ai-assistant-trigger')
    expect(assistant.exists()).toBe(true)
    expect(assistant.attributes('aria-label')).toContain(prompt)
    wrapper.unmount()
  })

  it('shows changePassword menu item and sends plain widget userId for local accounts', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    useAuthStore().currentUser = { username: 'alice', nickname: 'Alice', authSource: 'local' }
    const installWidget = vi.fn(() => ({ destroy: vi.fn(), on: vi.fn(), getPanelLayout: () => ({ side: null, reservedWidth: 0 }) }))
    window.DataAgentWidget = { installWidget }

    const wrapper = mount(Layout, {
      global: {
        plugins: [pinia],
        stubs: {
          ...stubs,
          'el-dropdown': { template: '<div class="dropdown-stub"><slot /><slot name="dropdown" /></div>' },
          'el-dropdown-menu': { template: '<div class="dropdown-menu-stub"><slot /></div>' },
          'el-dropdown-item': { props: ['command'], template: '<button :data-command="command"><slot /></button>' },
          'el-dialog': { template: '<div />' }
        }
      }
    })
    await new Promise(resolve => setTimeout(resolve, 0))

    expect(wrapper.find('[data-command="myAccess"]').exists()).toBe(true)
    expect(wrapper.find('[data-command="changePassword"]').exists()).toBe(true)
    expect(wrapper.find('[data-command="logout"]').exists()).toBe(true)
    expect(installWidget).toHaveBeenCalledWith(expect.objectContaining({ userId: 'alice' }))
    wrapper.unmount()
  })

  it('hides changePassword menu item and uses OAuth username as widget userId for OAuth accounts', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    useAuthStore().currentUser = { username: 'sso:u-42', nickname: 'Bob', authSource: 'sso' }
    const installWidget = vi.fn(() => ({ destroy: vi.fn(), on: vi.fn(), getPanelLayout: () => ({ side: null, reservedWidth: 0 }) }))
    window.DataAgentWidget = { installWidget }

    const wrapper = mount(Layout, {
      global: {
        plugins: [pinia],
        stubs: {
          ...stubs,
          'el-dropdown': { template: '<div class="dropdown-stub"><slot /><slot name="dropdown" /></div>' },
          'el-dropdown-menu': { template: '<div class="dropdown-menu-stub"><slot /></div>' },
          'el-dropdown-item': { props: ['command'], template: '<button :data-command="command"><slot /></button>' },
          'el-dialog': { template: '<div />' }
        }
      }
    })
    await new Promise(resolve => setTimeout(resolve, 0))

    expect(wrapper.find('[data-command="changePassword"]').exists()).toBe(false)
    expect(wrapper.find('[data-command="logout"]').exists()).toBe(true)
    expect(installWidget).toHaveBeenCalledWith(expect.objectContaining({ userId: 'sso:u-42' }))
    wrapper.unmount()
  })

  it('toasts once, preserves currentUser, and stays on page when logout fails', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const authStore = useAuthStore()
    authStore.currentUser = { username: 'alice', nickname: 'Alice', authSource: 'local' }
    window.DataAgentWidget = {
      installWidget: vi.fn(() => ({ destroy: vi.fn(), on: vi.fn(), getPanelLayout: () => ({ side: null, reservedWidth: 0 }) }))
    }

    request.defaults.adapter = (config) => {
      if (config.url === '/auth/logout') {
        const error = Object.assign(new Error(''), {
          config,
          response: { status: 500, data: {}, config }
        })
        return Promise.reject(error)
      }
      return Promise.resolve({ status: 200, config, headers: {}, data: { code: 200, data: null } })
    }

    const messageError = vi.spyOn(ElMessage, 'error').mockImplementation(() => {})
    const dropdownStub = {
      name: 'ElDropdownStub',
      emits: ['command'],
      template: '<div class="dropdown-stub"><slot /><slot name="dropdown" /></div>'
    }
    const wrapper = mount(Layout, {
      global: {
        plugins: [pinia],
        stubs: {
          ...stubs,
          'el-dropdown': dropdownStub,
          'el-dropdown-menu': { template: '<div class="dropdown-menu-stub"><slot /></div>' },
          'el-dropdown-item': { props: ['command'], template: '<button :data-command="command"><slot /></button>' },
          'el-dialog': { template: '<div />' }
        }
      }
    })

    wrapper.findComponent(dropdownStub).vm.$emit('command', 'myAccess')
    expect(routerPush).toHaveBeenCalledWith('/my-access')
    wrapper.findComponent(dropdownStub).vm.$emit('command', 'logout')
    await flushPromises()

    expect(messageError).toHaveBeenCalledTimes(1)
    expect(messageError).toHaveBeenCalledWith('退出登录失败，请重试')
    expect(authStore.currentUser).toEqual({ username: 'alice', nickname: 'Alice', authSource: 'local' })
    expect(routerReplace).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('clears currentUser and navigates to /login when logout succeeds', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const authStore = useAuthStore()
    authStore.currentUser = { username: 'alice', nickname: 'Alice', authSource: 'local' }
    window.DataAgentWidget = {
      installWidget: vi.fn(() => ({ destroy: vi.fn(), on: vi.fn(), getPanelLayout: () => ({ side: null, reservedWidth: 0 }) }))
    }

    request.defaults.adapter = async (config) => ({
      status: 200,
      config,
      headers: {},
      data: { code: 200, data: null, message: 'ok' }
    })

    const messageError = vi.spyOn(ElMessage, 'error').mockImplementation(() => {})
    const dropdownStub = {
      name: 'ElDropdownStub',
      emits: ['command'],
      template: '<div class="dropdown-stub"><slot /><slot name="dropdown" /></div>'
    }
    const wrapper = mount(Layout, {
      global: {
        plugins: [pinia],
        stubs: {
          ...stubs,
          'el-dropdown': dropdownStub,
          'el-dropdown-menu': { template: '<div class="dropdown-menu-stub"><slot /></div>' },
          'el-dropdown-item': { props: ['command'], template: '<button :data-command="command"><slot /></button>' },
          'el-dialog': { template: '<div />' }
        }
      }
    })

    wrapper.findComponent(dropdownStub).vm.$emit('command', 'myAccess')
    expect(routerPush).toHaveBeenCalledWith('/my-access')
    wrapper.findComponent(dropdownStub).vm.$emit('command', 'logout')
    await flushPromises()

    expect(messageError).not.toHaveBeenCalled()
    expect(authStore.currentUser).toBeNull()
    expect(routerReplace).toHaveBeenCalledTimes(1)
    expect(routerReplace).toHaveBeenCalledWith('/login')
    wrapper.unmount()
  })
})
