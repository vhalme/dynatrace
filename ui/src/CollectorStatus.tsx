import { useEffect, useState } from 'react'
import { formatAge } from './format'
import { ageAtFetch, STALE_AFTER_SECONDS, type Store } from './store'

/**
 * When the collector last reported, counting up every second; a warning once the data is stale,
 * naming the cause: the collector (it was already late at the last fetch) or the page (it has
 * not fetched since). The only part of the page that re-renders on a timer. The seconds since
 * the last fetch are counted with performance.now(), so the browser's clock is never compared
 * with the database's.
 */
export function CollectorStatus({ store }: { store: Store }) {
  const [clock, setClock] = useState(() => performance.now())
  useEffect(() => {
    const timer = setInterval(() => setClock(performance.now()), 1000)
    return () => clearInterval(timer)
  }, [])

  const atFetch = ageAtFetch(store)
  if (atFetch === null) {
    return (
      <p className="warning" role="alert">
        The collector has not reported yet: there is no data to show.
      </p>
    )
  }
  const sinceFetch = Math.max(0, clock - store.fetchedAt) / 1000
  const age = atFetch + sinceFetch
  if (atFetch > STALE_AFTER_SECONDS) {
    return (
      <p className="warning" role="alert">
        The collector has not reported for {formatAge(age)}. The numbers below are not current.
      </p>
    )
  }
  if (age > STALE_AFTER_SECONDS) {
    return (
      <p className="warning" role="alert">
        Not refreshed for {formatAge(sinceFetch)}; the numbers below may not be current.
      </p>
    )
  }
  return <p className="muted status">last collected {formatAge(age)} ago</p>
}
