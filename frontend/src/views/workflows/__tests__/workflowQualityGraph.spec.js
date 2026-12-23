import { describe, expect, it } from 'vitest'
import { workflowQualityGraph } from '../workflowQualityGraph'

describe('workflowQualityGraph', () => {
  it('attaches current checks to the producer without adding check nodes to the DAG', () => {
    const definition = {
      taskDefinitionList: [
        { taskCode: 101, taskName: 'load', taskType: 'SEATUNNEL', xPlatformTaskMeta: { taskId: 1 } },
        { taskCode: 102, taskName: 'report', taskType: 'SQL', xPlatformTaskMeta: { taskId: 2 } }
      ],
      processTaskRelationList: [
        { preTaskCode: 0, postTaskCode: 101 },
        { preTaskCode: 101, postTaskCode: 102 }
      ]
    }
    const checks = [
      { producerTaskId: 1, tableId: 6, tableName: 'sales.orders', change: 'ADD', rules: [
        { id: 10, label: '行数下限', published: false }, { id: 11, label: '自定义 SQL', published: false }
      ] },
      { producerTaskId: 1, tableId: 7, tableName: 'sales.removed', change: 'REMOVE', rules: [
        { id: 12, label: '数据新鲜度', published: true }
      ] }
    ]
    const graph = workflowQualityGraph(JSON.stringify(definition), checks)
    expect(graph.edges).toEqual([{ id: '101-102', source: '101', target: '102' }])
    expect(graph.nodes.map(node => [node.id, node.data.ruleCount])).toEqual([['101', 2], ['102', 0]])
    expect(graph.nodes[0].data.rules.map(rule => rule.tableId)).toEqual([6, 6])
    expect(graph.nodes[1].position.x).toBeGreaterThan(graph.nodes[0].position.x)
  })
})
