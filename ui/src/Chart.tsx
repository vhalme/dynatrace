import { axisMax, linePath, slotX } from './chartGeometry'

interface Props {
  title: string
  kind: 'line' | 'bars'
  values: (number | null)[] // one per poll; null: nothing to show for that poll
  times: number[] // the polls' times, ms
  format: (value: number) => string
  hovered: number | null // the poll under the pointer, shared by the charts of one query
  onHover: (index: number | null) => void
}

const WIDTH = 1000 // the drawing's own units; the SVG stretches to the available width
const HEIGHT = 140
const clock = (ms: number) => new Date(ms).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' })

/** A line or bar chart drawn as plain SVG: a few elements, no chart library. */
export function Chart({ title, kind, values, times, format, hovered, onHover }: Props) {
  const max = axisMax(values)
  const n = values.length
  const known = values.filter((v) => v !== null)
  const at = hovered !== null && hovered < n ? hovered : null
  const summary = known.length ? `latest ${format(known.at(-1)!)}, highest ${format(max)}, ${n} intervals` : 'no data'

  return (
    <figure className="chart">
      <figcaption>
        {title}
        <span className="muted">
          {at === null ? ` · up to ${format(max)}` : ` · ${clock(times[at])}: ${values[at] === null ? 'no value' : format(values[at]!)}`}
        </span>
      </figcaption>
      <svg
        viewBox={`0 0 ${WIDTH} ${HEIGHT}`}
        preserveAspectRatio="none"
        role="img"
        aria-label={`${title}: ${summary}`}
        onPointerMove={(e) => {
          const box = e.currentTarget.getBoundingClientRect()
          onHover(Math.min(n - 1, Math.max(0, Math.floor(((e.clientX - box.left) / box.width) * n))))
        }}
        onPointerLeave={() => onHover(null)}
      >
        {at !== null && <rect className="cursor" x={(at * WIDTH) / n} width={WIDTH / n} height={HEIGHT} />}
        {kind === 'line' ? (
          <path className="line" d={linePath(values, max, WIDTH, HEIGHT)} />
        ) : (
          values.map((value, i) =>
            value === null ? null : (
              <rect
                key={times[i]}
                className="bar"
                x={slotX(i, n, WIDTH) - (WIDTH / n) * 0.4}
                width={(WIDTH / n) * 0.8}
                y={HEIGHT - (value / max) * HEIGHT}
                height={(value / max) * HEIGHT}
              />
            ),
          )
        )}
      </svg>
      <div className="axis muted">
        <span>{n > 0 && clock(times[0])}</span>
        <span>{n > 0 && clock(times[n - 1])}</span>
      </div>
    </figure>
  )
}
