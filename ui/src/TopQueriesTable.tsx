import { useState } from 'react'
import type { TopQuery } from './api'
import { formatCount, formatDuration, formatPerCall, formatShare } from './format'
import { type SortKey, sortQueries } from './sort'

interface Props {
  rows: TopQuery[]
  selectedId: number | null
  onSelect: (statementId: number) => void
}

const SORTABLE: { key: SortKey; label: string }[] = [
  { key: 'total_exec_time_ms', label: 'Total time' },
  { key: 'calls', label: 'Calls' },
  { key: 'mean_exec_time_ms', label: 'Mean' },
]

export function TopQueriesTable({ rows, selectedId, onSelect }: Props) {
  const [sortKey, setSortKey] = useState<SortKey>('total_exec_time_ms')
  const sorted = sortQueries(rows, sortKey)

  const header = (key: SortKey, label: string) => (
    <th key={key} className="num" aria-sort={sortKey === key ? 'descending' : 'none'}>
      <button type="button" className={sortKey === key ? 'sort active' : 'sort'} onClick={() => setSortKey(key)}>
        {label}
        {sortKey === key ? ' ▼' : ''}
      </button>
    </th>
  )

  return (
    <table className="queries">
      <thead>
        <tr>
          <th>Query</th>
          {SORTABLE.map(({ key, label }) => header(key, label))}
          <th className="num" title="Rows returned or changed per call">Rows / call</th>
          <th className="num" title="Shared blocks hit + read per call: the work one call does. Many blocks for few rows usually means a missing index.">
            Blocks / call
          </th>
        </tr>
      </thead>
      <tbody>
        {sorted.map((row) => (
          <tr
            key={row.statement_id}
            className={row.statement_id === selectedId ? 'selected' : undefined}
            aria-selected={row.statement_id === selectedId}
            tabIndex={0}
            onClick={() => onSelect(row.statement_id)}
            onKeyDown={(e) => {
              if (e.key === 'Enter' || e.key === ' ') {
                e.preventDefault()
                onSelect(row.statement_id)
              }
            }}
          >
            <td className="sql">
              <code>{row.query}</code>
              <span className="role">{row.role_name}</span>
            </td>
            <td className="num">
              {formatDuration(row.total_exec_time_ms)}
              <span className="share">{formatShare(row.share_of_total)}</span>
            </td>
            <td className="num">{formatCount(row.calls)}</td>
            <td className="num">{formatDuration(row.mean_exec_time_ms)}</td>
            <td className="num">{formatPerCall(row.rows_per_call)}</td>
            <td className="num">{formatPerCall(row.buffers_per_call)}</td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}
