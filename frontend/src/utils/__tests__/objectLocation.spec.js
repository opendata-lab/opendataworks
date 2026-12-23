import { describe, expect, it } from 'vitest'
import {
  highlightSegments,
  objectLocation,
  pickDefaultTableSpace,
  refKey,
  tableLineageLocation,
  tableStudioLocation
} from '../objectLocation'

describe('objectLocation', () => {
  it('maps every supported ObjectRef type to its in-app target', () => {
    expect(objectLocation({ type: 'TABLE', id: '42', spaceId: '7' }))
      .toEqual({ path: '/tables/42', query: { spaceId: '7' } })
    expect(objectLocation({ type: 'WORKFLOW', id: '11', spaceId: '7' }))
      .toEqual({ path: '/workflows/11', query: { spaceId: '7' } })
    expect(objectLocation({ type: 'TASK', id: '21', spaceId: '7' }))
      .toEqual({ path: '/tasks', query: { spaceId: '7', taskId: '21' } })
    expect(objectLocation({ type: 'QUERY_HISTORY', id: '900', spaceId: '7' }))
      .toEqual({ path: '/datastudio', query: { spaceId: '7', historyId: '900' } })
    expect(objectLocation({ type: 'RUN', id: '301', spaceId: '7' }))
      .toEqual({ path: '/runs', query: { scope: 'current', spaceId: '7', runId: '301' } })
    expect(objectLocation({ type: 'ISSUE', id: '55', spaceId: '7' }))
      .toEqual({ path: '/inspection', query: { spaceId: '7', issueId: '55' } })
    expect(objectLocation({ type: 'SPACE_SOURCE', id: '101', spaceId: '7' }))
      .toEqual({ path: '/settings', query: { tab: 'datasource', spaceId: '7', sourceId: '101' } })
    expect(objectLocation({ type: 'SPACE_SOURCE', id: '101', spaceId: '7' }, { intent: 'metadata' }))
      .toEqual({ path: '/metadata-sync', query: { spaceId: '7', spaceDatasourceId: '101' } })
    expect(objectLocation({ type: 'COMPUTE_SOURCE', id: '10', spaceId: null }))
      .toEqual({ path: '/metadata-sync', query: { sourceId: '10', tab: 'history' } })
    // 备份失败：空间消息去空间备份记录（只看失败），平台级消息和容量去平台设置
    expect(objectLocation({ type: 'BACKUP_RUN', id: '70', spaceId: '7' }))
      .toEqual({ path: '/backup', query: { spaceId: '7', status: 'FAILED' } })
    expect(objectLocation({ type: 'BACKUP_RUN', id: '70', spaceId: null }))
      .toEqual({ path: '/settings', query: { tab: 'backup' } })
    expect(objectLocation({ type: 'BACKUP_CAPACITY', id: '1', spaceId: null }))
      .toEqual({ path: '/settings', query: { tab: 'backup' } })
    expect(objectLocation({ type: 'COMPUTE_SOURCE', id: '10', spaceId: null }, { category: 'METADATA' }))
      .toEqual({ path: '/metadata-sync', query: { sourceId: '10', tab: 'history', status: 'ABNORMAL' } })
    expect(objectLocation({ type: 'COMPUTE_SOURCE', id: '10', spaceId: null }, { category: 'METADATA', historyId: '601' }))
      .toEqual({ path: '/metadata-sync', query: { sourceId: '10', tab: 'history', status: 'ABNORMAL', historyId: '601' } })
    expect(objectLocation({ type: 'COMPUTE_SOURCE', id: '10', spaceId: null }, { category: 'METADATA', historyId: '0' }))
      .toEqual({ path: '/metadata-sync', query: { sourceId: '10', tab: 'history', status: 'ABNORMAL' } })
    expect(objectLocation({ type: 'SPACE', id: '7', spaceId: null }))
      .toEqual({ path: '/workflows', query: { spaceId: '7' } })
  })

  it('rejects forged, missing, or unknown refs', () => {
    expect(objectLocation(null)).toBeNull()
    expect(objectLocation({ type: 'TABLE', id: '42', spaceId: null })).toBeNull()
    expect(objectLocation({ type: 'TABLE', id: '0', spaceId: '7' })).toBeNull()
    expect(objectLocation({ type: 'TABLE', id: '../evil', spaceId: '7' })).toBeNull()
    expect(objectLocation({ type: 'UNKNOWN', id: '1', spaceId: '1' })).toBeNull()
    expect(objectLocation({ type: 'SPACE', id: null, spaceId: null })).toBeNull()
  })

  it('builds Studio/Lineage locations and safe highlight segments', () => {
    const item = { ref: { type: 'TABLE', id: '42', spaceId: '7' }, db: 'dw', name: 'orders' }
    const sp = { ref: { type: 'TABLE', id: '42', spaceId: '8' }, spaceId: '8', clusterId: '10' }
    expect(tableStudioLocation(item, sp))
      .toEqual({ path: '/datastudio', query: { spaceId: '8', tableId: '42', clusterId: '10', database: 'dw', tableName: 'orders' } })
    expect(tableLineageLocation(item, sp))
      .toEqual({ path: '/lineage', query: { spaceId: '8', tableId: '42' } })
    expect(refKey({ type: 'table', id: 42, spaceId: 8 })).toBe('TABLE:8:42')
    expect(highlightSegments('dw.orders_1', 'ORDERS')).toEqual([
      { text: 'dw.', match: false },
      { text: 'orders', match: true },
      { text: '_1', match: false }
    ])

    const multi = {
      ref: { type: 'TABLE', id: '42', spaceId: '1' },
      spaces: [
        { ref: { type: 'TABLE', id: '42', spaceId: '1' }, spaceId: '1', hitTypes: ['TABLE_NAME'] },
        { ref: { type: 'TABLE', id: '42', spaceId: '2' }, spaceId: '2', hitTypes: ['TABLE_NAME'] }
      ]
    }
    expect(pickDefaultTableSpace(multi, { currentSpaceId: '2' })?.spaceId).toBe('2')
    expect(pickDefaultTableSpace(multi, { currentSpaceId: '9' })?.spaceId).toBe('1')
    expect(pickDefaultTableSpace(multi, { currentSpaceId: '2', preferredSpaceId: '1' })?.spaceId).toBe('1')
  })
})
