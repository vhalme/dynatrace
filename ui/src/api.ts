import { createClient } from '@supabase/supabase-js'

// The page reads the monitoring schema through Supabase's Data API with the publishable key: it can
// call the three read functions in db/monitoring.sql and nothing else (DESIGN.md §5, ADR 0005).
const url = import.meta.env.VITE_SUPABASE_URL
const key = import.meta.env.VITE_SUPABASE_PUBLISHABLE_KEY
if (!url || !key) {
  throw new Error('VITE_SUPABASE_URL and VITE_SUPABASE_PUBLISHABLE_KEY must be set in ../.env (see .env.example)')
}
const monitoring = createClient(url, key).schema('monitoring')

/** One statement over the window, as monitoring.top_queries returns it. */
export interface TopQuery {
  statement_id: number
  role_name: string
  query: string
  calls: number
  total_exec_time_ms: number
  mean_exec_time_ms: number
  share_of_total: number
  rows_per_call: number
  buffers_per_call: number
}

/** One poll for one statement, as monitoring.query_series returns it. */
export interface SeriesPoint {
  polled_at: string
  interval_seconds: number | null // null: no interval (first poll, or after downtime)
  calls: number | null // null: a gap; 0: polled, not called
  mean_exec_time_ms: number | null
}

export interface CollectorStatus {
  last_poll_at: string | null // null: the collector has never stored a poll
  seconds_since_last_poll: number | null
}

export async function fetchTopQueries(windowMinutes: number): Promise<TopQuery[]> {
  const { data, error } = await monitoring.rpc('top_queries', { window_minutes: windowMinutes })
  if (error) throw new Error(error.message)
  return data as TopQuery[]
}

export async function fetchSeries(statementId: number, windowMinutes: number): Promise<SeriesPoint[]> {
  const { data, error } = await monitoring.rpc('query_series', {
    statement_id: statementId,
    window_minutes: windowMinutes,
  })
  if (error) throw new Error(error.message)
  return data as SeriesPoint[]
}

export async function fetchCollectorStatus(): Promise<CollectorStatus> {
  const { data, error } = await monitoring.rpc('collector_status')
  if (error) throw new Error(error.message)
  return (data as CollectorStatus[])[0]
}
