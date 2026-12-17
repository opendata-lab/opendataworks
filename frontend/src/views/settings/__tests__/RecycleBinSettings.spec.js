import { flushPromises, mount } from '@vue/test-utils'
import { expect, it } from 'vitest'
import ElementPlus from 'element-plus'
import request from '@/utils/request'
import RecycleBinSettings from '../RecycleBinSettings.vue'

it('loads and saves the platform retention period without a space', async () => {
  const previous = request.defaults.adapter
  const calls = []
  request.defaults.adapter = async config => {
    calls.push([config.method, config.url, config.params])
    return { config, status: 200, data: { code: 200, data: config.params?.days ?? 30 } }
  }
  const wrapper = mount(RecycleBinSettings, { global: { plugins: [ElementPlus] } })
  try {
    await flushPromises()
    const input = wrapper.get('input')
    expect(input.element.value).toBe('30')
    await input.setValue('7')
    await input.trigger('change')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(calls).toEqual([
      ['get', '/v1/settings/recycle-bin', undefined],
      ['put', '/v1/settings/recycle-bin', { days: 7 }]
    ])
  } finally {
    wrapper.unmount()
    request.defaults.adapter = previous
  }
})
