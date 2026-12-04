import { describe, expect, it } from 'vitest'
import { axisMax, linePath, slotX } from './chartGeometry'

describe('linePath', () => {
  it('draws through consecutive values, highest at the top', () => {
    // Four slots of 25 across 100; the height is 10 and the scale is 10.
    expect(linePath([0, 10, 5, 5], 10, 100, 10)).toBe('M12.5 10.0L12.5 10.0L37.5 0.0L62.5 5.0L87.5 5.0')
  })

  it('breaks at a gap and starts again after it', () => {
    const path = linePath([5, null, 5, 5], 10, 100, 10)

    expect(path.match(/M/g)).toHaveLength(2)
    expect(path).not.toContain('37.5') // nothing is drawn in the gap's slot
  })

  it('draws nothing for only gaps', () => {
    expect(linePath([null, null], 10, 100, 10)).toBe('')
  })
})

describe('slotX and axisMax', () => {
  it('puts a point in the middle of its slot, so a line point sits over its bar', () => {
    expect(slotX(0, 4, 100)).toBe(12.5)
    expect(slotX(3, 4, 100)).toBe(87.5)
  })

  it('scales to the largest value and never to zero', () => {
    expect(axisMax([1, null, 7, 3])).toBe(7)
    expect(axisMax([null, 0])).toBe(1)
  })
})
