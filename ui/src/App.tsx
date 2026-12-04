import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { fetchCollectorStatus, fetchTopQueries } from './api'
import { formatAge } from './format'
import { QueryDetail } from './QueryDetail'
import { TopQueriesTable } from './TopQueriesTable'

const WINDOWS = [5, 15, 60]
const REFRESH_MS = 15_000 // the collector's default poll interval: refreshing faster shows nothing new
const STALE_AFTER_SECONDS = 60 // four missed polls: the numbers on the page are no longer current

export function App() {
  const [windowMinutes, setWindowMinutes] = useState(15)
  const [autoRefresh, setAutoRefresh] = useState(true)
  const [selectedId, setSelectedId] = useState<number | null>(null)
  const refetchInterval = autoRefresh ? REFRESH_MS : false

  const top = useQuery({
    queryKey: ['top', windowMinutes],
    queryFn: () => fetchTopQueries(windowMinutes),
    refetchInterval,
    placeholderData: keepPreviousData, // keep the table while a new window loads
  })
  const status = useQuery({ queryKey: ['status'], queryFn: fetchCollectorStatus, refetchInterval })

  const secondsSince = status.data?.seconds_since_last_poll ?? null
  const neverReported = status.isSuccess && secondsSince === null
  const stale = neverReported || (secondsSince !== null && secondsSince > STALE_AFTER_SECONDS)
  const selected = top.data?.find((q) => q.statement_id === selectedId) ?? null

  const refresh = () => {
    void top.refetch()
    void status.refetch()
  }

  return (
    <main>
      <header>
        <h1>Mini Database Monitor</h1>
        <div className="controls">
          <label>
            Window{' '}
            <select value={windowMinutes} onChange={(e) => setWindowMinutes(Number(e.target.value))}>
              {WINDOWS.map((m) => (
                <option key={m} value={m}>
                  last {m} min
                </option>
              ))}
            </select>
          </label>
          <label>
            <input type="checkbox" checked={autoRefresh} onChange={(e) => setAutoRefresh(e.target.checked)} /> Auto-refresh
          </label>
          <button type="button" onClick={refresh} disabled={top.isFetching}>
            {top.isFetching ? 'Refreshing…' : 'Refresh'}
          </button>
          <span className="muted" aria-live="polite">
            {secondsSince !== null && `last collected ${formatAge(secondsSince)} ago`}
          </span>
        </div>
      </header>

      {stale && (
        <p className="warning" role="alert">
          {neverReported
            ? 'The collector has not reported yet: there is no data to show.'
            : `The collector has not reported for ${formatAge(secondsSince!)}. The numbers below are not current.`}
        </p>
      )}

      <h2>Top queries, last {windowMinutes} minutes</h2>
      {top.isPending && <p className="muted">Loading…</p>}
      {top.isError && (
        <p className="error" role="alert">
          Could not load the top queries: {top.error.message}{' '}
          <button type="button" onClick={refresh}>
            Retry
          </button>
        </p>
      )}
      {top.isSuccess && top.data.length === 0 && (
        <p className="muted">
          {stale
            ? 'No data: the collector is not reporting.'
            : `No query ran in the last ${windowMinutes} minutes (or the collector only just started).`}
        </p>
      )}
      {top.isSuccess && top.data.length > 0 && (
        <TopQueriesTable rows={top.data} selectedId={selectedId} onSelect={setSelectedId} />
      )}

      {selected && <QueryDetail query={selected} windowMinutes={windowMinutes} refetchInterval={refetchInterval} />}
    </main>
  )
}
