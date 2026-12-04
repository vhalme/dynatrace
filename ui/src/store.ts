import type { Delta, Feed, Statement } from './api'

export interface Poll {
  id: number
  at: number // polled_at, ms
  intervalSeconds: number | null // null: no interval (first poll, or the first after downtime)
}

/**
 * The last hour of the monitoring data, held in the browser. Every number on the page is derived
 * from it (derive.ts), so no interaction waits for the network; a refresh only adds new polls.
 */
export interface Store {
  now: number // the database clock at the last fetch, ms
  fetchedAt: number // performance.now() at the last fetch: for counting seconds since, without the browser's clock
  lastPollAt: number | null
  cursor: string | null // polled_at of the newest poll, as received: the next fetch asks for polls after it
  polls: Poll[] // oldest first
  deltas: Delta[] // in poll order
  statements: Map<number, Statement>
}

const HOUR_MS = 60 * 60_000

export const STALE_AFTER_SECONDS = 60 // four missed polls: the numbers on the page are no longer current

/** Seconds since the collector's last poll, at the moment of the last fetch (database clock). */
export function ageAtFetch(store: Store): number | null {
  return store.lastPollAt === null ? null : (store.now - store.lastPollAt) / 1000
}

/** Adds a feed to the store and drops what is older than an hour. Pure: returns a new store. */
export function merge(previous: Store | undefined, feed: Feed, fetchedAt: number): Store {
  const incoming = feed.polls.map((p) => ({ id: p.id, at: Date.parse(p.polled_at), intervalSeconds: p.interval_seconds }))
  // Poll ids only grow. If a new poll's id is not higher, the tables were emptied: start again.
  const restarted = previous && incoming.length > 0 && incoming[0].id <= (previous.polls.at(-1)?.id ?? 0)
  const base = restarted ? undefined : previous

  const now = Date.parse(feed.now)
  const polls = [...(base?.polls ?? []), ...incoming].filter((p) => p.at > now - HOUR_MS)
  const oldestId = polls[0]?.id ?? Infinity
  const statements = new Map(base?.statements)
  for (const s of feed.statements) statements.set(s.id, s)

  return {
    now,
    fetchedAt,
    lastPollAt: feed.last_poll_at === null ? null : Date.parse(feed.last_poll_at),
    cursor: feed.polls.at(-1)?.polled_at ?? base?.cursor ?? null,
    polls,
    deltas: [...(base?.deltas ?? []), ...feed.deltas].filter((d) => d[0] >= oldestId),
    statements,
  }
}
