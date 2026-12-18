import { describe, expect, it } from 'vitest'
import { demoAdapter } from '@/demo/mockServer'

const request = async (url, params = {}) => {
  const response = await demoAdapter({
    method: 'get',
    url,
    baseURL: '',
    params
  })
  return response.data.data
}

describe('execution monitor demo endpoints', () => {
  it('returns workflow rows and same-response statistics', async () => {
    const result = await request('/v1/executions/workflow-instances', {
      status: 'failed',
      pageNum: 1,
      pageSize: 10
    })

    expect(result.records).toEqual(expect.arrayContaining([
      expect.objectContaining({
        workflowId: 2,
        status: 'failed',
        expandable: true
      })
    ]))
    expect(result.statistics.totalExecutions).toBe(result.total)
    expect(result.statistics.failedCount).toBe(result.total)
  })

  it('returns task rows for an expanded workflow instance', async () => {
    const rows = await request('/v1/executions/workflows/1/instances/900006/tasks')

    expect(rows).toEqual(expect.arrayContaining([
      expect.objectContaining({
        platformTaskId: 1,
        taskName: expect.any(String)
      })
    ]))
  })

  it('serves portal runs and both overviews in demo mode with pre-filter status counts', async () => {
    const runs = await request('/v1/portal/runs', { scope: 'current', status: 'failed', page: 1, size: 10 })
    expect(runs.counts.all).toBeGreaterThanOrEqual(runs.counts.failed)
    expect(runs.records.every((r) => r.status === 'failed')).toBe(true)

    const data = await request('/v1/portal/overview/data')
    expect(data.totalTables).toBeGreaterThan(0)
    expect(data.storage).toBeTruthy()
    expect(data.completeness).toBeTruthy()

    const ops = await request('/v1/portal/overview/ops', { scope: 'all' })
    expect(ops.totalTasks).toBeGreaterThan(0)
    expect(ops.completionTrend).toHaveLength(24)
  })
})
