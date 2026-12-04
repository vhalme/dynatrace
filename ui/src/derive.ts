import { callsPerMinute } from './format'
import type { Store } from './store'

/** One statement over the window: a row of the top-queries table. */
export interface TopQuery {
  statement_id: number
  role_name: string
  query: string
  calls: number
  total_exec_time_ms: number
  mean_exec_time_ms: number // total / calls over the window, never a mean of interval means
  share_of_total: number | null // this statement's part of all database time in the window
  rows_per_call: number
  buffers_per_call: number // shared blocks hit + read: the work one call does
}

/** One poll of one statement: a point of its charts. */
export interface SeriesPoint {
  at: number
  mean: number | null // null: the statement did not run, or a gap
  callsPerMinute: number | null // null: a gap (not collecting); 0: collecting, not called
}

/**
 * The top-queries table for the last `minutes`. A poll counts only if its whole interval lies in
 * the window, so the window never includes activity from before it (it can miss up to one poll
 * interval at its start).
 */
export function topQueries(store: Store, minutes: number): TopQuery[] {
  const cutoff = store.now - minutes * 60_000
  // Polls are in time order: once one interval starts inside the window, all later ones do.
  const first = store.polls.find((p) => p.intervalSeconds !== null && p.at - p.intervalSeconds * 1000 >= cutoff)
  if (!first) return []

  const sums = new Map<number, { calls: number; total: number; rows: number; buffers: number }>()
  let allTime = 0
  for (const [pollId, statementId, calls, total, rows, buffers] of store.deltas) {
    if (pollId < first.id) continue
    const sum = sums.get(statementId) ?? { calls: 0, total: 0, rows: 0, buffers: 0 }
    sums.set(statementId, { calls: sum.calls + calls, total: sum.total + total, rows: sum.rows + rows, buffers: sum.buffers + buffers })
    allTime += total
  }
  return [...sums].map(([id, sum]) => ({
    statement_id: id,
    role_name: store.statements.get(id)?.role_name ?? '',
    query: store.statements.get(id)?.query ?? '',
    calls: sum.calls,
    total_exec_time_ms: sum.total,
    mean_exec_time_ms: sum.total / sum.calls,
    share_of_total: allTime > 0 ? sum.total / allTime : null,
    rows_per_call: sum.rows / sum.calls,
    buffers_per_call: sum.buffers / sum.calls,
  }))
}

/** One statement, poll by poll, over the same window as the table. */
export function series(store: Store, statementId: number, minutes: number): SeriesPoint[] {
  const cutoff = store.now - minutes * 60_000
  const ofStatement = new Map(store.deltas.filter((d) => d[1] === statementId).map((d) => [d[0], d]))
  return store.polls
    .filter((p) => p.at - (p.intervalSeconds ?? 0) * 1000 >= cutoff)
    .map((p) => {
      const delta = ofStatement.get(p.id)
      return {
        at: p.at,
        mean: delta ? delta[3] / delta[2] : null,
        callsPerMinute: callsPerMinute(delta?.[2] ?? 0, p.intervalSeconds),
      }
    })
}
