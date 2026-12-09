import { definition } from '@/utils/__tests__/datasourceFixtures'
import { describe, it, expect, vi, afterEach } from 'vitest'
import { mount } from '@vue/test-utils'
import { defineComponent, h, reactive, ref } from 'vue'
import Columns from '../components/DataStudioRightPanelColumns.vue'

vi.mock('@/demo/runtime', () => ({ isDemoMode: false }))
let wrapper
afterEach(() => { wrapper?.unmount() })

const ElTableStub = defineComponent({
  name: 'ElTable',
  inheritAttrs: false,
  props: { data: { type: Array, default: () => [] } },
  setup(props, { slots }) {
    return () => {
      const cols = (slots.default ? slots.default() : []).filter(
        (vnode) => vnode && vnode.children && typeof vnode.children.default === 'function',
      )
      return h('table', [
        h(
          'tbody',
          props.data.map((row, $index) =>
            h(
              'tr',
              { key: $index },
              cols.map((col, colIndex) =>
                h('td', { key: colIndex }, col.children.default({ row, $index })),
              ),
            ),
          ),
        ),
      ])
    }
  },
})

const passStub = { inheritAttrs: false, template: '<span><slot /></span>' }
const popconfirmStub = { inheritAttrs: false, template: '<span><slot name="reference" /></span>' }
const inputStub = { inheritAttrs: false, template: '<input />' }

describe('primary key controls', () => {
  it.each([
    ['MYSQL', 1, [true, true, false]],
    ['', 1, [true, true, false]], // 旧缓存从连接配置恢复类型
    ['MYSQL', 0, [false, false, false]],
    ['DORIS', 1, [true, true, true]],
    ['DORIS', 0, [true, true, true]],
  ])('%s synced=%s applies row-specific primary edit permissions', (sourceType, isSynced, disabled) => {
    const rows = reactive([{ id: 1, fieldName: 'id', isPrimary: 1 }, { id: 2, fieldName: 'name', isPrimary: 0 }, { id: null, fieldName: 'new_key', isPrimary: 0 }])
    const ctx = {
      activeTab: ref('t1'), tabStates: reactive({ t1: { table: { sourceType, typeDefinition: definition(sourceType || 'MYSQL'), isSynced }, fieldsEditing: true } }),
      getTableSourceType: () => sourceType || 'MYSQL',
      hasEngineProperties: () => sourceType === 'DORIS', structureEditBlockedReason: () => (sourceType === 'POSTGRESQL' ? 'PostgreSQL 暂不支持在线修改表结构' : ''), isAggregateTable: () => false,
      getFieldRows: () => rows, addField: vi.fn(), removeField: vi.fn(), generateMetadata: vi.fn(),
    }
    wrapper = mount(Columns, {
      global: {
        provide: { dataStudioCtx: ctx },
        stubs: {
          ElTable: ElTableStub,
          ElTooltip: passStub,
          ElPopconfirm: popconfirmStub,
          ElInput: inputStub,
          ElButton: passStub,
          ElTag: passStub,
        },
      },
    })
    const switches = wrapper.findAll('tbody input[role="switch"]')
    expect(switches).toHaveLength(6)
    disabled.forEach((value, i) => {
      expect(switches[i * 2 + 1].element.disabled).toBe(value)
      expect(switches[i * 2].element.disabled).toBe(false)
    })
  })
})
