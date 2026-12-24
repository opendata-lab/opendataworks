import { describe, expect, it } from 'vitest'
import { fmtDuration } from '../format'

describe('fmtDuration', () => {
  it('结束 − 开始，按秒、分、小时显示', () => {
    expect(fmtDuration({ startedAt: '2026-12-24T02:00:00', finishedAt: '2026-12-24T02:00:42' })).toBe('42 秒')
    expect(fmtDuration({ startedAt: '2026-12-24T02:00:00', finishedAt: '2026-12-24T02:03:05' })).toBe('3 分 5 秒')
    expect(fmtDuration({ startedAt: '2026-12-24T02:00:00', finishedAt: '2026-12-24T03:20:00' })).toBe('1 小时 20 分')
  })

  it('还在跑的显示已进行多久；没有开始时间显示 —', () => {
    const now = new Date('2026-12-24T02:10:00').getTime()
    expect(fmtDuration({ startedAt: '2026-12-24T02:00:00', status: 'RUNNING' }, now)).toBe('已进行 10 分')
    expect(fmtDuration({ status: 'SKIPPED' })).toBe('—')
  })
})
