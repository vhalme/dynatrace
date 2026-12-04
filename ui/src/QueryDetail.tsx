import { useState } from 'react'
import { Chart } from './Chart'
import type { SeriesPoint } from './derive'
import { formatDuration } from './format'

/** The selected query over the window: mean latency and calls per minute, one slot per poll. */
export function QueryDetail({ points }: { points: SeriesPoint[] }) {
  const [hovered, setHovered] = useState<number | null>(null)
  const times = points.map((p) => p.at)

  return (
    <section aria-label="Selected query over time">
      <Chart
        title="Mean latency per interval"
        kind="line"
        values={points.map((p) => p.mean)}
        times={times}
        format={formatDuration}
        hovered={hovered}
        onHover={setHovered}
      />
      <Chart
        title="Calls per minute in each interval"
        kind="bars"
        values={points.map((p) => p.callsPerMinute)}
        times={times}
        format={(v: number) => v.toFixed(0)}
        hovered={hovered}
        onHover={setHovered}
      />
      <p className="muted">Gaps: the collector was not running or had just started. No mean: the query did not run.</p>
    </section>
  )
}
