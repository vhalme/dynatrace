import { describe, expect, it } from 'vitest'
import { callsPerMinute, formatAge, formatDuration, formatShare } from './format'

describe('formatDuration', () => {
  it('picks the unit a person reads easily', () => {
    expect(formatDuration(0.42)).toBe('0.42 ms')
    expect(formatDuration(12.34)).toBe('12.3 ms')
    expect(formatDuration(1240)).toBe('1.24 s')
    expect(formatDuration(210_000)).toBe('3.5 min')
  })
})

describe('formatShare and formatAge', () => {
  it('shows a share as a percentage, and no share as a dash', () => {
    expect(formatShare(0.916)).toBe('91.6 %')
    expect(formatShare(null)).toBe('–')
  })

  it('shows the collector age in the largest whole unit', () => {
    expect(formatAge(12.4)).toBe('12 s')
    expect(formatAge(185)).toBe('3 min')
    expect(formatAge(7300)).toBe('2 h')
  })
})

describe('callsPerMinute', () => {
  it('is the same picture as calls per interval when intervals are 15 s', () => {
    expect(callsPerMinute(30, 15)).toBe(120)
  })

  it('does not turn a longer interval after a failed poll into a burst', () => {
    // 60 calls over 30 s is the same rate as 30 calls over 15 s.
    expect(callsPerMinute(60, 30)).toBe(callsPerMinute(30, 15))
  })

  it('keeps a gap a gap, and an idle interval zero', () => {
    expect(callsPerMinute(null, null)).toBeNull()
    expect(callsPerMinute(0, 15)).toBe(0)
  })
})
