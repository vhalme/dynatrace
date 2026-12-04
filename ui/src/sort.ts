import type { TopQuery } from './derive'

/** The three orders the brief asks for: by total time (default), mean time and calls. */
export type SortKey = 'total_exec_time_ms' | 'mean_exec_time_ms' | 'calls'

/** Largest first: the on-call engineer wants the worst query at the top. Ties keep a stable order. */
export function sortQueries(rows: readonly TopQuery[], key: SortKey): TopQuery[] {
  return [...rows].sort((a, b) => b[key] - a[key] || a.statement_id - b.statement_id)
}
