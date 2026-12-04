import { describe, expect, it } from 'vitest'
import type { TopQuery } from './derive'
import { sortQueries } from './sort'

const query = (statement_id: number, total: number, mean: number, calls: number): TopQuery => ({
  statement_id,
  role_name: 'shop',
  query: `SELECT ${statement_id}`,
  calls,
  total_exec_time_ms: total,
  mean_exec_time_ms: mean,
  share_of_total: 0,
  rows_per_call: 1,
  buffers_per_call: 1,
})

// A frequent fast lookup, a rare slow report, and one in between.
const lookup = query(1, 900, 0.5, 1800)
const report = query(2, 600, 300, 2)
const other = query(3, 1000, 10, 100)

describe('sortQueries', () => {
  it('puts the query that used the most database time first by default order', () => {
    expect(sortQueries([lookup, report, other], 'total_exec_time_ms').map((q) => q.statement_id)).toEqual([3, 1, 2])
  })

  it('by mean, puts the slowest single call first', () => {
    expect(sortQueries([lookup, report, other], 'mean_exec_time_ms').map((q) => q.statement_id)).toEqual([2, 3, 1])
  })

  it('by calls, puts the most frequent first', () => {
    expect(sortQueries([lookup, report, other], 'calls').map((q) => q.statement_id)).toEqual([1, 3, 2])
  })

  it('keeps ties in a stable order and does not change its input', () => {
    const rows = [query(5, 10, 1, 1), query(4, 10, 1, 1)]
    expect(sortQueries(rows, 'total_exec_time_ms').map((q) => q.statement_id)).toEqual([4, 5])
    expect(rows.map((q) => q.statement_id)).toEqual([5, 4])
  })
})
