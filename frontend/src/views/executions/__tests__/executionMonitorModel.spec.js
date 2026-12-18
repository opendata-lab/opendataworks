import dayjs from 'dayjs'
import { describe, expect, it } from 'vitest'
import {
  buildPortalRunParams,
  parseRunsQuery,
  serializeRunsQuery
} from '../executionMonitorModel'

describe('execution monitor model', () => {
  it('parses and serializes portal run query, drops spaceId in all scope, and clears time bounds on runId', () => {
    const parsedAll = parseRunsQuery({ scope: 'all', spaceId: '9', status: 'failed', page: '2' }, '1')
    expect(parsedAll.scope).toBe('all')
    expect(parsedAll.spaceId).toBe('')
    expect(serializeRunsQuery(parsedAll)).toEqual({ scope: 'all', status: 'failed', page: '2' })

    const parsedPoint = parseRunsQuery({ scope: 'current', spaceId: '3', runId: '77', timeRange: 'today' }, '1')
    const pointParams = buildPortalRunParams(parsedPoint, dayjs('2026-12-17T10:00:00'))
    expect(pointParams).toEqual({ scope: 'current', spaceId: 3, runId: 77, page: 1, size: 20 })
    expect(pointParams).not.toHaveProperty('from')
    expect(pointParams).not.toHaveProperty('to')

    const explicitToday = buildPortalRunParams({
      scope: 'current', spaceId: '3', status: 'failed',
      from: '2026-12-17T00:00:00', to: '2026-12-18T00:00:00', page: 1, size: 20
    })
    expect(explicitToday).toEqual({
      scope: 'current', spaceId: 3, status: 'failed',
      from: '2026-12-17T00:00:00', to: '2026-12-18T00:00:00', page: 1, size: 20
    })
  })
})
