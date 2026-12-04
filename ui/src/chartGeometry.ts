/** Chart geometry as pure functions. One slot per poll, so charts over the same polls line up. */

/** The x of the middle of slot i, of n slots across the width. */
export function slotX(i: number, n: number, width: number): number {
  return ((i + 0.5) * width) / n
}

/** An SVG path through the values; null breaks the line, so a gap is a gap and never drawn across. */
export function linePath(values: readonly (number | null)[], max: number, width: number, height: number): string {
  let path = ''
  let drawing = false
  values.forEach((value, i) => {
    if (value === null) {
      drawing = false
      return
    }
    const x = slotX(i, values.length, width).toFixed(1)
    const y = (height - (value / max) * height).toFixed(1)
    // A lone point becomes a zero-length segment, which a round line cap shows as a dot.
    path += drawing ? `L${x} ${y}` : `M${x} ${y}L${x} ${y}`
    drawing = true
  })
  return path
}

/** The top of the y axis: the largest value, or 1 when there is nothing to scale by. */
export function axisMax(values: readonly (number | null)[]): number {
  return Math.max(0, ...values.filter((v) => v !== null)) || 1
}
