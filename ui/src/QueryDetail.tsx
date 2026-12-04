import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { Bar, BarChart, CartesianGrid, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { fetchSeries, type TopQuery } from './api'
import { callsPerMinute, formatDuration } from './format'

interface Props {
  query: TopQuery
  windowMinutes: number
  refetchInterval: number | false
}

const time = (iso: string) => new Date(iso).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' })

/** The selected query over the window: mean latency and calls per minute, one point per poll. */
export function QueryDetail({ query, windowMinutes, refetchInterval }: Props) {
  const series = useQuery({
    queryKey: ['series', query.statement_id, windowMinutes],
    queryFn: () => fetchSeries(query.statement_id, windowMinutes),
    refetchInterval,
    placeholderData: keepPreviousData,
  })

  // Gaps (no interval) stay null, so the charts break instead of drawing a zero.
  const points = (series.data ?? []).map((p) => ({
    time: time(p.polled_at),
    mean: p.mean_exec_time_ms,
    callsPerMinute: callsPerMinute(p.calls, p.interval_seconds),
  }))

  return (
    <section className="detail" aria-label="Selected query">
      <pre className="full-sql">{query.query}</pre>
      {series.isError && <p className="error">Could not load the chart: {series.error.message}</p>}
      {series.isPending && <p className="muted">Loading the chart…</p>}
      {series.isSuccess && (
        <>
          <h3>Mean latency per interval</h3>
          <ResponsiveContainer width="100%" height={180}>
            <LineChart data={points} syncId="query" margin={{ left: 8, right: 16 }}>
              <CartesianGrid strokeDasharray="3 3" />
              {/* band scale: one slot per poll, as in the bar chart below, so the two line up */}
              <XAxis dataKey="time" minTickGap={40} scale="band" />
              <YAxis tickFormatter={(v: number) => formatDuration(v)} width={80} />
              <Tooltip formatter={(v) => (typeof v === 'number' ? formatDuration(v) : '–')} />
              <Line dataKey="mean" name="Mean" type="monotone" stroke="#1a56db" dot={false} connectNulls={false} isAnimationActive={false} />
            </LineChart>
          </ResponsiveContainer>
          <h3>Calls per minute in each interval</h3>
          <ResponsiveContainer width="100%" height={140}>
            <BarChart data={points} syncId="query" margin={{ left: 8, right: 16 }}>
              <CartesianGrid strokeDasharray="3 3" />
              <XAxis dataKey="time" minTickGap={40} />
              <YAxis width={80} />
              <Tooltip formatter={(v) => (typeof v === 'number' ? v.toFixed(0) : '–')} />
              <Bar dataKey="callsPerMinute" name="Calls / min" fill="#7da2e8" isAnimationActive={false} />
            </BarChart>
          </ResponsiveContainer>
          <p className="muted">Gaps: the collector was not running or had just started. No mean: the query did not run.</p>
        </>
      )}
    </section>
  )
}
