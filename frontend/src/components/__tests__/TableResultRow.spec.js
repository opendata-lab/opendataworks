import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import TableResultRow from '../TableResultRow.vue'
import { personalObjectsApi } from '@/api/personalObjects'

vi.mock('@/api/personalObjects', () => ({
  personalObjectsApi: { setFavorite: vi.fn() }
}))

const sharedTable = {
  ref: { type: 'TABLE', id: '42', spaceId: '2' },
  name: 'orders',
  comment: '订单明细表',
  spaceName: '空间B',
  favorite: true,
  db: 'dw',
  layer: 'DWD',
  businessDomain: '交易域',
  dataDomain: '订单',
  owner: '王',
  spaces: [
    {
      ref: { type: 'TABLE', id: '42', spaceId: '1' },
      spaceId: '1',
      spaceName: '空间A',
      sourceId: '101',
      sourceName: 'A别名-主库',
      clusterId: '10',
      favorite: false,
      hitTypes: [],
      matchedFields: []
    },
    {
      ref: { type: 'TABLE', id: '42', spaceId: '2' },
      spaceId: '2',
      spaceName: '空间B',
      sourceId: '102',
      sourceName: 'B别名-主库',
      clusterId: '10',
      favorite: true,
      hitTypes: ['FIELD_COMMENT'],
      matchedFields: [{ fieldName: 'secret_margin', fieldNameHit: false, fieldComment: '敏感毛利' }]
    }
  ]
}

describe('TableResultRow', () => {
  let router
  beforeEach(async () => {
    personalObjectsApi.setFavorite.mockReset()
    router = createRouter({
      history: createMemoryHistory(),
      routes: ['/', '/tables/:id', '/datastudio', '/lineage'].map((p) => ({ path: p, component: { template: '<div />' } }))
    })
    await router.push('/')
  })

  it('defaults to the hitting space and switches star, alias, links and visible fields per space', async () => {
    // 即使当前空间是 1，但只有空间 2 有敏感字段命中 -> 默认选中空间 2
    const wrapper = mount(TableResultRow, {
      props: { item: sharedTable, keyword: '敏感毛利', currentSpaceId: '1' },
      global: { plugins: [router] }
    })

    expect(wrapper.classes()).toContain('result-card')
    expect(wrapper.get('.source-name').text()).toBe('B别名-主库')
    expect(wrapper.get('.field-hits').text()).toContain('secret_margin')
    expect(wrapper.get('.favorite-btn').classes()).toContain('starred')
    expect(wrapper.get('.result-title').attributes('href')).toContain('/tables/42?spaceId=2')

    // 切换到空间 A -> 别名、星标、字段命中与链接同步切换，不泄漏空间 B 的敏感字段
    const [chipA] = wrapper.findAll('.space-chip')
    await chipA.trigger('click')
    await flushPromises()
    expect(wrapper.get('.source-name').text()).toBe('A别名-主库')
    expect(wrapper.find('.field-hits').exists()).toBe(false)
    expect(wrapper.get('.favorite-btn').classes()).not.toContain('starred')
    expect(wrapper.get('.result-title').attributes('href')).toContain('/tables/42?spaceId=1')
    expect(wrapper.findAll('.action-link').map((a) => a.attributes('href'))).toEqual([
      '/datastudio?spaceId=1&tableId=42&clusterId=10&database=dw&tableName=orders',
      '/lineage?spaceId=1&tableId=42'
    ])
  })

  it('persists confirmed favorite update for original space after switching card space', async () => {
    let resolveUnstarB
    personalObjectsApi.setFavorite.mockImplementationOnce(() => new Promise((r) => { resolveUnstarB = r }))
    const wrapper = mount(TableResultRow, {
      props: { item: sharedTable, keyword: '敏感毛利', currentSpaceId: '1' },
      global: { plugins: [router] }
    })

    // 在空间 B（当前已收藏）点击取消收藏，响应前切到空间 A
    await wrapper.get('.favorite-btn').trigger('click')
    const [chipA, chipB] = wrapper.findAll('.space-chip')
    await chipA.trigger('click')
    expect(wrapper.get('.favorite-btn').classes()).not.toContain('starred')

    // 空间 B 的取消收藏成功返回后切回空间 B，B 保持已取消收藏
    resolveUnstarB({ ref: { type: 'TABLE', id: '42', spaceId: '2' }, favorite: false })
    await flushPromises()
    await chipB.trigger('click')
    expect(wrapper.get('.favorite-btn').classes()).not.toContain('starred')
  })
})
