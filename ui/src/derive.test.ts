import { describe, expect, it } from 'vitest'
import type { Delta } from './api'
import { series, topQueries } from './derive'
import type { Poll, Store } from './store'

const NOW = Date.parse('2026-12-04T12:00:00Z')
const secondsAgo = (s: number) => NOW - s * 1000

/** A first poll (a gap) 60 s ago, then three 15-second polls; ids 1 to 4. */
const POLLS: Poll[] = [
  { id: 1, at: secondsAgo(60), intervalSeconds: null },
  { id: 2, at: secondsAgo(45), intervalSeconds: 15 },
  { id: 3, at: secondsAgo(30), intervalSeconds: 15 },
  { id: 4, at: secondsAgo(15), intervalSeconds: 15 },
]

const store = (deltas: Delta[], polls: Poll[] = POLLS): Store => ({
  now: NOW,
  fetchedAt: 0,
  lastPollAt: polls.at(-1)?.at ?? null,
  cursor: null,
  polls,
  deltas,
  statements: new Map([
    [1, { id: 1, role_name: 'shop', query: 'SELECT a' }],
    [2, { id: 2, role_name: 'shop', query: 'SELECT b' }],
  ]),
})

const row = (s: Store, id: number, minutes = 15) => topQueries(s, minutes).find((q) => q.statement_id === id)!

describe('topQueries', () => {
  it('mean is total over calls, not the average of interval means', () => {
    // One 100 ms call, then nine 1 ms calls. The average of the two interval means would be 50.5 ms.
    const s = store([[2, 1, 1, 100, 1, 10], [3, 1, 9, 9, 9, 90]])

    expect(row(s, 1).mean_exec_time_ms).toBeCloseTo(10.9)
    expect(row(s, 1).calls).toBe(10)
  })

  it('shares of database time add up to one', () => {
    const s = store([[2, 1, 1, 90, 1, 1], [3, 2, 3, 10, 3, 3]])

    expect(row(s, 1).share_of_total).toBeCloseTo(0.9)
    expect(topQueries(s, 15).reduce((sum, q) => sum + q.share_of_total!, 0)).toBeCloseTo(1)
  })

  it('rows and buffers per call are their own sums', () => {
    const s = store([[2, 1, 2, 4, 5, 40]])

    expect(row(s, 1).rows_per_call).toBe(2.5)
    expect(row(s, 1).buffers_per_call).toBe(20)
  })

  it('counts only intervals that lie inside the window', () => {
    // An interval that started 20 minutes ago and ended 14 minutes ago is outside a 15-minute window.
    const polls: Poll[] = [{ id: 1, at: secondsAgo(14 * 60), intervalSeconds: 6 * 60 }, ...POLLS.slice(1)]
    const s = store([[1, 1, 1000, 1000, 0, 0], [2, 1, 4, 4, 0, 0]], polls)

    expect(row(s, 1, 15).calls).toBe(4)
    expect(row(s, 1, 30).calls).toBe(1004)
  })

  it('is empty when no interval lies in the window', () => {
    expect(topQueries(store([], [POLLS[0]]), 15)).toEqual([])
  })
})

describe('series', () => {
  it('shows a gap when not collecting, and zero when the statement did not run', () => {
    const points = series(store([[2, 1, 1, 100, 1, 1], [3, 1, 9, 9, 9, 9]]), 1, 15)

    expect(points.map((p) => p.callsPerMinute)).toEqual([null, 4, 36, 0]) // gap, 1 and 9 calls in 15 s, idle
    expect(points.map((p) => p.mean)).toEqual([null, 100, 1, null]) // no mean without calls
  })

  it('covers the same window as the table', () => {
    const polls: Poll[] = [{ id: 1, at: secondsAgo(14 * 60), intervalSeconds: 6 * 60 }, ...POLLS.slice(1)]
    const s = store([[1, 1, 1000, 1000, 0, 0], [2, 1, 4, 4, 0, 0]], polls)

    expect(series(s, 1, 15).map((p) => p.at)).toEqual(polls.slice(1).map((p) => p.at))
  })

  it('a longer interval after a failed poll is not a burst of calls', () => {
    const polls: Poll[] = [...POLLS.slice(0, 3), { id: 4, at: NOW, intervalSeconds: 30 }]
    const points = series(store([[3, 1, 10, 10, 0, 0], [4, 1, 20, 20, 0, 0]], polls), 1, 15)

    expect(points.at(-1)!.callsPerMinute).toBe(points.at(-2)!.callsPerMinute)
  })
})
