import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useMemo, useState } from 'react'
import { fetchFeed } from './api'
import { CollectorStatus } from './CollectorStatus'
import { series, topQueries } from './derive'
import { QueryDetail } from './QueryDetail'
import { ageAtFetch, merge, STALE_AFTER_SECONDS, type Store } from './store'
import { TopQueriesTable } from './TopQueriesTable'

const WINDOWS = [5, 15, 60]
const REFRESH_MS = 15_000 // the collector's default poll interval: refreshing faster shows nothing new
const FEED = ['feed']

export function App() {
  const [windowMinutes, setWindowMinutes] = useState(15)
  const [autoRefresh, setAutoRefresh] = useState(true)
  const [selectedId, setSelectedId] = useState<number | null>(null)

  // The one request of the page: the polls since the newest one held, merged into the local hour.
  // Window, sort and selection below are computed from that copy and never wait for the network.
  const queryClient = useQueryClient()
  const feed = useQuery({
    queryKey: FEED,
    queryFn: async () => {
      const held = queryClient.getQueryData<Store>(FEED)
      return merge(held, await fetchFeed(held?.cursor ?? null), performance.now())
    },
    refetchInterval: autoRefresh ? REFRESH_MS : false,
    structuralSharing: false, // merge already builds the new store; no need to compare it with the old one
  })
  const store = feed.data

  const rows = useMemo(() => (store ? topQueries(store, windowMinutes) : []), [store, windowMinutes])
  const selected = rows.find((q) => q.statement_id === selectedId) ?? null
  const points = useMemo(
    () => (store && selected ? series(store, selected.statement_id, windowMinutes) : []),
    [store, selected, windowMinutes],
  )
  const stale = store ? (ageAtFetch(store) ?? Infinity) > STALE_AFTER_SECONDS : false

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
          <button type="button" onClick={() => void feed.refetch()} disabled={feed.isFetching}>
            {feed.isFetching ? 'Refreshing…' : 'Refresh'}
          </button>
        </div>
      </header>

      {store && <CollectorStatus store={store} />}
      {feed.isError && (
        <p className="error" role="alert">
          Could not {store ? 'refresh' : 'load'} the data: {feed.error.message}{' '}
          <button type="button" onClick={() => void feed.refetch()}>
            Retry
          </button>
        </p>
      )}

      <h2>Top queries, last {windowMinutes} minutes</h2>
      {feed.isPending && <p className="muted">Loading…</p>}
      {store && rows.length === 0 && (
        <p className="muted">
          {stale
            ? 'No data: the collector is not reporting.'
            : `No query ran in the last ${windowMinutes} minutes (or the collector only just started).`}
        </p>
      )}
      {rows.length > 0 && (
        <TopQueriesTable rows={rows} selectedId={selectedId} onSelect={setSelectedId} detail={<QueryDetail points={points} />} />
      )}
    </main>
  )
}
