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

  it('ignores stale in-flight response when objectRef switches space', async () => {
    let resolveFirst
    personalObjectsApi.setFavorite.mockImplementationOnce(() => new Promise((r) => { resolveFirst = r }))
    const refA = { type: 'TABLE', id: '42', spaceId: '1' }
    const refB = { type: 'TABLE', id: '42', spaceId: '2' }
    const wrapper = mount(FavoriteButton, { props: { objectRef: refA, modelValue: false } })

    await wrapper.get('button').trigger('click')
    await wrapper.setProps({ objectRef: refB, modelValue: false })
    resolveFirst({ ref: refA, favorite: true })
    await flushPromises()
    expect(wrapper.get('button').classes()).not.toContain('starred')
    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
  })
})
