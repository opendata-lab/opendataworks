import { mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { ElMessage } from 'element-plus'
import AgentSettings from '../AgentSettings.vue'
import request from '@/utils/request'

const originalAdapter = request.defaults.adapter

const createHttpError = (config, status, data = {}) => {
  const error = new Error(`Request failed with status code ${status}`)
  error.config = config
  error.response = { status, data, config }
  return error
}

const flush = async () => {
  await nextTick()
  await new Promise((r) => setTimeout(r, 20))
  await nextTick()
}

const mountAgentSettings = () =>
  mount(AgentSettings, {
    global: {
      stubs: {
        SettingsSection: {
          template: '<div class="settings-section"><slot name="actions" /><slot /></div>'
        },
        SettingsRow: {
          props: ['label', 'description'],
          template: '<div class="settings-row"><span class="label">{{ label }}</span><slot /></div>'
        }
      }
    }
  })

describe('AgentSettings', () => {
  let errorSpy
  let successSpy
  let consoleErrorSpy

  beforeEach(() => {
    vi.clearAllMocks()
    errorSpy = vi.spyOn(ElMessage, 'error').mockImplementation(() => ({ close: vi.fn() }))
    successSpy = vi.spyOn(ElMessage, 'success').mockImplementation(() => ({ close: vi.fn() }))
    consoleErrorSpy = vi.spyOn(console, 'error').mockImplementation(() => {})
  })

  afterEach(() => {
    request.defaults.adapter = originalAdapter
    errorSpy.mockRestore()
    successSpy.mockRestore()
    consoleErrorSpy.mockRestore()
  })

  it('renders inputs and saves configured agent IDs directly', async () => {
    let capturedPutPayload = null
    request.defaults.adapter = async (config) => {
      if (config.method === 'get' && config.url === '/v1/settings/agent') {
        return {
          status: 200,
          config,
          headers: {},
          data: { code: 200, data: { queryAgentId: '', metadataAgentId: '' }, message: 'ok' }
        }
      }
      if (config.method === 'put' && config.url === '/v1/settings/agent') {
        capturedPutPayload = JSON.parse(config.data)
        return {
          status: 200,
          config,
          headers: {},
          data: {
            code: 200,
            data: {
              queryAgentId: 'custom_query_agent',
              metadataAgentId: 'custom_meta_agent'
            },
            message: 'ok'
          }
        }
      }
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    }

    const wrapper = mountAgentSettings()
    await flush()

    const alert = wrapper.findComponent({ name: 'ElAlert' })
    expect(alert.exists()).toBe(true)
    expect(alert.text()).toContain('尚未配置')

    const inputs = wrapper.findAllComponents({ name: 'ElInput' })
    expect(inputs.length).toBe(2)
    expect(inputs[0].props('disabled')).toBe(false)
    expect(inputs[1].props('disabled')).toBe(false)

    await inputs[0].setValue('custom_query_agent')
    await inputs[1].setValue('custom_meta_agent')

    const saveBtn = wrapper.findAllComponents({ name: 'ElButton' }).find((b) => b.text().includes('保存'))
    expect(saveBtn.props('disabled')).toBe(false)

    await saveBtn.trigger('click')
    await flush()

    expect(capturedPutPayload).toEqual({
      queryAgentId: 'custom_query_agent',
      metadataAgentId: 'custom_meta_agent'
    })
    expect(successSpy).toHaveBeenCalledTimes(1)
    expect(successSpy).toHaveBeenCalledWith('已保存')
    expect(errorSpy).not.toHaveBeenCalled()

    const tags = wrapper.findAllComponents({ name: 'ElTag' })
    expect(tags[0].text()).toBe('已配置')
    expect(tags[1].text()).toBe('已配置')
  })

  it('renders already saved settings as configured', async () => {
    request.defaults.adapter = async (config) => ({
      status: 200,
      config,
      headers: {},
      data: {
        code: 200,
        data: {
          queryAgentId: 'agent_default',
          metadataAgentId: 'agent_default'
        },
        message: 'ok'
      }
    })

    const wrapper = mountAgentSettings()
    await flush()

    const inputs = wrapper.findAllComponents({ name: 'ElInput' })
    expect(inputs[0].props('modelValue')).toBe('agent_default')
    expect(inputs[1].props('modelValue')).toBe('agent_default')

    const tags = wrapper.findAllComponents({ name: 'ElTag' })
    expect(tags[0].text()).toBe('已配置')
    expect(tags[1].text()).toBe('已配置')

    const alert = wrapper.findComponent({ name: 'ElAlert' })
    expect(alert.exists()).toBe(false)
  })

  it('shows backend not-found error once via default request notification and keeps state unsaved', async () => {
    request.defaults.adapter = (config) => {
      if (config.method === 'get' && config.url === '/v1/settings/agent') {
        return Promise.resolve({
          status: 200,
          config,
          headers: {},
          data: { code: 200, data: { queryAgentId: '', metadataAgentId: '' }, message: 'ok' }
        })
      }
      if (config.method === 'put' && config.url === '/v1/settings/agent') {
        return Promise.reject(
          createHttpError(config, 400, {
            code: 500,
            message: '助手 ID 不存在：wrong_agent',
            data: null
          })
        )
      }
      return Promise.reject(new Error(`Unexpected request: ${config.method} ${config.url}`))
    }

    const wrapper = mountAgentSettings()
    await flush()

    const inputs = wrapper.findAllComponents({ name: 'ElInput' })
    await inputs[0].setValue('wrong_agent')

    const saveBtn = wrapper.findAllComponents({ name: 'ElButton' }).find((b) => b.text().includes('保存'))
    await saveBtn.trigger('click')
    await flush()

    expect(errorSpy).toHaveBeenCalledTimes(1)
    expect(errorSpy).toHaveBeenCalledWith('助手 ID 不存在：wrong_agent')
    expect(successSpy).not.toHaveBeenCalled()

    const tags = wrapper.findAllComponents({ name: 'ElTag' })
    expect(tags[0].text()).toBe('未配置')
    expect(tags[1].text()).toBe('未配置')
    expect(inputs[0].props('modelValue')).toBe('wrong_agent')
    expect(saveBtn.props('disabled')).toBe(false)
  })

  it('shows backend unreachable error once and preserves previously saved settings', async () => {
    const unreachableMessage = '无法连接 DataAgent 服务，请确认服务已启动并检查 ODW_DATAAGENT_BASE_URL 配置'
    request.defaults.adapter = (config) => {
      if (config.method === 'get' && config.url === '/v1/settings/agent') {
        return Promise.resolve({
          status: 200,
          config,
          headers: {},
          data: {
            code: 200,
            data: { queryAgentId: 'agent_default', metadataAgentId: '' },
            message: 'ok'
          }
        })
      }
      if (config.method === 'put' && config.url === '/v1/settings/agent') {
        return Promise.reject(
          createHttpError(config, 400, {
            code: 500,
            message: unreachableMessage,
            data: null
          })
        )
      }
      return Promise.reject(new Error(`Unexpected request: ${config.method} ${config.url}`))
    }

    const wrapper = mountAgentSettings()
    await flush()

    const inputs = wrapper.findAllComponents({ name: 'ElInput' })
    await inputs[1].setValue('agent_meta')

    const saveBtn = wrapper.findAllComponents({ name: 'ElButton' }).find((b) => b.text().includes('保存'))
    await saveBtn.trigger('click')
    await flush()

    expect(errorSpy).toHaveBeenCalledTimes(1)
    expect(errorSpy).toHaveBeenCalledWith(unreachableMessage)
    expect(successSpy).not.toHaveBeenCalled()

    const tags = wrapper.findAllComponents({ name: 'ElTag' })
    expect(tags[0].text()).toBe('已配置')
    expect(tags[1].text()).toBe('未配置')
    expect(inputs[1].props('modelValue')).toBe('agent_meta')
  })
})
