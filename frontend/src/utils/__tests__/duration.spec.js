import { describe, expect, it } from 'vitest'
import { formatDuration, formatDurationMs } from '../duration'

describe('formatDuration (seconds)', () => {
  it('adapts the unit and shows at most two levels', () => {
    expect(formatDuration(20)).toBe('20 秒')
    expect(formatDuration(600)).toBe('10 分')
    expect(formatDuration(750)).toBe('12 分 30 秒')
    expect(formatDuration(7980)).toBe('2 小时 13 分')
    expect(formatDuration(7200)).toBe('2 小时')
    expect(formatDuration(93600)).toBe('1 天 2 小时')
    expect(formatDuration(172800)).toBe('2 天')
  })
  it('returns - for missing or invalid values', () => {
    for (const v of [null, undefined, '', 'abc', -1]) expect(formatDuration(v)).toBe('-')
    expect(formatDuration(0)).toBe('0 秒')
  })
})

describe('formatDurationMs', () => {
  it('keeps sub-second and one-decimal precision for short durations', () => {
    expect(formatDurationMs(350)).toBe('350 毫秒')
    expect(formatDurationMs(1234)).toBe('1.2 秒')
    expect(formatDurationMs(5000)).toBe('5 秒')
    expect(formatDurationMs(192000)).toBe('3 分 12 秒')
    expect(formatDurationMs(-5)).toBe('-')
  })
})
