import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import TableResultRow from '../TableResultRow.vue'
import { personalObjectsApi } from '@/api/personalObjects'

vi.mock('@/api/personalObjects', () => ({
  personalObjectsApi: { setFavorite: vi.fn(), recordVisit: vi.fn().mockResolvedValue(null) }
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
    personalObjectsApi.recordVisit.mockReset().mockResolvedValue(null)
    router = createRouter({
      history: createMemoryHistory(),
      routes: ['/', '/tables/:id', '/datastudio', '/lineage'].map((p) => ({ path: p, component: { template: '<div />' } }))
    })
    await router.push('/')
  })

  it('uses pickDefaultTableSpace for star/links/fields and opens table in clicked space while recording visit', async () => {
    // 当前空间是 1，但只有空间 2 有敏感字段命中 -> 默认上下文选空间 2；当前空间标签为蓝色且带「（当前）」
    const wrapper = mount(TableResultRow, {
      props: { item: sharedTable, keyword: '敏感毛利', currentSpaceId: '1' },
      global: { plugins: [router] }
    })

    expect(wrapper.classes()).toContain('result-card')
    expect(wrapper.get('.source-name').text()).toBe('B别名-主库')
    expect(wrapper.get('.field-hits').text()).toContain('secret_margin')
    expect(wrapper.get('.favorite-btn').classes()).toContain('starred')
    expect(wrapper.get('.result-title').attributes('href')).toContain('/tables/42?spaceId=2')
    expect(wrapper.findAll('.action-link').map((a) => a.attributes('href'))).toEqual([
      '/datastudio?spaceId=2&tableId=42&clusterId=10&database=dw&tableName=orders',
      '/lineage?spaceId=2&tableId=42'
    ])

    const [chipA, chipB] = wrapper.findAll('.space-chip')
    expect(chipA.classes()).toContain('tag-blue')
    expect(chipA.text()).toBe('空间A（当前）')
    expect(chipA.attributes('title')).toBe('在「空间A」打开此表')
    expect(chipA.attributes('href')).toBe('/tables/42?spaceId=1')
    expect(chipB.classes()).toContain('tag-gray')
    expect(chipB.text()).toBe('空间B')
    expect(chipB.attributes('title')).toBe('在「空间B」打开此表')
    expect(chipB.attributes('href')).toBe('/tables/42?spaceId=2')

    // 点击空间 A 标签直接以空间 A 打开表详情并记录访问
    await chipA.trigger('click')
    await flushPromises()
    expect(personalObjectsApi.recordVisit).toHaveBeenCalledWith({ type: 'TABLE', id: '42', spaceId: '1' })
    expect(router.currentRoute.value.fullPath).toBe('/tables/42?spaceId=1')
  })

  it('renders 未分层 and 未归类 when layer and domains are null', async () => {
    const wrapper = mount(TableResultRow, {
      props: {
        item: { ...sharedTable, layer: '', businessDomain: null, dataDomain: null },
        currentSpaceId: '1'
      },
      global: { plugins: [router] }
    })

    expect(wrapper.text()).toContain('未分层')
    expect(wrapper.text()).toContain('未归类')
    expect(wrapper.text()).not.toContain('未分类')
  })

  it('toggles favorite on default space ref', async () => {
    personalObjectsApi.setFavorite.mockResolvedValueOnce({
      ref: { type: 'TABLE', id: '42', spaceId: '2' },
      favorite: false
    })
    const wrapper = mount(TableResultRow, {
      props: { item: sharedTable, keyword: '敏感毛利', currentSpaceId: '1' },
      global: { plugins: [router] }
    })

    await wrapper.get('.favorite-btn').trigger('click')
    await flushPromises()
    expect(personalObjectsApi.setFavorite).toHaveBeenCalledWith({ type: 'TABLE', id: '42', spaceId: '2' }, false)
    expect(wrapper.get('.favorite-btn').classes()).not.toContain('starred')
  })
})
