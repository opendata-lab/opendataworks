// 服务账号 MCP 工具权限的显示规则，账号列表和工具权限抽屉共用
export function readOnlyNames(catalog) {
  return catalog.filter(t => t.readOnly).map(t => t.name)
}

/** 列表里「工具权限」列的标签。tools 为 null 表示全部工具。 */
export function toolsLabel(tools, catalog = []) {
  if (tools == null) return { text: '全部工具', type: 'success' }
  const total = catalog.length
  const reads = readOnlyNames(catalog)
  if (total && tools.length === reads.length && reads.every(n => tools.includes(n))) return { text: '全部只读', type: 'primary' }
  if (total && tools.length >= total) return { text: '全部读写', type: 'success' }
  return { text: total ? `自定义 ${tools.length}/${total}` : `自定义 ${tools.length} 个`, type: 'warning' }
}

/** 一组工具当前的档位：none / r / rw / mixed。始终开通的工具不参与判断。 */
export function groupLevel(tools, selected) {
  const free = tools.filter(t => !t.locked)
  const has = t => selected.has(t.name)
  if (free.every(t => !has(t))) return 'none'
  if (tools.every(has)) return tools.some(t => !t.readOnly) ? 'rw' : 'r'
  if (tools.filter(t => t.readOnly).every(has) && tools.filter(t => !t.readOnly).every(t => !has(t))) return 'r'
  return 'mixed'
}

export function applyGroupLevel(tools, selected, level) {
  const next = new Set(selected)
  tools.forEach(t => {
    if (t.locked) return
    const want = level === 'rw' || (level === 'r' && t.readOnly)
    want ? next.add(t.name) : next.delete(t.name)
  })
  return next
}

export function groupCatalog(catalog) {
  const groups = []
  catalog.forEach(t => {
    let g = groups.find(x => x.name === t.group)
    if (!g) groups.push(g = { name: t.group, tools: [] })
    g.tools.push(t)
  })
  return groups
}
