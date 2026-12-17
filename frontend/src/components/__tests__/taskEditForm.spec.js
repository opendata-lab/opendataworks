import { describe, expect, it } from 'vitest'
import {
  buildTaskPayload,
  buildTaskSaveSuccessMessage,
  createDefaultTaskModel,
  resolveTaskWorkflowId,
  shouldPromptUnboundWorkflowGuidance,
  syncTaskDatasourceType
} from '../taskEditForm'

describe('taskEditForm', () => {
  it('defaults dolphinFlag to YES, spaceDatasourceId and datasourceType to null for new tasks without legacy DataX fields', () => {
    const model = createDefaultTaskModel()
    expect(model.dolphinFlag).toBe('YES')
    expect(model.spaceDatasourceId).toBeNull()
    expect(model.datasourceType).toBeNull()
    expect(model.syncConfig).toBeNull()
    expect(model).not.toHaveProperty('targetDatasourceName')
    expect(model).not.toHaveProperty('sourceTable')
    expect(model).not.toHaveProperty('targetTable')
    expect(model).not.toHaveProperty('columnMapping')
  })

  it('preserves spaceDatasourceId for SQL tasks and clears it for non-SQL tasks', () => {
    const sqlPayload = buildTaskPayload({
      ...createDefaultTaskModel(),
      taskName: 'sql_with_space_ds',
      dolphinNodeType: 'SQL',
      spaceDatasourceId: 42
    })
    expect(sqlPayload.spaceDatasourceId).toBe(42)

    const shellPayload = buildTaskPayload({
      ...createDefaultTaskModel(),
      taskName: 'shell_task',
      dolphinNodeType: 'SHELL',
      spaceDatasourceId: 42
    })
    expect(shellPayload.spaceDatasourceId).toBeNull()
  })

  it('builds SEATUNNEL payload with syncConfig and omits legacy DataX fields', () => {
    const syncConfig = {
      source: { datasource: 'mysql_order', table: 'shop.orders' },
      target: { datasource: 'doris_dw', table: 'ods.ods_orders', writeMode: 'append' }
    }
    const payload = buildTaskPayload({
      ...createDefaultTaskModel(),
      taskName: 'batch_sync_demo',
      dolphinNodeType: 'SEATUNNEL',
      datasourceName: 'ignored_dolphin_ds',
      datasourceType: 'MYSQL',
      taskSql: 'SELECT 1',
      targetDatasourceName: 'legacy_ds',
      sourceTable: 'legacy_src',
      targetTable: 'legacy_tgt',
      columnMapping: '{}',
      syncConfig
    })

    expect(payload.syncConfig).toEqual(syncConfig)
    expect(payload.datasourceName).toBeNull()
    expect(payload.datasourceType).toBeNull()
    expect(payload.taskSql).toBeNull()
    expect(payload).not.toHaveProperty('targetDatasourceName')
    expect(payload).not.toHaveProperty('sourceTable')
    expect(payload).not.toHaveProperty('targetTable')
    expect(payload).not.toHaveProperty('columnMapping')
  })

  it('clears syncConfig for non-SEATUNNEL tasks', () => {
    const payload = buildTaskPayload({
      ...createDefaultTaskModel(),
      taskName: 'sql_task',
      dolphinNodeType: 'SQL',
      syncConfig: { source: { datasource: 'a', table: 'b.c' } }
    })

    expect(payload.syncConfig).toBeNull()
  })

  it('normalizes dolphinFlag and preserves it in save payload', () => {
    const payload = buildTaskPayload({
      ...createDefaultTaskModel(),
      taskName: 'task_demo',
      dolphinFlag: 'no',
      datasourceName: ' ',
      datasourceType: 'DORIS'
    })

    expect(payload.dolphinFlag).toBe('NO')
    expect(payload.datasourceName).toBeNull()
    expect(payload.datasourceType).toBeNull()
  })

  it('syncs datasourceType from matched dolphin datasource option', () => {
    const task = {
      ...createDefaultTaskModel(),
      datasourceName: 'oceanbase_prod',
      datasourceType: 'DORIS'
    }

    syncTaskDatasourceType(task, [
      { name: 'mysql_ds', type: 'MYSQL' },
      { name: 'oceanbase_prod', type: 'OCEANBASE' }
    ])

    expect(task.datasourceType).toBe('OCEANBASE')
    expect(buildTaskPayload(task).datasourceType).toBe('OCEANBASE')
  })

  it('clears datasourceType when datasourceName is empty', () => {
    const task = {
      ...createDefaultTaskModel(),
      datasourceName: '   ',
      datasourceType: 'OCEANBASE'
    }

    syncTaskDatasourceType(task, [{ name: 'oceanbase_prod', type: 'OCEANBASE' }])

    expect(task.datasourceName).toBe('')
    expect(task.datasourceType).toBeNull()
    expect(buildTaskPayload(task).datasourceType).toBeNull()
  })

  it('normalizes cleared workflowId to explicit null in save payload so backend unbinds it', () => {
    const undefinedPayload = buildTaskPayload({
      ...createDefaultTaskModel(),
      taskName: 'task_unbind_undefined',
      workflowId: undefined
    })
    const emptyPayload = buildTaskPayload({
      ...createDefaultTaskModel(),
      taskName: 'task_unbind_empty',
      workflowId: ''
    })
    const boundPayload = buildTaskPayload({
      ...createDefaultTaskModel(),
      taskName: 'task_bound',
      workflowId: 42
    })

    expect(Object.prototype.hasOwnProperty.call(undefinedPayload, 'workflowId')).toBe(true)
    expect(undefinedPayload.workflowId).toBeNull()
    expect(JSON.parse(JSON.stringify(undefinedPayload))).toHaveProperty('workflowId', null)

    expect(emptyPayload.workflowId).toBeNull()
    expect(JSON.parse(JSON.stringify(emptyPayload))).toHaveProperty('workflowId', null)

    expect(boundPayload.workflowId).toBe(42)
  })

  it('resolves workflowId from saved response, payload, or draft task', () => {
    expect(resolveTaskWorkflowId({ workflowId: 12 }, {}, {})).toBe(12)
    expect(resolveTaskWorkflowId({ task: { workflowId: 13 } }, {}, {})).toBe(13)
    expect(resolveTaskWorkflowId({}, { task: { workflowId: 14 } }, {})).toBe(14)
    expect(resolveTaskWorkflowId({}, {}, { workflowId: 15 })).toBe(15)
    expect(resolveTaskWorkflowId({}, { task: { workflowId: '' } }, { workflowId: null })).toBeNull()
  })

  it('marks related task saves without workflow as needing workflow guidance', () => {
    expect(shouldPromptUnboundWorkflowGuidance(null, { fromRelatedTask: true })).toBe(true)
    expect(shouldPromptUnboundWorkflowGuidance(12, { fromRelatedTask: true })).toBe(false)
    expect(shouldPromptUnboundWorkflowGuidance(null, { fromRelatedTask: false })).toBe(false)
  })

  it('uses workflow-aware success messages after related task saves', () => {
    expect(buildTaskSaveSuccessMessage(false, 12, { fromRelatedTask: true })).toBe('创建成功，工作流有变化')
    expect(buildTaskSaveSuccessMessage(false, null, { fromRelatedTask: true })).toBe('创建成功，请绑定工作流后发布上线')
    expect(buildTaskSaveSuccessMessage(true, null, { fromRelatedTask: false })).toBe('更新成功')
  })
})
