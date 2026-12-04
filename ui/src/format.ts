/** Durations as a person reads them: 0.42 ms, 12.3 ms, 1.24 s, 3.5 min. */
export function formatDuration(ms: number): string {
  if (ms < 1) return `${ms.toFixed(2)} ms`
  if (ms < 1000) return `${ms.toFixed(1)} ms`
  if (ms < 60_000) return `${(ms / 1000).toFixed(2)} s`
  return `${(ms / 60_000).toFixed(1)} min`
}

export function formatCount(n: number): string {
  return Math.round(n).toLocaleString('en-US')
}

/** Per-call averages: one decimal below 10, whole numbers above. */
export function formatPerCall(n: number): string {
  return n < 10 ? n.toFixed(1) : formatCount(n)
}

export function formatShare(share: number | null): string {
  return share === null ? '–' : `${(share * 100).toFixed(1)} %`
}

/** How long ago the collector last reported: 12 s, 3 min, 2 h. */
export function formatAge(seconds: number): string {
  if (seconds < 60) return `${Math.round(seconds)} s`
  if (seconds < 3600) return `${Math.floor(seconds / 60)} min`
  return `${Math.floor(seconds / 3600)} h`
}

/**
 * Calls per minute for one interval of the chart. The raw count of an interval that is longer
 * than usual (after a failed poll) would look like a burst of calls (DESIGN.md §7).
 */
export function callsPerMinute(calls: number | null, intervalSeconds: number | null): number | null {
  if (calls === null || intervalSeconds === null || intervalSeconds <= 0) return null
  return (calls * 60) / intervalSeconds
}
