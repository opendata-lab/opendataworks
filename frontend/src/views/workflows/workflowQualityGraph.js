export function workflowQualityGraph(rawDefinition, checks) {
  let definition
  try {
    definition = typeof rawDefinition === 'string' ? JSON.parse(rawDefinition) : rawDefinition
  } catch {
    return { nodes: [], edges: [] }
  }
  const tasks = definition?.taskDefinitionList || []
  const codes = new Set(tasks.map(task => String(task.taskCode ?? task.code)))
  const predecessors = new Map()
  const edges = []
  for (const relation of definition?.processTaskRelationList || []) {
    const source = String(relation.preTaskCode)
    const target = String(relation.postTaskCode)
    if (!codes.has(source) || !codes.has(target)) continue
    if (!predecessors.has(target)) predecessors.set(target, [])
    predecessors.get(target).push(source)
    edges.push({ id: `${source}-${target}`, source, target })
  }

  const columns = new Map()
  const visiting = new Set()
  const columnOf = id => {
    if (columns.has(id)) return columns.get(id)
    if (visiting.has(id)) return 0
    visiting.add(id)
    const column = Math.max(0, ...(predecessors.get(id) || []).map(parent => columnOf(parent) + 1))
    visiting.delete(id)
    columns.set(id, column)
    return column
  }

  const rulesByTask = new Map()
  for (const check of checks) {
    if (check.change === 'REMOVE') continue
    const producer = String(check.producerTaskId)
    const rules = rulesByTask.get(producer) || []
    rules.push(...check.rules.map(rule => ({ ...rule, tableId: check.tableId, tableName: check.tableName })))
    rulesByTask.set(producer, rules)
  }

  const lanes = new Map()
  const nodes = tasks.map(task => {
    const id = String(task.taskCode ?? task.code)
    const column = columnOf(id)
    const lane = lanes.get(column) || 0
    lanes.set(column, lane + 1)
    const rules = rulesByTask.get(String(task.xPlatformTaskMeta?.taskId)) || []
    return {
      id,
      type: 'workflow-task',
      position: { x: column * 300, y: lane * 132 },
      data: { name: task.taskName || task.name, type: task.taskType, rules, ruleCount: rules.length }
    }
  })
  return { nodes, edges }
}
