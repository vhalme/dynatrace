import { describe, expect, it } from 'vitest'
import type { Feed } from './api'
import { merge } from './store'

const at = (minute: number, second = 0) =>
  `2026-12-04T12:${String(minute).padStart(2, '0')}:${String(second).padStart(2, '0')}.123456+00:00`

const feed = (now: string, pollMinutes: number[], firstId = pollMinutes[0]): Feed => ({
  now,
  last_poll_at: pollMinutes.length ? at(pollMinutes.at(-1)!) : null,
  polls: pollMinutes.map((m, i) => ({ id: firstId + i, polled_at: at(m), interval_seconds: 60 })),
  deltas: pollMinutes.map((_, i) => [firstId + i, 7, 1, 1, 1, 1]),
  statements: [{ id: 7, role_name: 'shop', query: 'SELECT 7' }],
})

describe('merge', () => {
  it('a refresh appends the new polls and moves the cursor to the newest, as received', () => {
    const first = merge(undefined, feed(at(3), [1, 2]), 0)
    const second = merge(first, feed(at(4), [3]), 0)

    expect(second.polls.map((p) => p.id)).toEqual([1, 2, 3])
    expect(second.deltas.map((d) => d[0])).toEqual([1, 2, 3])
    expect(second.cursor).toBe(at(3)) // the exact string: microseconds are not lost on the way back
    expect(first.polls).toHaveLength(2) // the previous store is not changed
  })

  it('a refresh with nothing new keeps the data and the cursor', () => {
    const first = merge(undefined, feed(at(3), [1, 2]), 0)
    const second = merge(first, { ...feed(at(3, 30), []), last_poll_at: at(2) }, 5000)

    expect(second.polls).toEqual(first.polls)
    expect(second.cursor).toBe(at(2))
    expect(second.fetchedAt).toBe(5000)
  })

  it('drops polls older than an hour, with their deltas', () => {
    const first = merge(undefined, feed(at(3), [1, 2]), 0)
    const anHourLater = '2026-12-04T13:01:30+00:00' // minute 1 is now older than an hour, minute 2 is not
    const second = merge(first, { ...feed(anHourLater, []), last_poll_at: at(2) }, 0)

    expect(second.polls.map((p) => p.id)).toEqual([2])
    expect(second.deltas.map((d) => d[0])).toEqual([2])
    expect(second.statements.get(7)?.query).toBe('SELECT 7')
  })

  it('starts again when the tables were emptied and poll ids restart', () => {
    const first = merge(undefined, feed(at(3), [1, 2], 50), 0) // ids 50, 51
    const second = merge(first, feed(at(5), [4], 1), 0) // a newer poll with id 1

    expect(second.polls.map((p) => p.id)).toEqual([1])
    expect(second.deltas.map((d) => d[0])).toEqual([1])
  })

  it('reports when the collector last stored a poll, or that it never did', () => {
    expect(merge(undefined, feed(at(3), []), 0).lastPollAt).toBeNull()
    expect(merge(undefined, feed(at(3), [1]), 0).lastPollAt).toBe(Date.parse(at(1)))
  })
})
