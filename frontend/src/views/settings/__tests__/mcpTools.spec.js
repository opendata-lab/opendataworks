import { describe, expect, it } from 'vitest'
import { applyGroupLevel, groupCatalog, groupLevel, toolsLabel } from '../mcpTools'

const catalog = [
  { name: 'odw_list_my_spaces', group: '空间与元数据', readOnly: true, locked: true },
  { name: 'odw_search_tables', group: '空间与元数据', readOnly: true },
  { name: 'odw_preview_create_table', group: '数据表', readOnly: true },
  { name: 'odw_create_table', group: '数据表', readOnly: false },
  { name: 'odw_update_table_metadata', group: '数据表', readOnly: false }
]

describe('service account MCP tool labels and groups', () => {
  it('labels all, read-only and custom selections', () => {
    expect(toolsLabel(null, catalog).text).toBe('全部工具')
    expect(toolsLabel(['odw_list_my_spaces', 'odw_search_tables', 'odw_preview_create_table'], catalog).text).toBe('全部只读')
    expect(toolsLabel(['odw_list_my_spaces', 'odw_create_table'], catalog).text).toBe('自定义 2/5')
    expect(toolsLabel(['odw_list_my_spaces'], []).text).toBe('自定义 1 个')
  })

  it('switches a group between none, read-only and read-write, keeping the locked tool', () => {
    const [meta, table] = groupCatalog(catalog)
    let selected = new Set(catalog.map(t => t.name))
    expect(groupLevel(table.tools, selected)).toBe('rw')
    selected = applyGroupLevel(table.tools, selected, 'r')
    expect(groupLevel(table.tools, selected)).toBe('r')
    expect(selected.has('odw_create_table')).toBe(false)
    selected = applyGroupLevel(meta.tools, selected, 'none')
    expect(selected.has('odw_list_my_spaces')).toBe(true)
    expect(groupLevel(meta.tools, selected)).toBe('none')
    selected.add('odw_create_table')
    expect(groupLevel(table.tools, selected)).toBe('mixed')
  })
})
