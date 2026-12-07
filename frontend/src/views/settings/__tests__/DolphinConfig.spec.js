import { mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import DolphinConfig from '../DolphinConfig.vue'
import { settingsApi } from '@/api/settings'
import { taskApi } from '@/api/task'

vi.mock('@/api/settings', () => ({
  settingsApi: {
    listDolphinConfigs: vi.fn(),
    createDolphinConfig: vi.fn(),
    updateDolphinConfigById: vi.fn(),
    deleteDolphinConfig: vi.fn(),
    setDefaultDolphinConfig: vi.fn(),
    testDolphinConnection: vi.fn(),
    testSavedDolphinConnection: vi.fn()
  }
}))

vi.mock('@/api/task', () => ({
  taskApi: {
    fetchEnvironments: vi.fn()
  }
}))

const flushPromises = async () => {
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 10))
  await nextTick()
}

const createDeferred = () => {
  let resolve
  let reject
  const promise = new Promise((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

describe('DolphinConfig', () => {
  const largeCode = '9223372036854775807'
  const secondCode = '9007199254740999'

  beforeEach(() => {
    vi.clearAllMocks()
    settingsApi.listDolphinConfigs.mockResolvedValue([
      {
        id: 11,
        configName: 'Prod Dolphin',
        url: 'http://prod-ds:12345/dolphinscheduler',
        projectName: 'prod_proj',
        projectCode: '1001',
        tenantCode: 'default',
        workerGroup: 'default',
        seatunnelEnvironmentCode: largeCode,
        executionType: 'PARALLEL',
        isActive: true,
        isDefault: 1,
        description: ''
      },
      {
        id: 12,
        configName: 'Stage Dolphin',
        url: 'http://stage-ds:12345/dolphinscheduler',
        projectName: 'stage_proj',
        projectCode: '1002',
        tenantCode: 'default',
        workerGroup: 'default',
        seatunnelEnvironmentCode: null,
        executionType: 'PARALLEL',
        isActive: true,
        isDefault: 0,
        description: ''
      }
    ])
    settingsApi.updateDolphinConfigById.mockResolvedValue({})
    taskApi.fetchEnvironments.mockResolvedValue([
      { code: 9223372036854776000, codeStr: largeCode, name: 'seatunnel-prod', workerGroups: ['default'] },
      { code: 9007199254741000, codeStr: secondCode, name: 'seatunnel-alt', workerGroups: ['default'] }
    ])
  })

  const mountComponent = () =>
    mount(DolphinConfig, {
      global: {
        stubs: {
          SettingsSection: {
            template: '<div class="settings-section"><slot name="actions" /><slot /></div>'
          },
          ElDialog: {
            props: ['modelValue', 'title'],
            template: '<div v-if="modelValue" class="el-dialog"><slot /><slot name="footer" /></div>'
          },
          ElForm: {
            template: '<form><slot /></form>',
            methods: {
              validate: () => Promise.resolve(true)
            }
          }
        }
      }
    })

  const findEditButtons = (wrapper) =>
    wrapper.findAllComponents({ name: 'ElButton' }).filter((btn) => btn.text() === '编辑')

  const findEnvSelect = (wrapper) => wrapper.findAllComponents({ name: 'ElSelect' })[0]

  const findRefreshButton = (wrapper) =>
    wrapper.findAllComponents({ name: 'ElButton' }).find((btn) => btn.text() === '刷新')

  const findFormInputByProp = (wrapper, prop) => {
    const formItem = wrapper
      .findAllComponents({ name: 'ElFormItem' })
      .find((item) => item.props('prop') === prop)
    return formItem?.findComponent({ name: 'ElInput' })
  }

  it('loads environments by saved config id, binds rendered options to raw codeStr, and submits selected or cleared code', async () => {
    const wrapper = mountComponent()
    await flushPromises()

    await findEditButtons(wrapper)[0].trigger('click')
    await flushPromises()

    expect(taskApi.fetchEnvironments).toHaveBeenCalledWith({ dolphinConfigId: 11 })

    const envSelect = findEnvSelect(wrapper)
    expect(envSelect.props('modelValue')).toBe(largeCode)
    expect(envSelect.props('disabled')).toBe(false)

    // Verify rendered ElOption values use the lossless raw decimal string (codeStr), not precision-lost env.code
    const options = envSelect.findAllComponents({ name: 'ElOption' })
    expect(options).toHaveLength(2)
    expect(options[0].props('value')).toBe(largeCode)
    expect(options[1].props('value')).toBe(secondCode)

    // Pick through the actual rendered option's value
    await envSelect.vm.$emit('update:modelValue', options[1].props('value'))
    await nextTick()

    const saveBtn = wrapper.findAllComponents({ name: 'ElButton' }).find((btn) => btn.text() === '保存')
    await saveBtn.trigger('click')
    await flushPromises()

    expect(settingsApi.updateDolphinConfigById).toHaveBeenCalledWith(
      11,
      expect.objectContaining({
        seatunnelEnvironmentCode: secondCode
      })
    )

    // Reopen and explicitly clear the SeaTunnel environment -> sends null
    settingsApi.updateDolphinConfigById.mockClear()
    await findEditButtons(wrapper)[0].trigger('click')
    await flushPromises()

    const reopenedEnvSelect = findEnvSelect(wrapper)
    await reopenedEnvSelect.vm.$emit('update:modelValue', null)
    await nextTick()

    const saveBtnAgain = wrapper.findAllComponents({ name: 'ElButton' }).find((btn) => btn.text() === '保存')
    await saveBtnAgain.trigger('click')
    await flushPromises()

    expect(settingsApi.updateDolphinConfigById).toHaveBeenCalledWith(
      11,
      expect.objectContaining({
        seatunnelEnvironmentCode: null
      })
    )
  })

  it('disables SeaTunnel environment picker, shows hint, and omits field when url or token is modified', async () => {
    const wrapper = mountComponent()
    await flushPromises()

    await findEditButtons(wrapper)[0].trigger('click')
    await flushPromises()

    const urlInput = findFormInputByProp(wrapper, 'url')
    await urlInput.setValue('http://new-ds:12345/dolphinscheduler')
    await nextTick()

    expect(findEnvSelect(wrapper).props('disabled')).toBe(true)
    expect(findRefreshButton(wrapper).props('disabled')).toBe(true)
    expect(wrapper.text()).toContain('修改连接信息后请先保存，再选择 Environment')

    const saveBtn = wrapper.findAllComponents({ name: 'ElButton' }).find((btn) => btn.text() === '保存')
    await saveBtn.trigger('click')
    await flushPromises()

    expect(settingsApi.updateDolphinConfigById).toHaveBeenCalledTimes(1)
    const [savedIdByUrl, payloadByUrl] = settingsApi.updateDolphinConfigById.mock.calls[0]
    expect(savedIdByUrl).toBe(11)
    expect(Object.prototype.hasOwnProperty.call(payloadByUrl, 'seatunnelEnvironmentCode')).toBe(false)

    // Reopen and edit only token -> also disables picker, shows hint, and omits seatunnelEnvironmentCode
    settingsApi.updateDolphinConfigById.mockClear()
    await findEditButtons(wrapper)[0].trigger('click')
    await flushPromises()

    const tokenInput = findFormInputByProp(wrapper, 'token')
    await tokenInput.setValue('new-secret-token')
    await nextTick()

    expect(findEnvSelect(wrapper).props('disabled')).toBe(true)
    expect(findRefreshButton(wrapper).props('disabled')).toBe(true)
    expect(wrapper.text()).toContain('修改连接信息后请先保存，再选择 Environment')

    const saveBtnToken = wrapper.findAllComponents({ name: 'ElButton' }).find((btn) => btn.text() === '保存')
    await saveBtnToken.trigger('click')
    await flushPromises()

    expect(settingsApi.updateDolphinConfigById).toHaveBeenCalledTimes(1)
    const [savedIdByToken, payloadByToken] = settingsApi.updateDolphinConfigById.mock.calls[0]
    expect(savedIdByToken).toBe(11)
    expect(Object.prototype.hasOwnProperty.call(payloadByToken, 'seatunnelEnvironmentCode')).toBe(false)
  })

  it('clears previous config options immediately and disables select while loading on switch or reopen', async () => {
    const secondLoad = createDeferred()
    taskApi.fetchEnvironments
      .mockResolvedValueOnce([
        { code: 9223372036854776000, codeStr: largeCode, name: 'seatunnel-prod', workerGroups: ['default'] }
      ])
      .mockReturnValueOnce(secondLoad.promise)

    const wrapper = mountComponent()
    await flushPromises()

    // Open first config -> loads its environment options
    await findEditButtons(wrapper)[0].trigger('click')
    await flushPromises()

    expect(findEnvSelect(wrapper).findAllComponents({ name: 'ElOption' })).toHaveLength(1)
    expect(findEnvSelect(wrapper).props('disabled')).toBe(false)

    // Close dialog via cancel -> clears options
    const cancelBtn = wrapper.findAllComponents({ name: 'ElButton' }).find((btn) => btn.text() === '取消')
    await cancelBtn.trigger('click')
    await nextTick()

    // Open second config while its environment fetch is still pending
    await findEditButtons(wrapper)[1].trigger('click')
    await nextTick()

    const loadingSelect = findEnvSelect(wrapper)
    expect(loadingSelect.props('loading')).toBe(true)
    expect(loadingSelect.props('disabled')).toBe(true)
    expect(findRefreshButton(wrapper).props('disabled')).toBe(true)
    expect(loadingSelect.findAllComponents({ name: 'ElOption' })).toHaveLength(0)

    // Resolve second config's environments -> select enables and shows only second config's options
    secondLoad.resolve([
      { code: 9007199254741000, codeStr: secondCode, name: 'seatunnel-stage', workerGroups: ['default'] }
    ])
    await flushPromises()

    const loadedSelect = findEnvSelect(wrapper)
    expect(loadedSelect.props('loading')).toBe(false)
    expect(loadedSelect.props('disabled')).toBe(false)
    const loadedOptions = loadedSelect.findAllComponents({ name: 'ElOption' })
    expect(loadedOptions).toHaveLength(1)
    expect(loadedOptions[0].props('value')).toBe(secondCode)
  })

  it('disables SeaTunnel environment selection before a new config is saved', async () => {
    const wrapper = mountComponent()
    await flushPromises()

    const createBtn = wrapper.findAllComponents({ name: 'ElButton' }).find((btn) => btn.text() === '新增环境')
    await createBtn.trigger('click')
    await flushPromises()

    expect(taskApi.fetchEnvironments).not.toHaveBeenCalled()
    const disabledInputs = wrapper
      .findAllComponents({ name: 'ElInput' })
      .filter((input) => input.props('disabled') === true)
    expect(disabledInputs.some((input) => String(input.props('placeholder')).includes('保存配置后'))).toBe(true)
  })
})
