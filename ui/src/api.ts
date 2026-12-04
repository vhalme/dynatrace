import { PostgrestClient } from '@supabase/postgrest-js'

// The page reads through Supabase's Data API with the publishable key, which may only read the
// monitoring schema. postgrest-js is the part of supabase-js that makes this call; the rest
// (auth, realtime, storage) is not needed and not shipped.
const url = import.meta.env.VITE_SUPABASE_URL
const key = import.meta.env.VITE_SUPABASE_PUBLISHABLE_KEY
if (!url || !key) {
  throw new Error('VITE_SUPABASE_URL and VITE_SUPABASE_PUBLISHABLE_KEY must be set in ../.env (see .env.example)')
}
const monitoring = new PostgrestClient(`${url}/rest/v1`, { headers: { apikey: key }, schema: 'monitoring' })

/** [poll id, statement id, calls, total ms, rows, buffers]: what one statement did before one poll. */
export type Delta = [number, number, number, number, number, number]

export interface Statement {
  id: number
  role_name: string
  query: string
}

/** What monitoring.feed returns (db/monitoring.sql): the polls after the cursor, within the last hour. */
export interface Feed {
  now: string // the database clock
  last_poll_at: string | null // null: the collector has never stored a poll
  polls: { id: number; polled_at: string; interval_seconds: number | null }[] // null: a gap
  deltas: Delta[]
  statements: Statement[]
}

/** @param after the polled_at of the newest poll already held, exactly as received; null for the whole hour */
export async function fetchFeed(after: string | null): Promise<Feed> {
  const { data, error } = await monitoring.rpc('feed', after ? { after } : {})
  if (error) throw new Error(error.message)
  return data as Feed
}
