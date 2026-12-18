import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import FavoriteButton from '../FavoriteButton.vue'
import { personalObjectsApi } from '@/api/personalObjects'

vi.mock('@/api/personalObjects', () => ({
  personalObjectsApi: { setFavorite: vi.fn() }
}))

describe('FavoriteButton', () => {
  beforeEach(() => personalObjectsApi.setFavorite.mockReset())

  it('toggles optimistically and emits updated value', async () => {
    const refObj = { type: 'TABLE', id: '42', spaceId: '7' }
    personalObjectsApi.setFavorite.mockResolvedValueOnce({ ref: refObj, favorite: true })
    const wrapper = mount(FavoriteButton, { props: { objectRef: refObj, modelValue: false } })

    await wrapper.get('button').trigger('click')
    expect(wrapper.get('button').classes()).toContain('starred')
    await flushPromises()
    expect(personalObjectsApi.setFavorite).toHaveBeenCalledWith(refObj, true)
    expect(wrapper.emitted('update:modelValue')).toEqual([[true]])
    expect(wrapper.emitted('change')?.[0]?.[0]).toEqual({ ref: refObj, favorite: true })
  })

  it('reverts optimistic state on failure', async () => {
    const refObj = { type: 'TABLE', id: '42', spaceId: '7' }
    let rejectReq
    personalObjectsApi.setFavorite.mockImplementationOnce(() => new Promise((_, rej) => { rejectReq = rej }))
    const wrapper = mount(FavoriteButton, { props: { objectRef: refObj, modelValue: true } })

    await wrapper.get('button').trigger('click')
    expect(wrapper.get('button').classes()).not.toContain('starred')
    rejectReq(new Error('network'))
    await flushPromises()
    expect(wrapper.get('button').classes()).toContain('starred')
    expect(wrapper.emitted('error')).toHaveLength(1)
  })

  it('keeps per-ref pending and confirmed state across space switches', async () => {
    let resolveA
    personalObjectsApi.setFavorite.mockImplementationOnce(() => new Promise((r) => { resolveA = r }))
    const refA = { type: 'TABLE', id: '42', spaceId: '1' }
    const refB = { type: 'TABLE', id: '42', spaceId: '2' }
    const wrapper = mount(FavoriteButton, { props: { objectRef: refA, modelValue: true } })

    // 在 A 取消收藏，响应前切到 B
    await wrapper.get('button').trigger('click')
    await wrapper.setProps({ objectRef: refB, modelValue: false })
    expect(wrapper.get('button').classes()).not.toContain('starred')

    // A 成功回写后，B 保持独立不变，切回 A 能看到 A 已取消收藏
    resolveA({ ref: refA, favorite: false })
    await flushPromises()
    expect(wrapper.get('button').classes()).not.toContain('starred')
    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
    expect(wrapper.emitted('change')?.[0]?.[0]).toEqual({ ref: refA, favorite: false })

    await wrapper.setProps({ objectRef: refA, modelValue: true })
    expect(wrapper.get('button').classes()).not.toContain('starred')
  })
})
