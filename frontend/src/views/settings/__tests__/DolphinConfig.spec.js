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

  it('loads environments by saved config id, uses lossless codeStr, and submits selected or cleared code', async () => {
    const wrapper = mountComponent()
    await flushPromises()

    const editBtn = wrapper.findAllComponents({ name: 'ElButton' }).find((btn) => btn.text() === '编辑')
    expect(editBtn).toBeTruthy()
    await editBtn.trigger('click')
    await flushPromises()

    expect(taskApi.fetchEnvironments).toHaveBeenCalledWith({ dolphinConfigId: 11 })

    const selects = wrapper.findAllComponents({ name: 'ElSelect' })
    const envSelect = selects[0]
    expect(envSelect.props('modelValue')).toBe(largeCode)

    // Switch to another large (> JS MAX_SAFE_INTEGER) environment code via codeStr
    await envSelect.vm.$emit('update:modelValue', secondCode)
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
    await editBtn.trigger('click')
    await flushPromises()

    const reopenedEnvSelect = wrapper.findAllComponents({ name: 'ElSelect' })[0]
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
